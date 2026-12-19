package com.subq.enginex

import android.util.Log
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
        // Неизвестные скалярные поля будущих версий формата: сохраняем как есть,
        // чтобы старая версия приложения их не стирала при перезаписи файла.
        val extra: Map<String, Any> = emptyMap(),
    )

    private val KNOWN_FIELDS = setOf("state", "ts", "title", "artist", "source", "kind", "tags")

    fun extrasOf(o: JSONObject): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        for (key in o.keys()) {
            if (key in KNOWN_FIELDS) continue
            val value = o.opt(key)
            if (value is String || value is Number || value is Boolean) out[key] = value
        }
        return out
    }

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
            extra = extrasOf(o),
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

    /** Метку из далёкого будущего (сильно рассинхронизированные часы) поджимаем к сейчас. */
    private fun clampFutureTs(ts: String): String {
        val moment = try {
            LocalDateTime.parse(ts, TS)
        } catch (e: Exception) {
            return ts
        }
        val now = LocalDateTime.now()
        return if (moment.isAfter(now.plusDays(1))) {
            val clamped = now.format(TS)
            Log.w("EngineXSync", "clamped future ts $ts -> $clamped")
            clamped
        } else {
            ts
        }
    }

    /** Версия формата в тексте файла (null - не читается или поля нет). */
    fun fileVersion(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        val root = try {
            JSONObject(text)
        } catch (e: Exception) {
            return null
        }
        if (!root.has("version") || root.isNull("version")) return null
        return root.optInt("version", -1).takeIf { it >= 0 }
    }

    private fun rankOf(e: Entry): Int = when (e.state) {
        "like" -> 2
        "dislike" -> 1
        else -> 0
    }

    /**
     * Детерминированный порядок записей (ts, ранг состояния, метаданные):
     * одинаков на всех устройствах, поэтому при равных метках копии не расходятся.
     */
    private fun compareEntries(a: Entry, b: Entry): Int {
        var c = a.ts.compareTo(b.ts)
        if (c != 0) return c
        c = rankOf(a).compareTo(rankOf(b))
        if (c != 0) return c
        c = a.title.compareTo(b.title)
        if (c != 0) return c
        c = a.artist.compareTo(b.artist)
        if (c != 0) return c
        c = a.source.compareTo(b.source)
        if (c != 0) return c
        c = a.kind.compareTo(b.kind)
        if (c != 0) return c
        return a.tags.compareTo(b.tags)
    }

    /** Слияние: побеждает более свежий ts; при равенстве - больший ранг записи (детерминированно). */
    fun merge(
        local: Map<String, Entry>,
        remote: Map<String, Entry>,
    ): LinkedHashMap<String, Entry> {
        val merged = LinkedHashMap<String, Entry>()
        for (entries in listOf(remote, local)) {
            for ((key, entry) in entries) {
                if (entry.state !in STATES || key.isEmpty()) continue
                val clamped = entry.copy(ts = clampFutureTs(entry.ts))
                val old = merged[key]
                if (old == null || compareEntries(clamped, old) >= 0) merged[key] = clamped
            }
        }
        return merged
    }

    /** Подписки одним списком с меткой времени (LWW целиком). null — секции нет/битая. */
    fun parseSubs(text: String?): Pair<Long, List<AuthorSub>>? {
        if (text.isNullOrBlank()) return null
        val root = try {
            JSONObject(text)
        } catch (e: Exception) {
            return null
        }
        val subs = root.optJSONObject("subs") ?: return null
        val ts = subs.optLong("ts", 0L)
        val arr = subs.optJSONArray("items") ?: return ts to emptyList()
        val items = mutableListOf<AuthorSub>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name").trim()
            val id = o.optString("id").trim()
            if (name.isEmpty() && id.isEmpty()) continue
            items.add(AuthorSub(o.optString("source").ifEmpty { "youtube" }, name, id))
        }
        return ts to items
    }

    /** Слияние подписок: побеждает список с большим ts; при равенстве — локальный. */
    fun mergeSubs(
        local: Pair<Long, List<AuthorSub>>,
        remote: Pair<Long, List<AuthorSub>>?,
    ): Pair<Long, List<AuthorSub>> {
        if (remote == null) return local
        return if (remote.first > local.first) remote else local
    }

    /** Закладки аудиокниг: {bookUrl: [глава, позиция мс, метка мс, название]}. */
    fun parseBooks(text: String?): Map<String, Audiokniga.AkProgress> {
        if (text.isNullOrBlank()) return emptyMap()
        val root = try {
            JSONObject(text)
        } catch (e: Exception) {
            return emptyMap()
        }
        val books = root.optJSONObject("books") ?: return emptyMap()
        val out = mutableMapOf<String, Audiokniga.AkProgress>()
        val keys = books.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val arr = books.optJSONArray(k) ?: continue
            if (arr.length() >= 2) {
                out[k] = Audiokniga.AkProgress(
                    arr.optInt(0), arr.optInt(1),
                    if (arr.length() > 2) arr.optLong(2) else 0L,
                    if (arr.length() > 3) arr.optString(3) else "",
                )
            }
        }
        return out
    }

    /** Сборка файла в том же формате, что пишет десктоп. */
    fun build(
        merged: Map<String, Entry>,
        updatedAt: String = now(),
        subs: Pair<Long, List<AuthorSub>>? = null,
        books: Map<String, Audiokniga.AkProgress>? = null,
    ): String {
        val likes = JSONObject()
        for (key in merged.keys.sorted()) {
            val e = merged.getValue(key)
            val obj = JSONObject()
                .put("state", e.state)
                .put("ts", e.ts)
                .put("title", e.title)
                .put("artist", e.artist)
                .put("source", e.source)
                .put("kind", e.kind)
                .put("tags", e.tags)
            for ((extraKey, extraValue) in e.extra) obj.put(extraKey, extraValue)
            likes.put(key, obj)
        }
        val root = JSONObject()
            .put("version", VERSION)
            .put("updated_at", updatedAt)
            .put("likes", likes)
        if (subs != null) {
            val items = org.json.JSONArray()
            for (s in subs.second) {
                items.put(
                    JSONObject().put("source", s.source).put("name", s.name).put("id", s.id),
                )
            }
            root.put("subs", JSONObject().put("ts", subs.first).put("items", items))
        }
        if (books != null) {
            root.put("books", Audiokniga.booksToJsonObject(books))
        }
        return root.toString(1)
    }
}
