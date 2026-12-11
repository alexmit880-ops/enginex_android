package com.subq.enginex

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

data class Station(
    val id: String,
    val title: String,
    val subtitle: String,
    val streamUrl: String,
    val artworkUrl: String?,
) {
    override fun toString(): String =
        if (subtitle.isEmpty()) title else "$title · $subtitle"
}

fun Station.toMediaItem(): MediaItem {
    val meta = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(subtitle.ifEmpty { null })
        .setDisplayTitle(title)
        .setIsPlayable(true)
    artworkUrl?.takeIf { it.isNotBlank() }?.let { meta.setArtworkUri(Uri.parse(it)) }
    return MediaItem.Builder()
        .setMediaId(id)
        .setUri(streamUrl)
        .setMediaMetadata(meta.build())
        .build()
}

object Catalog {
    const val ROOT_ID = "root"
    const val CAT_RADIO = "cat:radio_top"
    const val CAT_SOMA = "cat:somafm"

    val somaFm: List<Station> = listOf(
        Station("somafm:groovesalad", "SomaFM Groove Salad", "SomaFM · электроника", "https://ice1.somafm.com/groovesalad-128-mp3", null),
        Station("somafm:lush", "SomaFM Lush", "SomaFM · чил", "https://ice1.somafm.com/lush-128-mp3", null),
        Station("somafm:dronezone", "SomaFM Drone Zone", "SomaFM · эмбиент", "https://ice1.somafm.com/dronezone-128-mp3", null),
        Station("somafm:secretagent", "SomaFM Secret Agent", "SomaFM · лаунж", "https://ice1.somafm.com/secretagent-128-mp3", null),
        Station("somafm:illstreet", "SomaFM Illinois Street Lounge", "SomaFM · лаунж", "https://ice1.somafm.com/illstreet-128-mp3", null),
    )

    @Volatile
    var radioTop: List<Station> = emptyList()
        private set

    @Volatile
    private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            radioTop = fetchRadioBrowserTop()
            loaded = true
        }
    }

    private fun fetchRadioBrowserTop(): List<Station> {
        val out = mutableListOf<Station>()
        try {
            val url = URL(
                "https://de1.api.radio-browser.info/json/stations/topvote/60" +
                    "?hidebroken=true&order=votes&reverse=true"
            )
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("User-Agent", "EngineXAndroid/0.1")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val arr = JSONArray(text)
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
        } catch (e: Exception) {
            // сеть недоступна: каталог останется только из SomaFM
        }
        return out
    }

    fun rootItem(): MediaItem =
        MediaItem.Builder()
            .setMediaId(ROOT_ID)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("EngineX")
                    .setFolderType(MediaMetadata.FOLDER_TYPE_MIXED)
                    .setIsPlayable(false)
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
                    .build()
            )
            .build()

    fun childrenOf(mediaId: String): List<MediaItem> = when (mediaId) {
        ROOT_ID -> listOf(
            categoryItem(CAT_RADIO, "Радио Live (топ-60)"),
            categoryItem(CAT_SOMA, "SomaFM"),
        )
        CAT_RADIO -> radioTop.map { it.toMediaItem() }
        CAT_SOMA -> somaFm.map { it.toMediaItem() }
        else -> emptyList()
    }

    fun itemById(mediaId: String): MediaItem? = when (mediaId) {
        ROOT_ID -> rootItem()
        CAT_RADIO, CAT_SOMA -> childrenOf(ROOT_ID).firstOrNull { it.mediaId == mediaId }
        else -> (radioTop + somaFm).firstOrNull { it.id == mediaId }?.toMediaItem()
    }

    fun search(query: String): List<MediaItem> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return (radioTop + somaFm)
            .filter { it.title.lowercase().contains(q) || it.subtitle.lowercase().contains(q) }
            .map { it.toMediaItem() }
    }
}
