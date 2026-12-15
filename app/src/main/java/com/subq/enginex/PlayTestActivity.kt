package com.subq.enginex

import android.app.Activity
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer

/**
 * Debug-харнесс для матрицы форматов: играет файл/поток выбранным движком
 * и пишет в лог машиночитаемый результат (BEGIN/ENGINE/STATE/FIRST_FRAME/
 * VIDEO_SIZE/ERROR/TIMEOUT). Запуск:
 *
 *   adb shell am start -n com.subq.enginex/.PlayTestActivity \
 *     --es path /sdcard/Movies/TEST_MEDIA/x.mkv --es engine exo|vlc|auto [--ei seconds 20]
 *
 * Читать: adb logcat -d -s EngineXTest
 */
class PlayTestActivity : Activity() {

    private var exo: ExoPlayer? = null
    private var vlc: MediaPlayer? = null
    private var libVlc: LibVLC? = null
    private var startedAt = 0L
    private var firstFrameLogged = false
    private var fd: android.os.ParcelFileDescriptor? = null
    private val wdHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val videoWatchdog = object : Runnable {
        override fun run() {
            if (firstFrameLogged) return
            Log.e(TAG, "ERROR code=NO_FRAME_TIMEOUT")
            finishSoon()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // в релизе харнесс инертен: запускается только при маркер-файле
        // (adb push .../files/harness.on), иначе сразу закрывается
        val marker = getExternalFilesDir(null)?.resolve("harness.on")
        if (marker == null || !marker.exists()) {
            Log.i(TAG, "harness disabled (no marker)")
            finish()
            return
        }
        if (intent.getBooleanExtra("reset_cache", false)) {
            Catalog.init(applicationContext)
            Catalog.resetCaches()
            Log.i(TAG, "RESET_CACHE done")
            finish()
            return
        }
        intent.getStringExtra("eq_preset")?.let {
            AudioFx.load(applicationContext)
            val p = runCatching { AudioFx.Preset.valueOf(it.uppercase()) }.getOrNull()
            if (p != null) {
                AudioFx.setPreset(applicationContext, p)
                Log.i(TAG, "EQ preset: ${p.label}")
            }
        }
        val path = intent.getStringExtra("path")
        val engine = intent.getStringExtra("engine") ?: "auto"
        val seconds = intent.getIntExtra("seconds", 20)
        if (path.isNullOrEmpty()) {
            finish()
            return
        }
        startedAt = SystemClock.elapsedRealtime()
        Log.i(TAG, "BEGIN path=$path engine=$engine")
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        setContentView(root)
        val resolved = if (engine == "auto") {
            if (path.endsWith(".avi", true) || path.endsWith(".wmv", true)) "vlc" else "exo"
        } else {
            engine
        }
        Log.i(TAG, "ENGINE $resolved")
        val uri = if (path.startsWith("/")) Uri.fromFile(java.io.File(path)) else Uri.parse(path)
        if (resolved == "exo") runExo(root, uri) else runVlc(root, path)

        Handler(Looper.getMainLooper()).postDelayed({
            Log.i(TAG, "TIMEOUT")
            finish()
        }, seconds * 1000L)
    }

    private fun elapsed(): Long = SystemClock.elapsedRealtime() - startedAt

    private fun finishSoon() {
        Handler(Looper.getMainLooper()).postDelayed({ finish() }, 500)
    }

    private fun stateName(state: Int): String = when (state) {
        Player.STATE_IDLE -> "IDLE"
        Player.STATE_BUFFERING -> "BUFFERING"
        Player.STATE_READY -> "READY"
        Player.STATE_ENDED -> "ENDED"
        else -> "OTHER_$state"
    }

    private fun runExo(root: FrameLayout, uri: Uri) {
        val pv = PlayerView(this).apply { useController = false }
        root.addView(
            pv,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        val p = ExoPlayer.Builder(this).build()
        exo = p
        pv.player = p
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                Log.i(TAG, "STATE ${stateName(state)} t=${elapsed()}")
                if (state == Player.STATE_ENDED) finishSoon()
            }

            override fun onRenderedFirstFrame() {
                if (!firstFrameLogged) {
                    firstFrameLogged = true
                    Log.i(TAG, "FIRST_FRAME t=${elapsed()} size=${p.videoSize.width}x${p.videoSize.height}")
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                Log.i(TAG, "VIDEO_SIZE ${videoSize.width}x${videoSize.height}")
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.e(
                    TAG,
                    "ERROR code=${error.errorCodeName} cause=${error.cause?.javaClass?.simpleName}:${error.cause?.message}",
                )
                finishSoon()
            }
        })
        p.setMediaItem(MediaItem.fromUri(uri))
        p.prepare()
        p.play()
    }

