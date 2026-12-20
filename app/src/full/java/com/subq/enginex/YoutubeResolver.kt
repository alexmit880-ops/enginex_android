package com.subq.enginex

import android.util.Log
import okhttp3.Dns
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.concurrent.TimeUnit

/** Downloader для NewPipeExtractor поверх OkHttp. */
private class OkHttpDownloader : Downloader() {
    private val client = OkHttpClient.Builder()
        // Системный DNS: DoH-ответы dns.google в крупных сетях IP, бывает режутся (ECONNREFUSED)
        .dns(Dns.SYSTEM)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    override fun execute(request: Request): Response {
        // Без query-параметров: в лог пишется только путь к токену
        Log.e("EngineXYT", "REQ ${request.httpMethod()} ${request.url().substringBefore('?').take(110)}")
        val urlStr = request.url()
        val isDomainCheck = request.httpMethod() == "GET" && (
            urlStr == "https://www.youtube.com" || urlStr == "https://www.youtube.com/" ||
                urlStr.startsWith("https://www.youtube.com/sw.js") ||
                urlStr.startsWith("https://www.youtube.com/results?search_query=&ucbcb=1")
            )
        if (isDomainCheck) {
            // NewPipe делает проверку доступности через проверку custom-domain
            // и поиска ссылки; у нас оба запроса легальны. Отдаём
            // минимальный ответ-заглушку (дальше парсинг - из ytInitialData).
            Log.e("EngineXYT", "SHORTCIRCUIT root fetch")
            val headers = mapOf(
                "set-cookie" to listOf("VISITOR_INFO1_LIVE=EngineXFake; path=/; domain=.youtube.com"),
                "content-type" to listOf("text/html; charset=utf-8"),
            )
            val body = if (urlStr.startsWith("https://www.youtube.com/results")) {
                "<html><body><script>var ytInitialData = " +
                    "{\"responseContext\":{\"serviceTrackingParams\":[" +
                    "{\"service\":\"CSI\",\"params\":[{\"key\":\"cver\",\"value\":\"2.20251211.09.00\"}]}]}," +
                    "\"contents\":{\"twoColumnSearchResultsRenderer\":{}}};" +
                    "</script></body></html>"
            } else {
                "<html><head><link rel=\"canonical\" href=\"https://www.youtube.com/\">" +
                    "</head><body></body></html>"
            }
            return Response(200, "OK", headers, body, urlStr)
        }
        try {
            // innertube на www.youtube.com с этого региона не роутится по SNI;
            // тот же API живёт на youtubei.googleapis.com
            val effectiveUrl = urlStr.replace(
                "https://www.youtube.com/youtubei/",
                "https://youtubei.googleapis.com/youtubei/",
            )
            val builder = okhttp3.Request.Builder().url(effectiveUrl)
            val hdrs = request.headers() ?: emptyMap()
            hdrs.forEach { (name, values) ->
                values.forEach { builder.addHeader(name, it) }
            }
            if (!hdrs.containsKey("User-Agent")) {
                builder.header(
                    "User-Agent",
                    "com.google.android.youtube/19.09.37 (Linux; U; Android 14) gzip",
                )
            }
            val data = request.dataToSend()
            if (request.httpMethod() == "GET" || data == null) {
                builder.method(request.httpMethod(), null)
            } else {
                val ct: MediaType? = hdrs["Content-Type"]?.firstOrNull()?.toMediaTypeOrNull()
                builder.method(request.httpMethod(), data.toRequestBody(ct))
            }
            val resp = client.newCall(builder.build()).execute()
            val text = resp.body?.string() ?: ""
            val headers = resp.headers.toMultimap()
            Log.e("EngineXYT", "RESP ${resp.code} len=${text.length} host=${resp.request.url.host}")
            return Response(resp.code, resp.message, headers, text, resp.request.url.toString())
        } catch (e: Exception) {
            Log.e("EngineXYT", "EXEC FAIL ${e.javaClass.simpleName}: ${e.message} cause=${e.cause}")
            throw e
        }
    }
}

