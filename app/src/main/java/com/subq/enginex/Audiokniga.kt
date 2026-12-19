package com.subq.enginex

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Аудиокниги с audiokniga-online.ru (DLE): листинги разделов/подборок,
 * страница книги с Playerjs-плейлистом глав. Зеркало десктопного парсера.
 */
object Audiokniga {
    const val BASE = "https://audiokniga-online.ru"

    val GENRES = listOf(
        "Фантастика" to "/fantastika/",
        "Фэнтези" to "/fjentezi/",
        "Попаданцы" to "/popadancy/",
        "Детективы" to "/detektivy/",
        "Романы" to "/roman/",
        "Ужасы и мистика" to "/uzhasy-mistika/",
        "Приключения" to "/prikljuchenija/",
        "Классика" to "/klasika/",
        "История" to "/istorija/",
    )
    val COLLECTIONS = listOf(
        "S.T.A.L.K.E.R." to "/podborki/stalker/",
        "S-T-I-K-S" to "/stiks/",
        "Страшные рассказы" to "/podborki/strashnye-rasskazy/",
        "Истории про деревню" to "/collections/7-istorii-pro-derevnju",
        "Постапокалипсис" to "/collections/11-postapokalipsis",
    )
    val SECTIONS = GENRES + COLLECTIONS

    fun sectionsAsCollections(): List<Catalog.OnlineCollection> = SECTIONS.map { (t, p) ->
        Catalog.OnlineCollection("ak:$p", "ak", t, "Аудиокниги · audiokniga-online.ru", "#f59e0b", p)
    }

    fun stripTags(html: String): String =
        html.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()

