package com.subq.enginex

import android.util.Log
import okhttp3.Dns
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.URL

/**
 * DNS через DoH (dns.google): обходит/проверяет системный DNS в сетях, где
 * youtube.com и резолверы блокируются провайдером/файрволом. Если DoH
 * недоступен — откат на системный DNS.
 * Для не-YouTube хостов (и Steam, и т.п.) используется системный DNS.
 *
 * Живёт в main (не во flavor full): используется общим сетевым кодом
 * PlaybackService и EngineXVideoProjectionService.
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
