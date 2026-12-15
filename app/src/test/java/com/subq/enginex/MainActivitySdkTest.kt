package com.subq.enginex

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * MainActivity создаётся на обеих ветках версий: на API 26-29 слушатель инсетов
 * использует старые systemWindowInset*, на API 30+ - getInsets(Type.systemBars()).
 * Тест проверяет onCreate без краша на обеих ветках; фактическая раздача инсетов
 * в Robolectric не эмулируется (media3-контроллер не биндится), это покрыто код-ревью.
 */
@RunWith(RobolectricTestRunner::class)
class MainActivitySdkTest {

    @Test
    @Config(sdk = [26])
    fun launches_onApi26() {
        assertEquals(26, Build.VERSION.SDK_INT)
        Robolectric.buildActivity(MainActivity::class.java).create().get()
    }

    @Test
    @Config(sdk = [30])
    fun launches_onApi30() {
        assertEquals(30, Build.VERSION.SDK_INT)
        Robolectric.buildActivity(MainActivity::class.java).create().get()
    }
}
