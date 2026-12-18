package com.subq.enginex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InvidiousHostsTest {

    @Test
    fun parse_instances_filters_and_dedupes() {
        val text = """
            [
              ["inv.example.com", {"type":"https","api":true}],
              ["plain.example.com", {"type":"http","api":true}],
              ["noapi.example.com", {"type":"https","api":false}],
              ["inv.example.com", {"type":"https","api":true}],
              ["", {"type":"https"}],
              ["bad host.example.com", {"type":"https"}],
              ["noapi-field.example.com", {"type":"https"}]
            ]
        """.trimIndent()
        assertEquals(
            listOf("https://inv.example.com", "https://noapi-field.example.com"),
            InvidiousHosts.parseInstances(text),
        )
    }

    @Test
    fun parse_instances_garbage_is_empty() {
        assertTrue(InvidiousHosts.parseInstances(null).isEmpty())
        assertTrue(InvidiousHosts.parseInstances("").isEmpty())
        assertTrue(InvidiousHosts.parseInstances("{not json").isEmpty())
        assertTrue(InvidiousHosts.parseInstances("{}").isEmpty())
    }

    @Test
    fun merge_hosts_good_first_then_hardcoded_then_remote() {
        val merged = InvidiousHosts.mergeHosts(
            good = "https://good.example.com",
            hardcoded = listOf("https://good.example.com", "https://hard.example.com"),
            discovered = listOf("https://hard.example.com", "https://remote.example.com"),
        )
        assertEquals(
            listOf(
                "https://good.example.com",
                "https://hard.example.com",
                "https://remote.example.com",
            ),
            merged,
        )
        assertEquals(
            listOf("https://hard.example.com"),
            InvidiousHosts.mergeHosts(null, listOf("https://hard.example.com"), emptyList()),
        )
    }
}