    private fun runVlc(root: FrameLayout, path: String) {
        val surface = SurfaceView(this)
        root.addView(
            surface,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        surface.holder.addCallback(object : android.view.SurfaceHolder.Callback {
            override fun surfaceCreated(holder: android.view.SurfaceHolder) {
                val lib = LibVLC(
                    this@PlayTestActivity,
                    arrayListOf("--codec=avcodec", "--avcodec-hw=none", "--aout=opensles"),
                ).also { libVlc = it }
                val mp = MediaPlayer(lib).also { vlc = it }
                mp.setEventListener { e ->
                    when (e.type) {
                        MediaPlayer.Event.Playing -> Log.i(TAG, "STATE PLAYING t=${elapsed()}")
                        MediaPlayer.Event.Vout -> {
                            if (!firstFrameLogged) {
                                firstFrameLogged = true
                                wdHandler.removeCallbacks(videoWatchdog)
                                Log.i(TAG, "FIRST_FRAME t=${elapsed()} (vlc vout)")
                            }
                        }
                        MediaPlayer.Event.EndReached -> {
                            wdHandler.removeCallbacks(videoWatchdog)
                            if (!firstFrameLogged) {
                                Log.e(TAG, "ERROR code=NO_FRAME_BEFORE_END")
                            } else {
                                Log.i(TAG, "STATE ENDED t=${elapsed()}")
                            }
                            finishSoon()
                        }
                        MediaPlayer.Event.EncounteredError -> {
                            wdHandler.removeCallbacks(videoWatchdog)
                            Log.e(TAG, "ERROR vlc")
                            finishSoon()
                        }
                        else -> Unit
                    }
                }
                mp.vlcVout.setVideoView(surface)
                mp.vlcVout.setWindowSize(holder.surfaceFrame.width(), holder.surfaceFrame.height())
                mp.vlcVout.attachViews()
                val media = if (path.startsWith("content://")) {
                    val pfd = contentResolver.openFileDescriptor(Uri.parse(path), "r")
                    fd = pfd
                    if (pfd != null) {
                        Media(
                            lib,
                            android.content.res.AssetFileDescriptor(
                                pfd,
                                0,
                                android.content.res.AssetFileDescriptor.UNKNOWN_LENGTH,
                            ),
                        )
                    } else {
                        Media(lib, path)
                    }
                } else {
                    Media(lib, path)
                }
                mp.media = media
                media.release()
                mp.play()
                wdHandler.postDelayed(videoWatchdog, 8_000)
            }

            override fun surfaceChanged(h: android.view.SurfaceHolder, f: Int, w: Int, hh: Int) = Unit
            override fun surfaceDestroyed(h: android.view.SurfaceHolder) = Unit
        })
    }

    override fun onDestroy() {
        exo?.release()
        exo = null
        vlc?.release()
        vlc = null
        libVlc?.release()
        libVlc = null
        try {
            fd?.close()
        } catch (e: Exception) {
            Log.w(TAG, "fd close failed: ${e.message}")
        }
        fd = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "EngineXTest"
    }
}
