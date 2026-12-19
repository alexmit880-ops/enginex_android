package com.subq.enginex

import org.json.JSONArray
import org.json.JSONObject

/** Подписка на автора (зеркало десктопных author subscriptions). */
data class AuthorSub(val source: String, val name: String, val id: String)

object AuthorSubscriptions {

    fun matches(a: AuthorSub, b: AuthorSub): Boolean {
        if (a.source != b.source) return false
        if (a.id.isNotBlank() && b.id.isNotBlank()) return a.id == b.id
        return a.name.trim().lowercase() == b.name.trim().lowercase()
    }

    /** (новый список, добавлен ли). Повторный вызов тем же автором — отписка. */
    fun toggle(list: List<AuthorSub>, sub: AuthorSub): Pair<List<AuthorSub>, Boolean> {
        val out = mutableListOf<AuthorSub>()
        var removed = false
        for (s in list) {
            if (matches(s, sub)) {
                removed = true
                continue
            }
            out.add(s)
        }
        return if (removed) out to false else (out + sub) to true
    }

    fun parse(text: String?): List<AuthorSub> {
        if (text.isNullOrBlank()) return emptyList()
        val arr = try {
            JSONArray(text)
        } catch (e: Exception) {
            return emptyList()
        }
        val out = mutableListOf<AuthorSub>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name")
            val id = o.optString("id")
            if (name.isBlank() && id.isBlank()) continue
            out.add(
                AuthorSub(
                    source = o.optString("source").ifBlank { "youtube" },
                    name = name,
                    id = id,
                )
            )
        }
        return out
    }

    fun toJson(list: List<AuthorSub>): String {
        val arr = JSONArray()
        for (s in list) {
            arr.put(
                JSONObject()
                    .put("source", s.source)
                    .put("name", s.name)
                    .put("id", s.id)
            )
        }
        return arr.toString()
    }

    /** Подписка из станции; null, если автора не определить. */
    fun subFromStation(st: Station): AuthorSub? {
        val name = Catalog.artistOf(st).substringBefore(",").trim()
        if (name.isBlank()) return null
        val source = if (st.id.startsWith("rutube:")) "rutube" else "youtube"
        // У станций Android нет author_id: у Rutube сопоставление по имени.
        return AuthorSub(source = source, name = name, id = "")
    }

    /** Круговая выдача по авторам: 1-й трек каждого, затем 2-й и т.д. */
    fun interleave(perAuthor: List<List<Station>>): List<Station> {
        val out = mutableListOf<Station>()
        var idx = 0
        var active = true
        while (active) {
            active = false
            for (tracks in perAuthor) {
                if (idx < tracks.size) {
                    out.add(tracks[idx])
                    active = true
                }
            }
            idx++
        }
        return out
    }

    /** ID плейлиста из ссылки YouTube (list= / /playlist/) или голого ID. */
    fun extractPlaylistId(text: String): String {
        val t = text.trim()
        if (t.isEmpty()) return ""
        Regex("[?&]list=([A-Za-z0-9_-]+)").find(t)?.let { return it.groupValues[1] }
        Regex("/playlist/([A-Za-z0-9_-]+)").find(t)?.let { return it.groupValues[1] }
        if (Regex("^(PL|OLAK|RD|UU|LL)[A-Za-z0-9_-]*$").matches(t)) return t
        return ""
    }
}
