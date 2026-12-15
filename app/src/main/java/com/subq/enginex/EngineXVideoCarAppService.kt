package com.subq.enginex

import android.content.Intent
import android.util.Log
import android.view.Surface
import androidx.car.app.AppManager
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/**
 * Видео в Android Auto по образцу Fermata Mirror: отдельный CarAppService
 * категории NAVIGATION, ACCESS_SURFACE в манифесте, SurfaceCallback и
 * NavigationTemplate. Кадры рисуются напрямую в Surface головного устройства.
 * Только для стоянки и пассажиров.
 */
class EngineXVideoCarAppService : CarAppService() {

    override fun onCreate() {
        super.onCreate()
        Catalog.init(applicationContext)
    }

    override fun createHostValidator(): HostValidator =
        if ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(R.array.hosts_allowlist)
                .build()
        }

    override fun onCreateSession(): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen = VideoScreen(carContext)
    }
}

private class VideoScreen(carContext: CarContext) : Screen(carContext), SurfaceCallback {

    private var player: ExoPlayer? = null
    private var surface: Surface? = null
    private var items: List<Station> = emptyList()
    private var index = 0
    private var playing = false

    init {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(this)
        lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) player?.pause()
        })
        Thread {
            try {
                Catalog.loadLocalVideos()
            } catch (e: Exception) {
                Log.e(TAG, "catalog load failed: ${e.message}")
            }
            val list = Catalog.localVideos + Catalog.iptvChannels
            androidx.core.content.ContextCompat.getMainExecutor(carContext).execute {
                items = list
                Log.i(TAG, "video items: ${items.size}")
                startPlayback()
            }
        }.start()
    }

    override fun onSurfaceAvailable(container: SurfaceContainer) {
        Log.i(TAG, "surface available ${container.width}x${container.height}")
        surface = container.surface
        startPlayback()
    }

    override fun onSurfaceDestroyed(container: SurfaceContainer) {
        Log.i(TAG, "surface destroyed")
        player?.clearVideoSurface()
        surface = null
    }

    override fun onClick(x: Float, y: Float) {
        toggle()
    }

    override fun onScroll(distanceX: Float, distanceY: Float) = Unit

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) = Unit

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val p = ExoPlayer.Builder(carContext.applicationContext)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true,
            )
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Log.e(TAG, "player error: ${error.errorCodeName} ${error.message}")
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                invalidate()
            }
        })
        player = p
        return p
    }

    private fun startPlayback() {
        val s = surface ?: return
        if (items.isEmpty()) return
        val p = ensurePlayer()
        p.setVideoSurface(s)
        if (p.mediaItemCount == 0) playAt(index)
    }

    private fun playAt(pos: Int) {
        if (items.isEmpty()) return
        index = pos.coerceIn(0, items.size - 1)
        val st = items[index]
        if (st.streamUrl.isEmpty()) {
            Log.w(TAG, "empty stream url: ${st.title}")
            return
        }
        Log.i(TAG, "playing: ${st.title}")
        val p = ensurePlayer()
        p.setMediaItem(MediaItem.fromUri(st.streamUrl))
        p.prepare()
        p.play()
    }

    private fun toggle() {
        val p = player ?: return
        if (p.isPlaying) p.pause() else p.play()
    }

    private fun step(delta: Int) {
        if (items.isEmpty()) return
        playAt((index + delta).coerceIn(0, items.size - 1))
    }

    override fun onGetTemplate(): Template {
        val strip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle(if (playing) "❚❚" else "▶")
                    .setOnClickListener { toggle() }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setTitle("⏮")
                    .setOnClickListener { step(-1) }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setTitle("⏭")
                    .setOnClickListener { step(1) }
                    .build()
            )
            .build()
        return NavigationTemplate.Builder()
            .setActionStrip(strip)
            .build()
    }

    companion object {
        private const val TAG = "EngineXVideo"
    }
}
