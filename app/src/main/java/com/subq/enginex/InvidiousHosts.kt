package com.subq.enginex

import org.json.JSONArray

/**
 * Чистая логика удалённого списка инстансов Invidious (без сети и prefs,
 * тестируется юнит-тестами). Источник списка: https://api.invidious.io/instances.json
 */
object InvidiousHosts {
    /** Разбор instances.json: только https-хосты с включённым api, без дублей. */
    fun parseInstances(text: String?): List<String> {
        if (text.isNullOrBlank()) return emptyList()
        val arr = try {
            JSONArray(text)
        } catch (e: Exception) {
            return emptyList()
        }
        val out = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val entry = arr.optJSONArray(i) ?: continue
            val domain = entry.optString(0).trim().trimEnd('/')
            val meta = entry.optJSONObject(1) ?: continue
            if (domain.isEmpty() || domain.contains(' ')) continue
            if (meta.optString("type", "https") != "https") continue
            if (meta.has("api") && !meta.optBoolean("api", true)) continue
            out.add("https://$domain")
        }
        return out.toList()
    }

    /** Порядок проб: рабочий хост первым, затем захардкоженные, затем удалённые; без дублей. */
    fun mergeHosts(good: String?, hardcoded: List<String>, discovered: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        if (!good.isNullOrEmpty()) out.add(good)
        out.addAll(hardcoded)
        out.addAll(discovered)
        return out.toList()
    }
}
