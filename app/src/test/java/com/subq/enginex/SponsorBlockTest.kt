package com.subq.enginex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SponsorBlockTest {

    @Test
    fun parse_skip_only_sorted_merged() {
        val json = """
            [
              {"actionType":"skip","segment":[30,40]},
              {"actionType":"mute","segment":[10,12]},
              {"actionType":"skip","segment":[5,9]},
              {"segment":[8,11]},
              {"actionType":"skip","segment":[20,18]},
              {"actionType":"skip","segment":[-1,3]},
              {"actionType":"skip","segment":[50,60],"extra":1}
            ]
        """.trimIndent()
        assertEquals(
            listOf(
                SponsorBlock.Seg(5.0, 11.0),
                SponsorBlock.Seg(30.0, 40.0),
                SponsorBlock.Seg(50.0, 60.0),
            ),
            SponsorBlock.parseSegments(json),
        )
    }

    @Test
    fun parse_garbage_empty() {
        assertEquals(emptyList<SponsorBlock.Seg>(), SponsorBlock.parseSegments(null))
        assertEquals(emptyList<SponsorBlock.Seg>(), SponsorBlock.parseSegments(""))
        assertEquals(emptyList<SponsorBlock.Seg>(), SponsorBlock.parseSegments("{}"))
        assertEquals(emptyList<SponsorBlock.Seg>(), SponsorBlock.parseSegments("nope"))
    }

    @Test
    fun skip_target_boundaries() {
        val segs = listOf(SponsorBlock.Seg(5.0, 11.0), SponsorBlock.Seg(30.0, 40.0))
        assertEquals(11.0, SponsorBlock.skipTarget(5.0, segs))
        assertEquals(11.0, SponsorBlock.skipTarget(10.9, segs))
        assertNull(SponsorBlock.skipTarget(11.0, segs))
        assertNull(SponsorBlock.skipTarget(4.9, segs))
        assertEquals(40.0, SponsorBlock.skipTarget(35.0, segs))
        assertNull(SponsorBlock.skipTarget(35.0, segs, setOf(40.0)))
        assertNull(SponsorBlock.skipTarget(35.0, emptyList()))
    }

    @Test
    fun video_id_extraction() {
        assertEquals("dQw4w9WgXcQ", SponsorBlock.youtubeVideoIdOf("dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", SponsorBlock.youtubeVideoIdOf("yt:dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", SponsorBlock.youtubeVideoIdOf("youtube:dQw4w9WgXcQ"))
        assertEquals(
            "dQw4w9WgXcQ",
            SponsorBlock.youtubeVideoIdOf("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PLx"),
        )
        assertEquals(
            "dQw4w9WgXcQ",
            SponsorBlock.youtubeVideoIdOf("https://youtu.be/dQw4w9WgXcQ"),
        )
        assertEquals(
            "dQw4w9WgXcQ",
            SponsorBlock.youtubeVideoIdOf("https://www.youtube.com/shorts/dQw4w9WgXcQ"),
        )
        assertNull(SponsorBlock.youtubeVideoIdOf("yt:short"))
        assertNull(SponsorBlock.youtubeVideoIdOf("https://example.com/page"))
        assertNull(SponsorBlock.youtubeVideoIdOf(null))
        assertNull(SponsorBlock.youtubeVideoIdOf(""))
    }

    @Test
    fun segments_url_shape() {
        val url = SponsorBlock.segmentsUrl("dQw4w9WgXcQ")
        assertTrue(url.startsWith("https://sponsor.ajay.app/api/skipSegments?videoID=dQw4w9WgXcQ"))
        val decoded = java.net.URLDecoder.decode(url, "UTF-8")
        assertTrue(decoded.contains("\"sponsor\""))
        assertTrue(decoded.contains("\"music_offtopic\""))
    }

    @Test
    fun fetch_with_fake_getter() {
        val segs = SponsorBlock.fetchSegments("x") {
            """[{"actionType":"skip","segment":[1,2]}]"""
        }
        assertEquals(listOf(SponsorBlock.Seg(1.0, 2.0)), segs)
        assertEquals(emptyList<SponsorBlock.Seg>(), SponsorBlock.fetchSegments("x") { null })
    }

    @Test
    fun dislike_parse_and_format() {
        assertEquals(522900L, DislikeCount.parse("""{"dislikes":522900}"""))
        assertEquals(-1L, DislikeCount.parse("""{"likes":3}"""))
        assertEquals(-1L, DislikeCount.parse("garbage"))
        assertEquals(-1L, DislikeCount.parse(null))
        assertEquals("999", DislikeCount.formatCompact(999))
        assertEquals("1.5 тыс.", DislikeCount.formatCompact(1500))
        assertEquals("522.9 тыс.", DislikeCount.formatCompact(522900))
        assertEquals("1 тыс.", DislikeCount.formatCompact(1000))
        assertEquals("2.5 млн", DislikeCount.formatCompact(2_500_000))
        assertEquals(
            42L,
            DislikeCount.fetch("x") { """{"dislikes":42}""" },
        )
    }
}
