package com.subq.enginex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LyricsLookupTest {

    @Test
    fun clean_title_strips_brackets_and_suffixes() {
        assertEquals("Song", LyricsLookup.cleanLyricsTitle("Song (Official Video)"))
        assertEquals("Song", LyricsLookup.cleanLyricsTitle("Song [Official Audio]"))
        assertEquals("Song", LyricsLookup.cleanLyricsTitle("Song - Official Video"))
        assertEquals("Song", LyricsLookup.cleanLyricsTitle("Song - HD"))
        assertEquals("My Song", LyricsLookup.cleanLyricsTitle("  My   Song  "))
    }

    @Test
    fun parse_get_synced_stripped_or_plain() {
        val synced = """{"syncedLyrics":"[00:01.00]line one\n[00:02.00]line two","plainLyrics":"P"}"""
        assertEquals("line one\nline two", LyricsLookup.parseLrcLibObject(synced))
        assertEquals("P", LyricsLookup.parseLrcLibObject("""{"plainLyrics":"  P  "}"""))
        assertEquals("", LyricsLookup.parseLrcLibObject("garbage"))
        assertEquals("", LyricsLookup.parseLrcLibObject(null))
    }

    @Test
    fun search_duration_and_artist_filter() {
        val items = """
            [
              {"trackName":"Song","artistName":"Singer","duration":300,"plainLyrics":"wrong dur"},
              {"trackName":"Song","artistName":"Other","duration":200,"plainLyrics":"wrong artist"},
              {"trackName":"Song","artistName":"Singer","duration":201,"plainLyrics":"right"}
            ]
        """.trimIndent()
        // запрос: 200 c; первый отклонён по длительности (>5 c), второй по автору
        assertEquals(
            "right",
            LyricsLookup.parseLrcLibSearch(items, "Singer", "Song", 200),
        )
    }

    @Test
    fun fetch_chain_get_then_search_then_ovh() {
        val calls = mutableListOf<String>()
        val get: (String) -> String? = { url ->
            calls.add(url)
            when {
                url.contains("/api/get?") -> null
                url.contains("/api/search?track_name=") ->
                    """[{"trackName":"Song","artistName":"Singer","duration":100,"plainLyrics":"from search"}]"""
                else -> null
            }
        }
        val text = LyricsLookup.fetchLyrics("Song (Official Video)", "Singer", 100, get)
        assertEquals("from search", text)
        assertTrue(calls[0].contains("track_name=Song"))
        assertTrue(!calls[0].contains("Official"))

        val ovh = LyricsLookup.fetchLyrics("Song", "Singer", 0) { url ->
            if (url.contains("lyrics.ovh")) """{"lyrics":"ovh text"}""" else null
        }
        assertEquals("ovh text", ovh)
        assertEquals("", LyricsLookup.fetchLyrics("Song", "Singer", 0) { null })
    }
}
