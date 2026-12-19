package com.subq.enginex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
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
    fun merge_tie_break_deterministic() {
        // равные метки: решает ранг (like > dislike > none), одинаково с обеих сторон
        val like = mapOf("youtube:a" to entry("like", "2026-01-01T10:00:00"))
        val none = mapOf("youtube:a" to entry("none", "2026-01-01T10:00:00"))
        assertEquals("like", LibrarySync.merge(like, none).getValue("youtube:a").state)
        assertEquals("like", LibrarySync.merge(none, like).getValue("youtube:a").state)
    }

    @Test
    fun file_version_parsing() {
        assertEquals(1, LibrarySync.fileVersion("""{"version":1,"likes":{}}"""))
        assertEquals(2, LibrarySync.fileVersion("""{"version":2,"likes":{}}"""))
        assertEquals(null, LibrarySync.fileVersion("{}"))
        assertEquals(null, LibrarySync.fileVersion("{broken"))
        assertEquals(null, LibrarySync.fileVersion(null))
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

    @Test
    fun parse_preserves_unknown_fields() {
        val text =
            """{"version":1,"likes":{"youtube:a":{"state":"like","ts":"2026-01-01T10:00:00","custom":"x","future_num":3}}}"""
        val parsed = LibrarySync.parse(text)
        val entry = parsed.getValue("youtube:a")
        assertEquals("x", entry.extra["custom"])
        assertEquals(3, (entry.extra["future_num"] as Number).toInt())
        val reparsed = LibrarySync.parse(LibrarySync.build(parsed, "2026-01-02T10:00:00"))
        assertEquals("x", reparsed.getValue("youtube:a").extra["custom"])
    }

    @Test
    fun merge_clamps_far_future_ts() {
        val local = mapOf("youtube:a" to entry("like", "2000-01-01T00:00:00"))
        val remote = mapOf("youtube:a" to entry("dislike", "2999-01-01T00:00:00"))
        val merged = LibrarySync.merge(local, remote)
        assertEquals("dislike", merged.getValue("youtube:a").state)
        assertTrue(!merged.getValue("youtube:a").ts.startsWith("2999"))
    }

    @Test
    fun merge_tombstone_dislike() {
        val local = mapOf("youtube:a" to entry("dislike", "2026-01-01T10:00:00"))
        val remote = mapOf("youtube:a" to entry("none", "2026-01-02T10:00:00"))
        assertEquals("none", LibrarySync.merge(local, remote).getValue("youtube:a").state)
    }

    @Test
    fun contract_sample_parses() {
        val text = javaClass.getResourceAsStream("/contracts/enginex_library.sample.json")
            ?.bufferedReader()?.use { it.readText() }
        assertTrue(text != null)
        val parsed = LibrarySync.parse(text)
        assertEquals("like", parsed.getValue("youtube:contract001").state)
        assertEquals("dislike", parsed.getValue("youtube:contract002").state)
        assertEquals("none", parsed.getValue("youtube:contract003").state)
    }

    @Test
    fun subs_roundtrip_in_build() {
        val subs = 1_700_000_000_000L to listOf(
            AuthorSub("youtube", "Artist One", ""),
            AuthorSub("rutube", "Artist Two", "rutube:42"),
        )
        val text = LibrarySync.build(emptyMap(), subs = subs)
        assertEquals(subs, LibrarySync.parseSubs(text))
    }

    @Test
    fun subs_absent_returns_null() {
        org.junit.Assert.assertNull(LibrarySync.parseSubs(null))
        org.junit.Assert.assertNull(LibrarySync.parseSubs("junk"))
        org.junit.Assert.assertNull(LibrarySync.parseSubs(LibrarySync.build(emptyMap())))
    }

    @Test
    fun subs_merge_newer_wins() {
        val local = 100L to listOf(AuthorSub("youtube", "Local", ""))
        val newer = 200L to listOf(AuthorSub("youtube", "Remote", ""))
        val older = 50L to listOf(AuthorSub("youtube", "Old", ""))
        assertEquals(newer, LibrarySync.mergeSubs(local, newer))
        assertEquals(local, LibrarySync.mergeSubs(local, older))
        assertEquals(local, LibrarySync.mergeSubs(local, null))
    }

    @Test
    fun build_without_subs_omits_section() {
        val text = LibrarySync.build(emptyMap())
        org.junit.Assert.assertFalse(text.contains("\"subs\""))
    }
}
