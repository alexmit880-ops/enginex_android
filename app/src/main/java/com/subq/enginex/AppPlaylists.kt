package com.subq.enginex

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class AppPlaylist(
    val id: String,
    val name: String,
    val pinned: Boolean,
    val songs: List<Station>,
)

/**
 * Свои плейлисты приложения (не MediaStore): доступны на телефоне и в Android Auto.
 * Закреплённые показываются плитками на главном экране AA, а «быстрое добавление»
 * кладёт трек в один выбранный плейлист одним нажатием.
 */
object AppPlaylists {
    private const val FILE_NAME = "app_playlists.json"
    private const val PREFS = "enginex_playlists"
    private const val KEY_QUICK = "quick_id"
    const val DEFAULT_NAME = "Для машины"

    private fun file(context: Context): File = File(context.applicationContext.filesDir, FILE_NAME)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun all(context: Context): List<AppPlaylist> = read(context)

    @Synchronized
    fun byId(context: Context, id: String): AppPlaylist? = read(context).firstOrNull { it.id == id }

    @Synchronized
    fun create(context: Context, name: String, station: Station? = null): AppPlaylist {
        val clean = name.trim().ifEmpty { "Плейлист" }
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        val songs = listOfNotNull(station)
        val pl = AppPlaylist(id, clean, pinned = false, songs = songs)
        write(context, read(context) + pl)
        return pl
    }

    @Synchronized
    fun rename(context: Context, id: String, name: String) {
        val clean = name.trim().ifEmpty { return }
        write(context, read(context).map { if (it.id == id) it.copy(name = clean) else it })
    }

    @Synchronized
    fun delete(context: Context, id: String) {
        write(context, read(context).filterNot { it.id == id })
        if (prefs(context).getString(KEY_QUICK, null) == id) {
            prefs(context).edit().remove(KEY_QUICK).apply()
        }
    }

    @Synchronized
    fun togglePin(context: Context, id: String): Boolean {
        var nowPinned = false
        val updated = read(context).map {
            if (it.id == id) {
                nowPinned = !it.pinned
                it.copy(pinned = nowPinned)
            } else it
        }
        write(context, updated)
        return nowPinned
    }

    /** Плейлист для одного тапа «＋» в AA. */
    @Synchronized
    fun quickPlaylist(context: Context): AppPlaylist? {
        val list = read(context)
        val quickId = prefs(context).getString(KEY_QUICK, null)
        return list.firstOrNull { it.id == quickId }
            ?: list.firstOrNull { it.pinned }
            ?: list.firstOrNull()
    }

    fun quickPlaylistName(context: Context): String =
        quickPlaylist(context)?.name ?: DEFAULT_NAME

    @Synchronized
    fun setQuick(context: Context, id: String) {
        if (read(context).any { it.id == id }) {
            prefs(context).edit().putString(KEY_QUICK, id).apply()
        }
    }

    fun quickId(context: Context): String? =
        prefs(context).getString(KEY_QUICK, null)

    fun clearQuick(context: Context) {
        prefs(context).edit().remove(KEY_QUICK).apply()
    }

    fun pinned(context: Context): List<AppPlaylist> = all(context).filter { it.pinned }

    /**
     * Быстрое добавление: в выбранный/закреплённый/первый плейлист, а если плейлистов
     * ещё нет — создаёт «Для машины» и закрепляет. Возвращает (имя, добавлен ли новый).
     */
    @Synchronized
    fun quickAdd(context: Context, station: Station): Pair<String, Boolean> {
        val list = read(context).toMutableList()
        val quickId = prefs(context).getString(KEY_QUICK, null)
        var idx = list.indexOfFirst { it.id == quickId }
        if (idx < 0) idx = list.indexOfFirst { it.pinned }
        if (idx < 0 && list.isNotEmpty()) idx = 0
        if (idx < 0) {
            val id = UUID.randomUUID().toString().replace("-", "").take(12)
            val pl = AppPlaylist(id, DEFAULT_NAME, pinned = true, songs = listOf(station))
            write(context, listOf(pl))
            prefs(context).edit().putString(KEY_QUICK, id).apply()
            return pl.name to true
        }
        val pl = list[idx]
        if (pl.songs.any { it.id == station.id }) return pl.name to false
        list[idx] = pl.copy(songs = pl.songs + station)
        write(context, list)
        return pl.name to true
    }

    @Synchronized
    fun addStation(context: Context, playlistId: String, station: Station): Boolean {
        val list = read(context).toMutableList()
        val idx = list.indexOfFirst { it.id == playlistId }
        if (idx < 0) return false
        val pl = list[idx]
        if (pl.songs.any { it.id == station.id }) return false
        list[idx] = pl.copy(songs = pl.songs + station)
        write(context, list)
        return true
    }

    @Synchronized
    fun removeStation(context: Context, playlistId: String, stationId: String): Boolean {
        val list = read(context).toMutableList()
        val idx = list.indexOfFirst { it.id == playlistId }
        if (idx < 0) return false
        val pl = list[idx]
        val songs = pl.songs.filterNot { it.id == stationId }
        if (songs.size == pl.songs.size) return false
        list[idx] = pl.copy(songs = songs)
        write(context, list)
        return true
    }

    // ---------------- JSON ----------------

    private fun read(context: Context): List<AppPlaylist> {
        val f = file(context)
        if (!f.exists()) return emptyList()
        return try {
            val root = JSONObject(f.readText())
            val arr = root.optJSONArray("playlists") ?: JSONArray()
            val out = mutableListOf<AppPlaylist>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val songsArr = o.optJSONArray("songs") ?: JSONArray()
                val songs = mutableListOf<Station>()
                for (j in 0 until songsArr.length()) {
                    songsArr.optJSONObject(j)?.let { songs += stationFromJson(it) }
                }
                out += AppPlaylist(
                    id = o.optString("id"),
                    name = o.optString("name", "Плейлист"),
                    pinned = o.optBoolean("pinned", false),
                    songs = songs,
                )
            }
            out
        } catch (e: Exception) {
            android.util.Log.w("EngineXPlaylists", "read failed: ${e.message}")
            emptyList()
        }
    }

    private fun write(context: Context, list: List<AppPlaylist>) {
        try {
            val arr = JSONArray()
            for (pl in list) {
                val songsArr = JSONArray()
                for (st in pl.songs) songsArr.put(stationToJson(st))
                arr.put(
                    JSONObject()
                        .put("id", pl.id)
                        .put("name", pl.name)
                        .put("pinned", pl.pinned)
                        .put("songs", songsArr),
                )
            }
            val root = JSONObject().put("playlists", arr)
            val f = file(context)
            val tmp = File(f.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(f)) {
                f.writeText(root.toString())
                tmp.delete()
            }
        } catch (e: Exception) {
            android.util.Log.e("EngineXPlaylists", "write failed: ${e.message}")
        }
    }

    private fun stationToJson(st: Station): JSONObject = JSONObject()
        .put("id", st.id)
        .put("title", st.title)
        .put("subtitle", st.subtitle)
        .put("streamUrl", st.streamUrl)
        .put("artworkUrl", st.artworkUrl ?: "")
        .put("folder", st.folder)
        .put("group", st.group)
        .put("epgId", st.epgId)

    private fun stationFromJson(o: JSONObject): Station = Station(
        id = o.optString("id"),
        title = o.optString("title"),
        subtitle = o.optString("subtitle"),
        streamUrl = o.optString("streamUrl"),
        artworkUrl = o.optString("artworkUrl").ifBlank { null },
        folder = o.optString("folder"),
        group = o.optString("group"),
        epgId = o.optString("epgId"),
    )
}
