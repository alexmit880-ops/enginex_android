package com.subq.enginex

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer

/**
 * Парковочное видео для Android Automotive OS: список локального видео
 * и IPTV, playback только когда нет UX-ограничений (DD-2/DD-3):
 * CarUxRestrictions с isRequiresDistractionOptimization ставит паузу
 * и заглушку; onPause всегда ставит паузу. Аудио в движении не играем
 * (background-audio-while-driving — бета для партнёров Google).
 */
class CarVideoActivity : Activity() {

    private lateinit var playerView: PlayerView
    private lateinit var placeholder: TextView
    private lateinit var status: TextView
    private lateinit var btnPlay: Button
    private lateinit var listView: ListView
    private lateinit var listPanel: LinearLayout
    private lateinit var root: FrameLayout

    private var player: ExoPlayer? = null
    private var restrictions: CarRestrictions? = null
    private var items: List<Station> = emptyList()
    private var index = -1
    private var vlcSurface: SurfaceView? = null
    private var libVlc: LibVLC? = null
    private var vlcPlayer: MediaPlayer? = null
    private var vlcFd: android.os.ParcelFileDescriptor? = null
    private var usingVlc = false
    private var fallbackDone = false
    private var vlcGotVout = false
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    /** VLC не шлёт EncounteredError на обрезанных файлах: watchdog первого кадра. */
    private val vlcWatchdog = Runnable {
        if (!usingVlc || vlcGotVout) return@Runnable
        status.text = "Ошибка потока (VLC): нет кадров"
        android.util.Log.e("EngineXCarVideo", "engine=vlc error=NO_FRAME_TIMEOUT attempts=2")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Catalog.init(this)

        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        playerView = PlayerView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
            useController = false
        }
        root.addView(playerView)