/**
 * Обёртка над YouTube через NewPipeExtractor (форк-совместимо с NewPipe/LibreTube).
 * Резолв только этого Invidious/Piped-источника — на поиск и не влияет:
 * поиск уходит в Catalog через innertube/Invidious/Rutube.
 *
 * Только для flavor `full` (GPL-3.0). В flavor `store` используется заглушка
 * из src/store (без NewPipeExtractor в зависимостях).
 */
object YoutubeResolver {

    @Volatile
    private var inited = false

    private fun ensureInit() {
        if (inited) return
        synchronized(this) {
            if (inited) return
            NewPipe.init(OkHttpDownloader())
            inited = true
            Log.e("EngineXYT", "NewPipeExtractor init done")
        }
    }

    fun search(query: String): List<Station> {
        ensureInit()
        Log.e("EngineXYT", "search start: $query")
        val service = NewPipe.getServices().firstOrNull {
            it.serviceInfo.name.equals("YouTube", ignoreCase = true)
        } ?: NewPipe.getService(0)
        val handler = service.searchQHFactory.fromQuery(query)
        val extractor = service.getSearchExtractor(handler)
        extractor.fetchPage()
        val out = mutableListOf<Station>()
        for (item in extractor.initialPage.items) {
            if (item !is StreamInfoItem) continue
            val url = item.url ?: continue
            val vid = url.substringAfter("v=", "").substringBefore("&")
            val title = item.name?.trim().orEmpty()
            if (vid.isEmpty() || title.isEmpty()) continue
            val thumb = item.thumbnails?.maxByOrNull { it.width }?.url
            out.add(
                Station(
                    id = "yt:$vid",
                    title = title,
                    subtitle = item.uploaderName ?: "",
                    streamUrl = "",
                    artworkUrl = thumb,
                )
            )
        }
        Log.e("EngineXYT", "search '$query': ${out.size} items")
        return out
    }

    fun resolveAudio(videoId: String): String? {
        ensureInit()
        val info = StreamInfo.getInfo("https://www.youtube.com/watch?v=$videoId")
        val best = info.audioStreams.maxByOrNull { it.averageBitrate }
        Log.e(
            "EngineXYT",
            "resolve $videoId: streams=${info.audioStreams.size} best=${best?.averageBitrate}kbps",
        )
        return best?.content
    }

    /**
     * Дорожки напрямую через NewPipe (обход Invidious): (видео, аудио для мерджа, хост).
     * Видео — лучшее только-видео до 1080p или muxed; аудио — лучший поток.
     */
    fun resolveVideoTracks(videoId: String): Triple<String?, String?, String?> {
        ensureInit()
        val info = StreamInfo.getInfo("https://www.youtube.com/watch?v=$videoId")
        fun heightOf(res: String?): Int =
            res?.substringAfter("x", "")?.filter { it.isDigit() }?.toIntOrNull() ?: 0
        val audioBest = info.audioStreams.maxByOrNull { it.averageBitrate }
        val videoOnly = info.videoOnlyStreams
            .filter { !it.content.isNullOrEmpty() }
            .maxByOrNull { heightOf(it.resolution) }
        val muxed = info.videoStreams
            .filter { !it.isVideoOnly && !it.content.isNullOrEmpty() }
            .maxByOrNull { heightOf(it.resolution) }
        val vH = heightOf(videoOnly?.resolution)
        val mH = heightOf(muxed?.resolution)
        Log.e(
            "EngineXYT",
            "np tracks $videoId: vOnly=$vH muxed=$mH audio=${audioBest?.averageBitrate}kbps",
        )
        return when {
            videoOnly != null && audioBest != null && vH >= mH ->
                Triple(videoOnly.content, audioBest.content, "newpipe")
            muxed != null -> Triple(muxed.content, null, "newpipe")
            videoOnly != null -> Triple(videoOnly.content, audioBest?.content, "newpipe")
            else -> Triple(null, null, "newpipe")
        }
    }
}
