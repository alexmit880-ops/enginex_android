package com.subq.enginex

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * SponsorBlock (skip-only) и ReturnYouTubeDislike: зеркало десктопной логики
 * (parse_sb_segments / sb_skip_target / format_compact_count), чтобы правила
 * пропуска отрезков и формат счётчика совпадали на обеих платформах.
 */
object SponsorBlock {
    val CATEGORIES = listOf(
        "sponsor", "selfpromo", "interaction", "intro", "outro", "music_offtopic", "hook",
    )

    data class Seg(val start: Double, val end: Double)

    fun segmentsUrl(videoId: String): String {
        val cats = CATEGORIES.joinToString(",", "[", "]") { "\"$it\"" }
        return "https://sponsor.ajay.app/api/skipSegments?videoID=" +
            URLEncoder.encode(videoId, "UTF-8") +
            "&categories=" + URLEncoder.encode(cats, "UTF-8")
    }

    /** actionType=skip (или отсутствует), валидные отрезки, сортировка и слияние. */
    fun parseSegments(jsonText: String?): List<Seg> {
        if (jsonText.isNullOrBlank()) return emptyList()
        val arr = try {
            JSONArray(jsonText)
        } catch (e: Exception) {
            return emptyList()
        }
        val out = mutableListOf<Seg>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optString("actionType", "skip") != "skip") continue
            val seg = item.optJSONArray("segment") ?: continue
            if (seg.length() != 2) continue
            val start = seg.optDouble(0, -1.0)
            val end = seg.optDouble(1, -1.0)
            if (start < 0 || end <= start) continue
            out.add(Seg(start, end))
        }
        val merged = mutableListOf<Seg>()
        for (s in out.sortedBy { it.start }) {
            val last = merged.lastOrNull()
            if (last != null && s.start <= last.end) {
                merged[merged.lastIndex] = Seg(last.start, maxOf(last.end, s.end))
            } else {
                merged.add(s)
            }
        }
        return merged
    }

    /** Конец отрезка, внутри которого позиция (как на десктопе), иначе null. */
    fun skipTarget(
        positionSec: Double,
        segments: List<Seg>,
        skipped: Set<Double> = emptySet(),
    ): Double? {
        for (seg in segments) {
            if (seg.start <= positionSec && positionSec < seg.end && seg.end !in skipped) {
                return seg.end
            }
        }
        return null
    }

    fun isVideoId(value: String?): Boolean =
        value != null && value.length == 11 &&
            value.all { it.isLetterOrDigit() || it == '_' || it == '-' }

    /** «yt:ID», голый ID, watch?v=, youtu.be, shorts/embed/live → 11-значный ID. */
    fun youtubeVideoIdOf(ref: String?): String? {
        val s = ref?.trim().orEmpty()
        if (s.isEmpty()) return null
        if (isVideoId(s)) return s
        val stripped = when {
            s.startsWith("yt:") -> s.removePrefix("yt:")
            s.startsWith("youtube:") -> s.removePrefix("youtube:")
            else -> s
        }
        if (isVideoId(stripped)) return stripped
        Regex("[?&]v=([A-Za-z0-9_-]{11})").find(s)?.let { return it.groupValues[1] }
        return Regex("(?:youtu\\.be/|/shorts/|/embed/|/live/)([A-Za-z0-9_-]{11})")
            .find(s)?.groupValues?.get(1)
    }

    fun fetchSegments(
        videoId: String,
        get: (String) -> String? = ::httpGet,
    ): List<Seg> =
        parseSegments(runCatching { get(segmentsUrl(videoId)) }.getOrNull())

    internal fun httpGet(url: String): String? = try {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 12000
            setRequestProperty("User-Agent", "EngineXPlayer/1.0")
        }
        if (conn.responseCode != HttpURLConnection.HTTP_OK) {
            null
        } else {
            conn.inputStream.bufferedReader().readText()
        }
    } catch (e: Exception) {
        null
    }
}

/** ReturnYouTubeDislike: счётчик дизлайков и компактная подпись (как на десктопе). */
object DislikeCount {
    const val API_URL = "https://returnyoutubedislikeapi.com/votes"

    fun parse(jsonText: String?): Long {
        if (jsonText.isNullOrBlank()) return -1
        val obj = try {
            JSONObject(jsonText)
        } catch (e: Exception) {
            return -1
        }
        if (!obj.has("dislikes")) return -1
        val v = obj.optDouble("dislikes", -1.0)
        return if (v < 0) -1 else v.toLong()
    }

    fun formatCompact(count: Long): String {
        val n = maxOf(0L, count)
        if (n < 1000) return n.toString()
        if (n < 1_000_000) return trim1(n / 1000.0) + " тыс."
        return trim1(n / 1_000_000.0) + " млн"
    }

    private fun trim1(v: Double): String =
        String.format(Locale.US, "%.1f", v).removeSuffix(".0")

    fun fetch(
        videoId: String,
        get: (String) -> String? = SponsorBlock::httpGet,
    ): Long = parse(
        runCatching {
            get("$API_URL?videoId=${URLEncoder.encode(videoId, "UTF-8")}")
        }.getOrNull(),
    )
}
