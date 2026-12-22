package com.subq.enginex

import android.content.ContentUris
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.MediaStore
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Station(
    val id: String,
    val title: String,
    val subtitle: String,
    val streamUrl: String,
    val artworkUrl: String?,
    val folder: String = "",
    val group: String = "",
    val epgId: String = "",
) {
    override fun toString(): String =
        if (subtitle.isEmpty()) title else "$title · $subtitle"
}

/** Уменьшенная обложка для мобильных данных (Wi-Fi не трогаем). Чистая функция для тестов. */
fun smallArtworkUrl(url: String, mobileData: Boolean): String {
    if (!mobileData || url.isBlank()) return url
    var out = url
    if (out.contains("ytimg.com", ignoreCase = true)) {
        out = out.replace(
            Regex("/(maxresdefault|sddefault|hqdefault)(_live|_webp)?\\.(jpg|jpeg|png|webp)", RegexOption.IGNORE_CASE),
        ) { m -> "/mqdefault${m.groupValues[2]}.${m.groupValues[3]}" }
    }
    if (out.contains("mzstatic.com", ignoreCase = true)) {
        out = out.replace(
            Regex("/(\\d{2,4})x(\\d{2,4})bb\\.(png|jpg|jpeg)", RegexOption.IGNORE_CASE),
        ) { m ->
            val w = m.groupValues[1].toIntOrNull() ?: 0
            val h = m.groupValues[2].toIntOrNull() ?: 0
            if (maxOf(w, h) > 300) "/300x300bb.${m.groupValues[3]}" else m.value
        }
    }
    if (out.contains("soundcloud", ignoreCase = true) ||
        out.contains("sndcdn.com", ignoreCase = true)
    ) {
        out = out.replace("-t500x500.", "-t300x300.")
    }
    return out
}

fun Station.toMediaItem(artworkData: ByteArray? = null): MediaItem {
    val meta = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(subtitle.ifEmpty { null })
        .setDisplayTitle(title)
        .setIsPlayable(true)
        .setIsBrowsable(false)
    artworkUrl?.takeIf { it.isNotBlank() }?.let { meta.setArtworkUri(Uri.parse(Catalog.artUrl(it) ?: it)) }
    // байты обложки: виджет AA не зависит от того, дотянется ли хост до artworkUri
    artworkData?.let { meta.setArtworkData(it, MediaMetadata.PICTURE_TYPE_FRONT_COVER) }
    return MediaItem.Builder()
        .setMediaId(id)
        .setUri(streamUrl)
        .setMediaMetadata(meta.build())
        .build()
}

/** Метаданные без URI: для YouTube-пунктов, URL резолвится перед игрой. */
fun Station.toMetadataItem(): MediaItem {
    val meta = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(subtitle.ifEmpty { null })
        .setDisplayTitle(title)
        .setIsPlayable(true)
        .setIsBrowsable(false)
    artworkUrl?.takeIf { it.isNotBlank() }?.let { meta.setArtworkUri(Uri.parse(Catalog.artUrl(it) ?: it)) }
    return MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(meta.build())
        .build()
}

object Catalog {
    const val ROOT_ID = "root"
    const val CAT_RADIO = "cat:radio_top"
    const val CAT_SOMA = "cat:somafm"
    const val CAT_IPTV = "cat:iptv"
    const val CAT_FAVS = "cat:favs"
    const val CAT_WAVE = "cat:wave"
    const val CAT_YTM = "cat:ytmusic"
    const val CAT_CHART = "cat:charts"
    const val CAT_RECENT = "cat:recent"
    const val IPTV_GROUP_PREFIX = "iptvgrp:"
    const val CAT_RADIO_ALL = "cat:radio_all"
    const val CAT_RADIO_RU = "cat:radio_ru"
    const val CAT_HOME = "cat:home"
    const val CAT_SUBS = "cat:subs"
    const val CAT_LOCAL_SONGS = "cat:local_songs"
    const val CAT_LOCAL_VIDEOS = "cat:local_videos"
    const val CAT_BOOKGENRE_PREFIX = "cat:bookgenre:"
    const val CAT_BOOKMEMORY = "cat:bookmemory"
    const val CAT_PODCASTS = "cat:podcasts"
    const val CAT_APP_PLAYLISTS = "cat:app_playlists"
    const val APP_PLAYLIST_PREFIX = "apppl:"
    const val PODCAST_SHOW_PREFIX = "podcastshow:"
    const val RADIO_GENRE_PREFIX = "radiogenre:"

