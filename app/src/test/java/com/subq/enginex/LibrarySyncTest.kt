package com.subq.enginex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LibrarySyncTest {

    private fun entry(state: String, ts: String, title: String = "") =
        LibrarySync.Entry(state = state, ts = ts, title = title)

    @Test
    fun parse_reads_valid_file() {
        val text = """
            {"version":1,"updated_at":"2026-01-01T10:00:00","likes":{
              "youtube:a":{"state":"like","ts":"2026-01-01T10:00:00","title":"A"},
              "youtube:b":{"state":"none","ts":"2026-01-02T10:00:00"}}}
        """.trimIndent()
        val parsed = LibrarySync.parse(text)
        assertEquals(setOf("youtube:a", "youtube:b"), parsed.keys)
        assertEquals("like", parsed.getValue("youtube:a").state)
        assertEquals("A", parsed.getValue("youtube:a").title)
    }

    @Test
    fun parse_rejects_wrong_version_and_bad_state() {
        val wrongVersion = """{"version":99,"likes":{"youtube:a":{"state":"like"}}}"""
        assertTrue(LibrarySync.parse(wrongVersion).isEmpty())
        val badState = """{"version":1,"likes":{"youtube:a":{"state":"huh"}}}"""
        assertTrue(LibrarySync.parse(badState).isEmpty())
        assertTrue(LibrarySync.parse("{not json").isEmpty())
        assertTrue(LibrarySync.parse(null).isEmpty())
    }

    @Test
    fun merge_prefers_newer_entry() {
        val local = mapOf("youtube:a" to entry("like", "2026-01-01T10:00:00"))
        val remote = mapOf("youtube:a" to entry("dislike", "2026-01-02T10:00:00"))
        assertEquals("dislike", LibrarySync.merge(local, remote).getValue("youtube:a").state)
    }

    @Test
    fun merge_tombstone_removes_like() {
        val local = mapOf("youtube:a" to entry("like", "2026-01-01T10:00:00"))
        val remote = mapOf("youtube:a" to entry("none", "2026-01-03T10:00:00"))
        assertEquals("none", LibrarySync.merge(local, remote).getValue("youtube:a").state)
    }

    @Test
    fun merge_local_wins_ties() {
        val local = mapOf("youtube:a" to entry("like", "2026-01-01T10:00:00"))
        val remote = mapOf("youtube:a" to entry("none", "2026-01-01T10:00:00"))
        assertEquals("like", LibrarySync.merge(local, remote).getValue("youtube:a").state)
    }

    @Test
    fun id_translation_youtube_prefix() {
        assertEquals("youtube:abc123", LibrarySync.toSyncKey("yt:abc123"))
        assertEquals("yt:abc123", LibrarySync.toFavId("youtube:abc123"))
        // круг в обе стороны
        assertEquals("yt:abc123", LibrarySync.toFavId(LibrarySync.toSyncKey("yt:abc123")))
        assertEquals("youtube:abc123", LibrarySync.toSyncKey(LibrarySync.toFavId("youtube:abc123")))
        // прочие id не трогаем
        assertEquals("radio:tv:x", LibrarySync.toSyncKey("radio:tv:x"))
        assertEquals("radio:tv:x", LibrarySync.toFavId("radio:tv:x"))
        assertEquals("rutube:7", LibrarySync.toSyncKey("rutube:7"))
        assertEquals("soundcloud:42", LibrarySync.toFavId("soundcloud:42"))
    }

    @Test
    fun build_and_parse_roundtrip() {
        val merged = linkedMapOf(
            "youtube:a" to entry("like", "2026-01-01T10:00:00", title = "A"),
            "radio:tv:x" to entry("dislike", "2026-01-02T10:00:00"),
        )
        val parsed = LibrarySync.parse(LibrarySync.build(merged, "2026-01-03T10:00:00"))
        assertEquals(merged.keys, parsed.keys)
        assertEquals("A", parsed.getValue("youtube:a").title)
        assertEquals("dislike", parsed.getValue("radio:tv:x").state)
    }
}
