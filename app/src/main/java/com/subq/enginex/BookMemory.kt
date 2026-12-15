package com.subq.enginex

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Память аудиокниг: что начал слушать, на какой главе и где остановился. */
object BookMemory {
    private const val PREFS = "enginex_books_memory"
    private const val KEY = "books"
    private const val LIMIT = 20

    data class Entry(
        val identifier: String,
        val title: String,
        val creator: String,
        val artwork: String?,
        val lastFileId: String,
        val lastFileTitle: String,
        val positionMs: Long,
        val updatedAt: Long,
    )

    fun record(
        ctx: Context,
        identifier: String,
        title: String,
        creator: String,
        artwork: String?,
        fileId: String,
        fileTitle: String,
    ) {
        val list = load(ctx).filterNot { it.identifier == identifier }.toMutableList()
        val old = load(ctx).firstOrNull { it.identifier == identifier }
        list.add(
            0,
            Entry(
                identifier, title, creator, artwork,
                fileId, fileTitle, old?.positionMs ?: 0L, System.currentTimeMillis(),
            )
        )
        save(ctx, list.take(LIMIT))
    }

    /** Позиция из плеера: находим книгу по файлу главы и обновляем место. */
    fun updatePosition(ctx: Context, fileId: String, positionMs: Long) {
        val list = load(ctx)
        val i = list.indexOfFirst { it.lastFileId == fileId }
        if (i < 0) return
        list[i] = list[i].copy(positionMs = positionMs, updatedAt = System.currentTimeMillis())
        save(ctx, list)
    }

    fun byIdentifier(ctx: Context, identifier: String): Entry? =
        load(ctx).firstOrNull { it.identifier == identifier }

    fun list(ctx: Context): List<Entry> = load(ctx)

    fun remove(ctx: Context, identifier: String) {
        save(ctx, load(ctx).filterNot { it.identifier == identifier })
    }

    private fun load(ctx: Context): MutableList<Entry> {
        val out = mutableListOf<Entry>()
        try {
            val text = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
                ?: return out
            val arr = JSONArray(text)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(
                    Entry(
                        o.optString("id"),
                        o.optString("title"),
                        o.optString("creator"),
                        o.optString("art").takeIf { it.isNotEmpty() },
                        o.optString("fileId"),
                        o.optString("fileTitle"),
                        o.optLong("pos"),
                        o.optLong("ts"),
                    )
                )
            }
        } catch (e: Exception) {
            android.util.Log.w("EngineXBooks", "memory load failed: ${e.message}")
        }
        return out
    }

    private fun save(ctx: Context, list: List<Entry>) {
        val arr = JSONArray()
        for (e in list) {
            arr.put(
                JSONObject()
                    .put("id", e.identifier)
                    .put("title", e.title)
                    .put("creator", e.creator)
                    .put("art", e.artwork ?: "")
                    .put("fileId", e.lastFileId)
                    .put("fileTitle", e.lastFileTitle)
                    .put("pos", e.positionMs)
                    .put("ts", e.updatedAt)
            )
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }
}
