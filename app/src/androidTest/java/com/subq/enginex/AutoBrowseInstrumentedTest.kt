package com.subq.enginex

import android.content.ComponentName
import android.os.Bundle
import android.os.SystemClock
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaMetadataCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Инструментальная проверка Android Auto-пути: browse-дерево сервиса,
 * русские станции, play/pause/next через MediaControllerCompat.
 */
@RunWith(AndroidJUnit4::class)
class AutoBrowseInstrumentedTest {

    private fun childrenOf(browser: MediaBrowserCompat, parentId: String, timeoutSec: Long = 180): List<MediaBrowserCompat.MediaItem> {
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

            val root = childrenOf(browser, Catalog.ROOT_ID, 60)
            assertTrue("root has radio", root.any { it.mediaId == Catalog.CAT_RADIO })

            val radioKids = childrenOf(browser, Catalog.CAT_RADIO, 180)
            assertTrue("radio has RU folder", radioKids.any { it.mediaId == Catalog.CAT_RADIO_RU })

            val ru = childrenOf(browser, Catalog.CAT_RADIO_RU, 180)
            assertTrue("RU stations non-empty", ru.isNotEmpty())
            assertTrue("RU stations playable", ru.all { it.isPlayable })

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
                    waitFor(60_000) {
                        controller.isPlaying &&
                            controller.currentMediaItem?.mediaId == ru.first().mediaId
                    },
                )

                controller.seekToNextMediaItem()
                assertTrue(
                    "next -> second RU playing",
                    waitFor(60_000) {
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
