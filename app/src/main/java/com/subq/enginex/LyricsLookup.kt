package com.subq.enginex

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import kotlin.math.abs

/**
 * Тексты песен: LRCLIB get -> LRCLIB search (с проверкой длительности ±5 c
 * и совпадения автора/названия) -> lyrics.ovh. Зеркало десктопной цепочки
 * (clean_lyrics_title / lookup_lrclib_plain / parse_lyrics_ovh).
 */
object LyricsLookup {

    fun cleanLyricsTitle(title: String): String {
        var text = title.replace(Regex("[\\(\\[].*?[\\)\\]]"), " ")
        text = text.replace(
            Regex(
                "\\s*-\\s*(official.*|music video.*|lyric(s)? video.*|hd|4k.*)$",
                RegexOption.IGNORE_CASE,
            ),
            "",
        )
        return text.split(Regex("\\s+")).joinToString(" ").trim().trim(' ', '-', '|')
    }

    private fun stripSynced(synced: String): String =
        synced.replace(Regex("\\[\\d+:\\d+(\\.\\d+)?]"), "")
            .replace(Regex("(?m)^\\[offset:.*]$"), "").trim()

    fun parseLrcLibObject(jsonText: String?): String {
        if (jsonText.isNullOrBlank()) return ""
        val obj = try {
            JSONObject(jsonText)
        } catch (e: Exception) {
            return ""
        }
        val synced = stripSynced(obj.optString("syncedLyrics"))
        return synced.ifBlank { obj.optString("plainLyrics").trim() }
    }

    fun parseLyricsOvh(jsonText: String?): String {
        if (jsonText.isNullOrBlank()) return ""
        val obj = try {
            JSONObject(jsonText)
        } catch (e: Exception) {
            return ""
        }
        return obj.optString("lyrics").trim()
    }

    private fun accept(
        item: JSONObject,
        artist: String,
        title: String,
        durationSec: Int,
    ): Boolean {
        if (durationSec > 0) {
            val d = item.optInt("duration", -1)
            if (d > 0 && abs(d - durationSec) > 5) return false
        }
        val ia = item.optString("artistName").trim().lowercase()
        val wa = artist.trim().lowercase()
        if (ia.isNotEmpty() && wa.isNotEmpty() && ia != wa &&
            !ia.contains(wa) && !wa.contains(ia)
        ) {
            return false
        }
        val it = item.optString("trackName").trim().lowercase()
        val wt = cleanLyricsTitle(title).lowercase()
        if (it.isNotEmpty() && wt.isNotEmpty() && it != wt &&
            !it.contains(wt) && !wt.contains(it)
        ) {
            return false
        }
        return true
    }

    fun parseLrcLibSearch(
        jsonText: String?,
        artist: String,
        title: String,
        durationSec: Int,
    ): String {
        if (jsonText.isNullOrBlank()) return ""
        val arr = try {
            JSONArray(jsonText)
        } catch (e: Exception) {
            return ""
        }
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (!accept(item, artist, title, durationSec)) continue
            val text = stripSynced(item.optString("syncedLyrics"))
                .ifBlank { item.optString("plainLyrics").trim() }
            if (text.isNotEmpty()) return text
        }
        return ""
    }

    fun fetchLyrics(
        title: String,
        artist: String,
        durationSec: Int,
        get: (String) -> String? = SponsorBlock::httpGet,
    ): String {
        val clean = cleanLyricsTitle(title).ifBlank { title }
        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
        val getUrl = "https://lrclib.net/api/get?track_name=${enc(clean)}" +
            "&artist_name=${enc(artist)}" +
            if (durationSec > 0) "&duration=$durationSec" else ""
        parseLrcLibObject(runCatching { get(getUrl) }.getOrNull())
            .takeIf { it.isNotEmpty() }?.let { return it }
        val search1 = "https://lrclib.net/api/search?track_name=${enc(clean)}" +
            "&artist_name=${enc(artist)}"
        parseLrcLibSearch(
            runCatching { get(search1) }.getOrNull(), artist, title, durationSec,
        ).takeIf { it.isNotEmpty() }?.let { return it }
        val search2 = "https://lrclib.net/api/search?q=${enc(clean)}"
        parseLrcLibSearch(
            runCatching { get(search2) }.getOrNull(), artist, title, durationSec,
        ).takeIf { it.isNotEmpty() }?.let { return it }
        val ovh = "https://api.lyrics.ovh/v1/${enc(artist)}/${enc(clean)}"
        return parseLyricsOvh(runCatching { get(ovh) }.getOrNull())
    }
}
