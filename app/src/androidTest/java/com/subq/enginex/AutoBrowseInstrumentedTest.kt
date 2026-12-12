package com.subq.enginex

import android.content.ComponentName
import android.os.Bundle
import android.os.SystemClock
import android.support.v4.media.MediaBrowserCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.sin

/**
 * Инструментальная проверка Android Auto-пути: browse-дерево сервиса,
 * русские станции, play/next/pause через MediaController.
 *
 * Детерминированно: каталог подсеивается в кеш приложения фейковыми
 * станциями с локальным WAV (60 c), живой RadioBrowser/API не дёргается.
 */
@RunWith(AndroidJUnit4::class)
class AutoBrowseInstrumentedTest {

    private fun seedFakeCatalog(): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val wav = File(context.filesDir, "test_tone.wav")
        if (!wav.exists() || wav.length() < 100_000) {
            val rate = 8000
            val seconds = 60
            val samples = rate * seconds
            val data = ByteArrayOutputStream()
            fun u32(v: Int) {
                data.write(v and 0xFF); data.write((v shr 8) and 0xFF)
                data.write((v shr 16) and 0xFF); data.write((v shr 24) and 0xFF)
            }
            fun u16(v: Int) {
                data.write(v and 0xFF); data.write((v shr 8) and 0xFF)
            }
            val pcmBytes = samples * 2
            data.write("RIFF".toByteArray()); u32(36 + pcmBytes); data.write("WAVE".toByteArray())
            data.write("fmt ".toByteArray()); u32(16); u16(1); u16(1)
            u32(rate); u32(rate * 2); u16(2); u16(16)
            data.write("data".toByteArray()); u32(pcmBytes)
            for (i in 0 until samples) {
                val v = (sin(2 * Math.PI * 440 * i / rate) * 12000).toInt()
                u16(v and 0xFFFF)
            }
            wav.writeBytes(data.toByteArray())
        }
        val url = wav.toURI().toString()
        val stations = JSONArray()
        for (i in 0 until 60) {
            val isRu = i % 2 == 0
            stations.put(
                JSONObject()
                    .put("id", "radio:fake$i")
                    .put("title", if (isRu) "Fake RU $i" else "Fake World $i")
                    .put("subtitle", if (isRu) "Russian Federation · test" else "United States · test")
                    .put("url", url)
                    .put("art", "")
            )
        }
        val cache = JSONObject()
            .put("ts", System.currentTimeMillis())
            .put("stations", stations)
        File(context.filesDir, "radio_catalog.json").writeText(cache.toString())
        return wav
    }

    @Before
    fun setUp() {
        seedFakeCatalog()
    }

    private fun childrenOf(browser: MediaBrowserCompat, parentId: String, timeoutSec: Long = 60): List<MediaBrowserCompat.MediaItem> {
        val latch = CountDownLatch(1)
        var result: List<MediaBrowserCompat.MediaItem>? = null
        var error: Bundle? = null
        browser.subscribe(parentId, object : MediaBrowserCompat.SubscriptionCallback() {
            override fun onChildrenLoaded(parent: String, children: MutableList<MediaBrowserCompat.MediaItem>) {
                if (parent == parentId) {
                    result = children
                    latch.countDown()
                }
            }

            override fun onError(parent: String) {
                error = Bundle()
                latch.countDown()
            }

            override fun onError(parent: String, options: Bundle) {
                error = options
                latch.countDown()
            }
        })
        assertTrue("children($parentId) timeout", latch.await(timeoutSec, TimeUnit.SECONDS))
        browser.unsubscribe(parentId)
        assertEquals("children($parentId) error=$error", null, error)
        return result ?: emptyList()
    }

    private fun waitFor(timeoutMs: Long, cond: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (cond()) return true
            Thread.sleep(500)
        }
        return cond()
    }

    @Test
    fun browseRadioRuAndTransportControls() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val browser = MediaBrowserCompat(
            context,
            ComponentName(context, PlaybackService::class.java),
            object : MediaBrowserCompat.ConnectionCallback() {},
            null,
        )
        browser.connect()
        try {
            assertTrue("browser connect", waitFor(30_000) { browser.isConnected })
            assertNotNull(browser.sessionToken)

            val root = childrenOf(browser, Catalog.ROOT_ID)
            assertTrue("root has radio", root.any { it.mediaId == Catalog.CAT_RADIO })

            val radioKids = childrenOf(browser, Catalog.CAT_RADIO)
            assertTrue("radio has RU folder", radioKids.any { it.mediaId == Catalog.CAT_RADIO_RU })

            val ru = childrenOf(browser, Catalog.CAT_RADIO_RU)
            assertEquals("RU stations from seeded cache", 30, ru.size)
            assertTrue("RU stations playable", ru.all { it.isPlayable })
            assertTrue("RU titles are fakes", ru.all { it.description.title.toString().startsWith("Fake RU") })

            // Транспорт — Media3-контроллер (очередь из RU-станций, next/pause).
            val token = androidx.media3.session.SessionToken(
                context, ComponentName(context, PlaybackService::class.java)
            )
            val controller = androidx.media3.session.MediaController.Builder(context, token)
                .buildAsync().get(30, TimeUnit.SECONDS)
            try {
                val items = ru.take(3).map { item ->
                    androidx.media3.common.MediaItem.Builder()
                        .setMediaId(item.mediaId.orEmpty())
                        .setUri(item.description.mediaUri)
                        .setMediaMetadata(
                            androidx.media3.common.MediaMetadata.Builder()
                                .setTitle(item.description.title)
                                .build()
                        )
                        .build()
                }
                controller.setMediaItems(items, 0, 0)
                controller.prepare()
                controller.play()
                assertTrue(
                    "playing first RU",
                    waitFor(30_000) {
                        controller.isPlaying &&
                            controller.currentMediaItem?.mediaId == ru.first().mediaId
                    },
                )

                controller.seekToNextMediaItem()
                assertTrue(
                    "next -> second RU playing",
                    waitFor(30_000) {
                        controller.isPlaying &&
                            controller.currentMediaItem?.mediaId == ru[1].mediaId
                    },
                )

                controller.pause()
                assertTrue(
                    "paused",
                    waitFor(15_000) {
                        !controller.isPlaying &&
                            controller.playbackState == androidx.media3.common.Player.STATE_READY
                    },
                )
            } finally {
                controller.release()
            }
        } finally {
            browser.disconnect()
        }
    }
}