    private lateinit var appContext: Context
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences("enginex", Context.MODE_PRIVATE)
        loadIptvCache()
    }

    /** IPTV — функция EngineX Pro: без лицензии каналы не отдаются ни в UI, ни в Android Auto. */
    private fun proUnlocked(): Boolean = Pro.isPro(appContext)

    val somaFm: List<Station> = listOf(
        Station("somafm:groovesalad", "SomaFM Groove Salad", "SomaFM · электроника", "https://ice1.somafm.com/groovesalad-128-mp3", null, group = "Электроника"),
        Station("somafm:lush", "SomaFM Lush", "SomaFM · чил", "https://ice1.somafm.com/lush-128-mp3", null, group = "Электроника"),
        Station("somafm:dronezone", "SomaFM Drone Zone", "SomaFM · эмбиент", "https://ice1.somafm.com/dronezone-128-mp3", null, group = "Электроника"),
        Station("somafm:secretagent", "SomaFM Secret Agent", "SomaFM · лаунж", "https://ice1.somafm.com/secretagent-128-mp3", null, group = "Электроника"),
        Station("somafm:illstreet", "SomaFM Illinois Street Lounge", "SomaFM · лаунж", "https://ice1.somafm.com/illstreet-128-mp3", null, group = "Электроника"),
    )

    val curatedStations: List<Station> = emptyList()

    val radioGroupsAll: List<String> = listOf(
        "Все жанры", "Поп", "Танцевальная", "Рок", "Разговорные", "Шансон", "Электроника",
    )

    fun radioGroupOf(st: Station): String {
        if (st.group.isNotBlank()) return st.group
        val t = (st.title + " " + st.subtitle).lowercase()
        return when {
            "шансон" in t || "chanson" in t -> "Шансон"
            "рок" in t || "rock" in t || "metal" in t -> "Рок"
            "talk" in t || "новост" in t || "news" in t || "информац" in t ||
                "разговор" in t -> "Разговорные"
            "dance" in t || "танцев" in t -> "Танцевальная"
            "электроника" in t || "electronic" in t || "ambient" in t ||
                "эмбиент" in t || "lounge" in t || "лаунж" in t || "chill" in t ||
                "house" in t || "techno" in t || "trance" in t || "edm" in t -> "Электроника"
            else -> "Поп"
        }
    }

    @Volatile
    var radioReachable: Set<String>? = null
        private set

    fun probeRadioAsync(onDone: () -> Unit = {}) {
        if (radioReachable != null) return
        Thread {
            val pool = java.util.concurrent.Executors.newFixedThreadPool(5)
            try {
                val targets = (somaFm + curatedStations).map { it.id to it.streamUrl }
                val futures = targets.map { (id, url) ->
                    pool.submit<Pair<String, Boolean>> {
                        val ok = try {
                            val conn = URL(url).openConnection() as HttpURLConnection
                            conn.connectTimeout = 6000
                            conn.readTimeout = 6000
                            conn.instanceFollowRedirects = true
                            conn.setRequestProperty("User-Agent", "Lavf62.7.100")
                            val code = conn.responseCode
                            conn.disconnect()
                            code in 200..399
                        } catch (e: Exception) {
                            false
                        }
                        id to ok
                    }
                }
                val okIds = futures.mapNotNull { f ->
                    try {
                        val (id, ok) = f.get(15, java.util.concurrent.TimeUnit.SECONDS)
                        if (ok) id else null
                    } catch (e: Exception) {
                        null
                    }
                }.toSet()
                radioReachable = okIds
                android.util.Log.e("EngineXRadio", "probe reachable=$okIds")
            } finally {
                pool.shutdown()
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post { onDone() }
        }.start()
    }

    /** Станции для мгновенного browse: загруженные, кеш с диска или bundled-снапшот (без сети). */
    fun radioStationsNow(): List<Station> =
        radioTop.ifEmpty { loadRadioCache()?.takeIf { it.isNotEmpty() } ?: loadRadioSnapshot() }

    fun radioInGroup(group: String): List<Station> {
        val reachable = radioReachable
        val local = (somaFm + curatedStations).filter {
            reachable == null || it.id in reachable
        }.distinctBy { it.streamUrl }
        val all = (local + radioTop).distinctBy { it.streamUrl }
        if (group.isBlank() || group == "Все жанры") return all
        return all.filter { radioGroupOf(it) == group }
    }

    @Volatile
    var radioTop: List<Station> = emptyList()

    @Volatile
    private var radioMirror: String = ""
        private set

    @Volatile
    private var loaded = false

    @Volatile
    private var lastLoadAttemptMs = 0L

    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val cached = loadRadioCache()
            // маленький кеш (остался от периода, когда .ru-потоки были недоступны)
            // не блокирует свежий каталог: полный список — от 60 станций
            if (cached != null && cached.size >= 60) {
                radioTop = cached
                loaded = true
                return
            }
            // кулдаун: неудачный добор не повторяем на каждый узел дерева подряд
            // (голова может параллельно перебирать подпапки радио в офлайне)
            val now = System.currentTimeMillis()
            if (lastLoadAttemptMs > 0 && now - lastLoadAttemptMs < 5 * 60 * 1000L) {
                if (radioTop.isEmpty()) {
                    radioTop = if (!cached.isNullOrEmpty()) cached else loadRadioSnapshot()
                }
                return
            }
            lastLoadAttemptMs = now
            val fetched = fetchRadioBrowserTop()
            if (fetched.isNotEmpty()) {
                radioTop = fetched
                loaded = true
                saveRadioCache(fetched)
            } else if (!cached.isNullOrEmpty()) {
                radioTop = cached // loaded не помечаем: следующая попытка снова в сеть
            } else {
                val snap = loadRadioSnapshot()
                if (snap.isNotEmpty()) radioTop = snap // loaded не помечаем: следующая попытка снова в сеть
            }
            // пустой результат не фиксируем: следующая попытка - при следующем входе в Радио/Главную
        }
    }

    private fun radioCacheFile(): File = File(appContext.filesDir, "radio_catalog.json")

    /** Сброс кешей каталога (debug-хук: после тестов в кеше могли остаться фейковые станции). */
    fun resetCaches() {
        android.util.Log.i("EngineXCache", "reset caches")
        try {
            radioCacheFile().delete()
        } catch (e: Exception) {
            android.util.Log.w("EngineXCache", "radio cache delete: ${e.message}")
        }
        radioTop = emptyList()
        localVideos = emptyList()
        localSongs = emptyList()
    }

    private fun parseStationArray(arr: JSONArray): List<Station> {
        val out = mutableListOf<Station>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url")
            val title = o.optString("title")
            if (url.isEmpty() || title.isEmpty()) continue
            out.add(
                Station(
                    id = o.optString("id").ifEmpty { "radio:snap$i" },
                    title = title,
                    subtitle = o.optString("subtitle"),
                    streamUrl = url,
                    artworkUrl = o.optString("art").ifEmpty { null },
                )
            )
        }
        return out
    }

    private fun loadRadioCache(): List<Station>? {
        try {
            val f = radioCacheFile()
            if (!f.exists()) return null
            val root = JSONObject(f.readText())
            val ts = root.optLong("ts", 0)
            if (System.currentTimeMillis() - ts > 24L * 3600 * 1000) return null
            return parseStationArray(root.optJSONArray("stations") ?: JSONArray())
        } catch (e: Exception) {
            return null
        }
    }

    private fun saveRadioCache(stations: List<Station>) {
        try {
            val arr = JSONArray()
            for (st in stations) {
                arr.put(
                    JSONObject()
                        .put("id", st.id)
                        .put("title", st.title)
                        .put("subtitle", st.subtitle)
                        .put("url", st.streamUrl)
                        .put("art", st.artworkUrl ?: "")
                )
            }
            radioCacheFile().writeText(
                JSONObject().put("ts", System.currentTimeMillis()).put("stations", arr).toString()
            )
        } catch (e: Exception) {
            // не критично
        }
    }

    private fun loadRadioSnapshot(): List<Station> {
        try {
            val text = appContext.assets.open("radio_snapshot.json").bufferedReader().use { it.readText() }
            val root = JSONObject(text)
            return parseStationArray(root.optJSONArray("stations") ?: JSONArray())
        } catch (e: Exception) {
            return emptyList()
        }
    }

    fun reportRadioClick(st: Station) {
        if (!st.id.startsWith("radio:")) return
        val uuid = st.id.removePrefix("radio:")
        if (uuid.isBlank() || uuid.startsWith("snap")) return
        val base = radioMirror.ifEmpty { "https://de1.api.radio-browser.info" }
        Thread {
            try {
                httpGet("$base/json/url/$uuid", timeoutMs = 8_000)
            } catch (e: Exception) {
                // best effort
            }
        }.start()
    }

    private fun httpGet(url: String, timeoutMs: Int = 15_000): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("User-Agent", "EngineXAndroid/0.1")
            conn.setRequestProperty("Accept-Encoding", "gzip")
            conn.instanceFollowRedirects = true
            if (conn.responseCode !in 200..299) {
                runCatching { conn.errorStream?.close() }
                throw IllegalStateException("HTTP ${conn.responseCode}")
            }
            val raw: java.io.InputStream = conn.inputStream
            val stream: java.io.InputStream =
                if (conn.contentEncoding.equals("gzip", ignoreCase = true)) {
                    java.util.zip.GZIPInputStream(raw)
                } else {
                    raw
                }
            return stream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPostJson(url: String, body: String, timeoutMs: Int = 20_000): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty(
            "User-Agent",
            "com.google.android.youtube/19.08.35 (Linux; U; Android 15) gzip",
        )
        conn.setRequestProperty("Accept-Encoding", "gzip")
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val baseStream: java.io.InputStream =
            if (conn.responseCode in 200..299) conn.inputStream
            else conn.errorStream ?: java.io.ByteArrayInputStream(ByteArray(0))
        val raw: java.io.InputStream =
            if (conn.contentEncoding.equals("gzip", ignoreCase = true)) {
                java.util.zip.GZIPInputStream(baseStream)
            } else baseStream
        return raw.bufferedReader().use { it.readText() }
    }

    private fun dedupStationKey(name: String, stream: String): String {
        val norm = name.lowercase().trim()
            .replace(Regex("\\s+"), " ")
            .replace(Regex("(?i)[\\s\\-]*\\d{2,3}\\s*k(ibps|kbps|bps)?$"), "")
            .replace(Regex("(?i)[\\s\\-]*hd$"), "")
            .trim()
        val host = try {
            URL(stream).host
        } catch (e: Exception) {
            ""
        }
        return "$norm|$host"
    }

    private fun radioMirrors(): List<String> {
        val fallback = listOf(
            "https://de1.api.radio-browser.info",
            "https://de2.api.radio-browser.info",
        )
        try {
            val cached = prefs.getString("rb_server", "") ?: ""
            if (cached.isNotEmpty()) return listOf(cached) + fallback.filter { it != cached }
            val text = httpGet("https://all.api.radio-browser.info/json/servers", timeoutMs = 10_000)
            val arr = JSONArray(text)
            val names = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val n = arr.optJSONObject(i)?.optString("name").orEmpty()
                if (n.contains(".api.radio-browser.info")) names.add("https://$n")
            }
            if (names.isNotEmpty()) {
                names.shuffle()
                prefs.edit().putString("rb_server", names.first()).apply()
                return (names.take(4) + fallback).distinct()
            }
        } catch (e: Exception) {
            android.util.Log.e("EngineXCatalog", "rb servers discovery failed: ${e.message}")
        }
        return fallback
    }

    private fun fetchRadioStations(limit: Int, country: String): List<Station> {
        val path = if (country.isNotEmpty()) {
            "/json/stations/bycountrycodeexact/" + URLEncoder.encode(country, "UTF-8") +
                "?limit=$limit&order=clickcount&reverse=true&hidebroken=true"
        } else {
            "/json/stations/search?order=clickcount&reverse=true&limit=$limit&hidebroken=true"
        }
        val allowedCodecs = setOf("", "mp3", "aac", "aac+", "aacp", "ogg", "opus", "mp4", "hls")
        for (mirror in radioMirrors()) {
            try {
                val text = httpGet(mirror + path, timeoutMs = 30_000)
                val arr = JSONArray(text)
                val best = linkedMapOf<String, Pair<Station, Int>>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val stream = obj.optString("url_resolved").ifEmpty { obj.optString("url") }
                    val name = obj.optString("name").trim()
                    if (stream.isEmpty() || name.isEmpty()) continue
                    val lowered = stream.lowercase().substringBefore('?')
                    if (lowered.endsWith(".pls") || lowered.endsWith(".m3u") || lowered.endsWith(".asx")) continue
                    val bitrate = obj.optInt("bitrate", 0)
                    if (bitrate in 1..63) continue
                    val codec = obj.optString("codec").lowercase()
                    if (codec.isNotEmpty() && codec !in allowedCodecs) continue
                    val countryName = obj.optString("country").trim()
                    val tags = obj.optString("tags").trim()
                    val sub = listOf(countryName, tags).filter { it.isNotEmpty() }.joinToString(" · ")
                    val favicon = obj.optString("favicon").trim().ifEmpty { null }
                    val st = Station(
                        id = "radio:" + obj.optString("stationuuid", i.toString()),
                        title = name,
                        subtitle = sub,
                        streamUrl = stream,
                        artworkUrl = favicon,
                    )
                    val key = dedupStationKey(name, stream)
                    val prev = best[key]
                    if (prev == null || bitrate > prev.second) best[key] = st to bitrate
                }
                val out = best.values.map { it.first }
                if (out.isNotEmpty()) {
                    radioMirror = mirror
                    android.util.Log.e("EngineXCatalog", "radio-browser: ${out.size} stations from $mirror")
                    return out
                }
            } catch (e: Exception) {
                android.util.Log.e("EngineXCatalog", "radio-browser mirror failed: $mirror", e)
            }
        }
        return emptyList()
    }

    private fun probeAliveStation(url: String): Boolean {
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 3000
            conn.readTimeout = 5000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "Lavf62.7.100")
            if (conn.responseCode >= 400) {
                conn.disconnect()
                return false
            }
            val ctype = (conn.contentType ?: "").lowercase()
            if (ctype.isNotEmpty() &&
                !listOf("audio", "mpeg", "ogg", "octet-stream", "aac").any { it in ctype }
            ) {
                conn.disconnect()
                return false
            }
            val buf = ByteArray(2048)
            val n = conn.inputStream.read(buf)
            conn.disconnect()
            n > 0
        } catch (e: Exception) {
            false
        }
    }

    private fun probeUntilAlive(ordered: List<Station>, target: Int): List<Station> {
        val alive = mutableListOf<Station>()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(12)
        try {
            var idx = 0
            while (alive.size < target && idx < ordered.size) {
                val chunk = ordered.subList(idx, minOf(ordered.size, idx + 48))
                idx += chunk.size
                val futures = chunk.map { st ->
                    pool.submit<Pair<Station, Boolean>> { st to probeAliveStation(st.streamUrl) }
                }
                for (f in futures) {
                    if (alive.size >= target) break
                    try {
                        val (st, ok) = f.get(30, java.util.concurrent.TimeUnit.SECONDS)
                        if (ok) alive.add(st)
                    } catch (e: Exception) {
                        // пропускаем станцию
                    }
                }
            }
        } finally {
            pool.shutdown()
        }
        return alive
    }

    private fun isMusicStation(st: Station): Boolean {
        val tags = (st.subtitle + " " + st.title).lowercase()
        val nonMusic = listOf(
            "news", "talk", "спорт", "sport", "политик", "politics", "разговор",
            "weather", "business", "новости",
        )
        return nonMusic.none { it in tags }
    }

    private fun fetchRadioBrowserTop(): List<Station> {
        // запас 300+150, отбор 40 мировых МУЗЫКАЛЬНЫХ + 50 российских живых без дублей
        val result = mutableListOf<Station>()
        val seenUrls = mutableSetOf<String>()
        val seenKeys = mutableSetOf<String>()
        val world = fetchRadioStations(300, "").filter { isMusicStation(it) }
        val plan = listOf(world to 40, fetchRadioStations(150, "RU") to 50)
        for ((group, target) in plan) {
            val fresh = group.filter {
                seenUrls.add(it.streamUrl) && seenKeys.add(dedupStationKey(it.title, it.streamUrl))
            }
            result.addAll(probeUntilAlive(fresh, target))
        }
        android.util.Log.e("EngineXCatalog", "station catalog: ${result.size} alive")
        return result
    }

    // ---------------- Аудиокниги archive.org ----------------

    /** Поиск русских аудиокниг; обложка - /services/img/<identifier>. */
    fun archiveAudioSearch(query: String): List<Station> {
        val queryText = query.trim()
        val q = if (queryText.isEmpty()) {
            "mediatype:audio AND (language:rus OR language:Russian OR language:russian)"
        } else {
            "($queryText) AND mediatype:audio AND (language:rus OR language:Russian OR language:russian)"
        }
        val url = "https://archive.org/advancedsearch.php?q=" +
            java.net.URLEncoder.encode(q, "UTF-8") +
            "&fl[]=identifier&fl[]=title&fl[]=creator&fl[]=downloads" +
            "&rows=30&page=1&output=json&sort[]=downloads+desc"
        val text = httpGet(url)
        val docs = JSONObject(text).getJSONObject("response").getJSONArray("docs")
        val out = mutableListOf<Station>()
        for (i in 0 until docs.length()) {
            val o = docs.optJSONObject(i) ?: continue
            val id = o.optString("identifier").trim()
            if (id.isEmpty()) continue
            val title = o.optString("title").trim().ifEmpty { id }
            val creator = o.optString("creator").trim()
            out.add(
                Station(
                    id = "book:$id",
                    title = title,
                    subtitle = creator,
                    streamUrl = "",
                    artworkUrl = "https://archive.org/services/img/$id",
                )
            )
        }
        android.util.Log.e("EngineXBooks", "archive search '$query': ${out.size}")
        return out
    }

    private fun stripHtml(s: String): String =
        s.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()

    /** Описание книги из метаданных. */
    fun archiveDescription(identifier: String): String {
        return try {
            val root = JSONObject(httpGet("https://archive.org/metadata/$identifier"))
            val meta = root.optJSONObject("metadata") ?: return ""
            val desc = meta.optString("description").ifEmpty { meta.optString("title") }
            stripHtml(desc).take(400)
        } catch (e: Exception) {
            ""
        }
    }

    /** Главы книги: mp3-файлы раздачи, упорядоченные по track. */
    fun archiveChapters(identifier: String): List<Station> {
        val root = JSONObject(httpGet("https://archive.org/metadata/$identifier"))
        val meta = root.optJSONObject("metadata")
        val bookTitle = meta?.optString("title").orEmpty().ifEmpty { identifier }
        val files = root.optJSONArray("files") ?: return emptyList()
        val out = mutableListOf<Pair<Int, Station>>()
        for (i in 0 until files.length()) {
            val f = files.optJSONObject(i) ?: continue
            val name = f.optString("name")
            if (!name.endsWith(".mp3", true)) continue
            val track = f.optString("track").substringBefore('/').trim().toIntOrNull()
                ?: (f.optString("title").takeIf { it.isNotEmpty() }?.let { Int.MAX_VALUE } ?: (i + 1))
            val title = f.optString("title").trim().ifEmpty {
                name.substringBeforeLast('.').replace('_', ' ')
            }
            val encoded = java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")
            out.add(
                track to Station(
                    id = "bookfile:$identifier/$name",
                    title = title,
                    subtitle = bookTitle,
                    streamUrl = "https://archive.org/download/$identifier/$encoded",
                    artworkUrl = "https://archive.org/services/img/$identifier",
                )
            )
        }
        return out.sortedBy { it.first }.map { it.second }
    }


    @Volatile
    var iptvChannels: List<Station> = emptyList()
        private set

    private val iptvPlaylistsMap = LinkedHashMap<String, List<Station>>()

    @Volatile
    var activeIptvPlaylist: String = ""
        private set

    val iptvPlaylistNames: List<String>
        get() = iptvPlaylistsMap.keys.toList()

    private fun iptvFile(): File = File(appContext.filesDir, "iptv_channels.json")

    private fun iptvPlaylistsFile(): File = File(appContext.filesDir, "iptv_playlists.json")

    private fun stationFromJson(o: JSONObject?): Station? {
        val obj = o ?: return null
        val url = obj.optString("url")
        if (url.isEmpty()) return null
        return Station(
            id = "iptv:$url",
            title = obj.optString("name").ifEmpty { "Канал" },
            subtitle = obj.optString("group"),
            streamUrl = url,
            artworkUrl = obj.optString("logo").ifEmpty { null },
            epgId = obj.optString("epg"),
        )
    }

    private fun saveIptvPlaylists() {
        try {
            val arr = JSONArray()
            for ((name, channels) in iptvPlaylistsMap) {
                val chArr = JSONArray()
                for (c in channels) {
                    chArr.put(
                        JSONObject()
                            .put("name", c.title)
                            .put("group", c.subtitle)
                            .put("url", c.streamUrl)
                            .put("logo", c.artworkUrl ?: "")
                            .put("epg", c.epgId)
                    )
                }
                arr.put(JSONObject().put("name", name).put("channels", chArr))
            }
            iptvPlaylistsFile().writeText(arr.toString())
            prefs.edit().putString("iptv_active_pl", activeIptvPlaylist).apply()
        } catch (e: Exception) {
            // не критично
        }
    }

    fun loadIptvCache() {
        try {
            val plFile = iptvPlaylistsFile()
            if (plFile.exists()) {
                val arr = JSONArray(plFile.readText())
                iptvPlaylistsMap.clear()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val name = o.optString("name").trim().ifEmpty { "Плейлист" }
                    val chArr = o.optJSONArray("channels") ?: JSONArray()
                    val list = mutableListOf<Station>()
                    for (j in 0 until chArr.length()) {
                        stationFromJson(chArr.optJSONObject(j))?.let { list.add(it) }
                    }
                    iptvPlaylistsMap[name] = sanitizeIptv(list)
                }
                val savedActive = prefs.getString("iptv_active_pl", "") ?: ""
                activeIptvPlaylist = if (iptvPlaylistsMap.containsKey(savedActive)) {
                    savedActive
                } else {
                    iptvPlaylistsMap.keys.firstOrNull().orEmpty()
                }
                iptvChannels = iptvPlaylistsMap[activeIptvPlaylist] ?: emptyList()
                android.util.Log.e(
                    "EngineXIptv",
                    "playlists loaded: ${iptvPlaylistsMap.size}, active=$activeIptvPlaylist channels=${iptvChannels.size}",
                )
                return
            }
        } catch (e: Exception) {
            android.util.Log.e("EngineXIptv", "playlists load failed: ${e.message}")
            iptvPlaylistsMap.clear()
        }
        try {
            val file = iptvFile()
            if (!file.exists()) return
            val arr = JSONArray(file.readText())
            val list = mutableListOf<Station>()
            for (i in 0 until arr.length()) {
                stationFromJson(arr.optJSONObject(i))?.let { list.add(it) }
            }
            iptvChannels = list
            if (list.isNotEmpty()) {
                iptvPlaylistsMap["Мои IPTV"] = list
                activeIptvPlaylist = "Мои IPTV"
                saveIptvPlaylists()
            }
            android.util.Log.e("EngineXIptv", "cache loaded: ${list.size} channels")
        } catch (e: Exception) {
            android.util.Log.e("EngineXIptv", "cache load failed: ${e.message}")
            iptvChannels = emptyList()
        }
    }

    private fun saveIptvCache() {
        try {
            val arr = JSONArray()
            for (c in iptvChannels) {
                arr.put(
                    JSONObject()
                        .put("name", c.title)
                        .put("group", c.subtitle)
                        .put("url", c.streamUrl)
                        .put("logo", c.artworkUrl ?: "")
                        .put("epg", c.epgId)
                )
            }
            iptvFile().writeText(arr.toString())
        } catch (e: Exception) {
            // не критично
        }
    }

    @Volatile var iptvEpgUrl: String = ""

    fun parseM3u(text: String): List<Station> {
        val out = mutableListOf<Station>()
        var pendingName: String? = null
        var pendingGroup = ""
        var pendingLogo: String? = null
        var pendingEpgId = ""
        val attrRe = Regex("""([\w-]+)="([^"]*)"""")
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("#EXTM3U") -> {
                    val attrs = attrRe.findAll(line).associate { it.groupValues[1] to it.groupValues[2] }
                    val epg = attrs["x-tvg-url"]?.takeIf { it.isNotBlank() }
                        ?: attrs["url-tvg"]?.takeIf { it.isNotBlank() }
                    if (epg != null && epg != iptvEpgUrl) {
                        iptvEpgUrl = epg
                        try {
                            prefs.edit().putString("iptv_epg_url", epg).apply()
                        } catch (_: Exception) {}
                        epgLoadedForUrl = ""
                        ensureEpgLoaded()
                    }
                }
                line.startsWith("#EXTINF") -> {
                    val attrs = attrRe.findAll(line).associate { it.groupValues[1] to it.groupValues[2] }
                    pendingGroup = attrs["group-title"].orEmpty()
                    pendingLogo = attrs["tvg-logo"]?.takeIf { it.isNotBlank() }
                    pendingEpgId = attrs["tvg-id"].orEmpty()
                    pendingName = line.substringAfterLast(',', "").trim()
                        .ifEmpty { attrs["tvg-name"].orEmpty() }
                }
                line.startsWith("#") -> Unit
                line.isNotEmpty() && pendingName != null -> {
                    out.add(
                        Station(
                            id = "iptv:$line",
                            title = pendingName!!.ifEmpty { "Канал" },
                            subtitle = pendingGroup,
                            streamUrl = line,
                            artworkUrl = pendingLogo,
                            epgId = pendingEpgId,
                        )
                    )
                    pendingName = null
                    pendingGroup = ""
                    pendingLogo = null
                    pendingEpgId = ""
                }
            }
        }
        return sanitizeIptv(out)
    }

    // ---------------- EPG (lean): сейчас/далее по tvg-id ----------------

    @Volatile private var epgLoadedForUrl: String = ""
    @Volatile private var epgLoading = false
    /** channel tvg-id -> (сейчас, далее) */
    @Volatile var epgNowNext: Map<String, Pair<String, String>> = emptyMap()

    /** Суффикс «сейчас/далее» для строки канала; пусто, если EPG нет. */
    fun epgSuffix(st: Station): String {
        if (st.epgId.isBlank()) return ""
        val (now, next) = epgNowNext[st.epgId] ?: return ""
        val parts = mutableListOf<String>()
        if (now.isNotBlank()) parts.add("▶ $now")
        if (next.isNotBlank()) parts.add("далее: $next")
        return if (parts.isEmpty()) "" else " · " + parts.joinToString(" · ")
    }

    private fun epgTimeToMs(s: String): Long {
        val clean = s.trim()
        return try {
            val fmt = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US)
            fmt.parse(clean)?.time ?: 0L
        } catch (e: Exception) {
            try {
                val fmt = java.text.SimpleDateFormat("yyyyMMddHHmmss", java.util.Locale.US)
                fmt.parse(clean)?.time ?: 0L
            } catch (_: Exception) {
                0L
            }
        }
    }

    /** Скачать и распарсить EPG активного плейлиста (xml/gz), если ещё не загружен для этого URL. */
    fun ensureEpgLoaded() {
        val url = iptvEpgUrl.ifBlank {
            try {
                prefs.getString("iptv_epg_url", "") ?: ""
            } catch (_: Exception) {
                ""
            }
        }
        if (url.isBlank() || url == epgLoadedForUrl || epgLoading) return
        epgLoading = true
        Thread {
            try {
                val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 20_000
                conn.readTimeout = 30_000
                conn.setRequestProperty("User-Agent", "EngineXAndroid/0.1")
                conn.setRequestProperty("Accept-Encoding", "gzip")
                val rawIn = conn.inputStream
                val probe = java.io.PushbackInputStream(rawIn, 2)
                val b0 = probe.read(); val b1 = probe.read()
                if (b0 >= 0 && b1 >= 0) probe.unread(byteArrayOf(b0.toByte(), b1.toByte()))
                val gz = b0 == 0x1f && b1 == 0x8b
                val input: java.io.InputStream =
                    if (gz || conn.contentEncoding.equals("gzip", ignoreCase = true)) {
                        java.util.zip.GZIPInputStream(probe)
                    } else {
                        probe
                    }
                val now = System.currentTimeMillis()
                val found = mutableMapOf<String, Pair<String, String>>()
                val parser = android.util.Xml.newPullParser()
                parser.setFeature(
                    org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES, false
                )
                parser.setInput(input, "UTF-8")
                var ev = parser.eventType
                var chId = ""
                var pStart = 0L; var pStop = 0L; var pTitle = ""
                var inTitle = false
                val sb = StringBuilder()
                while (ev != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                    when (ev) {
                        org.xmlpull.v1.XmlPullParser.START_TAG -> when (parser.name) {
                            "programme" -> {
                                chId = parser.getAttributeValue(null, "channel") ?: ""
                                pStart = epgTimeToMs(parser.getAttributeValue(null, "start") ?: "")
                                pStop = epgTimeToMs(parser.getAttributeValue(null, "stop") ?: "")
                                pTitle = ""
                            }
                            "title" -> { inTitle = true; sb.setLength(0) }
                        }
                        org.xmlpull.v1.XmlPullParser.TEXT -> if (inTitle) sb.append(parser.text)
                        org.xmlpull.v1.XmlPullParser.END_TAG -> when (parser.name) {
                            "title" -> { pTitle = sb.toString().trim(); inTitle = false }
                            "programme" -> {
                                if (chId.isNotEmpty() && pTitle.isNotEmpty() && pStart > 0) {
                                    val cur = found[chId]
                                    when {
                                        now in pStart until pStop -> {
                                            val next = cur?.second.orEmpty()
                                            found[chId] = pTitle to next
                                        }
                                        pStart > now -> {
                                            val curNow = cur?.first.orEmpty()
                                            val curNext = cur?.second.orEmpty()
                                            val best = when {
                                                curNext.isEmpty() -> pStart
                                                else -> pStart // порядок в файле обычно хронологический
                                            }
                                            if (curNext.isEmpty() || best < pStart) {
                                                found[chId] = curNow to pTitle
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    ev = parser.next()
                }
                try { input.close() } catch (_: Exception) {}
                conn.disconnect()
                if (found.isNotEmpty()) {
                    epgNowNext = found
                    epgLoadedForUrl = url
                    try {
                        val arr = org.json.JSONArray()
                        for ((id, pr) in found) {
                            arr.put(JSONObject().put("id", id).put("now", pr.first).put("next", pr.second))
                        }
                        prefs.edit()
                            .putString("epg_cache", arr.toString())
                            .putLong("epg_cache_at", System.currentTimeMillis())
                            .apply()
                    } catch (_: Exception) {}
                    android.util.Log.i("EngineXEpg", "epg loaded: ${found.size} channels")
                }
            } catch (e: Exception) {
                android.util.Log.e("EngineXEpg", "epg load failed: ${e.message}")
            } finally {
                epgLoading = false
            }
        }.start()
    }

    /** Восстановить EPG-кэш из prefs (без сети) при старте. */
    fun restoreEpgCache() {
        if (epgNowNext.isNotEmpty()) return
        try {
            val raw = prefs.getString("epg_cache", "") ?: ""
            if (raw.isEmpty()) return
            val arr = JSONArray(raw)
            val m = mutableMapOf<String, Pair<String, String>>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isNotEmpty()) m[id] = o.optString("now") to o.optString("next")
            }
            if (m.isNotEmpty()) epgNowNext = m
            iptvEpgUrl = prefs.getString("iptv_epg_url", "") ?: ""
        } catch (_: Exception) {}
    }

    /** Дубли в списках: одинаковое имя + тот же поток. Одноимённые файлы из разных папок остаются. */
    fun dedupStations(list: List<Station>): List<Station> =
        list.distinctBy { it.title.trim().lowercase() + "|" + it.streamUrl }

    private val tzToken = Regex("""[+\-\u2212]\d{1,2}""")
    private val qualityToken = Regex(
        """\b(HD|FHD|UHD|4K|SD|HEVC|H\.?265|H\.?264)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val origToken = Regex("""\b(orig|original)\b""", RegexOption.IGNORE_CASE)
    private val parenToken = Regex("""\s*\([^)]*\)""")

    /**
     * Ключ канала: без городов в скобках, сдвигов времени (+0/+2/-1), качества
     * (HD/4K/HEVC), orig и fps (50/60 после HD). «ТНТ4» и «2x2» не трогаются.
     */
    private fun channelKey(name: String): String {
        var s = name.trim()
        s = parenToken.replace(s, " ")
        s = tzToken.replace(s, " ")
        val hadQuality = qualityToken.containsMatchIn(s)
        s = qualityToken.replace(s, " ")
        if (hadQuality) s = s.replace(Regex("""\b(25|30|50|60)\b"""), " ")
        s = origToken.replace(s, " ")
        return s.lowercase().replace('ё', 'е').replace(Regex("""\s+"""), " ").trim()
    }

    /**
     * Дубли по названию канала: остаётся самый короткий вариант (обычно
     * базовое имя без «+2 (Город) HD orig»), позиция — первая встреченная.
     */
    fun sanitizeIptv(list: List<Station>): List<Station> {
        val byKey = LinkedHashMap<String, Station>()
        for (st in list) {
            val key = channelKey(st.title)
            if (key.isEmpty()) continue
            val prev = byKey[key]
            if (prev == null || st.title.length < prev.title.length) byKey[key] = st
        }
        return byKey.values.toList()
    }

    /** Добавляет каналы из текста M3U (дедуп по URL). Возвращает число новых. */
    fun loadIptvFromText(text: String): Int {
        val parsed = parseM3u(text)
        val known = iptvChannels.map { it.streamUrl }.toMutableSet()
        var added = 0
        val merged = iptvChannels.toMutableList()
        for (c in parsed) {
            if (known.add(c.streamUrl)) {
                merged.add(c)
                added++
            }
        }
        iptvChannels = merged
        if (activeIptvPlaylist.isNotEmpty()) {
            iptvPlaylistsMap[activeIptvPlaylist] = merged
            saveIptvPlaylists()
        }
        saveIptvCache()
        return added
    }

    fun loadIptvFromUrl(url: String): Int {
        val added = loadIptvFromText(httpGet(url, 20_000))
        prefs.edit().putString("iptv_source", url).apply()
        return added
    }

    fun addIptvPlaylist(nameRaw: String, channels: List<Station>): Int {
        val seen = mutableSetOf<String>()
        val deduped = channels.filter { seen.add(it.streamUrl) }
        var name = nameRaw.trim().ifEmpty { "Плейлист" }
        if (iptvPlaylistsMap.containsKey(name)) {
            var n = 2
            while (iptvPlaylistsMap.containsKey("$name $n")) n++
            name = "$name $n"
        }
        iptvPlaylistsMap[name] = deduped
        activeIptvPlaylist = name
        iptvChannels = deduped
        saveIptvPlaylists()
        saveIptvCache()
        return deduped.size
    }

    fun addIptvPlaylistFromText(name: String, text: String): Int =
        addIptvPlaylist(name, parseM3u(text))

    fun addIptvPlaylistFromUrl(name: String, url: String): Int {
        val text = httpGet(url, 20_000)
        prefs.edit().putString("iptv_source", url).apply()
        return addIptvPlaylistFromText(name, text)
    }

    fun setActiveIptvPlaylist(name: String) {
        if (!iptvPlaylistsMap.containsKey(name)) return
        activeIptvPlaylist = name
        iptvChannels = iptvPlaylistsMap[name] ?: emptyList()
        saveIptvPlaylists()
        saveIptvCache()
    }

    fun deleteIptvPlaylist(name: String) {
        if (!iptvPlaylistsMap.containsKey(name)) return
        val wasActive = activeIptvPlaylist == name
        iptvPlaylistsMap.remove(name)
        if (wasActive) {
            activeIptvPlaylist = iptvPlaylistsMap.keys.firstOrNull().orEmpty()
            iptvChannels = iptvPlaylistsMap[activeIptvPlaylist] ?: emptyList()
        }
        saveIptvPlaylists()
        saveIptvCache()
    }

    fun iptvGroups(): List<String> =
        iptvChannels.map { it.subtitle }.distinct().sortedBy { it.lowercase() }

    fun iptvInGroup(group: String): List<Station> =
        iptvChannels.filter { it.subtitle == group }.sortedBy { it.title.lowercase() }

    // ---------------- Избранное ----------------

    data class Fav(val id: String, val title: String, val subtitle: String, val artwork: String?, val url: String = "")

    fun favorites(): List<Fav> {
        val raw = prefs.getString("favorites_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id")
                if (id.isEmpty()) null else Fav(id, o.optString("title"), o.optString("subtitle"), o.optString("artwork").ifEmpty { null }, o.optString("url"))
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun isFavorite(id: String): Boolean = favorites().any { it.id == id }

    // ---------------- Блокировка артиста (десктоп 1.2.64) ----------------

    /** Нормализованное имя артиста для блокировки; пусто — блокировать нечего. */
    fun blockedArtistKey(st: Station): String = songArtist(st).trim().lowercase()

    fun blockedArtists(): Set<String> =
        (prefs.getStringSet("blocked_artists", emptySet()) ?: emptySet()).map { it.lowercase() }.toSet()

    fun isBlockedArtist(st: Station): Boolean {
        val key = blockedArtistKey(st)
        return key.isNotEmpty() && key in blockedArtists()
    }

    /** Переключает блокировку артиста станции; возвращает новое состояние (true = заблокирован). */
    fun toggleBlockedArtist(st: Station): Boolean {
        val key = blockedArtistKey(st)
        if (key.isEmpty()) return false
        val all = blockedArtists().toMutableSet()
        val nowBlocked = if (key in all) {
            all.remove(key)
            false
        } else {
            all.add(key)
            true
        }
        prefs.edit().putStringSet("blocked_artists", all).apply()
        return nowBlocked
    }

    /** Убирает треки заблокированных артистов (лента/радио/волна/похожие; ручной выбор не режется). */
    fun filterBlockedArtists(list: List<Station>): List<Station> {
        val blocked = blockedArtists()
        if (blocked.isEmpty()) return list
        return list.filter { blockedArtistKey(it) !in blocked }
    }

    /** Сервис ставит колбэк notifyChildrenChanged, чтобы голова видела новое дерево. */
    @Volatile var onFavoritesChanged: (() -> Unit)? = null

    /** Только пользовательские переключения (не applySyncState) — для автосинхронизации. */
    @Volatile var onFavoriteToggled: (() -> Unit)? = null

    fun toggleFavorite(st: Station): Boolean {
        val favs = favorites().toMutableList()
        // Совместимость форматов: телефонный «yt:..» и десктопный «youtube:..»
        val altId = if (st.id.startsWith("yt:")) LibrarySync.toSyncKey(st.id) else LibrarySync.toFavId(st.id)
        val existing = favs.firstOrNull { it.id == st.id || it.id == altId }
        val nowFav: Boolean
        if (existing != null) {
            favs.removeAll { it.id == st.id || it.id == altId }
            nowFav = false
        } else {
            favs.add(Fav(st.id, st.title, st.subtitle, st.artworkUrl, st.streamUrl))
            nowFav = true
        }
        val arr = JSONArray()
        for (f in favs) {
            arr.put(JSONObject().put("id", f.id).put("title", f.title).put("subtitle", f.subtitle).put("artwork", f.artwork ?: "").put("url", f.url))
        }
        val sync = favSyncMap()
        sync[LibrarySync.toSyncKey(st.id)] = JSONObject()
            .put("state", if (nowFav) "like" else "none")
            .put("ts", LibrarySync.now())
            .put("title", st.title)
            .put("artist", st.subtitle)
            .put("source", st.id.substringBefore(":"))
        prefs.edit()
            .putString("favorites_json", arr.toString())
            .putString(FAV_SYNC_KEY, syncObject(sync).toString())
            .apply()
        onFavoritesChanged?.invoke()
        onFavoriteToggled?.invoke()
        return nowFav
    }

    // ---------------- Синхронизация избранного (OneDrive) ----------------

    private const val FAV_SYNC_KEY = "fav_sync_json"

    private fun favSyncMap(): MutableMap<String, JSONObject> {
        val out = LinkedHashMap<String, JSONObject>()
        val raw = prefs.getString(FAV_SYNC_KEY, null) ?: return out
        try {
            val root = JSONObject(raw)
            for (key in root.keys()) root.optJSONObject(key)?.let { out[key] = it }
        } catch (e: Exception) {
            // битый кэш не мешает: состояние пересоберётся из избранного
        }
        return out
    }

    private fun syncObject(map: Map<String, JSONObject>): JSONObject {
        val root = JSONObject()
        for ((key, value) in map) root.put(key, value)
        return root
    }

    /** Локальное состояние избранного в общем формате (с метками времени). */
    fun favSyncEntries(): LinkedHashMap<String, LibrarySync.Entry> {
        val map = favSyncMap()
        val out = LinkedHashMap<String, LibrarySync.Entry>()
        for ((id, o) in map) {
            val state = o.optString("state")
            if (state !in LibrarySync.STATES) continue
            out[LibrarySync.toSyncKey(id)] = LibrarySync.Entry(
                state = state,
                ts = o.optString("ts"),
                title = o.optString("title"),
                artist = o.optString("artist"),
                source = o.optString("source"),
                kind = o.optString("kind"),
                tags = o.optString("tags"),
                extra = LibrarySync.extrasOf(o),
            )
        }
        for (fav in favorites()) {
            val key = LibrarySync.toSyncKey(fav.id)
            val old = out[key]
            out[key] = LibrarySync.Entry(
                state = "like",
                ts = old?.ts.orEmpty(),
                title = fav.title,
                artist = fav.subtitle,
                source = old?.source ?: key.substringBefore(":"),
                extra = old?.extra ?: emptyMap(),
            )
        }
        return out
    }

    /**
     * Применяет слитое состояние: лайки добавляются в избранное, снятые и
     * дизлайки убираются. Полная карта сохраняется для следующего слияния.
     */
    fun applySyncState(merged: Map<String, LibrarySync.Entry>): Int {
        var applied = 0
        val favs = favorites().toMutableList()
        val map = favSyncMap()
        for ((id, entry) in merged) {
            val favId = LibrarySync.toFavId(id)
            val inFavs = favs.any { it.id == favId || it.id == id }
            when (entry.state) {
                "like" -> if (!inFavs) {
                    favs.add(Fav(favId, entry.title, entry.artist, null))
                    applied++
                }
                else -> if (inFavs) {
                    favs.removeAll { it.id == favId || it.id == id }
                    applied++
                }
            }
            val syncObj = JSONObject()
                .put("state", entry.state)
                .put("ts", entry.ts)
                .put("title", entry.title)
                .put("artist", entry.artist)
                .put("source", entry.source)
                .put("kind", entry.kind)
                .put("tags", entry.tags)
            for ((extraKey, extraValue) in entry.extra) syncObj.put(extraKey, extraValue)
            map[id] = syncObj
        }
        val arr = JSONArray()
        for (f in favs) {
            arr.put(JSONObject().put("id", f.id).put("title", f.title).put("subtitle", f.subtitle).put("artwork", f.artwork ?: "").put("url", f.url))
        }
        prefs.edit()
            .putString("favorites_json", arr.toString())
            .putString(FAV_SYNC_KEY, syncObject(map).toString())
            .apply()
        onFavoritesChanged?.invoke()
        return applied
    }

    // ---------------- Синхронизация подписок (тот же файл OneDrive) ----------------

    /** Локальные подписки + метка последнего сохранения (LWW целиком). */
    fun subsSyncState(): Pair<Long, List<AuthorSub>> =
        prefs.getLong("author_subs_ts", 0L) to
            AuthorSubscriptions.parse(prefs.getString("author_subscriptions", null))

    /** Применяет слитые подписки, если метка свежее локальной. Возвращает 1 при изменении списка. */
    fun applySubsSync(state: Pair<Long, List<AuthorSub>>): Int {
        val cur = subsSyncState()
        if (state.first <= cur.first) return 0
        prefs.edit()
            .putString("author_subscriptions", AuthorSubscriptions.toJson(state.second))
            .putLong("author_subs_ts", state.first)
            .apply()
        android.util.Log.i("EngineXSync", "subs applied: ${state.second.size} (ts=${state.first})")
        return if (state.second != cur.second) 1 else 0
    }

    data class SyncOutcome(val total: Int, val applied: Int, val writeError: Throwable?)

    /** Один проход синка файла: чтение → версия → лайки+подписки merge/apply → запись. */
    fun syncNowFile(context: Context, uri: Uri): SyncOutcome {
        val text = context.contentResolver.openInputStream(uri)
            ?.bufferedReader()?.use { it.readText() }
        val fileVersion = LibrarySync.fileVersion(text)
        require(fileVersion == null || fileVersion <= LibrarySync.VERSION) {
            "Файл синхронизации версии $fileVersion: обновите приложение"
        }
        val merged = LibrarySync.merge(favSyncEntries(), LibrarySync.parse(text))
        var applied = applySyncState(merged)
        val mergedSubs = LibrarySubsMerge(subsSyncState(), LibrarySync.parseSubs(text))
        applied += applySubsSync(mergedSubs)
        val mergedBooks = Audiokniga.mergeProgress(
            Audiokniga.parseProgress(prefs.getString("ak_progress", null)),
            LibrarySync.parseBooks(text),
        )
        prefs.edit().putString("ak_progress", Audiokniga.progressToJson(mergedBooks)).apply()
        val writeError = runCatching {
            context.contentResolver.openOutputStream(uri, "wt")
                ?.bufferedWriter()?.use { it.write(LibrarySync.build(merged, subs = mergedSubs, books = mergedBooks)) }
                ?: error("поток не открылся")
        }.exceptionOrNull()
        return SyncOutcome(merged.size, applied, writeError)
    }

    private fun LibrarySubsMerge(
        local: Pair<Long, List<AuthorSub>>,
        remote: Pair<Long, List<AuthorSub>>?,
    ): Pair<Long, List<AuthorSub>> = LibrarySync.mergeSubs(local, remote)

    /** Автосинк без UI (сервисы/машина): sync_uri из sync_prefs, троттлинг 60 с. */
    fun syncNow(context: Context) {
        val cfg = context.applicationContext
            .getSharedPreferences("sync_prefs", Context.MODE_PRIVATE)
        val uriStr = cfg.getString("sync_uri", null) ?: return
        if (System.currentTimeMillis() - cfg.getLong("sync_last_ms", 0L) < 60_000) return
        val uri = try {
            Uri.parse(uriStr)
        } catch (e: Exception) {
            return
        }
        Thread {
            try {
                val out = syncNowFile(context.applicationContext, uri)
                cfg.edit().putLong("sync_last_ms", System.currentTimeMillis()).apply()
                android.util.Log.i(
                    "EngineXSync",
                    "auto sync: total=${out.total} applied=${out.applied} " +
                        "writeError=${out.writeError?.message}",
                )
            } catch (e: SecurityException) {
                cfg.edit().remove("sync_uri").apply()
                android.util.Log.w("EngineXSync", "auto sync: доступ к файлу потерян: ${e.message}")
            } catch (e: Exception) {
                android.util.Log.w("EngineXSync", "auto sync failed: ${e.message}")
            }
        }.start()
    }

    /** Подписки авторов: prefs (тот же ключ, что у телефона/видео) + метка изменения для синка. */
    fun storedAuthorSubs(): List<AuthorSub> =
        AuthorSubscriptions.parse(prefs.getString("author_subscriptions", null))

    fun saveAuthorSubs(subs: List<AuthorSub>) {
        prefs.edit()
            .putString("author_subscriptions", AuthorSubscriptions.toJson(subs))
            .putLong("author_subs_ts", System.currentTimeMillis())
            .apply()
    }

    /** Книги «Продолжить слушать» как Station (id book:... → главы по тапу). */
    fun memoryBookStations(): List<Station> = BookMemory.list(appContext).map {
        Station(
            id = "book:" + it.identifier,
            title = it.title,
            subtitle = it.lastFileTitle +
                if (it.positionMs > 0) " · ${it.positionMs / 60_000} мин" else "",
            streamUrl = "",
            artworkUrl = it.artwork,
        )
    }

    /**
     * Генерируемая обложка, когда настоящей нет: инициал на фирменном градиенте.
     * Виджет AA без artworkData показывает пустой скелетон (хост не всегда тянет artworkUri).
     */
    fun fallbackArtworkBytes(st: Station): ByteArray {
        val letter = st.title.trim().firstOrNull()?.uppercase() ?: "E"
        val bmp = android.graphics.Bitmap.createBitmap(512, 512, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        val grad = android.graphics.LinearGradient(
            0f, 0f, 512f, 512f,
            android.graphics.Color.parseColor("#B71C1C"),
            android.graphics.Color.parseColor("#311B92"),
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, 512f, 512f, android.graphics.Paint().apply { shader = grad })
        val paint = android.graphics.Paint().apply {
            color = android.graphics.Color.WHITE
            textSize = 300f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            textAlign = android.graphics.Paint.Align.CENTER
            isAntiAlias = true
        }
        canvas.drawText(letter, 256f, 370f, paint)
        return java.io.ByteArrayOutputStream().use { out ->
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
            bmp.recycle()
            out.toByteArray()
        }
    }

    /** Главная: только последние 10 медиа (книги «продолжить» живут в разделе «Аудиокниги»). */
    fun homeStations(): List<Station> = filterBlockedArtists(recentStations()).take(10)

    /** Audiokniga-online книги в процессе (ak_progress из синка/телефона). */
    fun akInProgressStations(): List<Station> = try {
        Audiokniga.parseProgress(prefs.getString("ak_progress", null))
            .entries
            .filter { it.value.ms > 5_000 }
            .sortedByDescending { it.value.ts }
            .map { (url, p) ->
                Station(
                    id = "akbook:$url",
                    title = p.title.ifEmpty { url.substringAfterLast('/') },
                    subtitle = "аудиокнига · ${p.ms / 60_000} мин",
                    streamUrl = "",
                    artworkUrl = null,
                )
            }
    } catch (e: Exception) {
        emptyList()
    }

    fun stationById(id: String): Station? =
        (radioTop + somaFm + iptvChannels + localSongs + localVideos).firstOrNull { it.id == id }

    // ---------------- Локальное видео (MediaStore) ----------------

    @Volatile
    var localVideos: List<Station> = emptyList()
        private set

    fun loadLocalVideos(): List<Station> {
        if (localVideos.isNotEmpty()) return localVideos
        val out = mutableListOf<Station>()
        try {
            val uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            val proj = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.TITLE,
                MediaStore.Video.Media.DURATION,
                MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            )
            appContext.contentResolver.query(
                uri,
                proj,
                null,
                null,
                MediaStore.Video.Media.TITLE + " ASC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val titleIdx = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.TITLE)
                val durIdx = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val bucketIdx = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val vid = cursor.getLong(idIdx)
                    val title = cursor.getString(titleIdx)?.trim().orEmpty()
                    if (title.isEmpty()) continue
                    val durMs = cursor.getLong(durIdx)
                    val durText = if (durMs > 0) {
                        val s = (durMs / 1000).toInt()
                        "%d:%02d".format(s / 60, s % 60)
                    } else {
                        ""
                    }
                    val bucket = cursor.getString(bucketIdx)?.trim().orEmpty()
                    val sub = listOf(durText, bucket).filter { it.isNotEmpty() }.joinToString(" · ")
                    val thumbUri = ContentUris.withAppendedId(
                        MediaStore.Video.Thumbnails.EXTERNAL_CONTENT_URI,
                        vid,
                    )
                    out.add(
                        Station(
                            id = "localvideo:$vid",
                            title = title,
                            subtitle = sub,
                            streamUrl = ContentUris.withAppendedId(uri, vid).toString(),
                            artworkUrl = thumbUri.toString(),
                            folder = bucket.ifBlank { "Без папки" },
                        )
                    )
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("EngineXLocal", "video load failed: ${e.message}")
        }
        localVideos = out
        android.util.Log.e("EngineXLocal", "local videos: ${out.size}")
        return out
    }

    fun videoFolders(): List<Pair<String, Int>> =
        localVideos.groupBy { it.folder.ifBlank { "Без папки" } }
            .entries
            .sortedByDescending { it.value.size }
            .map { it.key to it.value.size }

    /** Реальный путь файла для локального видео; не-null только для .avi (XviD и т.п. — в NP идёт через VLC). */
    fun localAviPath(st: Station): String? {
        if (!st.id.startsWith("localvideo:")) return null
        val vid = st.id.removePrefix("localvideo:").toLongOrNull() ?: return null
        return try {
            val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, vid)
            appContext.contentResolver.query(
                uri,
                arrayOf(MediaStore.Video.Media.DATA),
                null,
                null,
                null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    val p = c.getString(0)
                    if (p != null && p.lowercase().endsWith(".avi")) p else null
                } else null
            }
        } catch (e: Exception) {
            android.util.Log.e("EngineXNPVid", "avi path lookup failed: ${e.message}")
            null
        }
    }

    // ---------------- Локальные песни (MediaStore) ----------------

    @Volatile
    var localSongs: List<Station> = emptyList()
        private set

    fun loadLocalSongs(): List<Station> {
        if (localSongs.isNotEmpty()) return localSongs
        val out = mutableListOf<Station>()
        val metaOut = mutableMapOf<String, SongMeta>()
        try {
            val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            val proj = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.ALBUM_ID,
                MediaStore.Audio.Media.DATA,
            )
            appContext.contentResolver.query(
                uri,
                proj,
                MediaStore.Audio.Media.IS_MUSIC + "=1",
                null,
                MediaStore.Audio.Media.TITLE + " ASC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val albumIdIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val dataIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                while (cursor.moveToNext()) {
                    val audioId = cursor.getLong(idIdx)
                    val title = cursor.getString(titleIdx)?.trim().orEmpty()
                    if (title.isEmpty()) continue
                    val artist = cursor.getString(artistIdx)?.trim().orEmpty()
                    val album = cursor.getString(albumIdx)?.trim().orEmpty()
                    val sub = listOf(artist, album)
                        .filter { it.isNotEmpty() && it != "<unknown>" }
                        .joinToString(" · ")
                    val path = cursor.getString(dataIdx)?.trim().orEmpty()
                    metaOut["local:$audioId"] = SongMeta(artist, album, folderOf(path), path)
                    val artUri = ContentUris.withAppendedId(
                        Uri.parse("content://media/external/audio/albumart"),
                        cursor.getLong(albumIdIdx),
                    )
                    out.add(
                        Station(
                            id = "local:$audioId",
                            title = title,
                            subtitle = sub,
                            streamUrl = ContentUris.withAppendedId(uri, audioId).toString(),
                            artworkUrl = artUri.toString(),
                        )
                    )
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("EngineXLocal", "load failed: ${e.message}")
        }
        localSongs = out
        localSongMeta = metaOut
        android.util.Log.e("EngineXLocal", "local songs: ${out.size}")
        return out
    }

    data class SongMeta(val artist: String, val album: String, val folder: String, val path: String)

    @Volatile
    var localSongMeta: Map<String, SongMeta> = emptyMap()
        private set

    private fun folderOf(path: String): String = path.substringBeforeLast('/', "").ifEmpty { path }

    fun songArtist(st: Station): String {
        val metaArtist = localSongMeta[st.id]?.artist?.trim().orEmpty()
        if (metaArtist.isNotEmpty() && metaArtist != "<unknown>") return metaArtist
        val sub = st.subtitle.substringBefore(" · ").trim()
        return if (sub == "<unknown>") "" else sub
    }

    fun songAlbum(st: Station): String =
        localSongMeta[st.id]?.album?.ifBlank { null }
            ?: st.subtitle.substringAfter(" · ", "").trim()

    fun songFolder(st: Station): String = localSongMeta[st.id]?.folder.orEmpty()

    fun folderName(path: String): String = path.substringAfterLast('/').ifBlank { path }

    fun isDownloaded(st: Station): Boolean {
        val path = localSongMeta[st.id]?.path.orEmpty()
        return path.contains("/Download/") || path.contains("/Downloads/")
    }

    fun downloadedSongs(): List<Station> = localSongs.filter { isDownloaded(it) }

    data class LocalPlaylist(val id: Long, val name: String, val songs: List<Station>)

    @Volatile
    private var cachedLocalPlaylists: List<LocalPlaylist>? = null

    fun localPlaylists(): List<LocalPlaylist> {
        cachedLocalPlaylists?.let { return it }
        val out = mutableListOf<LocalPlaylist>()
        try {
            val byAudioId = localSongs.associateBy { it.id.removePrefix("local:") }
            val plUri = MediaStore.Audio.Playlists.EXTERNAL_CONTENT_URI
            appContext.contentResolver.query(
                plUri,
                arrayOf(MediaStore.Audio.Playlists._ID, "name"),
                null,
                null,
                "name" + " ASC",
            )?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(MediaStore.Audio.Playlists._ID)
                val nameIdx = c.getColumnIndexOrThrow("name")
                while (c.moveToNext()) {
                    val pid = c.getLong(idIdx)
                    val name = c.getString(nameIdx)?.trim().orEmpty().ifBlank { "Плейлист" }
                    val songs = mutableListOf<Station>()
                    val mUri = MediaStore.Audio.Playlists.Members.getContentUri("external", pid)
                    appContext.contentResolver.query(
                        mUri,
                        arrayOf(MediaStore.Audio.Playlists.Members.AUDIO_ID),
                        null,
                        null,
                        MediaStore.Audio.Playlists.Members._ID + " ASC",
                    )?.use { mc ->
                        val ai = mc.getColumnIndexOrThrow(MediaStore.Audio.Playlists.Members.AUDIO_ID)
                        while (mc.moveToNext()) {
                            byAudioId[mc.getLong(ai).toString()]?.let { songs.add(it) }
                        }
                    }
                    if (songs.isNotEmpty()) out.add(LocalPlaylist(pid, name, songs))
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("EngineXLocal", "playlists load failed: ${e.message}")
        }
        cachedLocalPlaylists = out
        return out
    }

    // ---------------- Онлайн-подборки (Rutube + радио) ----------------

    data class OnlineCollection(
        val id: String,
        val kind: String,
        val title: String,
        val subtitle: String,
        val colorHex: String,
        val key: String,
    )

    fun radioGenreCollections(): List<OnlineCollection> = listOf(
        OnlineCollection("radio:soma", "radio_soma", "SomaFM", "все каналы SomaFM", "#ff6d00", "soma"),
        OnlineCollection("radio:tag:jazz", "radio_tag", "Джаз", "RadioBrowser · jazz", "#7c4dff", "jazz"),
        OnlineCollection("radio:tag:rock", "radio_tag", "Рок", "RadioBrowser · rock", "#ff2d55", "rock"),
        OnlineCollection("radio:tag:pop", "radio_tag", "Поп", "RadioBrowser · pop", "#d500f9", "pop"),
        OnlineCollection("radio:tag:classical", "radio_tag", "Классика", "RadioBrowser · classical", "#0091ea", "classical"),
        OnlineCollection("radio:tag:lofi", "radio_tag", "Лоу-фай", "RadioBrowser · lofi", "#00bfa5", "lofi"),
        OnlineCollection("radio:tag:chillout", "radio_tag", "Чилл", "RadioBrowser · chillout", "#00c853", "chillout"),
        OnlineCollection("radio:tag:dance", "radio_tag", "Танцевальная", "RadioBrowser · dance", "#ff5722", "dance"),
        OnlineCollection("radio:tag:retro", "radio_tag", "Ретро", "RadioBrowser · retro", "#8d6e63", "retro"),
    )

    @Volatile
    private var rutubeCatsCache: List<OnlineCollection>? = null

    fun cachedRutubeCategories(): List<OnlineCollection>? = rutubeCatsCache

    private fun fallbackRutubeCollections(): List<OnlineCollection> {
        val names = listOf("Музыка", "Фильмы", "Сериалы", "Мультфильмы", "Спорт", "Юмор", "Видеоигры", "Новости")
        val palette = listOf("#ff2d55", "#7c4dff", "#0091ea", "#00bfa5", "#ff6d00", "#d500f9", "#00c853", "#ff5722")
        return names.mapIndexed { i, n ->
            OnlineCollection("rutube_search:$n", "rutube_search", n, "Rutube · подборка", palette[i % palette.size], n)
        }
    }

    fun rutubeCategories(): List<OnlineCollection> {
        rutubeCatsCache?.let { return it }
        val out = mutableListOf<OnlineCollection>()
        try {
            val text = httpGet("https://rutube.ru/api/video/category/?format=json&client=wdp")
            val arr = JSONArray(text)
            val palette = listOf("#ff2d55", "#7c4dff", "#0091ea", "#00bfa5", "#ff6d00", "#d500f9", "#00c853", "#ff5722")
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val cid = o.optString("id")
                val name = o.optString("name").trim()
                if (cid.isEmpty() || name.isEmpty()) continue
                out.add(
                    OnlineCollection(
                        "rutube:$cid", "rutube", name, "Rutube · категория",
                        palette[out.size % palette.size], cid,
                    )
                )
            }
        } catch (e: Exception) {
            android.util.Log.e("EngineXColl", "rutube categories failed", e)
        }
        if (out.isNotEmpty()) {
            rutubeCatsCache = out
            return out
        }
        return fallbackRutubeCollections()
    }

    fun rutubeCategorySongs(categoryId: String): List<Station> {
        val text = httpGet("https://rutube.ru/api/video/category/$categoryId/?format=json&client=wdp")
        val results = JSONObject(text).optJSONArray("results") ?: JSONArray()
        val out = mutableListOf<Station>()
        for (i in 0 until results.length()) {
            val o = results.optJSONObject(i) ?: continue
            val vid = o.optString("id")
            val title = o.optString("title").trim()
            if (vid.isEmpty() || title.isEmpty()) continue
            // скрытые автором видео в выдаче есть, но потока у них нет (play/options -> 244)
            if (o.optBoolean("is_hidden")) continue
            val author = o.optJSONObject("author")?.optString("name").orEmpty()
            val thumb = o.optString("thumbnail_url").ifEmpty { null }
            out.add(
                Station(
                    id = "rutube:$vid",
                    title = title,
                    subtitle = author,
                    streamUrl = "",
                    artworkUrl = thumb,
                )
            )
        }
        android.util.Log.e("EngineXRu", "rutube category '$categoryId': ${out.size} items")
        return out
    }

    fun fetchRadioByTag(tag: String): List<Station> {
        val mirrors = listOf(
            "https://de1.api.radio-browser.info",
            "https://de2.api.radio-browser.info",
        )
        for (mirror in mirrors) {
            try {
                val text = httpGet(
                    mirror + "/json/stations/bytag/" + URLEncoder.encode(tag, "UTF-8") +
                        "?hidebroken=true&order=votes&reverse=true&limit=40",
                    timeoutMs = 30_000,
                )
                val arr = JSONArray(text)
                val out = mutableListOf<Station>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val stream = obj.optString("url_resolved").ifEmpty { obj.optString("url") }
                    val name = obj.optString("name").trim()
                    if (stream.isEmpty() || name.isEmpty()) continue
                    if (stream.substringBefore('?').lowercase().endsWith(".pls")) continue
                    val country = obj.optString("country").trim()
                    val tags = obj.optString("tags").trim()
                    val sub = listOf(country, tags).filter { it.isNotEmpty() }.joinToString(" · ")
                    val favicon = obj.optString("favicon").trim().ifEmpty { null }
                    out.add(
                        Station(
                            id = "radio:" + obj.optString("stationuuid", i.toString()),
                            title = name,
                            subtitle = sub,
                            streamUrl = stream,
                            artworkUrl = favicon,
                        )
                    )
                }
                if (out.isNotEmpty()) return out
            } catch (e: Exception) {
                android.util.Log.e("EngineXCatalog", "radio bytag failed: $mirror/$tag", e)
            }
        }
        return emptyList()
    }


    // ---------------- Недавние (узел «Продолжить слушать») ----------------

    /** Недавние как станции: новый формат — объекты {id,title,subtitle,artwork},
     *  легаси — plain id строки (метаданные тогда только из stationById/избранного). */
    fun recentEntries(): List<Station> {
        val raw = try {
            prefs.getString("recent_json", null)
        } catch (e: Exception) {
            null
        } ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i)
                if (o != null) {
                    val id = o.optString("id")
                    if (id.isEmpty()) null else Station(
                        id,
                        o.optString("title").ifEmpty { id },
                        o.optString("subtitle"),
                        "",
                        o.optString("artwork").ifEmpty { null },
                    )
                } else {
                    arr.optString(i).takeIf { it.isNotEmpty() }
                        ?.let { Station(it, it, "", "", null) }
                }
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun recentIds(): List<String> = recentEntries().map { it.id }

    fun recordRecent(st: Station) {
        if (st.id.isEmpty() || st.id.startsWith("cat:") || st.id == ROOT_ID) return
        val entries = recentEntries().toMutableList()
        val old = entries.firstOrNull { it.id == st.id }
        entries.removeAll { it.id == st.id }
        val merged = Station(
            st.id,
            st.title.takeIf { it.isNotBlank() && it != st.id } ?: old?.title ?: st.id,
            st.subtitle.takeIf { it.isNotBlank() } ?: old?.subtitle ?: "",
            "",
            st.artworkUrl ?: old?.artworkUrl,
        )
        entries.add(0, merged)
        val arr = JSONArray()
        entries.take(10).forEach { e ->
            arr.put(
                JSONObject()
                    .put("id", e.id)
                    .put("title", e.title)
                    .put("subtitle", e.subtitle)
                    .put("artwork", e.artworkUrl ?: "")
            )
        }
        try {
            prefs.edit().putString("recent_json", arr.toString()).apply()
        } catch (e: Exception) {
            // недавние — необязательная подсказка
        }
    }

    fun recordRecent(mediaId: String) {
        if (mediaId.isEmpty()) return
        val st = stationById(mediaId)
            ?: favorites().firstOrNull { it.id == mediaId }?.let {
                Station(it.id, it.title, it.subtitle, "", it.artwork)
            }
            ?: Station(mediaId, mediaId, "", "", null)
        recordRecent(st)
    }

    fun recordRecentItem(item: MediaItem) {
        val md = item.mediaMetadata
        recordRecent(
            Station(
                item.mediaId,
                md.title?.toString()?.takeIf { it.isNotBlank() }
                    ?: md.displayTitle?.toString()?.takeIf { it.isNotBlank() }
                    ?: item.mediaId,
                md.artist?.toString() ?: "",
                "",
                md.artworkUri?.toString(),
            )
        )
    }

    fun recentStations(): List<Station> = recentEntries().mapNotNull { entry ->
        stationById(entry.id)
            ?: favorites().firstOrNull { it.id == entry.id }?.let {
                Station(it.id, it.title, it.subtitle, "", it.artwork)
            }
            ?: entry.takeIf { it.title.isNotBlank() && it.title != it.id }
    }

    fun isRemoteId(id: String): Boolean =
        id.startsWith("yt:") || id.startsWith("rutube:") || id.startsWith("yandex:") || id.startsWith("soundcloud:")

    fun favoriteStations(): List<Station> {
        val favs = favorites()
        // локальные списки догружаем, иначе stationById их не найдёт и избранное
        // молча выпадает из списка (вызывающие в машине зовут это из фоновых потоков)
        if (favs.any { it.id.startsWith("local:") }) loadLocalSongs()
        if (favs.any { it.id.startsWith("localvideo:") }) loadLocalVideos()
        if (favs.any { it.id.startsWith("radio:") }) radioStationsNow()
        return favs.mapNotNull { fav ->
            stationById(fav.id)
                ?: when {
                    isRemoteId(fav.id) -> Station(fav.id, fav.title, fav.subtitle, "", fav.artwork)
                    // избранное, пришедшее с десктопа до перевода id в «yt:..»
                    fav.id.startsWith("youtube:") ->
                        Station(LibrarySync.toFavId(fav.id), fav.title, fav.subtitle, "", fav.artwork)
                    // десктопные ТВ-каналы: URL потока зашит в сам id
                    fav.id.startsWith("radio:tv:") ->
                        Station(fav.id, fav.title, fav.subtitle, fav.id.removePrefix("radio:tv:"), fav.artwork)
                    // локальные/книги/soundcloud: раньше else -> null терял их все;
                    // поток берём из сохранённого url (toggleFavorite), книги откроются главами
                    else -> Station(fav.id, fav.title, fav.subtitle, fav.url, fav.artwork)
                }
        }
    }

    // ---------------- YouTube через Invidious ----------------

    private val invidiousCandidates = listOf(
        "https://yt.chocolatemoo53.com",
        "https://invidious.privacyredirect.com",
        "https://inv.nadeko.net",
        "https://invidious.0011.lt",
        "https://inv.tux.pizza",
    )

    @Volatile
    private var invidiousGood: String? = null

    private val invHostsRefreshing = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun invidiousHosts(): List<String> {
        if (invidiousGood == null) {
            invidiousGood = prefs.getString("inv_host", null)
        }
        val cachedHosts: List<String> = try {
            val arr = JSONArray(prefs.getString("inv_hosts_json", null) ?: "[]")
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotEmpty() }
        } catch (e: Exception) {
            emptyList()
        }
        val cachedAt = prefs.getLong("inv_hosts_at", 0L)
        val stale = cachedHosts.isEmpty() || System.currentTimeMillis() - cachedAt > 24L * 60 * 60 * 1000
        val discovered: List<String> = when {
            cachedHosts.isNotEmpty() && !stale -> cachedHosts
            cachedHosts.isNotEmpty() -> {
                refreshInvidiousHostsAsync()
                cachedHosts
            }
            else -> discoverHosts()
        }
        return InvidiousHosts.mergeHosts(invidiousGood, invidiousCandidates, discovered)
    }

    private fun refreshInvidiousHostsAsync() {
        if (!invHostsRefreshing.compareAndSet(false, true)) return
        Thread {
            try {
                discoverHosts()
            } finally {
                invHostsRefreshing.set(false)
            }
        }.start()
    }

    private fun discoverHosts(): List<String> {
        return try {
            val text = httpGet("https://api.invidious.io/instances.json", 12_000)
            val out = InvidiousHosts.parseInstances(text)
            if (out.isNotEmpty()) {
                prefs.edit()
                    .putString("inv_hosts_json", JSONArray(out).toString())
                    .putLong("inv_hosts_at", System.currentTimeMillis())
                    .apply()
            }
            out
        } catch (e: Exception) {
            android.util.Log.e("EngineXInv", "discover failed: ${e.message}")
            emptyList()
        }
    }

    // Хост последнего успешного запроса — per-thread: параллельные resolve
    // не должны переписывать чужой host (иначе localize уведёт URL на чужой инстанс).
    private val invidiousLastHostTl = ThreadLocal<String?>()

    /** Негативный кеш: недавно упавшие хосты пропускаем, чтобы не ждать все таймауты подряд. */
    private val invidiousFailedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Состояние одного инстанса для экрана диагностики источников. */
    data class InvHostStatus(
        val host: String,
        val current: Boolean,
        val ok: Boolean?,
        val latencyMs: Long,
        val checkedAt: Long,
    )

    private val invidiousHealth = java.util.concurrent.ConcurrentHashMap<String, InvHostStatus>()

    private fun recordInvHealth(host: String, ok: Boolean, startedAt: Long) {
        val now = System.currentTimeMillis()
        invidiousHealth[host] = InvHostStatus(host, host == invidiousGood, ok, now - startedAt, now)
    }

    /** Текущий рабочий хост (или null, если ещё не выбран успешный). */
    fun invidiousGoodHost(): String? {
        if (invidiousGood == null) invidiousGood = prefs.getString("inv_host", null)
        return invidiousGood
    }

    /** Состояние известных инстансов: текущий хост помечен, остальные - по последним проверкам. */
    fun invidiousStatus(): List<InvHostStatus> {
        val good = invidiousGoodHost()
        return invidiousHosts().take(12).map { host ->
            invidiousHealth[host] ?: InvHostStatus(host, host == good, null, -1L, 0L)
        }
    }

    /** Фоновая проверка доступности первых инстансов; onDone вызывается в фоновом потоке. */
    fun checkInvidiousHostsAsync(onDone: () -> Unit) {
        Thread {
            var promoted: String? = null
            for (host in invidiousHosts().take(8)) {
                val startedAt = System.currentTimeMillis()
                val ok = try {
                    httpGet("$host/api/v1/stats", 4_000).isNotEmpty()
                } catch (e: Exception) {
                    false
                }
                recordInvHealth(host, ok, startedAt)
                if (ok) {
                    invidiousFailedAt.remove(host)
                    if (promoted == null) promoted = host
                }
            }
            if (promoted != null && invidiousGood == null) {
                invidiousGood = promoted
                prefs.edit().putString("inv_host", promoted).apply()
            }
            onDone()
        }.start()
    }

    private fun invidiousGetText(path: String, query: String = ""): String? {
        val now = System.currentTimeMillis()
        val allHosts = invidiousHosts()
        val hosts = allHosts.filter { h ->
            val failedAt = invidiousFailedAt[h] ?: 0L
            now - failedAt > 60_000L
        }.ifEmpty { allHosts }.take(5)
        for (host in hosts) {
            val startedAt = System.currentTimeMillis()
            try {
                val url = if (query.isEmpty()) "$host/api/v1/$path" else "$host/api/v1/$path?$query"
                val text = httpGet(url, 10_000)
                // бывает 200 с JSON-ошибкой или обрезком без форматов:
                // такой хост не считаем хорошим, пробуем следующий
                val trimmed = text.trim()
                val usable = try {
                    when {
                        trimmed.startsWith("[") -> { JSONArray(trimmed); true }
                        trimmed.startsWith("{") -> {
                            val obj = JSONObject(trimmed)
                            val err = obj.opt("error")
                            val hasError = err != null &&
                                err != JSONObject.NULL &&
                                !(err is Boolean && !err) &&
                                err.toString().isNotEmpty() &&
                                err.toString() != "false"
                            !hasError && obj.length() > 0
                        }
                        else -> false
                    }
                } catch (e: Exception) {
                    false
                }
                if (!usable) {
                    invidiousFailedAt[host] = System.currentTimeMillis()
                    recordInvHealth(host, false, startedAt)
                    android.util.Log.e(
                        "EngineXInv",
                        "host $host bad payload len=${text.length}: ${trimmed.take(120)}",
                    )
                    continue
                }
                invidiousFailedAt.remove(host)
                invidiousGood = host
                recordInvHealth(host, true, startedAt)
                invidiousLastHostTl.set(host)
                prefs.edit().putString("inv_host", host).apply()
                android.util.Log.e("EngineXInv", "ok host=$host path=$path len=${text.length}")
                return text
            } catch (e: Exception) {
                invidiousFailedAt[host] = System.currentTimeMillis()
                recordInvHealth(host, false, startedAt)
                android.util.Log.e("EngineXInv", "host $host failed: ${e.message}")
                continue
            }
        }
        return null
    }

    @Volatile
    var ytSearchCache: Map<String, Station> = emptyMap()
        private set

    private val ytSearchCacheLock = Any()

    // Видео-NP: плейлист/позиция передаются в NowPlayingActivity статически
    @Volatile
    var npVideoItems: List<Station> = emptyList()

    @Volatile
    var npVideoIndex: Int = 0

    @Volatile
    var npVideoPositionMs: Long = 0L

    private fun runsText(o: JSONObject?): String {
        if (o == null) return ""
        val runs = o.optJSONArray("runs") ?: return o.optString("simpleText")
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            sb.append(runs.optJSONObject(i)?.optString("text").orEmpty())
        }
        return sb.toString().trim()
    }

    private fun searchInnertube(query: String): List<Station> {
        val key = "AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8"
        val body = JSONObject()
            .put(
                "context",
                JSONObject().put(
                    "client",
                    JSONObject()
                        .put("clientName", "WEB")
                        .put("clientVersion", "2.20241210.01.00")
                        .put("hl", "en")
                        .put("gl", "US"),
                ),
            )
            .put("query", query)
            .toString()
        val text = httpPostJson(
            "https://youtubei.googleapis.com/youtubei/v1/search?key=$key&prettyPrint=false",
            body,
        )
        val out = mutableListOf<Station>()
        fun walk(o: Any?) {
            when (o) {
                is JSONObject -> {
                    val vr = o.optJSONObject("videoRenderer")
                    if (vr != null) {
                        val vid = vr.optString("videoId")
                        val title = runsText(vr.optJSONObject("title"))
                        if (vid.isNotEmpty() && title.isNotEmpty() &&
                            out.none { it.id == "yt:$vid" }
                        ) {
                            val author = runsText(vr.optJSONObject("longBylineText"))
                            val len = runsText(vr.optJSONObject("lengthText"))
                            val sub = listOf(author, len)
                                .filter { it.isNotEmpty() }
                                .joinToString(" · ")
                            out.add(
                                Station(
                                    id = "yt:$vid",
                                    title = title,
                                    subtitle = sub,
                                    streamUrl = "",
                                    artworkUrl = "https://i.ytimg.com/vi/$vid/mqdefault.jpg",
                                )
                            )
                        }
                        return
                    }
                    for (k in o.keys()) walk(o.opt(k))
                }
                is JSONArray -> for (i in 0 until o.length()) walk(o.opt(i))
            }
        }
        walk(JSONObject(text))
        android.util.Log.e("EngineXYT", "innertube search '$query': ${out.size} items")
        return out
    }

    private fun httpGetBrowser(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 20_000
        conn.setRequestProperty(
            "User-Agent",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36",
        )
        conn.setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9")
        conn.setRequestProperty("Accept-Encoding", "gzip")
        conn.instanceFollowRedirects = true
        if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
        val raw: java.io.InputStream = conn.inputStream
        val stream: java.io.InputStream =
            if (conn.contentEncoding.equals("gzip", ignoreCase = true)) {
                java.util.zip.GZIPInputStream(raw)
            } else {
                raw
            }
        return stream.bufferedReader().use { it.readText() }
    }

    fun searchYandex(query: String): List<Station> {
        val enc = URLEncoder.encode(query, "UTF-8")
        val text = httpGetBrowser("https://music.yandex.ru/search?text=$enc")
        val marker = "\"type\":\"track\",\"data\":{"
        val out = mutableListOf<Station>()
        var idx = 0
        while (out.size < 30) {
            val start = text.indexOf(marker, idx)
            if (start < 0) break
            var depth = 0
            var end = -1
            var inStr = false
            var esc = false
            var i = start + marker.length - 1
            while (i < text.length) {
                val ch = text[i]
                if (esc) {
                    esc = false
                } else if (ch == '\\' && inStr) {
                    esc = true
                } else if (ch == '"') {
                    inStr = !inStr
                } else if (!inStr && ch == '{') {
                    depth++
                } else if (!inStr && ch == '}') {
                    depth--
                    if (depth == 0) { end = i; break }
                }
                i++
            }
            if (end < 0) break
            val seg = text.substring(start + marker.length - 1, end + 1)
            idx = end + 1
            try {
                val d = JSONObject(seg)
                val id = d.optString("id")
                val title0 = d.optString("title")
                if (id.isEmpty() || title0.isEmpty()) continue
                val artists = d.optJSONArray("artists")
                val artist = if (artists != null && artists.length() > 0) {
                    artists.optJSONObject(0)?.optString("name").orEmpty()
                } else {
                    ""
                }
                val version = d.optString("version")
                val title = if (version.isNotEmpty()) "$title0 ($version)" else title0
                val durMs = d.optLong("durationMs", 0)
                val dur = if (durMs > 0) {
                    val sec = (durMs / 1000).toInt()
                    "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"
                } else {
                    ""
                }
                val coverRaw = d.optString("coverUri")
                val cover = if (coverRaw.isNotEmpty()) {
                    "https://" + coverRaw.replace("%%", "400x400")
                } else {
                    ""
                }
                val preview = d.optString("previewUrl")
                val subtitle = listOf(artist, dur).filter { it.isNotEmpty() }.joinToString(" · ")
                out.add(
                    Station(
                        id = "yandex:$id",
                        title = title,
                        subtitle = subtitle,
                        streamUrl = preview,
                        artworkUrl = cover.ifEmpty { null },
                    )
                )
            } catch (e: Exception) {
                android.util.Log.e("EngineXYandex", "track parse failed: ${e.message}")
            }
        }
        android.util.Log.e("EngineXYandex", "search '$query': ${out.size} items")
        return out
    }

    fun resolveYandexAudio(trackId: String): String? {
        val token = prefs.getString("yandex_token", "") ?: ""
        if (token.isBlank()) return null
        return try {
            val conn = URL("https://music.yandex.ru/api/v2.1/handlers/track/$trackId/download-info")
                .openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36",
            )
            conn.setRequestProperty("Authorization", "OAuth $token")
            val xml = conn.inputStream.bufferedReader().use { it.readText() }
            val host = Regex("<host>([^<]+)</host>").find(xml)?.groupValues?.get(1) ?: return null
            val path = Regex("<path>([^<]+)</path>").find(xml)?.groupValues?.get(1) ?: return null
            val salt = "XGRv^mJoshchorhttp://music.yandex.ru"
            val sign = java.security.MessageDigest.getInstance("MD5")
                .digest((salt + path).toByteArray())
                .joinToString("") { "%02x".format(it) }
            "https://$host/get-music-content/$sign/$path"
        } catch (e: Exception) {
            android.util.Log.e("EngineXYandex", "download-info failed: ${e.message}")
            null
        }
    }

    fun searchApple(query: String): List<Station> {
        val enc = URLEncoder.encode(query, "UTF-8")
        val text = httpGetBrowser(
            "https://itunes.apple.com/search?term=$enc&entity=song&limit=30&country=RU"
        )
        val arr = JSONObject(text).optJSONArray("results") ?: JSONArray()
        val out = mutableListOf<Station>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val tid = o.optLong("trackId", 0)
            val title = o.optString("trackName")
            if (tid == 0L || title.isEmpty()) continue
            val artist = o.optString("artistName")
            val ms = o.optLong("trackTimeMillis", 0)
            val dur = if (ms > 0) {
                val sec = (ms / 1000).toInt()
                "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"
            } else {
                ""
            }
            val art = o.optString("artworkUrl100").replace("100x100bb.jpg", "400x400bb.jpg")
            out.add(
                Station(
                    id = "apple:$tid",
                    title = title,
                    subtitle = listOf(artist, dur).filter { it.isNotEmpty() }.joinToString(" · "),
                    streamUrl = o.optString("previewUrl"),
                    artworkUrl = art.ifEmpty { null },
                )
            )
        }
        android.util.Log.e("EngineXApple", "search '$query': ${out.size} items")
        return out
    }

    @Volatile
    private var scClientIdCache: String? = null

    fun soundcloudClientId(): String {
        scClientIdCache?.let { return it }
        prefs.getString("sc_client_id", "")?.takeIf { it.isNotBlank() }?.let {
            scClientIdCache = it
            return it
        }
        val home = httpGetBrowser("https://soundcloud.com/")
        val scripts = Regex("""<script[^>]+src="([^"]+\.js)"""").findAll(home)
            .map { it.groupValues[1] }.toList()
        val candidates = mutableListOf<String>()
        for (src in scripts) {
            try {
                val js = httpGetBrowser(src)
                if (!js.contains("set(\"client_id\"")) continue
                for (cand in Regex("""["']([0-9a-zA-Z]{32})["']""").findAll(js).map { it.groupValues[1] }) {
                    if (cand !in candidates) candidates.add(cand)
                }
            } catch (e: Exception) {
                android.util.Log.e("EngineXSC", "script fetch failed: ${e.message}")
            }
        }
        for (cand in candidates) {
            val ok = try {
                val conn = URL("https://api-v2.soundcloud.com/search/tracks?q=test&client_id=$cand&limit=1")
                    .openConnection() as HttpURLConnection
                conn.connectTimeout = 15_000
                conn.readTimeout = 15_000
                conn.setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36",
                )
                val code = conn.responseCode
                conn.disconnect()
                code == 200
            } catch (e: Exception) {
                false
            }
            if (ok) {
                scClientIdCache = cand
                prefs.edit().putString("sc_client_id", cand).apply()
                android.util.Log.e("EngineXSC", "client_id found")
                return cand
            }
        }
        android.util.Log.e("EngineXSC", "client_id not found (${candidates.size} candidates)")
        return ""
    }

    fun searchSoundCloud(query: String): List<Station> {
        var cid = soundcloudClientId()
        if (cid.isEmpty()) return emptyList()
        val enc = URLEncoder.encode(query, "UTF-8")
        fun fetchColl(clientId: String): JSONArray {
            val text = httpGetBrowser(
                "https://api-v2.soundcloud.com/search/tracks?q=$enc&client_id=$clientId&limit=30&offset=0"
            )
            return try {
                JSONObject(text).optJSONArray("collection") ?: JSONArray()
            } catch (e: Exception) {
                JSONArray()
            }
        }
        var coll = fetchColl(cid)
        if (coll.length() == 0) {
            // закэшированный client_id мог протухнуть: сбрасываем кеш и ищем заново один раз
            scClientIdCache = null
            prefs.edit().remove("sc_client_id").apply()
            val fresh = soundcloudClientId()
            if (fresh.isNotEmpty() && fresh != cid) coll = fetchColl(fresh)
        }
        val out = mutableListOf<Station>()
        for (i in 0 until coll.length()) {
            val t = coll.optJSONObject(i) ?: continue
            val tid = t.optLong("id", 0)
            val title = t.optString("title")
            if (tid == 0L || title.isEmpty()) continue
            val user = t.optJSONObject("user")?.optString("username").orEmpty()
            val durMs = t.optLong("duration", 0)
            val dur = if (durMs > 0) {
                val sec = (durMs / 1000).toInt()
                "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"
            } else {
                ""
            }
            var progUrl = ""
            var hlsUrl = ""
            val transc = t.optJSONObject("media")?.optJSONArray("transcodings")
            if (transc != null) {
                for (j in 0 until transc.length()) {
                    val tr = transc.optJSONObject(j) ?: continue
                    val proto = tr.optJSONObject("format")?.optString("protocol").orEmpty()
                    val u = tr.optString("url")
                    if (u.isEmpty()) continue
                    if (proto == "progressive" && progUrl.isEmpty()) progUrl = u
                    else if (proto == "hls" && hlsUrl.isEmpty()) hlsUrl = u
                }
            }
            val chosenUrl = progUrl.ifEmpty { hlsUrl }
            if (chosenUrl.isEmpty()) continue
            val stream = try {
                val withCid = if (chosenUrl.contains("?")) {
                    "$chosenUrl&client_id=$cid"
                } else {
                    "$chosenUrl?client_id=$cid"
                }
                JSONObject(httpGetBrowser(withCid)).optString("url")
            } catch (e: Exception) {
                android.util.Log.e("EngineXSC", "stream resolve failed track=$tid: ${e.message}")
                ""
            }
            if (stream.isEmpty()) continue
            val artRaw = t.optString("artwork_url")
            val art = artRaw.replace("large.jpg", "t500x500.jpg")
            out.add(
                Station(
                    id = "soundcloud:$tid",
                    title = title,
                    subtitle = listOf(user, dur).filter { it.isNotEmpty() }.joinToString(" · "),
                    streamUrl = stream,
                    artworkUrl = art.ifEmpty { null },
                )
            )
        }
        android.util.Log.e("EngineXSC", "search '$query': ${out.size} items")
        return out
    }

    fun audiusHost(): String {
        val cached = prefs.getString("audius_host", "") ?: ""
        if (cached.isNotEmpty()) return cached
        return try {
            val text = httpGetBrowser("https://api.audius.co")
            val arr = JSONObject(text).optJSONArray("data") ?: JSONArray()
            val host = if (arr.length() > 0) arr.optString(0).trimEnd('/') else ""
            if (host.isNotEmpty()) prefs.edit().putString("audius_host", host).apply()
            host
        } catch (e: Exception) {
            android.util.Log.e("EngineXAudius", "discovery failed: ${e.message}")
            ""
        }
    }

    fun searchAudius(query: String): List<Station> {
        val host = audiusHost()
        if (host.isEmpty()) return emptyList()
        val enc = URLEncoder.encode(query, "UTF-8")
        val text = httpGetBrowser("$host/v1/tracks/search?query=$enc&app_name=EngineXRadio&limit=30")
        val arr = JSONObject(text).optJSONArray("data") ?: JSONArray()
        val out = mutableListOf<Station>()
        for (i in 0 until arr.length()) {
            val t = arr.optJSONObject(i) ?: continue
            val id = t.optString("id")
            val title = t.optString("title")
            if (id.isEmpty() || title.isEmpty()) continue
            if (t.has("is_streamable") && !t.optBoolean("is_streamable", true)) continue
            val user = t.optJSONObject("user")?.optString("name").orEmpty()
            val sec = t.optInt("duration", 0)
            val dur = if (sec > 0) "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}" else ""
            val art = t.optJSONObject("artwork")?.optString("150x150").orEmpty()
            out.add(
                Station(
                    id = "audius:$id",
                    title = title,
                    subtitle = listOf(user, dur).filter { it.isNotEmpty() }.joinToString(" · "),
                    streamUrl = "$host/v1/tracks/$id/stream?app_name=EngineXRadio",
                    artworkUrl = art.ifEmpty { null },
                )
            )
        }
        android.util.Log.e("EngineXAudius", "search '$query': ${out.size} items")
        return out
    }

    fun searchArchive(query: String): List<Station> {
        val safe = query.replace("(", " ").replace(")", " ").replace("\"", "").trim()
        if (safe.isEmpty()) return emptyList()
        val enc = URLEncoder.encode("title:($safe) AND mediatype:(audio)", "UTF-8")
        val text = httpGetBrowser(
            "https://archive.org/advancedsearch.php?q=$enc" +
                "&fl%5B%5D=identifier&fl%5B%5D=title&fl%5B%5D=creator" +
                "&sort%5B%5D=downloads+desc&rows=25&output=json"
        )
        val docs = (JSONObject(text).optJSONObject("response")?.optJSONArray("docs")) ?: JSONArray()
        val items = mutableListOf<Triple<String, String, String>>()
        for (i in 0 until docs.length()) {
            val d = docs.optJSONObject(i) ?: continue
            val ident = d.optString("identifier")
            val title = d.optString("title")
            if (ident.isEmpty() || title.isEmpty()) continue
            items.add(Triple(ident, title, d.optString("creator")))
        }
        val out = java.util.Collections.synchronizedList(mutableListOf<Station>())
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        try {
            val futures = items.map { (ident, title, creator) ->
                pool.submit<Station?> {
                    try {
                        val meta = JSONObject(httpGetBrowser("https://archive.org/metadata/$ident"))
                        val files = meta.optJSONArray("files") ?: JSONArray()
                        var best: Pair<String, Int>? = null
                        for (j in 0 until files.length()) {
                            val f = files.optJSONObject(j) ?: continue
                            val name = f.optString("name")
                            val lower = name.lowercase()
                            val score = when {
                                lower.endsWith(".mp3") && "128" in lower -> 0
                                lower.endsWith(".mp3") -> 1
                                lower.endsWith(".ogg") || lower.endsWith(".oga") -> 2
                                lower.endsWith(".m4a") -> 3
                                lower.endsWith(".flac") -> 4
                                else -> continue
                            }
                            if (best == null || score < best!!.second) best = name to score
                        }
                        val fname = best?.first ?: return@submit null
                        val encName = fname.split("/").joinToString("/") {
                            URLEncoder.encode(it, "UTF-8").replace("+", "%20")
                        }
                        Station(
                            id = "archive:$ident",
                            title = title,
                            subtitle = creator,
                            streamUrl = "https://archive.org/download/$ident/$encName",
                            artworkUrl = "https://archive.org/services/img/$ident",
                        )
                    } catch (e: Exception) {
                        android.util.Log.e("EngineXArchive", "metadata failed $ident: ${e.message}")
                        null
                    }
                }
            }
            for ((idx, f) in futures.withIndex()) {
                val st = try {
                    f.get(30, java.util.concurrent.TimeUnit.SECONDS)
                } catch (e: Exception) {
                    null
                }
                if (st != null) out.add(st)
                if (out.size >= 20) break
            }
        } finally {
            pool.shutdown()
        }
        android.util.Log.e("EngineXArchive", "search '$query': ${out.size} items")
        return out
    }

    private const val JAMENDO_CLIENT_ID = "22806f8e"

    fun searchJamendo(query: String): List<Station> {
        val enc = URLEncoder.encode(query, "UTF-8")
        val text = httpGet(
            "https://api.jamendo.com/v3.0/tracks/?client_id=$JAMENDO_CLIENT_ID" +
                "&format=json&search=$enc&limit=30&order=relevance"
        )
        val arr = JSONObject(text).optJSONArray("results") ?: JSONArray()
        val out = mutableListOf<Station>()
        for (i in 0 until arr.length()) {
            val t = arr.optJSONObject(i) ?: continue
            val tid = t.optLong("id", 0)
            val title = t.optString("name")
            val audio = t.optString("audio")
            if (tid == 0L || title.isEmpty() || audio.isEmpty()) continue
            val artist = t.optString("artist_name")
            val durSec = t.optInt("duration", 0)
            val dur = if (durSec > 0) {
                "${durSec / 60}:${(durSec % 60).toString().padStart(2, '0')}"
            } else {
                ""
            }
            val licRaw = t.optString("license_ccurl")
            val lic = licRaw.substringAfter("/licenses/", "").substringBefore("/").uppercase()
            val licLabel = if (lic.isNotEmpty()) "CC $lic" else ""
            out.add(
                Station(
                    id = "jamendo:$tid",
                    title = title,
                    subtitle = listOf(artist, dur, licLabel).filter { it.isNotEmpty() }.joinToString(" · "),
                    streamUrl = audio,
                    artworkUrl = t.optString("image").ifEmpty { null },
                )
            )
        }
        android.util.Log.e("EngineXJamendo", "search '$query': ${out.size} items")
        return out
    }

    fun searchYouTube(query: String): List<Station> {
        val viaInnertube = try {
            searchInnertube(query)
        } catch (e: Exception) {
            android.util.Log.e("EngineXYT", "innertube search failed: ${e.message}")
            emptyList()
        }
        if (viaInnertube.isNotEmpty()) {
            synchronized(ytSearchCacheLock) {
                val cache = ytSearchCache.toMutableMap()
                viaInnertube.forEach { cache[it.id] = it }
                ytSearchCache = cache
            }
            return viaInnertube
        }
        val viaNewPipe = try {
            YoutubeResolver.search(query)
        } catch (e: Exception) {
            android.util.Log.e("EngineXYT", "newpipe search failed", e)
            emptyList()
        }
        if (viaNewPipe.isNotEmpty()) {
            synchronized(ytSearchCacheLock) {
                val cache = ytSearchCache.toMutableMap()
                viaNewPipe.forEach { cache[it.id] = it }
                ytSearchCache = cache
            }
            return viaNewPipe
        }
        val q = URLEncoder.encode(query, "UTF-8")
        val text = invidiousGetText("search", "q=$q&type=video")
        val arr = if (text == null) {
            JSONArray()
        } else {
            try {
                JSONArray(text)
            } catch (e: Exception) {
                JSONObject(text).optJSONArray("results") ?: JSONArray()
            }
        }
        val out = mutableListOf<Station>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val vid = o.optString("videoId")
            val title = o.optString("title").trim()
            if (vid.isEmpty() || title.isEmpty()) continue
            var thumb: String? = null
            val thumbs = o.optJSONArray("videoThumbnails")
            if (thumbs != null && thumbs.length() > 0) {
                thumb = thumbs.optJSONObject(thumbs.length() - 1)?.optString("url")
            }
            out.add(
                Station(
                    id = "yt:$vid",
                    title = title,
                    subtitle = o.optString("author"),
                    streamUrl = "",
                    artworkUrl = thumb,
                )
            )
        }
        if (out.isEmpty()) {
            val viaRutube = try {
                searchRutube(query)
            } catch (e: Exception) {
                android.util.Log.e("EngineXRu", "rutube fallback failed: ${e.message}")
                emptyList()
            }
            if (viaRutube.isNotEmpty()) {
                synchronized(ytSearchCacheLock) {
                    val cache = ytSearchCache.toMutableMap()
                    viaRutube.forEach { cache[it.id] = it }
                    ytSearchCache = cache
                }
                return viaRutube
            }
        }
        synchronized(ytSearchCacheLock) {
            val cache = ytSearchCache.toMutableMap()
            out.forEach { cache[it.id] = it }
            ytSearchCache = cache
        }
        return out
    }

    /** Прямой аудио-URL ролика с живого инстанса (adaptiveFormats, только аудио). */
    /** Поиск на Rutube: публичный JSON API (без yt-dlp и посредников). */
    fun searchRutube(query: String): List<Station> {
        val q = URLEncoder.encode(query, "UTF-8")
        val text = httpGet("https://rutube.ru/api/search/video/?query=$q&page=1&per_page=20")
        val results = JSONObject(text).optJSONArray("results") ?: JSONArray()
        val out = mutableListOf<Station>()
        for (i in 0 until results.length()) {
            val o = results.optJSONObject(i) ?: continue
            val vid = o.optString("id")
            val title = o.optString("title").trim()
            if (vid.isEmpty() || title.isEmpty()) continue
            if (o.optBoolean("is_hidden")) continue
            val author = o.optJSONObject("author")?.optString("name").orEmpty()
            val thumb = o.optString("thumbnail_url").ifEmpty { null }
            out.add(
                Station(
                    id = "rutube:$vid",
                    title = title,
                    subtitle = author,
                    streamUrl = "",
                    artworkUrl = thumb,
                )
            )
        }
        android.util.Log.e("EngineXRu", "rutube search '$query': ${out.size} items")
        return out
    }

    fun parseInvidiousVideos(arr: JSONArray, limit: Int = 30): List<Station> {
        val out = mutableListOf<Station>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val vid = o.optString("videoId")
            val title = o.optString("title").trim()
            if (vid.isEmpty() || title.isEmpty()) continue
            var thumb: String? = null
            val thumbs = o.optJSONArray("videoThumbnails")
            if (thumbs != null && thumbs.length() > 0) {
                thumb = thumbs.optJSONObject(thumbs.length() - 1)?.optString("url")
            }
            out.add(
                Station(
                    id = "yt:$vid",
                    title = title,
                    subtitle = o.optString("author"),
                    streamUrl = "",
                    artworkUrl = thumb,
                )
            )
            if (out.size >= limit) break
        }
        synchronized(ytSearchCacheLock) {
            val cache = ytSearchCache.toMutableMap()
            out.forEach { cache[it.id] = it }
            ytSearchCache = cache
        }
        return out
    }

    /** Импорт плейлиста YouTube по ID (Invidious /playlists/<id>). */
    fun importPlaylistStations(playlistId: String): List<Station> {
        if (playlistId.isBlank()) return emptyList()
        val text = invidiousGetText("playlists/$playlistId") ?: return emptyList()
        val videos = try {
            JSONObject(text).optJSONArray("videos")
        } catch (e: Exception) {
            null
        } ?: JSONArray()
        return parseInvidiousVideos(videos, 100)
    }

    /** Видео канала по ID канала (Invidious /channels/<id>/videos). */
    fun channelStationsById(channelId: String, limit: Int = 30): List<Station> {
        if (channelId.isBlank()) return emptyList()
        val text = invidiousGetText("channels/$channelId/videos") ?: return emptyList()
        val arr = try {
            JSONArray(text)
        } catch (e: Exception) {
            try {
                JSONObject(text).optJSONArray("videos")
            } catch (e2: Exception) {
                null
            }
        } ?: JSONArray()
        return parseInvidiousVideos(arr, limit)
    }

    /** ID канала по имени автора (поиск по каналам, точное имя прежде первого). */
    fun channelIdByName(name: String): String {
        val q = URLEncoder.encode(name, "UTF-8")
        val text = invidiousGetText("search", "q=$q&type=channel") ?: return ""
        val arr = try {
            JSONArray(text)
        } catch (e: Exception) {
            JSONArray()
        }
        var fallback = ""
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val cid = o.optString("authorId")
            if (cid.isBlank()) continue
            if (fallback.isEmpty()) fallback = cid
            if (o.optString("author").equals(name, ignoreCase = true)) return cid
        }
        return fallback
    }

    /** Видео автора Rutube: поиск по имени с фильтром по точному автору. */
    fun rutubeAuthorStations(name: String, limit: Int = 30): List<Station> {
        val found = searchRutube(name)
        val exact = found.filter { it.subtitle.equals(name, ignoreCase = true) }
        return (exact.ifEmpty { found }).take(limit)
    }

    /** Свежие треки подписок на авторов (вперемешку, до 8 от каждого). */
    fun authorSubscriptionStations(subs: List<AuthorSub>): List<Station> {
        val per = mutableListOf<List<Station>>()
        for (sub in subs) {
            val tracks = try {
                if (sub.source == "rutube") {
                    rutubeAuthorStations(sub.name, 8)
                } else {
                    val cid = sub.id.ifBlank { channelIdByName(sub.name) }
                    if (cid.isBlank()) emptyList() else channelStationsById(cid, 8)
                }
            } catch (e: Exception) {
                android.util.Log.e("EngineXSubs", "sub ${sub.name} failed: ${e.message}")
                emptyList()
            }
            if (tracks.isNotEmpty()) per.add(tracks)
        }
        return AuthorSubscriptions.interleave(per)
    }

    /** Прямой HLS-поток Rutube: api/play/options -> video_balancer (m3u8). */
    fun resolveRutubeAudio(videoId: String): String? {
        val text = httpGet("https://rutube.ru/api/play/options/$videoId/?format=json&no_404=true")
        val root = JSONObject(text)
        val vb = root.optJSONObject("video_balancer")
        if (vb == null) {
            val detail = root.optJSONObject("detail")?.optString("name")
            android.util.Log.w("EngineXRu", "rutube $videoId: no video_balancer detail=$detail")
            return null
        }
        for (key in listOf("m3u8", "default")) {
            val v = vb.optString(key)
            if (v.isNotEmpty()) return v
        }
        val keys = vb.keys()
        while (keys.hasNext()) {
            val v = vb.optString(keys.next())
            if (v.contains(".m3u8")) return v
        }
        return null
    }

    fun resolveRemoteAudio(id: String): String? =
        if (id.startsWith("rutube:")) {
            resolveRutubeAudio(id.removePrefix("rutube:"))
        } else if (id.startsWith("yandex:")) {
            resolveYandexAudio(id.removePrefix("yandex:"))
        } else if (id.startsWith("soundcloud:")) {
            resolveSoundCloudId(id.removePrefix("soundcloud:"))
        } else if (id.startsWith("radio:")) {
            // избранное с пустым url (синк с десктопа / старые записи): ищем станцию в загруженном списке радио
            radioStationsNow().firstOrNull { it.id == id }?.streamUrl?.takeIf { it.isNotEmpty() }
        } else {
            resolveYouTubeAudio(id.removePrefix("yt:"))
        }

    /** Прямой поток трека SoundCloud по id (как резолв внутри searchSoundCloud). */
    fun resolveSoundCloudId(trackId: String): String? {
        val cid = soundcloudClientId()
        if (cid.isEmpty() || trackId.isBlank()) return null
        return try {
            val text = httpGetBrowser("https://api-v2.soundcloud.com/tracks/$trackId?client_id=$cid")
            val transc = JSONObject(text).optJSONObject("media")?.optJSONArray("transcodings")
                ?: return null
            var chosen = ""
            var fallback = ""
            for (j in 0 until transc.length()) {
                val tr = transc.optJSONObject(j) ?: continue
                val proto = tr.optJSONObject("format")?.optString("protocol").orEmpty()
                val u = tr.optString("url")
                if (u.isEmpty()) continue
                if (fallback.isEmpty()) fallback = u
                if (proto == "progressive") { chosen = u; break }
            }
            val withCid = (chosen.ifEmpty { fallback }).let { base ->
                if (base.contains("?")) "$base&client_id=$cid" else "$base?client_id=$cid"
            }
            if (withCid.isEmpty()) null
            else JSONObject(httpGetBrowser(withCid)).optString("url").takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            android.util.Log.w("EngineXSC", "resolveSoundCloudId $trackId failed: ${e.message}")
            null
        }
    }

    private val resolvedAudioCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    // TTL кэшей резолва: подписанные URL привязаны к IP/времени, вечный кэш = внезапные 403.
    private val ytCacheTtlMs = 5 * 60_000L
    private val resolvedAudioAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val resolvedVideoAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val resolvedTracksAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun ytCacheFresh(at: java.util.concurrent.ConcurrentHashMap<String, Long>, id: String): Boolean {
        val t = at[id] ?: return false
        return System.currentTimeMillis() - t < ytCacheTtlMs
    }

    fun resolveYouTubeAudio(videoId: String): String? {
        if (ytCacheFresh(resolvedAudioAt, videoId)) resolvedAudioCache[videoId]?.let { return it }
        val np = java.util.concurrent.atomic.AtomicReference<String?>()
        val inv = java.util.concurrent.atomic.AtomicReference<String?>()
        val latch = java.util.concurrent.CountDownLatch(2)
        Thread {
            try {
                val u = YoutubeResolver.resolveAudio(videoId)
                if (u != null) np.set(u)
            } catch (e: Exception) {
                android.util.Log.e("EngineXYT", "newpipe resolve failed", e)
            } finally {
                latch.countDown()
            }
        }.start()
        Thread {
            try {
                val u = resolveInvidiousAudio(videoId)
                if (u != null) inv.set(u)
            } catch (e: Exception) {
                android.util.Log.e("EngineXYT", "invidious resolve failed", e)
            } finally {
                latch.countDown()
            }
        }.start()
        // Не ждём обе ветки: достаточно первой успешной. Поздний успех
        // ветки всё равно попадёт в кэш (см. потоки выше) и не потеряется.
        val deadline = System.currentTimeMillis() + 25_000L
        while (np.get() == null && inv.get() == null &&
            System.currentTimeMillis() < deadline
        ) {
            try {
                Thread.sleep(100)
            } catch (e: InterruptedException) {
                android.util.Log.e("EngineXYT", "resolve race interrupted")
                break
            }
        }
        // проксированный через Invidious URL надёжнее прямого googlevideo:
        // в этой сети пряые CDN-адреса отдают 403
        val url = inv.get() ?: np.get()
        // Кэшируем только выбранный URL (Invidious предпочтительнее прямого googlevideo):
        // запись из обоих потоков отравляла кэш прямым URL, который потом давал 403.
        if (url != null) {
            resolvedAudioCache[videoId] = url
            resolvedAudioAt[videoId] = System.currentTimeMillis()
        }
        val host = url?.let { android.net.Uri.parse(it).host } ?: "-"
        android.util.Log.e(
            "EngineXYT",
            "resolve $videoId -> ${if (url != null) "OK" else "FAIL"} host=$host",
        )
        return url
    }

    /** Превью YouTube через Invidious-инстанс: i.ytimg.com в этой сети недоступен. */
    fun ytThumbUrl(videoId: String): String? {
        val host = invidiousGood ?: invidiousLastHostTl.get() ?: return null
        val h = android.net.Uri.parse(host).host ?: return null
        return "https://$h/vi/$videoId/mqdefault.jpg"
    }

    /** Обложка/постер станции с учётом сети. */
    fun posterUrl(st: Station): String? {
        val raw = if (st.id.startsWith("yt:")) {
            ytThumbUrl(st.id.removePrefix("yt:")) ?: st.artworkUrl
        } else {
            st.artworkUrl
        }
        return artUrl(raw)
    }

    /** Сотовые данные без Wi-Fi/Ethernet: экономим трафик на обложках. */
    fun isMobileData(): Boolean {
        if (!::appContext.isInitialized) return false
        return try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE)
                as? android.net.ConnectivityManager ?: return false
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) &&
                !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
        } catch (_: Exception) {
            false
        }
    }

    fun artUrl(url: String?): String? {
        if (url.isNullOrBlank()) return url
        return try {
            smallArtworkUrl(url, isMobileData())
        } catch (_: Exception) {
            url
        }
    }

    private fun resolveInvidiousAudio(videoId: String): String? {
        val text = invidiousGetText("videos/$videoId", "local=true") ?: return null
        val data = JSONObject(text)
        val formats = data.optJSONArray("adaptiveFormats")
        val hls = data.optString("hlsUrl")
        android.util.Log.e(
            "EngineXInv",
            "audio json len=${text.length} formats=${formats?.length() ?: -1} hls=${hls.isNotEmpty()} " +
                "err=${data.optString("error")}",
        )
        if (formats == null) return hls.ifEmpty { null }
        var bestUrl: String? = null
        var bestBitrate = -1
        for (i in 0 until formats.length()) {
            val f = formats.optJSONObject(i) ?: continue
            // разные версии Invidious: старые отдают mimeType, новые - type
            val mime = f.optString("mimeType").ifEmpty { f.optString("type") }
            if (!mime.startsWith("audio/")) continue
            val bitrate = f.optInt("bitrate", 0)
            val url = f.optString("url")
            android.util.Log.e("EngineXInv", "  fmt i=$i mime=${mime.take(30)} br=$bitrate url=${url.length}")
            if (url.isNotEmpty() && bitrate > bestBitrate) {
                bestBitrate = bitrate
                bestUrl = url
            }
        }
        android.util.Log.e("EngineXInv", "audio best=${bestUrl != null} br=$bestBitrate")
        return bestUrl ?: hls.ifEmpty { null }
    }

    private val resolvedVideoCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** «Live-станция»: похожие видео для seed-ролика (бесконечная очередь). */
    fun youtubeRadio(seedVideoId: String): List<Station> {
        val text = invidiousGetText("videos/$seedVideoId", "local=true") ?: return emptyList()
        val data = JSONObject(text)
        val arr = data.optJSONArray("recommendedVideos") ?: return emptyList()
        val out = mutableListOf<Station>()
        val seen = mutableSetOf<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val vid = o.optString("videoId")
            val title = o.optString("title").trim()
            if (vid.isEmpty() || title.isEmpty() || !seen.add(vid)) continue
            val author = o.optString("author").trim()
            val thumb = o.optJSONArray("videoThumbnails")
                ?.optJSONObject(0)
                ?.optString("url")
                .orEmpty()
            out.add(
                Station(
                    id = "yt:$vid",
                    title = title,
                    subtitle = author,
                    streamUrl = "",
                    artworkUrl = thumb.takeIf { it.isNotEmpty() },
                )
            )
        }
        val filtered = filterBlockedArtists(out)
        android.util.Log.e("EngineXYT", "radio for $seedVideoId: ${filtered.size} items (blocked filtered)")
        return filtered
    }

    fun resolveYouTubeVideo(videoId: String): String? {
        if (ytCacheFresh(resolvedVideoAt, videoId)) resolvedVideoCache[videoId]?.let { return it }
        // Инстансы Invidious массово дохнут/блокируют выходы VPN — прямой NewPipe фолбэк.
        val url = resolveInvidiousVideo(videoId)
            ?: try { YoutubeResolver.resolveVideoTracks(videoId).first } catch (e: Exception) {
                android.util.Log.e("EngineXYT", "newpipe video fallback failed: ${e.message}")
                null
            }
        if (url != null) {
            resolvedVideoCache[videoId] = url
            resolvedVideoAt[videoId] = System.currentTimeMillis()
        }
        val host = url?.let { android.net.Uri.parse(it).host } ?: "-"
        android.util.Log.e("EngineXYT", "video resolve $videoId -> ${if (url != null) "OK host=$host" else "FAIL"}")
        return url
    }

    private fun resolveInvidiousVideo(videoId: String): String? {
        val text = invidiousGetText("videos/$videoId", "local=true") ?: return null
        val data = JSONObject(text)
        val formats = data.optJSONArray("formats") ?: JSONArray()
        var bestUrl: String? = null
        var bestHeight = -1
        var fallbackUrl: String? = null
        var fallbackHeight = Int.MAX_VALUE
        for (i in 0 until formats.length()) {
            val f = formats.optJSONObject(i) ?: continue
            // разные версии Invidious: старые отдают mimeType, новые - type
            val mime = f.optString("mimeType").ifEmpty { f.optString("type") }
            val mimeFull = mime + " " + f.optString("codecs")
            if (!mimeFull.startsWith("video/mp4")) continue
            // muxed: в одной строке кодеки видео (avc) и аудио (mp4a)
            if (!(mimeFull.contains("avc") && mimeFull.contains("mp4a"))) continue
            val url = f.optString("url")
            if (url.isEmpty()) continue
            val h = f.optInt("height", 0)
            if (h in 1..1080 && h > bestHeight) { bestHeight = h; bestUrl = url }
            if (h > 1080 && h < fallbackHeight) { fallbackHeight = h; fallbackUrl = url }
        }
        return bestUrl ?: fallbackUrl ?: data.optString("hlsUrl").ifEmpty { null }
    }

    private val resolvedVideoTracksCache =
        java.util.concurrent.ConcurrentHashMap<String, Triple<String, String?, String?>>()

    fun localizeInvidiousUrl(url: String, instanceHost: String): String {
        try {
            val uri = android.net.Uri.parse(url)
            val ihost = android.net.Uri.parse(instanceHost).host ?: return url
            val host = uri.host ?: return url
            if (host == ihost) return url
            val parts = ihost.split(".")
            val domain = if (parts.size >= 2) parts.takeLast(2).joinToString(".") else ihost
            if (host == domain || host.endsWith(".$domain")) {
                return uri.buildUpon().authority(ihost).build().toString()
            }
        } catch (e: Exception) {
            // вернуть как есть
        }
        return url
    }

    /** Сброс кэшей YouTube resolve по треку: свежий resolve даст новые URL. */
    fun invalidateYouTubeTracks(videoId: String) {
        resolvedVideoTracksCache.remove(videoId)
        resolvedVideoCache.remove(videoId)
        resolvedAudioCache.remove(videoId)
        resolvedTracksAt.remove(videoId)
        resolvedVideoAt.remove(videoId)
        resolvedAudioAt.remove(videoId)
    }

    /** Пометка хоста Invidious как плохого (403 на медиа): следующий resolve выберет другой.
     *  Принимает домен или полный базовый URL; ключи failedAt/good/prefs — полные URL. */
    fun markInvidiousHostFailed(host: String?) {
        if (host.isNullOrEmpty()) return
        val key = if (host.contains("://")) host.trimEnd('/') else "https://${host.trimEnd('/')}"
        invidiousFailedAt[key] = System.currentTimeMillis()
        if (invidiousGood == key) {
            invidiousGood = null
            // иначе invidiousHosts() перечитает плохой хост из prefs первым
            if (prefs.getString("inv_host", null) == key) {
                prefs.edit().remove("inv_host").apply()
            }
        }
        android.util.Log.e("EngineXInv", "host marked failed (403): $key")
    }

    /** (одиночный URL или только-видео, аудио для мерджа или null, хост инстанса) */
    fun resolveYouTubeVideoTracks(videoId: String): Triple<String?, String?, String?> {
        if (ytCacheFresh(resolvedTracksAt, videoId)) resolvedVideoTracksCache[videoId]?.let { return it }
        var pair = resolveInvidiousVideoTracks(videoId)
        if (pair.first == null) {
            // Все инстансы недоступны с текущего выхода — дорожки напрямую через NewPipe.
            pair = try {
                YoutubeResolver.resolveVideoTracks(videoId)
            } catch (e: Exception) {
                android.util.Log.e("EngineXYT", "newpipe tracks fallback failed: ${e.message}")
                pair
            }
        }
        if (pair.first != null) {
            resolvedVideoTracksCache[videoId] = Triple(pair.first!!, pair.second, pair.third)
            resolvedTracksAt[videoId] = System.currentTimeMillis()
        }
        android.util.Log.e(
            "EngineXYT",
            "video tracks $videoId -> ${pair.first != null} merged=${pair.second != null}",
        )
        return pair
    }

    private fun resolveInvidiousVideoTracks(videoId: String): Triple<String?, String?, String?> {
        val text = invidiousGetText("videos/$videoId", "local=true") ?: return Triple(null, null, null)
        val host = invidiousLastHostTl.get().orEmpty()
        val data = JSONObject(text)
        val formats = data.optJSONArray("formats") ?: JSONArray()
        var muxUrl: String? = null
        var muxH = -1
        var muxHiUrl: String? = null
        var muxHiH = Int.MAX_VALUE
        for (i in 0 until formats.length()) {
            val f = formats.optJSONObject(i) ?: continue
            if (!f.optString("mimeType").startsWith("video/mp4")) continue
            val url = f.optString("url")
            if (url.isEmpty()) continue
            val h = f.optInt("height", 0)
            if (h in 1..720 && h > muxH) { muxH = h; muxUrl = url }
            if (h > 720 && h < muxHiH) { muxHiH = h; muxHiUrl = url }
        }
        android.util.Log.e("EngineXYT", "formats=${formats.length()} muxH=$muxH")
        val adaptive = data.optJSONArray("adaptiveFormats") ?: JSONArray()
        var vUrl: String? = null
        var vH = -1
        var aUrl: String? = null
        var aBitrate = -1
        for (i in 0 until minOf(3, adaptive.length())) {
            android.util.Log.e("EngineXYT", "adaptive[$i]=${adaptive.optJSONObject(i)?.toString()?.take(340)}")
        }
        for (i in 0 until adaptive.length()) {
            val f = adaptive.optJSONObject(i) ?: continue
            val mime = f.optString("mimeType").ifEmpty { f.optString("type") }
            val url = f.optString("url")
            if (url.isEmpty()) continue
            if (mime.startsWith("video")) {
                var h = f.optInt("height", 0)
                if (h <= 0) h = f.optString("qualityLabel").filter { it.isDigit() }.toIntOrNull() ?: 0
                if (h in 1..1080 && h > vH) { vH = h; vUrl = url }
            } else if (mime.startsWith("audio")) {
                val br = f.optInt("bitrate", 0)
                if (br > aBitrate || aUrl == null) { aBitrate = br; aUrl = url }
            }
        }
        android.util.Log.e("EngineXYT", "adaptive=${adaptive.length()} vH=$vH aBitrate=$aBitrate")
        // Адаптивная пара выше muxed (напр. 1080p+opus против 720p muxed) — берём её:
        // это и есть прирост качества; иначе muxed остаётся надёжным фолбэком.
        if (vUrl != null && aUrl != null && vH > muxH) return Triple(vUrl, aUrl, host)
        muxUrl?.let { return Triple(it, null, host) }
        muxHiUrl?.let { return Triple(it, null, host) }
        if (vUrl != null && aUrl != null) return Triple(vUrl, aUrl, host)
        vUrl?.let { return Triple(it, null, host) }
        return Triple(data.optString("hlsUrl").ifEmpty { null }, null, host)
    }

    // ---------------- Журнал событий и «Моя волна» ----------------

    data class WaveEvent(
        val id: String,
        val title: String,
        val artist: String,
        val act: String,
        val sec: Int,
        val via: String,
        val ts: Long,
    )

    fun artistOf(st: Station): String {
        if (st.id.startsWith("local:")) {
            val a = songArtist(st)
            if (a.isNotBlank()) return a
        }
        return st.subtitle.substringBefore("·").trim()
    }

    fun recordEvent(st: Station, act: String, sec: Int, via: String) {
        try {
            val arr = JSONArray(prefs.getString("events_json", "[]"))
            arr.put(
                JSONObject()
                    .put("id", st.id)
                    .put("title", st.title)
                    .put("artist", artistOf(st))
                    .put("act", act)
                    .put("sec", sec)
                    .put("via", via)
                    .put("ts", System.currentTimeMillis())
            )
            while (arr.length() > 2000) arr.remove(0)
            prefs.edit().putString("events_json", arr.toString()).apply()
        } catch (e: Exception) {
            android.util.Log.e("EngineXWave", "record failed: ${e.message}")
        }
    }

    fun events(): List<WaveEvent> {
        val out = mutableListOf<WaveEvent>()
        try {
            val arr = JSONArray(prefs.getString("events_json", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(
                    WaveEvent(
                        o.optString("id"),
                        o.optString("title"),
                        o.optString("artist"),
                        o.optString("act"),
                        o.optInt("sec"),
                        o.optString("via"),
                        o.optLong("ts"),
                    )
                )
            }
        } catch (e: Exception) {
            android.util.Log.e("EngineXWave", "events parse failed: ${e.message}")
        }
        return out
    }

    /**
     * Replay: топ треков за период по локальным событиям (сумма секунд прослушивания).
     * Подзаголовок — время прослушивания; тап по элементу играет его как обычно.
     */
    fun replayStations(days: Int = 30, limit: Int = 20): List<Station> {
        val since = System.currentTimeMillis() - days.toLong() * 24 * 60 * 60 * 1000
        val byId = LinkedHashMap<String, MutableList<WaveEvent>>()
        for (e in events()) {
            if (e.ts < since || e.id.isEmpty()) continue
            byId.getOrPut(e.id) { mutableListOf() }.add(e)
        }
        return byId.entries
            .sortedByDescending { en -> en.value.sumOf { it.sec } }
            .take(limit)
            .map { (id, evs) ->
                val first = evs.first()
                val totalSec = evs.sumOf { it.sec }
                val mins = totalSec / 60
                val timeLabel = if (mins >= 60) "${mins / 60} ч ${mins % 60} мин" else "$mins мин"
                stationById(id)
                    ?: Station(
                        id,
                        first.title.ifBlank { id },
                        listOf(first.artist, timeLabel, "${evs.size} раз").filter { it.isNotBlank() }.joinToString(" · "),
                        "",
                        null,
                    )
            }
    }

    fun tasteArtists(limit: Int = 4): List<String> {
        val scores = mutableMapOf<String, Double>()
        val now = System.currentTimeMillis()
        for (ev in events()) {
            if (ev.artist.isBlank()) continue
            val ageDays = (now - ev.ts) / 86400000.0
            val decay = Math.pow(0.5, ageDays / 30.0)
            val w = when (ev.act) {
                "like" -> 3.0
                "complete" -> 2.0
                "play" -> 0.5
                "skip" -> if (ev.sec < 30) -1.0 else 0.0
                "dislike" -> -4.0
                else -> 0.0
            }
            if (w != 0.0) scores[ev.artist] = (scores[ev.artist] ?: 0.0) + w * decay
        }
        return scores.entries.sortedByDescending { it.value }.take(limit).map { it.key }
    }

    val youtubePicks: List<Pair<String, String>> = listOf(
        "Сейчас в эфире" to "live music radio stream",
        "Музыка" to "музыка хиты 2026",
        "Подкасты" to "подкаст",
        "Видеоигры" to "video game music soundtrack",
        "Джемы" to "lofi jam session",
        "Анимация" to "animation music video",
        "Туризм" to "путешествия видео",
        "Экшен и приключения" to "adventure action trailer",
    )

    fun waveQueue(maxTotal: Int = 25): List<Station> {
        var seeds = tasteArtists(4)
        if (seeds.isEmpty()) {
            seeds = favorites()
                .map { artistOf(Station(it.id, it.title, it.subtitle, "", it.artwork)) }
                .filter { it.isNotBlank() }
                .distinct()
                .take(4)
        }
        val queries = (seeds + listOf("музыка хиты", "lofi beats")).distinct().take(4)
        val seen = mutableSetOf<String>()
        val buckets = queries.map { q ->
            try {
                searchYouTube(q).filter { seen.add(it.id) }.take(8)
            } catch (e: Exception) {
                android.util.Log.e("EngineXWave", "wave search '$q' failed: ${e.message}")
                emptyList()
            }
        }
        val out = mutableListOf<Station>()
        var round = 0
        while (out.size < maxTotal) {
            var added = false
            for (b in buckets) {
                if (round < b.size && out.size < maxTotal) {
                    out.add(b[round])
                    added = true
                }
            }
            if (!added) break
            round++
        }
        val filtered = filterBlockedArtists(out)
        android.util.Log.e("EngineXWave", "wave seeds=$seeds items=${filtered.size}")
        return filtered
    }

    @Volatile
    private var waveCache: List<Station> = emptyList()

    @Volatile
    private var waveCacheAt = 0L

    @Volatile
    private var ytMusicCache: List<Station> = emptyList()

    @Volatile
    private var ytMusicCacheAt = 0L

    @Volatile
    private var chartCache: List<Station> = emptyList()

    @Volatile
    private var chartCacheAt = 0L

    /** Только кеш, без сети (для мгновенного рендера автомобильных экранов). */
    fun waveCachePeek(): List<Station> = waveCache

    fun ytMusicCachePeek(): List<Station> = ytMusicCache

    fun chartCachePeek(): List<Station> = chartCache

    fun waveQueueCached(): List<Station> {
        val now = System.currentTimeMillis()
        if (waveCache.isNotEmpty() && now - waveCacheAt < 10 * 60 * 1000L) return waveCache
        val q = waveQueue()
        if (q.isNotEmpty()) {
            waveCache = q
            waveCacheAt = now
        }
        return q.ifEmpty { waveCache }
    }

    fun youtubeMusicTop(): List<Station> {
        val now = System.currentTimeMillis()
        if (ytMusicCache.isNotEmpty() && now - ytMusicCacheAt < 10 * 60 * 1000L) return ytMusicCache
        val q = try {
            searchYouTube("музыка хиты 2026")
        } catch (e: Exception) {
            android.util.Log.e("EngineXYT", "ytMusicTop failed: ${e.message}")
            emptyList()
        }
        if (q.isNotEmpty()) {
            ytMusicCache = q
            ytMusicCacheAt = now
        }
        return q.ifEmpty { ytMusicCache }
    }

    fun youtubeChartsTop(): List<Station> {
        val now = System.currentTimeMillis()
        if (chartCache.isNotEmpty() && now - chartCacheAt < 10 * 60 * 1000L) return chartCache
        val seen = mutableSetOf<String>()
        val out = mutableListOf<Station>()
        for (query in listOf("billboard hot 100 2026", "русские хиты чарт 2026")) {
            try {
                for (st in searchYouTube(query)) {
                    if (seen.add(st.id)) out.add(st)
                }
            } catch (e: Exception) {
                android.util.Log.e("EngineXYT", "chart search '$query' failed: ${e.message}")
            }
        }
        val top = out.take(30)
        if (top.isNotEmpty()) {
            chartCache = top
            chartCacheAt = now
        }
        return top.ifEmpty { chartCache }
    }

    fun prewarmAutoBrowse() {
        Thread {
            try {
                ensureLoaded()
            } catch (e: Exception) {
                // пустой кэш auto-категорий не критичен
            }
            try {
                waveQueueCached()
            } catch (e: Exception) {
                // см. выше
            }
            try {
                youtubeMusicTop()
            } catch (e: Exception) {
                // см. выше
            }
            try {
                youtubeChartsTop()
            } catch (e: Exception) {
                // см. выше
            }
        }.start()
    }

    // ---------------- Browse-дерево для MediaLibrarySession ----------------

    fun rootItem(): MediaItem =
        MediaItem.Builder()
            .setMediaId(ROOT_ID)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("EngineX")
                    .setFolderType(MediaMetadata.FOLDER_TYPE_MIXED)
                    .setIsPlayable(false)
                    .setIsBrowsable(true)
                    .build()
            )
            .build()

    private fun categoryItem(id: String, title: String): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setFolderType(MediaMetadata.FOLDER_TYPE_MIXED)
                    .setIsPlayable(false)
                    .setIsBrowsable(true)
                    .build()
            )
            .build()

    fun rootChildren(): List<MediaItem> {
        val out = mutableListOf(
            categoryItem(CAT_WAVE, "Моя волна"),
            categoryItem(CAT_YTM, "YouTube Music"),
            categoryItem(CAT_RADIO, "Радио Live"),
            categoryItem(CAT_SOMA, "SomaFM"),
            categoryItem(CAT_PODCASTS, "Подкасты"),
        )
        if (::appContext.isInitialized) {
            val playlists = runCatching { AppPlaylists.all(appContext) }.getOrDefault(emptyList())
            if (playlists.isNotEmpty()) out.add(categoryItem(CAT_APP_PLAYLISTS, "Мои плейлисты"))
        }
        if (recentStations().isNotEmpty()) out.add(categoryItem(CAT_RECENT, "Недавние"))
        if (proUnlocked() && iptvChannels.isNotEmpty()) {
            out.add(categoryItem(CAT_IPTV, "IPTV"))
        }
        if (favorites().isNotEmpty()) out.add(categoryItem(CAT_FAVS, "Избранное"))
        return out
    }

    fun childrenOf(mediaId: String): List<MediaItem> = when (mediaId) {
        ROOT_ID -> rootChildren()
        CAT_WAVE -> waveQueueCached().map { it.toMetadataItem() }
        CAT_YTM -> youtubeMusicTop().map { it.toMetadataItem() }
        CAT_CHART -> youtubeChartsTop().map { it.toMetadataItem() }
        CAT_RADIO -> listOf(
            categoryItem(CAT_RADIO_ALL, "Все станции"),
            categoryItem(CAT_RADIO_RU, "Русские станции"),
        ) + radioGroupsAll.drop(1)
            .filter { g -> radioStationsNow().any { radioGroupOf(it) == g } }
            .map { categoryItem(RADIO_GENRE_PREFIX + it, it) }
        CAT_RADIO_ALL -> radioStationsNow().map { it.toMediaItem() }
        CAT_RADIO_RU -> radioStationsNow().filter { "Russian Federation" in it.subtitle }
            .map { it.toMediaItem() }
        CAT_SOMA -> somaFm.map { it.toMediaItem() }
        CAT_IPTV -> if (!proUnlocked()) {
            emptyList()
        } else {
            iptvGroups().map { g ->
                categoryItem(
                    IPTV_GROUP_PREFIX + g,
                    g.ifEmpty { "Без жанра" },
                )
            }
        }
        CAT_RECENT -> recentStations()
            .filter { proUnlocked() || !it.id.startsWith("iptv:") }
            .map { st ->
                if (isRemoteId(st.id)) st.toMetadataItem() else st.toMediaItem()
            }
        CAT_FAVS -> favoriteStations()
            .filter { proUnlocked() || !it.id.startsWith("iptv:") }
            .map { st ->
                if (isRemoteId(st.id)) st.toMetadataItem() else st.toMediaItem()
            }
        CAT_PODCASTS -> Podcasts.cachedTop(appContext).map { show ->
            categoryItem(PODCAST_SHOW_PREFIX + show.id, show.title)
        }
        CAT_APP_PLAYLISTS -> AppPlaylists.all(appContext).map { pl ->
            categoryItem(APP_PLAYLIST_PREFIX + pl.id, (if (pl.pinned) "📌 " else "") + pl.name)
        }
        else -> {
            if (mediaId.startsWith(PODCAST_SHOW_PREFIX)) {
                val showId = mediaId.removePrefix(PODCAST_SHOW_PREFIX)
                val show = Podcasts.cachedTop(appContext).firstOrNull { it.id == showId }
                    ?: PodcastShow(showId, "Подкаст", "", "", "")
                Podcasts.episodes(appContext, show).map { it.toMediaItem() }
            } else if (mediaId.startsWith(APP_PLAYLIST_PREFIX)) {
                val pl = AppPlaylists.byId(appContext, mediaId.removePrefix(APP_PLAYLIST_PREFIX))
                pl?.songs.orEmpty().map { st ->
                    if (isRemoteId(st.id)) st.toMetadataItem() else st.toMediaItem()
                }
            } else if (mediaId.startsWith(RADIO_GENRE_PREFIX)) {
                val g = mediaId.removePrefix(RADIO_GENRE_PREFIX)
                radioStationsNow().filter { radioGroupOf(it) == g }.map { it.toMediaItem() }
            } else if (mediaId.startsWith(IPTV_GROUP_PREFIX)) {
                if (!proUnlocked()) emptyList()
                else iptvInGroup(mediaId.removePrefix(IPTV_GROUP_PREFIX)).map { it.toMediaItem() }
            } else {
                emptyList()
            }
        }
    }

    fun itemById(mediaId: String): MediaItem? {
        if (!proUnlocked() &&
            (mediaId.startsWith("iptv:") || mediaId.startsWith(IPTV_GROUP_PREFIX))
        ) {
            return null
        }
        return when (mediaId) {
        ROOT_ID -> rootItem()
        CAT_RADIO, CAT_SOMA, CAT_IPTV, CAT_FAVS, CAT_WAVE, CAT_YTM, CAT_CHART, CAT_RECENT,
        CAT_PODCASTS, CAT_APP_PLAYLISTS,
        -> rootChildren().firstOrNull { it.mediaId == mediaId } ?: categoryItem(mediaId, "EngineX")
        CAT_RADIO_ALL -> categoryItem(CAT_RADIO_ALL, "Все станции")
        CAT_RADIO_RU -> categoryItem(CAT_RADIO_RU, "Русские станции")
        else -> {
            if (mediaId.startsWith(RADIO_GENRE_PREFIX)) {
                categoryItem(mediaId, mediaId.removePrefix(RADIO_GENRE_PREFIX))
            } else if (mediaId.startsWith(PODCAST_SHOW_PREFIX)) {
                val showId = mediaId.removePrefix(PODCAST_SHOW_PREFIX)
                val title = Podcasts.cachedTop(appContext).firstOrNull { it.id == showId }?.title ?: "Подкаст"
                categoryItem(mediaId, title)
            } else if (mediaId.startsWith(APP_PLAYLIST_PREFIX)) {
                val pl = AppPlaylists.byId(appContext, mediaId.removePrefix(APP_PLAYLIST_PREFIX))
                categoryItem(mediaId, pl?.name ?: "Плейлист")
            } else if (mediaId.startsWith(IPTV_GROUP_PREFIX)) {
                val g = mediaId.removePrefix(IPTV_GROUP_PREFIX)
                categoryItem(mediaId, g.ifEmpty { "Без жанра" })
            } else {
                stationById(mediaId)?.let { st ->
                    if (isRemoteId(st.id)) st.toMetadataItem() else st.toMediaItem()
                } ?: ytSearchCache[mediaId]?.toMetadataItem()
                ?: favorites().firstOrNull { it.id == mediaId }?.let { fav ->
                    Station(fav.id, fav.title, fav.subtitle, "", fav.artwork).toMetadataItem()
                }
            }
        }
        }
    }

    /** Поиск везде: один запрос по YouTube + RuTube + SoundCloud, источник — в подзаголовке. */
    fun searchEverywhere(query: String): List<Station> {
        if (query.isBlank()) return emptyList()
        fun tag(st: Station, src: String): Station =
            st.copy(subtitle = if (st.subtitle.isNotBlank()) "$src · ${st.subtitle}" else src)
        val out = mutableListOf<Station>()
        try {
            out += searchYouTube(query).take(8).map { tag(it, "YouTube") }
        } catch (e: Exception) {
            android.util.Log.e("EngineXSearch", "everywhere yt failed: ${e.message}")
        }
        try {
            out += searchRutube(query).take(8).map { tag(it, "RuTube") }
        } catch (e: Exception) {
            android.util.Log.e("EngineXSearch", "everywhere rutube failed: ${e.message}")
        }
        try {
            out += searchSoundCloud(query).take(8).map { tag(it, "SoundCloud") }
        } catch (e: Exception) {
            android.util.Log.e("EngineXSearch", "everywhere sc failed: ${e.message}")
        }
        return out
    }

    fun search(query: String): List<MediaItem> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val pool = if (proUnlocked()) radioTop + somaFm + iptvChannels else radioTop + somaFm
        val local = pool
            .filter { it.title.lowercase().contains(q) || it.subtitle.lowercase().contains(q) }
            .map { it.toMediaItem() }
        val remote = try {
            searchEverywhere(query).map { it.toMetadataItem() }
        } catch (e: Exception) {
            emptyList()
        }
        return (local + remote).take(40)
    }
}
