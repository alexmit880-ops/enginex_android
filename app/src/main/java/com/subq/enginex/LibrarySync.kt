package com.subq.enginex

import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Общий формат синхронизации избранного с десктопом (EngineX Player):
 * `%OneDrive%/enginex_library.json`. Слияние по времени записи (LWW):
 * побеждает более свежее состояние, при равных метках - локальное.
 *
 * Формат (версия 1):
 * {"version":1,"updated_at":"...","likes":{"<track_id>":{"state":"like|dislike|none",
 *  "ts":"yyyy-MM-ddTHH:mm:ss","title":"","artist":"","source":"","kind":"","tags":""}}}
 */
object LibrarySync {
    const val VERSION = 1
    val STATES = setOf("like", "dislike", "none")

    private val TS: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    /** Текущая метка времени в формате десктопа (Python isoformat, секунды). */
    fun now(): String = LocalDateTime.now().format(TS)

    /**
     * Телефонный id YouTube-станции («yt:<videoid>») → ключ десктопа
     * («youtube:<videoid>»). Остальные id не трогаем.
     */
    fun toSyncKey(id: String): String =
        if (id.startsWith("yt:")) "youtube:" + id.removePrefix("yt:") else id

    /** Ключ десктопа → телефонный id станции (обратное к [toSyncKey]). */
    fun toFavId(key: String): String =
        if (key.startsWith("youtube:")) "yt:" + key.removePrefix("youtube:") else key

    data class Entry(
        val state: String,
        val ts: String,
        val title: String = "",
        val artist: String = "",
        val source: String = "",
        val kind: String = "",
        val tags: String = "",
    )

    private fun entryOf(o: JSONObject?): Entry? {
        if (o == null) return null
        val state = o.optString("state")
        if (state !in STATES) return null
        return Entry(
            state = state,
            ts = o.optString("ts"),
            title = o.optString("title"),
            artist = o.optString("artist"),
            source = o.optString("source"),
            kind = o.optString("kind"),
            tags = o.optString("tags"),
        )
    }

    /** Разбор файла: битый JSON или чужой формат -> пустая карта. */
    fun parse(text: String?): LinkedHashMap<String, Entry> {
        val out = LinkedHashMap<String, Entry>()
        if (text.isNullOrBlank()) return out
        val root = try {
            JSONObject(text)
        } catch (e: Exception) {
            return out
        }
        if (root.optInt("version", 0) != VERSION) return out
        val likes = root.optJSONObject("likes") ?: return out
        for (key in likes.keys()) {
            val entry = entryOf(likes.optJSONObject(key)) ?: continue
            if (key.isNotEmpty()) out[key] = entry
        }
        return out
    }

    /** Слияние: побеждает более свежий ts; при равенстве - локальный. */
    fun merge(
        local: Map<String, Entry>,
        remote: Map<String, Entry>,
    ): LinkedHashMap<String, Entry> {
        val merged = LinkedHashMap<String, Entry>()
        for (entries in listOf(remote, local)) {
            for ((key, entry) in entries) {
                if (entry.state !in STATES || key.isEmpty()) continue
                val old = merged[key]
                if (old == null || entry.ts >= old.ts) merged[key] = entry
            }
        }
        return merged
    }

    /** Сборка файла в том же формате, что пишет десктоп. */
    fun build(merged: Map<String, Entry>, updatedAt: String = now()): String {
        val likes = JSONObject()
        for (key in merged.keys.sorted()) {
            val e = merged.getValue(key)
            likes.put(
                key,
                JSONObject()
                    .put("state", e.state)
                    .put("ts", e.ts)
                    .put("title", e.title)
                    .put("artist", e.artist)
                    .put("source", e.source)
                    .put("kind", e.kind)
                    .put("tags", e.tags),
            )
        }
        return JSONObject()
            .put("version", VERSION)
            .put("updated_at", updatedAt)
            .put("likes", likes)
            .toString(1)
    }
}
