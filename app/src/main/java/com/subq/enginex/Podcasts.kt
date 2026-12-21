package com.subq.enginex

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class PodcastShow(
    val id: String,
    val title: String,
    val artist: String,
    val genre: String,
    val artworkUrl: String,
) {
    fun toStation(): Station = Station(
        id = SHOW_ID_PREFIX + id,
        title = title,
        subtitle = listOf(artist, genre).filter { it.isNotBlank() }.distinct().joinToString(" · "),
        streamUrl = "",
        artworkUrl = artworkUrl.ifBlank { null },
        folder = "podcasts",
    )

    companion object {
        const val SHOW_ID_PREFIX = "podcastshow:"
    }
}

/**
 * Русские подкасты через открытые данные Apple: чарт подкастов (Marketing Tools RSS)
 * и выпуски через iTunes Lookup (entity=podcastEpisode, у выпусков есть прямой episodeUrl).
 * Данные кэшируются в SharedPreferences, при недоступности сети используется кэш/запасной список.
 */
object Podcasts {
    private const val PREFS = "enginex_podcasts"
    private const val KEY_TOP = "top_json"
    private const val KEY_TS = "top_ts"
    private const val TOP_URL =
        "https://rss.applemarketingtools.com/api/v2/ru/podcasts/top/30/podcasts.json"
    private const val LOOKUP_BASE = "https://itunes.apple.com/lookup"
    private const val TOP_TTL_MS = 6 * 60 * 60 * 1000L
    private const val EPISODE_TTL_MS = 30 * 60 * 1000L
    private const val UA = "EngineX/0.3.47 (Android)"

    private data class CachedEpisodes(val at: Long, val episodes: List<Station>)
    private val episodeCache = ConcurrentHashMap<String, CachedEpisodes>()

    /** Кэш (даже устаревший) или встроенный запасной список — для мгновенного показа. */
    fun cachedTop(context: Context): List<PodcastShow> {
        val raw = prefs(context).getString(KEY_TOP, null)
        val parsed = raw?.let { runCatching { parseTop(it) }.getOrNull() }.orEmpty()
        return if (parsed.isNotEmpty()) parsed else FALLBACK_TOP
    }

    fun isCacheFresh(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val ts = prefs(context).getLong(KEY_TS, 0L)
        return ts > 0L && now - ts < TOP_TTL_MS &&
            !prefs(context).getString(KEY_TOP, null).isNullOrBlank()
    }

    /** Блокирующий: свежий кэш → сеть → устаревший кэш/запасной список. Вызывать в фоне. */
    fun topShows(context: Context): List<PodcastShow> {
        if (isCacheFresh(context)) return cachedTop(context)
        return refreshTop(context)
    }

    /** Принудительное обновление из сети (в фоне); при ошибке — кэш/запасной список. */
    fun refreshTop(context: Context): List<PodcastShow> {
        return try {
            val shows = fetchTop()
            if (shows.isNotEmpty()) {
                prefs(context).edit()
                    .putString(KEY_TOP, serializeTop(shows))
                    .putLong(KEY_TS, System.currentTimeMillis())
                    .apply()
                shows
            } else {
                cachedTop(context)
            }
        } catch (e: Exception) {
            android.util.Log.w("EngineXPodcasts", "top fetch failed: ${e.message}")
            cachedTop(context)
        }
    }

    private fun fetchTop(): List<PodcastShow> {
        val body = httpGet(TOP_URL)
        val shows = parseTop(body)
        if (shows.isEmpty()) throw IOException("empty podcast chart")
        return shows
    }

    /** Выпуски подкаста: Station с прямым streamUrl (mp3/m4a из Apple lookup). */
    fun episodes(context: Context, show: PodcastShow): List<Station> {
        val cached = episodeCache[show.id]
        val now = System.currentTimeMillis()
        if (cached != null && now - cached.at < EPISODE_TTL_MS) return cached.episodes
        return try {
            val list = fetchEpisodes(show)
            episodeCache[show.id] = CachedEpisodes(now, list)
            list
        } catch (e: Exception) {
            android.util.Log.w("EngineXPodcasts", "episodes failed: ${show.title}: ${e.message}")
            cached?.episodes.orEmpty()
        }
    }

