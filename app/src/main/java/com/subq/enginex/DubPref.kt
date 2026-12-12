package com.subq.enginex

import android.content.Context
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import java.util.Locale

/**
 * Выбор аудиодорожки: нормализация языка, ранжирование (русская озвучка
 * дубляж > многоголосый > одноголосый, без AD/комментариев, затем каналы
 * и кодек) и память выбора по серии (язык + название дорожки, не индекс).
 */
object DubPref {

    fun normalizeLang(raw: String?): String {
        val s = raw?.lowercase(Locale.ROOT)?.trim().orEmpty()
        if (s.isEmpty() || s == "und" || s == "unknown" || s == "zxx") return ""
        if (s.startsWith("ru") || s == "rus" || s.contains("russian") || s.contains("русск")) return "ru"
        if (s.startsWith("en") || s.contains("english")) return "en"
        return if (s.length >= 2 && s.substring(0, 2).all { it.isLetter() }) s.substring(0, 2) else s
    }

    private fun normalizeTitle(t: String?): String =
        (t ?: "").lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

    private fun titleScore(title: String?): Int {
        val t = (title ?: "").lowercase(Locale.ROOT)
        var score = 0
        if ("дубляж" in t || "dub" in t || "лицензи" in t) score += 300
        if ("многоголос" in t) score += 200
        if ("одноголос" in t) score += 100
        if ("описательн" in t || "audio descri" in t || Regex("\\bad\\b").containsMatchIn(t)) score -= 500
        if ("comment" in t || "коммент" in t) score -= 500
        return score
    }

    private fun scoreAudio(
        format: Format,
        memLang: String,
        memTitle: String,
    ): Int {
        val lang = normalizeLang(format.language)
        val label = format.label.orEmpty()
        val labelLow = label.lowercase(Locale.ROOT)
        var score = titleScore(label)
        if (lang == "ru") {
            score += 1000
        } else if (labelLow.contains("русск") || labelLow.contains("russian")) {
            score += 800
        }
        if (memLang.isNotEmpty() && lang == memLang &&
            normalizeTitle(label) == memTitle && memTitle.isNotEmpty()
        ) {
            score += 10000
        }
        val channels = format.channelCount
        if (channels > 2) score += (channels - 2) * 10
        val mime = format.sampleMimeType.orEmpty().lowercase(Locale.ROOT)
        val codecs = format.codecs.orEmpty().lowercase(Locale.ROOT)
        if (mime.contains("ac3") || mime.contains("e-ac-3") || codecs.contains("eac3") ||
            codecs.contains("ec-3") || codecs.contains("ac-3")
        ) {
            score += 30
        } else if (mime.contains("aac") || codecs.contains("aac")) {
            score += 10
        }
        if (format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0) score += 5
        return score
    }

    private fun seriesKey(context: Context, item: MediaItem?): String {
        val uri = try {
            item?.requestMetadata?.mediaUri ?: item?.localConfiguration?.uri
        } catch (e: Exception) {
            null
        }
        if (uri == null) return "stream"
        val s = uri.toString()
        return if (s.startsWith("content://") || s.startsWith("file://")) {
            s.substringBeforeLast('/').takeLast(90)
        } else {
            try {
                android.net.Uri.parse(s).host?.takeIf { it.isNotEmpty() } ?: s.take(60)
            } catch (e: Exception) {
                s.take(60)
            }
        }
    }

    private fun loadMemory(context: Context, key: String): Pair<String, String> {
        return try {
            val raw = context.getSharedPreferences("enginex", Context.MODE_PRIVATE)
                .getString("dub_mem::$key", "") ?: ""
            val parts = raw.split("|", limit = 2)
            if (parts.size == 2) parts[0] to parts[1] else "" to ""
        } catch (e: Exception) {
            "" to ""
        }
    }

    private fun saveMemory(context: Context, key: String, format: Format) {
        try {
            val lang = normalizeLang(format.language)
            val title = normalizeTitle(format.label)
            context.getSharedPreferences("enginex", Context.MODE_PRIVATE)
                .edit().putString("dub_mem::$key", "$lang|$title").apply()
        } catch (e: Exception) {
            // память — необязательная подсказка
        }
    }

    fun applyToPlayer(player: Player, context: Context) {
        try {
            val tracks: Tracks = player.currentTracks
            val key = seriesKey(context, player.currentMediaItem)
            val (memLang, memTitle) = loadMemory(context, key)
            var bestGroup: TrackGroup? = null
            var bestIndex = -1
            var bestScore = Int.MIN_VALUE
            var bestFormat: Format? = null
            for (gi in tracks.groups.indices) {
                val g = tracks.groups[gi]
                if (g.type != C.TRACK_TYPE_AUDIO) continue
                for (ti in 0 until g.length) {
                    val f = g.getTrackFormat(ti)
                    val sc = scoreAudio(f, memLang, memTitle)
                    if (sc > bestScore) {
                        bestScore = sc
                        bestGroup = g.mediaTrackGroup
                        bestIndex = ti
                        bestFormat = f
                    }
                }
            }
            val group = bestGroup ?: return
            val fmt = bestFormat ?: return
            val already = tracks.groups.firstOrNull { it.mediaTrackGroup.id == group.id }
                ?.isTrackSelected(bestIndex) == true
            Log.e(
                "EngineXDub",
                "pick lang=${normalizeLang(fmt.language)} label=${fmt.label} " +
                    "score=$bestScore already=$already key=$key",
            )
            if (!already) {
                val override = TrackSelectionOverride(group, listOf(bestIndex))
                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .setOverrideForType(override)
                    .build()
                saveMemory(context, key, fmt)
            }
        } catch (e: Exception) {
            Log.e("EngineXDub", "apply failed: ${e.message}", e)
        }
    }
}
