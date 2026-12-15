package com.subq.enginex

import android.content.Intent
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Версионные ветки MediaKeepAliveService: на API 26-28 startForeground без типа,
 * на API 29+ - с типом mediaPlayback. Обе ветки должны реально выполняться.
 */
@RunWith(RobolectricTestRunner::class)
class MediaKeepAliveServiceSdkTest {

    @Test
    @Config(sdk = [26])
    fun startForeground_withoutType_onApi26() {
        assertEquals(26, Build.VERSION.SDK_INT)
        val service = Robolectric.buildService(MediaKeepAliveService::class.java).create().get()
        service.onStartCommand(Intent(), 0, 1)
        assertNotNull(shadowOf(service).lastForegroundNotification)
        service.stopSelf()
    }

    @Test
    @Config(sdk = [29])
    fun startForeground_withType_onApi29() {
        assertEquals(29, Build.VERSION.SDK_INT)
        val service = Robolectric.buildService(MediaKeepAliveService::class.java).create().get()
        service.onStartCommand(Intent(), 0, 1)
        assertNotNull(shadowOf(service).lastForegroundNotification)
        service.stopSelf()
    }

    @Test
    @Config(sdk = [34])
    fun startForeground_withType_onApi34() {
        assertEquals(34, Build.VERSION.SDK_INT)
        val service = Robolectric.buildService(MediaKeepAliveService::class.java).create().get()
        service.onStartCommand(Intent(), 0, 1)
        assertNotNull(shadowOf(service).lastForegroundNotification)
        service.stopSelf()
    }
}
