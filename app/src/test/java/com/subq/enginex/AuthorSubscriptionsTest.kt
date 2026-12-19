package com.subq.enginex

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AuthorSubscriptionsTest {

    private fun station(id: String, subtitle: String) = Station(
        id = id,
        title = "Title",
        subtitle = subtitle,
        streamUrl = "",
        artworkUrl = null,
    )

    @Test
    fun toggleAddRemoveByName() {
        val sub = AuthorSub("youtube", "A", "")
        val (addedList, added) = AuthorSubscriptions.toggle(emptyList(), sub)
        assertTrue(added)
        assertEquals(1, addedList.size)
        val (removedList, added2) = AuthorSubscriptions.toggle(
            addedList,
            AuthorSub("youtube", "a", "")
        )
        assertFalse(added2)
        assertTrue(removedList.isEmpty())
    }

    @Test
    fun rutubeMatchesByIdThenName() {
        val subs = listOf(AuthorSub("rutube", "Old", "42"))
        val (out, added) = AuthorSubscriptions.toggle(
            subs, AuthorSub("rutube", "New", "42")
        )
        assertFalse(added)
        assertTrue(out.isEmpty())
        val (out2, added2) = AuthorSubscriptions.toggle(
            subs, AuthorSub("rutube", "old", "")
        )
        assertFalse(added2)
        assertTrue(out2.isEmpty())
        val (out3, added3) = AuthorSubscriptions.toggle(
            subs, AuthorSub("youtube", "Old", "")
        )
        assertTrue(added3)
        assertEquals(2, out3.size)
    }

    @Test
    fun parseRoundtripAndGarbage() {
        val subs = listOf(AuthorSub("rutube", "C", "1"))
        assertEquals(subs, AuthorSubscriptions.parse(AuthorSubscriptions.toJson(subs)))
        assertEquals(emptyList<AuthorSub>(), AuthorSubscriptions.parse("{broken"))
        assertEquals(emptyList<AuthorSub>(), AuthorSubscriptions.parse(null))
        assertEquals(emptyList<AuthorSub>(), AuthorSubscriptions.parse("{\"a\":1}"))
        assertEquals(
            listOf(AuthorSub("youtube", "N", "")),
            AuthorSubscriptions.parse("""[{"x":1},{"name":"N"}]""")
        )
    }

    @Test
    fun subFromStationSources() {
        assertEquals(
            AuthorSub("youtube", "A", ""),
            AuthorSubscriptions.subFromStation(station("yt:v1", "A, B · 2024"))
        )
        assertEquals(
            AuthorSub("rutube", "Chan", ""),
            AuthorSubscriptions.subFromStation(station("rutube:v9", "Chan"))
        )
        assertNull(AuthorSubscriptions.subFromStation(station("yt:v2", "")))
    }

    @Test
    fun interleaveRoundRobin() {
        val a = station("yt:1", "A")
        val b = station("yt:2", "A")
        val c = station("yt:3", "B")
        assertEquals(
            listOf(a, c, b),
            AuthorSubscriptions.interleave(listOf(listOf(a, b), listOf(c)))
        )
        assertEquals(
            emptyList<Station>(),
            AuthorSubscriptions.interleave(listOf(emptyList(), emptyList()))
        )
    }

    @Test
    fun extractPlaylistIdCases() {
        assertEquals(
            "PL123abc_-X",
            AuthorSubscriptions.extractPlaylistId(
                "https://www.youtube.com/watch?v=abc&list=PL123abc_-X"
            )
        )
        assertEquals(
            "OLAK5uy_abc",
            AuthorSubscriptions.extractPlaylistId(
                "https://music.youtube.com/playlist?list=OLAK5uy_abc"
            )
        )
        assertEquals(
            "RD12345",
            AuthorSubscriptions.extractPlaylistId("https://youtu.be/x?list=RD12345")
        )
        assertEquals(
            "PLbareID123",
            AuthorSubscriptions.extractPlaylistId("  PLbareID123 ")
        )
        assertEquals("", AuthorSubscriptions.extractPlaylistId("привет"))
        assertEquals("", AuthorSubscriptions.extractPlaylistId(""))
    }

    @Test
    fun parseInvidiousVideosFixture() {
        val arr = JSONArray(
            """[
              {"videoId":"v1","title":"One","author":"Auth",
               "videoThumbnails":[{"url":"t1"}]},
              {"videoId":"","title":"Skip"},
              {"videoId":"v2","title":"Two","author":"Auth2"}
            ]"""
        )
        val out = Catalog.parseInvidiousVideos(arr, 30)
        assertEquals(2, out.size)
        assertEquals("yt:v1", out[0].id)
        assertEquals("Auth", out[0].subtitle)
        assertEquals("t1", out[0].artworkUrl)
        assertEquals("yt:v2", out[1].id)
    }
}