    private fun fetchEpisodes(show: PodcastShow): List<Station> {
        val url = "$LOOKUP_BASE?id=${show.id}&entity=podcastEpisode&country=ru&limit=50"
        val body = httpGet(url)
        val root = JSONObject(body)
        val arr = root.optJSONArray("results") ?: JSONArray()
        val entries = mutableListOf<Pair<String, Station>>()
        val seen = mutableSetOf<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val wrapper = o.optString("wrapperType")
            val kind = o.optString("kind")
            if (wrapper != "podcastEpisode" && kind != "podcast-episode") continue
            val stream = o.optString("episodeUrl")
            if (stream.isBlank()) continue
            val trackId = o.optString("trackId")
            if (trackId.isBlank() || !seen.add(trackId)) continue
            val title = o.optString("trackName").ifBlank { "Выпуск" }
            val art = o.optString("artworkUrl600")
                .ifBlank { o.optString("artworkUrl160") }
                .ifBlank { show.artworkUrl }
                .ifBlank { null }
            val releaseIso = o.optString("releaseDate")
            val date = formatDate(releaseIso)
            val dur = formatDuration(o.optLong("trackTimeMillis", 0L))
            val subParts = listOf(show.title, date, dur).filter { it.isNotBlank() }
            val st = Station(
                id = "podcast:${show.id}:$trackId",
                title = title,
                subtitle = subParts.joinToString(" · "),
                streamUrl = stream,
                artworkUrl = art,
                folder = "podcasts",
                group = show.id,
            )
            entries += releaseIso to st
        }
        // Свежие выпуски первыми: ISO-дата UTC сравнивается лексикографически.
        return entries.sortedByDescending { it.first }.map { it.second }
    }

    // Вспомогательный HTTP без зависимостей (вызывается только из фоновых потоков).
    private fun httpGet(url: String): String {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 10_000
                requestMethod = "GET"
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun parseTop(body: String): List<PodcastShow> {
        val root = JSONObject(body)
        val feed = root.optJSONObject("feed") ?: return emptyList()
        val arr = feed.optJSONArray("results") ?: return emptyList()
        val out = mutableListOf<PodcastShow>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            val name = o.optString("name").ifBlank { o.optString("artistName") }
            if (id.isBlank() || name.isBlank()) continue
            val art = upgradeArt(o.optString("artworkUrl100"))
            val genres = o.optJSONArray("genres")
            val genre = (0 until (genres?.length() ?: 0))
                .mapNotNull { genres?.optJSONObject(it)?.optString("name") }
                .firstOrNull { it.isNotBlank() }.orEmpty()
            out += PodcastShow(
                id = id,
                title = name,
                artist = o.optString("artistName"),
                genre = genre,
                artworkUrl = art,
            )
        }
        return out
    }

    private fun serializeTop(shows: List<PodcastShow>): String {
        val arr = JSONArray()
        for (s in shows) {
            arr.put(
                JSONObject()
                    .put("id", s.id)
                    .put("title", s.title)
                    .put("artist", s.artist)
                    .put("genre", s.genre)
                    .put("artworkUrl", s.artworkUrl),
            )
        }
        return JSONObject().put("shows", arr).toString()
    }

    private fun upgradeArt(url: String): String {
        if (url.isBlank()) return ""
        return url.replace(Regex("/(\\d{2,3})x\\1bb\\.(png|jpg|jpeg)"), "/300x300bb.$2")
            .replace("/100x100bb.", "/300x300bb.")
            .replace("/60x60bb.", "/300x300bb.")
    }

    private fun formatDate(iso: String): String {
        if (iso.length < 10) return ""
        return try {
            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US)
            val date = sdf.parse(iso.substring(0, 10)) ?: return ""
            java.text.SimpleDateFormat("dd.MM.yyyy", Locale.US).format(date)
        } catch (_: Exception) {
            ""
        }
    }

    private fun formatDuration(ms: Long): String {
        if (ms <= 0L) return ""
        val totalMin = ms / 60_000L
        val h = totalMin / 60L
        val m = totalMin % 60L
        return if (h > 0) "$h ч $m мин" else "$m мин"
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // Запасной список, если первый запуск без сети (срез русского чарта Apple).
    private val FALLBACK_TOP = listOf(
        PodcastShow(
            "1616175210", "Живой Гвоздь", "Живой Гвоздь", "Новости",
            "https://is1-ssl.mzstatic.com/image/thumb/Podcasts116/v4/90/52/75/905275ed-f2be-27c4-79d7-f29aab6e8d81/mza_7605185391224941442.jpg/300x300bb.png",
        ),
        PodcastShow(
            "1584333326", "ХРУМ или Сказочный Детектив", "Детское Радио", "Дети и семья",
            "https://is1-ssl.mzstatic.com/image/thumb/Podcasts221/v4/e6/82/9e/e6829ef6-e459-2a09-604a-81cfcce59f6e/mza_10871182931858567044.jpg/300x300bb.png",
        ),
        PodcastShow(
            "1207571791", "Сергей Стиллавин и его друзья", "Радио \"Маяк\"", "Юмор",
            "https://is1-ssl.mzstatic.com/image/thumb/Podcasts221/v4/c7/e3/cc/c7e3cc5f-0652-ab36-58d3-30cb3140257f/mza_2741321549599789749.png/300x300bb.png",
        ),
        PodcastShow(
            "1171712709", "Что случилось", "Медуза / Meduza", "Новости",
            "https://is1-ssl.mzstatic.com/image/thumb/Podcasts116/v4/e9/0a/6f/e90a6f6f-e887-20dd-e14e-1875722ab961/mza_15073287594106986909.png/300x300bb.png",
        ),
        PodcastShow(
            "1552776590", "Тут такое дело", "Тут такое дело", "Тру-крайм",
            "https://is1-ssl.mzstatic.com/image/thumb/Podcasts221/v4/37/bb/ec/37bbec30-b7d4-690b-0fb8-e17b0335284c/mza_11219930614432263926.png/300x300bb.png",
        ),
        PodcastShow(
            "1616151435", "Дилетант", "Дилетант", "История",
            "https://is1-ssl.mzstatic.com/image/thumb/Podcasts112/v4/a7/db/3b/a7db3b09-6780-2494-e6fd-cbf79a094420/mza_13981893844891545163.jpg/300x300bb.jpg",
        ),
        PodcastShow(
            "256504435", "Радио-Т", "Umputun, Bobuk, Gray, Ksenks, Alek.sys", "Технологии",
            "https://is1-ssl.mzstatic.com/image/thumb/Podcasts115/v4/93/66/b5/9366b579-dd53-68e8-0230-9da4bc1db1cf/mza_8842407178439681051.jpg/300x300bb.jpg",
        ),
        PodcastShow(
            "1480163149", "У Холмов Есть Подкаст", "У Холмов Есть Подкаст", "Тру-крайм",
            "https://is1-ssl.mzstatic.com/image/thumb/Podcasts113/v4/bf/b1/2c/bfb12cd4-f2ac-ace8-3b16-34e5d6033f64/mza_346599430136030555.jpg/300x300bb.jpg",
        ),
        PodcastShow(
            "1068329384", "Завтракаст (Zavtracast)", "Завтракаст (Zavtracast)", "Досуг",
            "https://is1-ssl.mzstatic.com/image/thumb/Podcasts211/v4/f5/9c/df/f59cdf2c-c373-c3ff-a4ce-3954fd33986c/mza_6115336264118076385.jpeg/300x300bb.jpeg",
        ),
        PodcastShow(
            "1505527741", "Дневники Лоры Палны", "Терменвокс", "Тру-крайм",
            "https://is1-ssl.mzstatic.com/image/thumb/Podcasts211/v4/58/e2/9a/58e29a38-a1cd-c7d7-ce47-c8deffea75fc/mza_16474268946259744546.png/300x300bb.png",
        ),
        PodcastShow(
            "1099742219", "Deep House Moscow", "Deep House Moscow", "Музыка",
            "https://is1-ssl.mzstatic.com/image/thumb/Podcasts113/v4/dd/5c/90/dd5c9062-5a80-8300-fd55-bd4ee8e84264/mza_3723674037479407705.jpg/300x300bb.jpg",
        ),
        PodcastShow(
            "1492099371", "Закат империи", "libo/libo", "История",
            "https://is1-ssl.mzstatic.com/image/thumb/Podcasts211/v4/51/58/57/51585791-aa4e-f088-08e7-8e71db6ed360/mza_3084948033780433492.jpg/300x300bb.jpg",
        ),
    )
}
