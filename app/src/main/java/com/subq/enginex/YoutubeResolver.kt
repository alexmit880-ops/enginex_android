package com.subq.enginex

import android.util.Log
import okhttp3.Dns
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * DNS через DoH (dns.google): мобильные/провайдерские DNS в этой сети
 * youtube.com не резолвят вовсе, а системный ДэНС-фильтр / троттлинг
 * ломает запросы. Если DoH недоступен — откат на системный DNS.
 * Для не-YouTube хостов сразу используется системный DNS (латентность
 * на каждый сегмент потока не нужна), ответы кэшируются.
 */
internal class DohDns : Dns {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, List<InetAddress>>()

    override fun lookup(hostname: String): List<InetAddress> {
        cache[hostname]?.let { return it }
        val needsDoh = hostname.contains("googlevideo") || hostname.contains("youtube") ||
            hostname.contains("ytimg") || hostname.contains("ggpht") || hostname.contains("google")
        if (!needsDoh) return Dns.SYSTEM.lookup(hostname)
        try {
            val url = URL("https://dns.google/resolve?name=$hostname&type=A")
            val conn = url.openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 8_000
            conn.readTimeout = 8_000
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val answer = JSONObject(text).optJSONArray("Answer") ?: JSONArray()
            val out = mutableListOf<InetAddress>()
            for (i in 0 until answer.length()) {
                val data = answer.optJSONObject(i)?.optString("data").orEmpty()
                val ip = parseIpv4(data) ?: continue
                out.add(InetAddress.getByAddress(hostname, ip))
            }
            if (out.isNotEmpty()) {
                cache[hostname] = out
                return out
            }
        } catch (e: Exception) {
            Log.e("EngineXYT", "DoH lookup $hostname failed: ${e.message}")
        }
        return Dns.SYSTEM.lookup(hostname)
    }

    private fun parseIpv4(text: String): ByteArray? {
        val parts = text.trim().split(".")
        if (parts.size != 4) return null
        val nums = parts.map { it.toIntOrNull() ?: return null }
        if (nums.any { it !in 0..255 }) return null
        return ByteArray(4) { nums[it].toByte() }
    }
}

/** Downloader для NewPipeExtractor поверх OkHttp с DoH-DNS. */
private class OkHttpDownloader : Downloader() {
    private val client = OkHttpClient.Builder()
        // системный DNS: DoH-ответы dns.google в туннеле дают IP, которые режутся (ECONNREFUSED)
        .dns(Dns.SYSTEM)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    override fun execute(request: Request): Response {
        // без query-строки: в ней бывают подписи и токены
        Log.e("EngineXYT", "REQ ${request.httpMethod()} ${request.url().substringBefore('?').take(110)}")
        val urlStr = request.url()
        val isDomainCheck = request.httpMethod() == "GET" && (
            urlStr == "https://www.youtube.com" || urlStr == "https://www.youtube.com/" ||
                urlStr.startsWith("https://www.youtube.com/sw.js") ||
                urlStr.startsWith("https://www.youtube.com/results?search_query=&ucbcb=1")
            )
        if (isDomainCheck) {
            // NewPipe качает главную страницу для проверки custom-domain
            // и версии клиента; в этой сети она ползёт минутами. Отдаём
            // минимальный валидный ответ (версия клиента — из ytInitialData).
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
            // innertube на www.youtube.com в этой сети режут по SNI;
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
 * Резолвер YouTube без посредников: поиск и аудио-стримы через
 * NewPipeExtractor (как в NewPipe/LibreTube). Публичные инстансы
 * Invidious/Piped из сети телефона часто недоступны — это запасной путь.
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
}