    fun linksText(segment: String): String =
        Regex("<a[^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL)
            .findAll(segment)
            .map { stripTags(it.groupValues[1]) }
            .filter { it.isNotEmpty() }
            .joinToString(", ")

    fun absUrl(path: String): String = when {
        path.isBlank() -> ""
        path.startsWith("http://") || path.startsWith("https://") -> path
        path.startsWith("/") -> BASE + path
        else -> "$BASE/$path"
    }

    fun parsePlaylist(text: String): List<Pair<String, String>> {
        return try {
            val arr = JSONArray(text)
            val out = mutableListOf<Pair<String, String>>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val file = item.optString("file").trim()
                if (file.isEmpty()) continue
                val title = item.optString("title").ifBlank { "Глава ${out.size + 1}" }
                out += title to absUrl(file)
            }
            out
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun parseBookPage(html: String): Map<String, String>? {
        val pl = Regex("""file\s*:\s*["']([^"']*playlist[^"']*)["']""").find(html)
            ?: return null
        val title = Regex("<h1[^>]*>(.*?)</h1>", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.let { stripTags(it.groupValues[1]) } ?: ""

        fun meta(label: String): String {
            val m = Regex(Regex.escape(label) + ":\\s*</span>").find(html) ?: return ""
            val rest = html.substring(m.range.last + 1)
            var end = rest.length
            Regex("<span[^>]*>\\s*[\\p{L}0-9_]+:</span>").find(rest)?.let { end = minOf(end, it.range.first) }
            val li = rest.indexOf("</li>")
            if (li in 0 until end) end = li
            return rest.substring(0, end)
        }

        val duration = Regex("Время:\\s*</span>\\s*([^<\\n]+)").find(html)
            ?.let { stripTags(it.groupValues[1]) } ?: ""
        // Обложка книги — первая data-src внутри #dle-content (.fimg): раньше в разметке
        // идёт сайдбар с чужими обложками (side-popular/side-recommend).
        val coverScope = html.substringAfter("dle-content", html)
        val cover = Regex("""data-src="(/uploads/[^"]+)"""").find(coverScope)
            ?.let { absUrl(it.groupValues[1]) }
            ?: Regex("""data-src="(/uploads/[^"]+)"""").find(html)
                ?.let { absUrl(it.groupValues[1]) } ?: ""
        return mapOf(
            "title" to title,
            "playlistUrl" to absUrl(pl.groupValues[1]),
            "author" to linksText(meta("Автор")).ifBlank { stripTags(meta("Автор")) },
            "narrator" to linksText(meta("Читает")).ifBlank { stripTags(meta("Читает")) },
            "duration" to duration,
            "genres" to stripTags(meta("Жанр")),
            "series" to linksText(meta("Цикл")),
            "cover" to cover,
        )
    }

    fun parseListing(html: String, limit: Int = 30): List<Station> {
        val out = mutableListOf<Station>()
        val titleRe = Regex("""<a class="short-title[^"]*" href="([^"]+)">(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
        val coverRe = Regex("""data-src="([^"]+)"""")
        val clockRe = Regex("""fa-clock-o"></span>([^<]+)<""")
        val authorRe = Regex("""xfsearch/avtor/[^"]*">(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
        val narrRe = Regex("""xfsearch/ispolnitel/[^"]*">(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
        for (chunk in html.split("<div class=\"short-item\">").drop(1)) {
            val tm = titleRe.find(chunk) ?: continue
            val url = tm.groupValues[1]
            val author = authorRe.find(chunk)?.let { stripTags(it.groupValues[1]) } ?: ""
            val narrator = narrRe.find(chunk)?.let { stripTags(it.groupValues[1]) } ?: ""
            val subtitle = listOf(author, narrator).filter { it.isNotEmpty() }.joinToString(" · ")
            out += Station(
                id = "akbook:$url",
                title = stripTags(tm.groupValues[2]).ifBlank { url },
                subtitle = subtitle,
                streamUrl = "",
                artworkUrl = coverRe.find(chunk)?.let { absUrl(it.groupValues[1]) },
            )
            if (out.size >= limit) break
        }
        return out
    }

    fun httpGetText(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 20000
            setRequestProperty("User-Agent", "Mozilla/5.0")
            instanceFollowRedirects = true
        }
        try {
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    fun listingStations(url: String, limit: Int = 30): List<Station> =
        parseListing(httpGetText(url), limit)

    fun bookChapterStations(url: String): Pair<Map<String, String>?, List<Station>> {
        val meta = parseBookPage(httpGetText(url)) ?: return null to emptyList()
        val raw = parsePlaylist(httpGetText(meta.getValue("playlistUrl")))
        val stations = raw.map { (title, file) ->
            Station(
                id = file,
                title = title,
                subtitle = listOfNotNull(
                    meta["title"]?.takeIf { it.isNotBlank() },
                    meta["author"]?.takeIf { it.isNotBlank() },
                ).joinToString(" · "),
                streamUrl = file,
                artworkUrl = meta["cover"]?.takeIf { it.isNotEmpty() },
            )
        }
        return meta to stations
    }

    // ---- прогресс прослушивания по книгам: bookUrl -> [глава, позиция мс, метка мс, название] ----

    data class AkProgress(val idx: Int, val ms: Int, val ts: Long, val title: String = "")

    fun parseProgress(text: String?): Map<String, AkProgress> {
        if (text.isNullOrBlank()) return emptyMap()
        return try {
            val obj = JSONObject(text)
            val out = mutableMapOf<String, AkProgress>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val arr = obj.optJSONArray(k) ?: continue
                if (arr.length() >= 2) {
                    out[k] = AkProgress(
                        arr.optInt(0), arr.optInt(1),
                        if (arr.length() > 2) arr.optLong(2) else 0L,
                        if (arr.length() > 3) arr.optString(3) else "",
                    )
                }
            }
            out
        } catch (e: Exception) {
            emptyMap()
        }
    }

    fun progressUpdated(
        progress: Map<String, AkProgress>,
        bookUrl: String,
        chapterIdx: Int,
        positionMs: Int,
        cap: Int = 20,
        ts: Long = 0L,
        title: String = "",
    ): Map<String, AkProgress> {
        val out = LinkedHashMap(progress)
        out[bookUrl] = AkProgress(
            chapterIdx, positionMs,
            ts.takeIf { it > 0 } ?: System.currentTimeMillis(), title,
        )
        while (out.size > cap) out.remove(out.keys.first())
        return out
    }

    private fun compareProgress(a: AkProgress, b: AkProgress): Int =
        a.ts.compareTo(b.ts).takeIf { it != 0 }
            ?: a.ms.compareTo(b.ms).takeIf { it != 0 }
            ?: a.idx.compareTo(b.idx)

    /** LWW по книге — та же семантика, что на десктопе (merge_ak_progress). */
    fun mergeProgress(
        local: Map<String, AkProgress>,
        remote: Map<String, AkProgress>,
    ): Map<String, AkProgress> {
        val merged = LinkedHashMap(remote)
        for ((k, v) in local) {
            val old = merged[k]
            if (old == null || compareProgress(v, old) >= 0) merged[k] = v
        }
        return merged
    }

    fun booksToJsonObject(progress: Map<String, AkProgress>): JSONObject {
        val obj = JSONObject()
        for ((k, v) in progress) {
            obj.put(k, JSONArray().put(v.idx).put(v.ms).put(v.ts).put(v.title))
        }
        return obj
    }

    fun progressToJson(progress: Map<String, AkProgress>): String =
        booksToJsonObject(progress).toString()
}