        placeholder = TextView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
            )
            text = "Видео доступно только на парковке"
            setTextColor(Color.WHITE)
            textSize = 22f
            visibility = View.GONE
        }
        root.addView(placeholder)

        status = TextView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply { topMargin = 24 }
            setTextColor(Color.parseColor("#FFB3BA"))
            textSize = 16f
        }
        root.addView(status)

        listPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#CC111318"))
            layoutParams = FrameLayout.LayoutParams(dp(380), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END)
            visibility = View.GONE
        }
        listView = ListView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            setOnItemClickListener { _, _, pos, _ ->
                playAt(pos)
                listPanel.visibility = View.GONE
            }
        }
        listPanel.addView(listView)
        root.addView(listPanel)

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#AA000000"))
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(72), Gravity.BOTTOM
            )
            setPadding(dp(12), 0, dp(12), 0)
        }
        fun barButton(label: String, onClick: () -> Unit): Button =
            Button(this).apply {
                text = label
                textSize = 18f
                layoutParams = LinearLayout.LayoutParams(dp(72), dp(56)).apply { marginEnd = dp(8) }
                setOnClickListener { onClick() }
            }
        btnPlay = barButton("▶") {
            if (usingVlc) {
                val mp = vlcPlayer
                if (mp != null) {
                    if (mp.isPlaying) mp.pause() else mp.play()
                }
            } else {
                val p = player
                if (p != null) {
                    if (p.isPlaying) p.pause() else p.play()
                }
            }
        }
        bar.addView(barButton("⏮") { step(-1) })
        bar.addView(btnPlay)
        bar.addView(barButton("⏭") { step(1) })
        bar.addView(barButton("⇄") {
            // ручной выбор движка: артефакты не ловятся как ошибка
            if (usingVlc) {
                stopVlc()
                playAt(index)
            } else {
                playVlcCurrent()
            }
        })
        bar.addView(TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setTextColor(Color.WHITE)
            textSize = 18f
            tag = "car_title"
        })
        bar.addView(barButton("Список") {
            listPanel.visibility = if (listPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }.apply {
            layoutParams = (layoutParams as LinearLayout.LayoutParams).apply { width = dp(104) }
        })
        bar.addView(barButton("✕") {
            stopVlc()
            finish()
        })
        root.addView(bar)

        setContentView(root)
        loadItems()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun titleView(): TextView? =
        (findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as? ViewGroup)
            ?.findViewWithTag<TextView>("car_title")

    private fun loadItems() {
        Thread {
            try {
                // без ensureLoaded: проба радиостанций не нужна видео-списку
                // (IPTV-кеш уже загружен в Catalog.init), видео — сразу
                Catalog.loadLocalVideos()
            } catch (e: Exception) {
                android.util.Log.e("EngineXCarVideo", "catalog load failed: ${e.message}")
            }
            val videos = Catalog.localVideos + Catalog.iptvChannels
            runOnUiThread {
                items = videos
                val titles = videos.map { it.title }
                listView.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, titles)
                status.text = if (videos.isEmpty()) "Нет видео и IPTV-каналов" else "Выбери видео из списка"
            }
        }.start()
    }

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val p = ExoPlayer.Builder(this)
            .setLoadControl(iptvLoadControl(this))
            .setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder()
                    .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                    .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true,
            )
            .build()
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguages("ru", "en")
            .setPreferredTextLanguages("ru", "en")
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                android.util.Log.e(
                    "EngineXCarVideo",
                    "exo error ${error.errorCodeName} on '${items.getOrNull(index)?.title}': ${error.cause?.javaClass?.simpleName}:${error.cause?.message}",
                )
                // fallback per-file: ExoPlayer не осилил кодек/контейнер -> VLC.
                // Только одна попытка на файл: после ошибки VLC - финальная ошибка,
                // без цикла Exo -> VLC -> Exo.
                if (!usingVlc && !fallbackDone) {
                    fallbackDone = true
                    status.text = "Ошибка ${error.errorCodeName} · запускаю VLC"
                    playVlcCurrent()
                } else {
                    // без авто-скипа: понятная ошибка на экране, не перескок канала
                    status.text = "Ошибка потока: ${error.errorCodeName}"
                }
            }

            override fun onPlaybackStateChanged(state: Int) {
                btnPlay.text = if (p.isPlaying) "❚❚" else "▶"
                if (state == Player.STATE_READY) status.text = ""
                if (state == Player.STATE_ENDED) {
                    val cur = items.getOrNull(index)
                    if (cur?.id?.startsWith("localvideo:") == true) step(1)
                    else status.text = "Трансляция завершена"
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                btnPlay.text = if (isPlaying) "❚❚" else "▶"
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                DubPref.applyToPlayer(p, this@CarVideoActivity)
            }
        })
        playerView.player = p
        AudioFx.attach(p)
        player = p
        return p
    }

    private fun playAt(pos: Int) {
        val st = items.getOrNull(pos) ?: return
        if (!Pro.isPro(this)) {
            // Видео в машине — платная функция Pro.
            placeholder.text = "Видео в машине — EngineX Pro (${Pro.PRICE_LABEL}).\n" +
                "Активируйте ключ на телефоне: Профиль → EngineX Pro."
            placeholder.visibility = View.VISIBLE
            return
        }
        if (!Pro.videoWarningSeen(this)) {
            Pro.markVideoWarningSeen(this)
            placeholder.text = "Экспериментально: видео в машине — только на стоянке " +
                "и для пассажира. Не смотрите за рулём в движении.\n" +
                "Нажмите ещё раз, чтобы продолжить."
            placeholder.visibility = View.VISIBLE
            return
        }
        index = pos
        titleView()?.text = st.title
        val url = st.streamUrl
        if (url.isEmpty()) {
            status.text = "Нет адреса потока: ${st.title}"
            return
        }
        stopVlc()
        fallbackDone = false
        android.util.Log.i("EngineXCarVideo", "play: ${st.title} $url")
        val p = ensurePlayer()
        p.setMediaItem(MediaItem.fromUri(url))
        p.prepare()
        p.play()
    }

    private fun ensureVlcUi(): SurfaceView {
        vlcSurface?.let { return it }
        val sv = SurfaceView(this).apply {
            // выше поверхности PlayerView, но под UI-слоем окна (панель кнопок)
            setZOrderMediaOverlay(true)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            visibility = View.GONE
        }
        // index 1: сразу над PlayerView и ПОД панелью управления,
        // иначе слой VLC перехватывает тапы по кнопкам
        root.addView(sv, 1)
        vlcSurface = sv
        return sv
    }

    /** VLC для файлов, которые ExoPlayer не осилил (XviD/DivX, WMV, DTS и т.п.).
     *  Рецепт из рабочей сборки: софтовый avcodec + setVideoView(SurfaceView). */
    private fun playVlcCurrent() {
        val st = items.getOrNull(index) ?: return
        val url = st.streamUrl
        if (url.isEmpty()) return
        try {
            player?.pause()
            usingVlc = true
            val sv = ensureVlcUi()
            sv.visibility = View.VISIBLE
            val vlc = libVlc ?: LibVLC(
                this,
                arrayListOf("--codec=avcodec", "--avcodec-hw=none", "--aout=opensles"),
            ).also { libVlc = it }
            val mp = vlcPlayer ?: MediaPlayer(vlc).also { vlcPlayer = it }
            mp.setEventListener { e ->
                when (e.type) {
                    MediaPlayer.Event.Vout -> {
                        vlcGotVout = true
                        ui.removeCallbacks(vlcWatchdog)
                    }
                    MediaPlayer.Event.EndReached -> {
                        ui.removeCallbacks(vlcWatchdog)
                        if (!vlcGotVout) {
                            runOnUiThread { status.text = "Ошибка потока (VLC): не удалось воспроизвести файл" }
                        } else {
                            runOnUiThread {
                                if (items.getOrNull(index)?.id?.startsWith("localvideo:") == true) step(1)
                            }
                        }
                    }
                    MediaPlayer.Event.EncounteredError -> {
                        ui.removeCallbacks(vlcWatchdog)
                        runOnUiThread {
                            status.text = "Ошибка потока (VLC): не удалось воспроизвести файл"
                        }
                    }
                    else -> Unit
                }
            }
            mp.vlcVout.setVideoView(sv)
            mp.vlcVout.setWindowSize(sv.width.coerceAtLeast(1), sv.height.coerceAtLeast(1))
            if (!mp.vlcVout.areViewsAttached()) mp.vlcVout.attachViews()
            val media = if (url.startsWith("content://")) {
                val pfd = contentResolver.openFileDescriptor(android.net.Uri.parse(url), "r")
                vlcFd = pfd
                if (pfd != null) {
                    Media(
                        vlc,
                        android.content.res.AssetFileDescriptor(
                            pfd, 0, android.content.res.AssetFileDescriptor.UNKNOWN_LENGTH
                        ),
                    )
                } else {
                    Media(vlc, url)
                }
            } else {
                Media(vlc, url)
            }
            media.addOption(":codec=avcodec")
            media.addOption(":avcodec-hw=none")
            mp.media = media
            media.release()
            mp.play()
            vlcGotVout = false
            ui.postDelayed(vlcWatchdog, 8_000)
            android.util.Log.i("EngineXCarVideo", "vlc fallback: ${st.title}")
        } catch (e: Exception) {
            status.text = "VLC: ${e.message}"
            android.util.Log.e("EngineXCarVideo", "vlc failed", e)
        }
    }

    private fun stopVlc() {
        if (!usingVlc) return
        ui.removeCallbacks(vlcWatchdog)
        vlcGotVout = true
        usingVlc = false
        try {
            vlcPlayer?.stop()
            vlcPlayer?.vlcVout?.detachViews()
        } catch (e: Exception) {
            android.util.Log.w("EngineXCarVideo", "vlc stop: ${e.message}")
        }
        try {
            vlcFd?.close()
        } catch (e: Exception) {
            android.util.Log.w("EngineXCarVideo", "fd close: ${e.message}")
        }
        vlcFd = null
        vlcSurface?.visibility = View.GONE
    }

    private fun step(delta: Int) {
        if (items.isEmpty()) return
        val next = (index + delta).coerceIn(0, items.size - 1)
        if (next != index) playAt(next)
    }

    override fun onStart() {
        super.onStart()
        if (packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_AUTOMOTIVE)) {
            val r = CarRestrictions(this) { restricted ->
                runOnUiThread {
                    if (restricted) {
                        player?.pause()
                        placeholder.visibility = View.VISIBLE
                    } else {
                        placeholder.visibility = View.GONE
                    }
                }
            }
            restrictions = r
            r.start()
        }
    }

    override fun onPause() {
        // DD-2: при ограничениях система ставит активити на паузу —
        // видео и звук обязаны встать здесь.
        player?.pause()
        vlcPlayer?.pause()
        super.onPause()
    }

    override fun onStop() {
        restrictions?.stop()
        restrictions = null
        super.onStop()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        vlcPlayer?.release()
        vlcPlayer = null
        libVlc?.release()
        libVlc = null
        try {
            vlcFd?.close()
        } catch (e: Exception) {
            android.util.Log.w("EngineXCarVideo", "fd close: ${e.message}")
        }
        vlcFd = null
        super.onDestroy()
    }
}
