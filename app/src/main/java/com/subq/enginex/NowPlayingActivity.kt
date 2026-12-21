package com.subq.enginex

import android.app.Activity
import android.content.ComponentName
import android.content.res.Configuration
import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.BaseAdapter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import android.app.AlertDialog
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import coil.load
import com.google.common.util.concurrent.MoreExecutors

/** Полноэкранный now-playing в стиле Apple Music (аудио — через сервис). */
class NowPlayingActivity : Activity() {

    private var controller: MediaController? = null
    private lateinit var ivArt: ImageView
    private lateinit var tvTitle: TextView
    private lateinit var tvArtist: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var tvCur: TextView
    private lateinit var tvDur: TextView
    private lateinit var btnPlay: Button
    private lateinit var lvQueue: ListView
    private lateinit var btnShuffle: Button
    private lateinit var btnRepeat: Button
    private lateinit var btnFav: Button
    private lateinit var btnQueue: Button
    private lateinit var btnSleep: Button
    private lateinit var btnEq: Button
    private lateinit var queueSection: View
    private lateinit var rowTimes: View
    private lateinit var btnClose: Button
    private lateinit var npRoot: LinearLayout
    private lateinit var rowTransport: View
    private lateinit var rowVolume: View
    private lateinit var rowQueueBtn: View
    private var queueOpen = false
    private var queueItems: List<androidx.media3.common.MediaItem> = emptyList()
    private var videoMode = false
    private var videoPlayer: androidx.media3.exoplayer.ExoPlayer? = null
    /** Canvas: отдельный глухой плеер — зацикленные первые секунды видео фоном. */
    private var canvasPlayer: androidx.media3.exoplayer.ExoPlayer? = null
    private var canvasView: androidx.media3.ui.PlayerView? = null
    private var canvasKey: String? = null
    private var videoItems: List<Station> = emptyList()
    private var videoIndex = 0
    private var videoIoRetries = 0
    private var videoDragging = false
    private lateinit var videoRoot: View
    private lateinit var videoOverlay: View
    private lateinit var videoSeek: SeekBar
    private lateinit var tvVCur: TextView
    private lateinit var tvVDur: TextView
    private lateinit var tvVTitle: TextView
    private lateinit var tvVStatus: TextView
    private lateinit var btnVPlay: Button
    private lateinit var btnVScale: Button
    private lateinit var btnVAudio: Button
    private var scaleMode: Int = 0
    private lateinit var btnVChannels: Button
    private lateinit var playerViewNp: androidx.media3.ui.PlayerView
    private lateinit var surfaceVlc: android.view.SurfaceView
    private var vlc: org.videolan.libvlc.LibVLC? = null
    private var vlcPlayer: org.videolan.libvlc.MediaPlayer? = null
    private var usingVlc = false
    private var vlcSurfaceReady = false
    private var pendingVlcPath: String? = null
    private var pendingVlcStartPosMs = 0L
    private var lastVlcVideoW = 0
    private var lastVlcVideoH = 0
    private var lastVlcSar = 1f
    private val videoHideRunnable = Runnable {
        if (videoMode) {
            videoOverlay.visibility = View.GONE
            hideSystemBars()
        }
    }
    private val videoTicker = object : Runnable {
        override fun run() {
            if (videoMode && !videoDragging) {
                val dur = videoDurationMs()
                val pos = videoPositionMs()
                if (dur > 0) {
                    videoSeek.max = dur.toInt()
                    videoSeek.progress = pos.toInt()
                    tvVCur.text = formatTime(pos)
                    tvVDur.text = formatTime(dur)
                    Catalog.npVideoPositionMs = pos
                }
            }
            if (videoMode) handler.postDelayed(this, 500)
        }
    }

    private fun videoDurationMs(): Long =
        if (usingVlc) (vlcPlayer?.length ?: 0L).coerceAtLeast(0L)
        else (videoPlayer?.duration ?: 0L).takeIf { it > 0 && it != C.TIME_UNSET } ?: 0L

    private fun videoPositionMs(): Long =
        if (usingVlc) (vlcPlayer?.time ?: 0L).coerceAtLeast(0L)
        else (videoPlayer?.currentPosition ?: 0L).coerceAtLeast(0L)

    private fun videoSeekTo(ms: Long) {
        if (usingVlc) {
            vlcPlayer?.time = ms
        } else {
            videoPlayer?.seekTo(ms)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var seekDragging = false
    private val ticker = object : Runnable {
        override fun run() {
            val c = controller
            if (c != null && !seekDragging) {
                val dur = c.duration
                if (dur > 0 && dur != C.TIME_UNSET) {
                    seekBar.max = dur.toInt()
                    seekBar.progress = c.currentPosition.toInt()
                    tvCur.text = formatTime(c.currentPosition)
                    tvDur.text = formatTime(dur)
                    if (!queueOpen) {
                        seekBar.visibility = View.VISIBLE
                        rowTimes.visibility = View.VISIBLE
                    }
                } else if (!queueOpen) {
                    // прямой эфир: длительности нет - сикбар не нужен
                    seekBar.visibility = View.GONE
                    rowTimes.visibility = View.GONE
                }
            }
            if (::btnSleep.isInitialized) btnSleep.text = SleepTimer.buttonLabel(this@NowPlayingActivity)
            if (::btnEq.isInitialized) {
                val p = AudioFx.preset
                val label = if (p == AudioFx.Preset.OFF) "EQ" else p.label
                if (btnEq.text.toString() != label) btnEq.text = label
            }
            handler.postDelayed(this, 500)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            // mediaMetadata сессии отстаёт на один трек - берём метаданные из события перехода
            refreshMeta(mediaItem?.mediaMetadata)
            if (queueOpen) {
                refreshQueue()
                updateQueueButtons()
            }
        }

        override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) {
            // радио: ICY-метаданные потока обновляют название текущего трека на лету
            android.util.Log.d(
                "EngineXNP",
                "metadata: title=${mediaMetadata.title} artist=${mediaMetadata.artist} album=${mediaMetadata.albumTitle}"
            )
            refreshMeta(mediaMetadata)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            btnPlay.text = if (isPlaying) "❚❚" else "▶"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_now_playing)

        ivArt = findViewById(R.id.iv_np_art)
        val artRadius = 24 * resources.displayMetrics.density
        ivArt.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: android.view.View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, artRadius)
            }
        }
        ivArt.clipToOutline = true
        canvasView = findViewById(R.id.player_canvas_np)
        canvasView?.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: android.view.View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, artRadius)
            }
        }
        canvasView?.clipToOutline = true
        tvTitle = findViewById(R.id.tv_np_title)
        tvArtist = findViewById(R.id.tv_np_artist)
        seekBar = findViewById(R.id.seek_np)
        tvCur = findViewById(R.id.tv_np_cur)
        tvDur = findViewById(R.id.tv_np_dur)
        btnPlay = findViewById(R.id.btn_np_play)
        lvQueue = findViewById(R.id.lv_queue)
        btnShuffle = findViewById(R.id.btn_shuffle)
        btnRepeat = findViewById(R.id.btn_repeat)
        btnFav = findViewById(R.id.btn_fav)
        btnQueue = findViewById(R.id.btn_np_queue)
        queueSection = findViewById(R.id.queue_section)
        rowTimes = findViewById(R.id.row_np_times)
        btnClose = findViewById(R.id.btn_np_close)
        npRoot = findViewById(R.id.np_root)
        rowTransport = findViewById(R.id.row_np_transport)
        rowVolume = findViewById(R.id.row_np_volume)
        rowQueueBtn = findViewById(R.id.row_np_queuebtn)
        if (intent.getBooleanExtra("video_mode", false)) {
            setupVideoMode()
            return
        }
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            applyLandscapeNp()
        }
        lvQueue.adapter = QueueAdapter()
        lvQueue.setOnItemClickListener { _, _, position, _ ->
            val c = controller ?: return@setOnItemClickListener
            if (position in 0 until c.mediaItemCount) {
                c.seekTo(position, 0L)
                c.play()
            }
        }
        btnQueue.setOnClickListener { toggleQueue() }
        // Образ плеера (Looks): 0=Яркое (от обложки), 1=Тёмное, 2=Минимал.
        val lookBtn = findViewById<Button>(R.id.btn_np_look)
        fun lookLabel(v: Int) = when (v) { 1 -> "🎨 Тёмное"; 2 -> "🎨 Минимал"; else -> "🎨 Яркое" }
        lookBtn.text = lookLabel(getSharedPreferences("enginex", MODE_PRIVATE).getInt("glass_look", 0))
        lookBtn.setOnClickListener {
            val sp = getSharedPreferences("enginex", MODE_PRIVATE)
            val next = (sp.getInt("glass_look", 0) + 1) % 3
            sp.edit().putInt("glass_look", next).apply()
            lookBtn.text = lookLabel(next)
            tintedArtKey = null
            applyArtworkTint(lastArtUri)
        }
        btnShuffle.setOnClickListener {
            val c = controller ?: return@setOnClickListener
            c.setShuffleModeEnabled(!c.shuffleModeEnabled)
            updateQueueButtons()
            refreshQueue()
        }
        btnRepeat.setOnClickListener {
            val c = controller ?: return@setOnClickListener
            c.setRepeatMode(
                when (c.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
            )
            updateQueueButtons()
        }
        btnFav.setOnClickListener { toggleCurrentFavorite() }
        findViewById<Button>(R.id.btn_lyrics).setOnClickListener { showLyrics() }
        findViewById<Button>(R.id.btn_np_stop).setOnClickListener {
            controller?.stop()
            finish()
        }
        btnEq = findViewById(R.id.btn_np_eq)
        AudioFx.load(this)
        btnEq.text = if (AudioFx.preset == AudioFx.Preset.OFF) "EQ" else AudioFx.preset.label
        btnEq.setOnClickListener {
            if (!Pro.isPro(this)) {
                ProUi.show(this) {}
                return@setOnClickListener
            }
            val p = AudioFx.next()
            AudioFx.setPreset(this, p)
            btnEq.text = if (p == AudioFx.Preset.OFF) "EQ" else p.label
            android.widget.Toast.makeText(
                this, "Эквалайзер: ${p.label}", android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
        btnSleep = findViewById(R.id.btn_np_sleep)
        btnSleep.text = SleepTimer.buttonLabel(this)
        btnSleep.setOnClickListener {
            SleepTimer.cycle(this)
            btnSleep.text = SleepTimer.buttonLabel(this)
            Toast.makeText(this, SleepTimer.status(this), Toast.LENGTH_SHORT).show()
        }

        btnClose.setOnClickListener { finish() }
        findViewById<Button>(R.id.btn_np_prev).setOnClickListener {
            controller?.seekToPreviousMediaItem()
        }
        findViewById<Button>(R.id.btn_np_next).setOnClickListener {
            controller?.seekToNextMediaItem()
        }
        btnPlay.setOnClickListener {
            val c = controller ?: return@setOnClickListener
            if (c.isPlaying) c.pause() else c.play()
        }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) = Unit
            override fun onStartTrackingTouch(bar: SeekBar?) {
                seekDragging = true
            }
            override fun onStopTrackingTouch(bar: SeekBar?) {
                seekDragging = false
                controller?.seekTo(bar?.progress?.toLong() ?: 0L)
            }
        })

        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val volumeBar = findViewById<SeekBar>(R.id.seek_np_volume)
        volumeBar.max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        volumeBar.progress = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        volumeBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, progress, 0)
                }
            }
            override fun onStartTrackingTouch(bar: SeekBar?) = Unit
            override fun onStopTrackingTouch(bar: SeekBar?) = Unit
        })

        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        future.addListener(
            {
                val c = future.get()
                controller = c
                c.addListener(playerListener)
                refreshMeta()
                btnPlay.text = if (c.isPlaying) "❚❚" else "▶"
                handler.post(ticker)
            },
            MoreExecutors.directExecutor(),
        )
    }

    private fun armVideoHide() {
        handler.removeCallbacks(videoHideRunnable)
        handler.postDelayed(videoHideRunnable, 3000)
    }

    private fun showVideoControls() {
        if (!videoMode) return
        videoOverlay.visibility = View.VISIBLE
        hideSystemBars()
        armVideoHide()
    }

    private fun hideSystemBars() {
        try {
            val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } catch (e: Exception) {
            android.util.Log.e("EngineXNPVid", "hideSystemBars failed: ${e.message}")
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && videoMode) hideSystemBars()
    }

    private fun applyScaleMode(save: Boolean = false) {
        val names = arrayOf("Вписать", "Заполнить", "Растянуть", "Авто")
        val mode = scaleMode.coerceIn(0, 3)
        val effective = if (mode == 3) {
            // Авто: заполнять, только если обрезка не больше ~38% кадра,
            // иначе вписать целиком (портрет + широкое видео не резать сильно).
            // Соотношение считается из фактических размеров окна и видео —
            // работает на любом разрешении экрана.
            val vw = if (::playerViewNp.isInitialized) playerViewNp.width else 0
            val vh = if (::playerViewNp.isInitialized) playerViewNp.height else 0
            val vs = videoPlayer?.videoSize
            val va = if (vs != null && vs.height > 0) {
                (vs.width.toFloat() / vs.height.toFloat()) * vs.pixelWidthHeightRatio
            } else {
                0f
            }
            if (vw > 0 && vh > 0 && va > 0f) {
                val viewAspect = vw.toFloat() / vh.toFloat()
                val visible = minOf(viewAspect / va, va / viewAspect)
                if (visible >= 0.62f) {
                    androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                } else {
                    androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
            } else if (resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_PORTRAIT
            ) {
                androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
            } else {
                androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            }
        } else {
            intArrayOf(
                androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT,
                androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
                androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL,
            )[mode]
        }
        if (::playerViewNp.isInitialized) {
            playerViewNp.resizeMode = effective
        }
        if (::btnVScale.isInitialized) btnVScale.text = names[mode]
        if (save) {
            getSharedPreferences("enginex", android.content.Context.MODE_PRIVATE)
                .edit().putInt("np_scale_mode", scaleMode).apply()
        }
    }


    private fun showAudioDialog() {
        val p = videoPlayer ?: return
        if (usingVlc) {
            tvVStatus.text = "В VLC-режиме выбор дорожки недоступен"
            return
        }
        val tracks = p.currentTracks
        val labels = mutableListOf<String>()
        val options = mutableListOf<Pair<androidx.media3.common.TrackGroup, Int>>()
        for (group in tracks.groups) {
            if (group.type != androidx.media3.common.C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                val f = group.getTrackFormat(i)
                val name = f.label?.takeIf { it.isNotBlank() }
                    ?: f.language?.takeIf { it.isNotBlank() } ?: "Трек ${options.size + 1}"
                val lang = f.language?.uppercase(java.util.Locale.ROOT) ?: ""
                val ch = if (f.channelCount > 0) " · ${f.channelCount} кан." else ""
                val mark = if (group.isTrackSelected(i)) " ✓" else ""
                labels.add("$name ($lang$ch)$mark")
                options.add(group.mediaTrackGroup to i)
            }
        }
        if (options.isEmpty()) {
            tvVStatus.text = "Аудиодорожек нет"
            return
        }
        // ручной выбор: DubPref увидит его в onTracksChanged и запомнит по серии
        android.app.AlertDialog.Builder(this)
            .setTitle("Аудиодорожка")
            .setItems(labels.toTypedArray()) { _, which ->
                val (g, idx) = options[which]
                val builder = p.trackSelectionParameters.buildUpon()
                builder.setOverrideForType(
                    androidx.media3.common.TrackSelectionOverride(g, listOf(idx))
                )
                p.trackSelectionParameters = builder.build()
            }
            .show()
    }

    private fun setKeepScreenOn(on: Boolean) {
        val flag = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (on) window.addFlags(flag) else window.clearFlags(flag)
    }

    private fun setupVideoMode() {
        videoMode = true
        setKeepScreenOn(true)
        val root = findViewById<View>(R.id.np_root)
        root.setPadding(0, 0, 0, 0)
        root.fitsSystemWindows = false
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        hideSystemBars()
        videoItems = Catalog.npVideoItems
        videoIndex = Catalog.npVideoIndex.coerceIn(0, maxOf(0, videoItems.size - 1))
        videoRoot = findViewById(R.id.video_root_np)
        videoOverlay = findViewById(R.id.video_overlay_np)
        playerViewNp = findViewById(R.id.player_view_np)
        videoSeek = findViewById(R.id.seek_v_np)
        tvVCur = findViewById(R.id.tv_vcur_np)
        tvVDur = findViewById(R.id.tv_vdur_np)
        tvVTitle = findViewById(R.id.tv_vtitle_np)
        tvVStatus = findViewById(R.id.tv_vstatus_np)
        btnVPlay = findViewById(R.id.btn_vplay_np)
        btnVChannels = findViewById(R.id.btn_vchannels_np)
        btnVScale = findViewById(R.id.btn_vscale_np)
        btnVAudio = findViewById(R.id.btn_vaudio_np)
        btnVAudio.visibility = View.GONE
        btnVAudio.setOnClickListener {
            showAudioDialog()
            armVideoHide()
        }
        scaleMode = getSharedPreferences("enginex", android.content.Context.MODE_PRIVATE)
            .getInt("np_scale_mode", 3)
        btnVScale.setOnClickListener {
            scaleMode = (scaleMode + 1) % 4
            applyScaleMode(save = true)
            armVideoHide()
        }
        applyScaleMode()
        playerViewNp.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (scaleMode == 3) applyScaleMode()
        }
        surfaceVlc = findViewById(R.id.surface_vlc_np)
        val hideIds = listOf(
            R.id.btn_np_close, R.id.iv_np_art, R.id.tv_np_title, R.id.tv_np_artist,
            R.id.queue_section, R.id.seek_np, R.id.row_np_times,
            R.id.row_np_transport, R.id.row_np_volume, R.id.row_np_queuebtn,
        )
        for (id in hideIds) findViewById<View>(id).visibility = View.GONE
        npRoot.setPadding(0, 0, 0, 0)
        npRoot.setBackgroundColor(android.graphics.Color.BLACK)
        videoRoot.visibility = View.VISIBLE
        val selector = androidx.media3.exoplayer.mediacodec.MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunedDecoder ->
            val infos = androidx.media3.exoplayer.mediacodec.MediaCodecUtil.getDecoderInfos(
                mimeType,
                requiresSecureDecoder,
                requiresTunedDecoder,
            )
            if (mimeType == "video/mp4v-es") {
                // XviD/GMC: платформенный HW-декодер даёт артефакты — предпочитаем программный
                androidx.media3.exoplayer.mediacodec.MediaCodecUtil.getDecoderInfosSortedBySoftwareOnly(infos)
            } else {
                infos
            }
        }
        val p = androidx.media3.exoplayer.ExoPlayer.Builder(this)
            .setRenderersFactory(
                androidx.media3.exoplayer.DefaultRenderersFactory(this).setMediaCodecSelector(selector)
            )
            .setLoadControl(iptvLoadControl(this))
            .setSeekForwardIncrementMs(30_000)
            .setSeekBackIncrementMs(10_000)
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
        videoPlayer = p
        playerViewNp.player = p
        p.addListener(
            object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    when (state) {
                        Player.STATE_READY -> {
                            tvVStatus.text = ""
                            showVideoControls()
                        }
                        Player.STATE_ENDED -> {
                            val cur = videoItems.getOrNull(videoIndex)
                            val isIptv = cur?.id?.startsWith("iptv:") == true
                            if (!isIptv && videoIndex + 1 < videoItems.size) {
                                playVideoAt(videoIndex + 1)
                            } else if (isIptv) {
                                // живой канал не листаем дальше самопроизвольно
                                tvVStatus.text = "Трансляция завершена"
                            }
                        }
                    }
                }

                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                    DubPref.applyToPlayer(p, this@NowPlayingActivity)
                    if (::btnVAudio.isInitialized) {
                        val audioCount = tracks.groups
                            .filter { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO }
                            .sumOf { it.length }
                        btnVAudio.visibility = if (audioCount > 1) View.VISIBLE else View.GONE
                    }
                }

                override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                    if (scaleMode == 3) applyScaleMode()
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    btnVPlay.text = if (isPlaying) "❚❚" else "▶"
                    setKeepScreenOn(isPlaying)
                }

                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    val tracks = playerViewNp.tag as? Triple<*, *, *>
                    if (tracks != null && tvVStatus.tag != true) {
                        val vUrl = tracks.first as? String
                        val aUrl = tracks.second as? String
                        val host = tracks.third as? String
                        if (vUrl != null && aUrl != null && !host.isNullOrEmpty()) {
                            val locV = Catalog.localizeInvidiousUrl(vUrl, host)
                            val locA = Catalog.localizeInvidiousUrl(aUrl, host)
                            if (locV != vUrl || locA != aUrl) {
                                tvVStatus.tag = true
                                android.util.Log.e("EngineXNPVid", "retry localized via $host")
                                val pl2 = videoPlayer
                                if (pl2 != null) {
                                    val factory = androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(
                                        androidx.media3.datasource.DefaultDataSource.Factory(this@NowPlayingActivity)
                                    )
                                    val merged = androidx.media3.exoplayer.source.MergingMediaSource(
                                        factory.createMediaSource(androidx.media3.common.MediaItem.fromUri(locV)),
                                        factory.createMediaSource(androidx.media3.common.MediaItem.fromUri(locA)),
                                    )
                                    pl2.setMediaSource(merged, pl2.currentPosition.coerceAtLeast(0))
                                    pl2.prepare()
                                    pl2.play()
                                    return
                                }
                            }
                        }
                    }
                    // 403 с companion-хоста: URL протух/привязан к чужому IP.
                    // Локализация выше не помогает (URL уже на хосте), поэтому:
                    // сброс кэша + плохой хост в негативный список + свежий resolve.
                    val curItem = videoItems.getOrNull(videoIndex)
                    if (error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS &&
                        curItem?.id?.startsWith("yt:") == true &&
                        curItem.streamUrl.isEmpty() &&
                        videoIoRetries < 2
                    ) {
                        videoIoRetries++
                        val vid = curItem.id.removePrefix("yt:")
                        Catalog.invalidateYouTubeTracks(vid)
                        Catalog.markInvidiousHostFailed(tracks?.third as? String)
                        android.util.Log.e(
                            "EngineXNPVid",
                            "IO retry $videoIoRetries for $vid (fresh resolve)",
                        )
                        tvVStatus.text = "Поток недоступен, пробую заново…"
                        val pos = videoPlayer?.currentPosition?.coerceAtLeast(0) ?: 0L
                        playVideoAt(videoIndex, pos, isRetry = true)
                        return
                    }
                    tvVStatus.text = "Ошибка потока: ${error.errorCodeName}"
                    android.util.Log.e("EngineXNPVid", "video error", error)
                }
            }
        )
        fun walk(v: View) {
            v.setOnTouchListener { _, ev ->
                if (ev.action == android.view.MotionEvent.ACTION_DOWN) armVideoHide()
                false
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(videoOverlay)
        findViewById<Button>(R.id.btn_vclose_np).setOnClickListener { finish() }
        findViewById<Button>(R.id.btn_vpip_np).setOnClickListener { enterPipNp() }
        btnVChannels.visibility = if (videoItems.size > 1) View.VISIBLE else View.GONE
        btnVChannels.setOnClickListener { showChannelDialog() }
        btnVPlay.setOnClickListener {
            if (usingVlc) {
                val mp = vlcPlayer
                if (mp != null) {
                    if (mp.isPlaying) mp.pause() else mp.play()
                }
            } else {
                val pl = videoPlayer
                if (pl != null) {
                    if (pl.isPlaying) pl.pause() else pl.play()
                }
            }
            showVideoControls()
        }
        findViewById<Button>(R.id.btn_vback_np).setOnClickListener {
            videoSeekTo(maxOf(0L, videoPositionMs() - 5000))
            showVideoControls()
        }
        findViewById<Button>(R.id.btn_vfwd_np).setOnClickListener {
            videoSeekTo(videoPositionMs() + 5000)
            showVideoControls()
        }
        playerViewNp.setOnClickListener {
            if (videoOverlay.visibility == View.VISIBLE) {
                videoOverlay.visibility = View.GONE
                handler.removeCallbacks(videoHideRunnable)
            } else {
                showVideoControls()
            }
        }
        videoSeek.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) = Unit
                override fun onStartTrackingTouch(bar: SeekBar?) {
                    videoDragging = true
                }
                override fun onStopTrackingTouch(bar: SeekBar?) {
                    videoDragging = false
                    videoSeekTo(bar?.progress?.toLong() ?: 0L)
                }
            }
        )
        showVideoControls()
        handler.post(videoTicker)
        playVideoAt(videoIndex, Catalog.npVideoPositionMs)
    }

    private fun playVideoAt(index: Int, startPosMs: Long = 0L, isRetry: Boolean = false) {
        val st = videoItems.getOrNull(index) ?: return
        if (!isRetry) videoIoRetries = 0
        videoIndex = index
        Catalog.npVideoIndex = index
        Catalog.npVideoPositionMs = startPosMs
        tvVTitle.text = st.title
        tvVStatus.tag = false
        playerViewNp.tag = null
        btnVChannels.text = "Каналы ${index + 1}/${videoItems.size}"
        val aviPath = Catalog.localAviPath(st)
        if (aviPath != null) {
            ensureVlc()
            videoPlayer?.stop()
            playerViewNp.visibility = View.GONE
            surfaceVlc.visibility = View.VISIBLE
            usingVlc = true
            if (::btnVScale.isInitialized) btnVScale.visibility = View.GONE
            if (::btnVAudio.isInitialized) btnVAudio.visibility = View.GONE
            pendingVlcStartPosMs = startPosMs
            if (vlcSurfaceReady) startVlc(aviPath, startPosMs) else pendingVlcPath = aviPath
            return
        }
        usingVlc = false
        if (::btnVScale.isInitialized) btnVScale.visibility = View.VISIBLE
        if (vlcPlayer != null) {
            vlcPlayer?.stop()
            playerViewNp.visibility = View.VISIBLE
            surfaceVlc.visibility = View.GONE
        }
        val pl = videoPlayer ?: return
        fun startWith(url: String) {
            val item = androidx.media3.common.MediaItem.Builder()
                .setUri(url)
                .setMediaMetadata(
                    androidx.media3.common.MediaMetadata.Builder()
                        .setTitle(st.title)
                        .setArtist(st.subtitle.ifEmpty { null })
                        .setDisplayTitle(st.title)
                        .build()
                )
                .build()
            pl.setMediaItem(item, startPosMs)
            pl.prepare()
            pl.play()
            showVideoControls()
        }
        fun startMerged(videoUrl: String, audioUrl: String, host: String? = null) {
            playerViewNp.tag = if (!host.isNullOrEmpty()) Triple(videoUrl, audioUrl, host) else null
            val factory = androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(
                androidx.media3.datasource.DefaultDataSource.Factory(this)
            )
            val vSrc = factory.createMediaSource(androidx.media3.common.MediaItem.fromUri(videoUrl))
            val aSrc = factory.createMediaSource(androidx.media3.common.MediaItem.fromUri(audioUrl))
            val merged = androidx.media3.exoplayer.source.MergingMediaSource(vSrc, aSrc)
            pl.setMediaSource(merged, startPosMs)
            pl.prepare()
            pl.play()
            showVideoControls()
        }
        if (Catalog.isRemoteId(st.id) && st.streamUrl.isEmpty()) {
            tvVStatus.text = "Загрузка потока…"
            Thread {
                val (url, audioUrl, host) = if (st.id.startsWith("yt:")) {
                    Catalog.resolveYouTubeVideoTracks(st.id.removePrefix("yt:"))
                } else {
                    Triple(Catalog.resolveRemoteAudio(st.id), null, null)
                }
                runOnUiThread {
                    if (videoIndex == index) {
                        if (url != null && audioUrl != null) startMerged(url, audioUrl, host)
                        else if (url != null) {
                            // тег с хостом нужен 403-retry и для одиночного (muxed) URL
                            playerViewNp.tag =
                                if (!host.isNullOrEmpty()) Triple(url, null, host) else null
                            startWith(url)
                        }
                        else tvVStatus.text = "Не удалось получить поток"
                    }
                }
            }.start()
        } else {
            startWith(st.streamUrl)
        }
    }

    private fun ensureVlc() {
        if (vlcPlayer != null) return
        val lib = org.videolan.libvlc.LibVLC(
            this,
            arrayListOf("--codec=avcodec", "--avcodec-hw=none", "--aout=opensles"),
        )
        vlc = lib
        val mp = org.videolan.libvlc.MediaPlayer(lib)
        vlcPlayer = mp
        surfaceVlc.holder.addCallback(
            object : android.view.SurfaceHolder.Callback {
                override fun surfaceCreated(holder: android.view.SurfaceHolder) {
                    mp.vlcVout.setVideoView(surfaceVlc)
                    mp.vlcVout.attachViews()
                    vlcSurfaceReady = true
                    applyVlcFit()
                    pendingVlcPath?.let { startVlc(it, pendingVlcStartPosMs) }
                    pendingVlcPath = null
                }

                override fun surfaceChanged(
                    holder: android.view.SurfaceHolder,
                    format: Int,
                    width: Int,
                    height: Int,
                ) {
                    if (width > 0 && height > 0) {
                        lastVlcVideoW = width
                        lastVlcVideoH = height
                    }
                    applyVlcFit()
                }

                override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {
                    vlcSurfaceReady = false
                    mp.vlcVout.detachViews()
                }
            }
        )
        mp.setEventListener { event ->
            when (event.type) {
                org.videolan.libvlc.MediaPlayer.Event.Playing -> runOnUiThread {
                    btnVPlay.text = "❚❚"
                    tvVStatus.text = ""
                    setKeepScreenOn(true)
                }
                org.videolan.libvlc.MediaPlayer.Event.Paused,
                org.videolan.libvlc.MediaPlayer.Event.Stopped -> runOnUiThread {
                    btnVPlay.text = "▶"
                    setKeepScreenOn(false)
                }
                org.videolan.libvlc.MediaPlayer.Event.EndReached -> runOnUiThread {
                    if (videoIndex + 1 < videoItems.size) playVideoAt(videoIndex + 1)
                }
                org.videolan.libvlc.MediaPlayer.Event.EncounteredError -> runOnUiThread {
                    tvVStatus.text = "Ошибка потока (VLC)"
                }
            }
        }
    }

    private fun applyVlcFit() {
        // размер окна для VLC: он сам масштабирует вывод под него
        val mp = vlcPlayer ?: return
        val vw = surfaceVlc.width
        val vh = surfaceVlc.height
        if (vw <= 0 || vh <= 0) return
        android.util.Log.e("EngineXNPVid", "setWindowSize ${vw}x$vh")
        mp.vlcVout.setWindowSize(vw, vh)
    }

    private fun startVlc(path: String, startPosMs: Long = 0L) {
        val mp = vlcPlayer ?: return
        val lib = vlc ?: return
        val media = org.videolan.libvlc.Media(lib, android.net.Uri.fromFile(java.io.File(path)))
        media.addOption(":codec=avcodec")
        media.addOption(":avcodec-hw=none")
        mp.media = media
        media.release()
        mp.play()
        if (startPosMs > 0) mp.time = startPosMs
        showVideoControls()
    }

    private fun showChannelDialog() {
        if (videoItems.size <= 1) return
        val names = videoItems.mapIndexed { i, st ->
            (if (i == videoIndex) "▶ " else "") + st.title
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Каналы")
            .setItems(names) { _, which -> playVideoAt(which) }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun enterPipNp() {
        try {
            enterPictureInPictureMode(
                android.app.PictureInPictureParams.Builder()
                    .setAspectRatio(android.util.Rational(16, 9))
                    .build()
            )
        } catch (e: Exception) {
            tvVStatus.text = "PiP недоступен: ${e.message}"
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (!videoMode) return
        if (isInPictureInPictureMode) {
            val factor = (newConfig.smallestScreenWidthDp / 400f).coerceIn(0.35f, 1f)
            videoOverlay.post {
                videoOverlay.pivotX = videoOverlay.width / 2f
                videoOverlay.pivotY = videoOverlay.height / 2f
                videoOverlay.scaleX = factor
                videoOverlay.scaleY = factor
            }
            armVideoHide()
        } else {
            videoOverlay.scaleX = 1f
            videoOverlay.scaleY = 1f
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!videoMode) {
            recreate()
        } else if (scaleMode == 3) {
            // экран повернули — авто-масштаб пересчитать под новое соотношение сторон
            applyScaleMode()
        }
    }

    private inner class QueueAdapter : BaseAdapter() {
        override fun getCount(): Int = queueItems.size
        override fun getItem(position: Int): androidx.media3.common.MediaItem = queueItems[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@NowPlayingActivity).apply {
                orientation = LinearLayout.VERTICAL
                val d = resources.displayMetrics.density
                setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
            }
            row.removeAllViews()
            val item = queueItems[position]
            val meta = item.mediaMetadata
            val current = position == controller?.currentMediaItemIndex
            row.addView(TextView(this@NowPlayingActivity).apply {
                text = (if (current) "▶ " else "") +
                    meta.title?.toString().orEmpty().ifBlank { "Без названия" }
                setTextColor(if (current) 0xFFFB7185.toInt() else 0xFFFFFFFF.toInt())
                textSize = 15f
                maxLines = 1
                setSingleLine(true)
            })
            val artist = meta.artist?.toString().orEmpty()
            if (artist.isNotBlank()) {
                row.addView(TextView(this@NowPlayingActivity).apply {
                    text = artist
                    setTextColor(0xFF9AA0A6.toInt())
                    textSize = 12f
                    maxLines = 1
                    setSingleLine(true)
                })
            }
            return row
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun coverNormalDp(): Int {
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return if (land) minOf(240, maxOf(130, resources.configuration.screenHeightDp - 110)) else 240
    }

    /** Альбомная ориентация NP: обложка слева, управление справа - всё на экране. */
    private fun applyLandscapeNp() {
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, 0, dp(16), 0)
        }
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }

        fun move(v: View) {
            (v.parent as? ViewGroup)?.removeView(v)
        }
        val rightViews = listOf<View>(
            tvTitle, tvArtist, queueSection, seekBar, rowTimes,
            rowTransport, rowVolume, rowQueueBtn,
        )
        move(btnClose)
        move(ivArt)
        rightViews.forEach(::move)
        // заголовок с кнопками выше - очереди больше места в ландшафте
        (tvTitle.layoutParams as? LinearLayout.LayoutParams)?.let { it.topMargin = dp(2) }
        val cw = coverNormalDp()
        ivArt.layoutParams = LinearLayout.LayoutParams(dp(cw), dp(cw)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(14)
        }
        left.addView(btnClose)
        left.addView(ivArt)
        rightViews.forEach { right.addView(it) }
        npRoot.orientation = LinearLayout.HORIZONTAL
        npRoot.setPadding(dp(18), dp(10), dp(18), dp(10))
        npRoot.addView(left, 0)
        npRoot.addView(right, 1)
    }

    private fun toggleQueue() {
        queueOpen = !queueOpen
        queueSection.visibility = if (queueOpen) View.VISIBLE else View.GONE
        btnQueue.text = if (queueOpen) "⌄ Свернуть" else "☰ Очередь"
        val lp = ivArt.layoutParams as LinearLayout.LayoutParams
        if (queueOpen) {
            lp.width = dp(72); lp.height = dp(72)
            lp.gravity = Gravity.START
            lp.topMargin = dp(16)
            tvTitle.gravity = Gravity.START
            tvArtist.gravity = Gravity.START
            seekBar.visibility = View.GONE
            rowTimes.visibility = View.GONE
            refreshQueue()
            updateQueueButtons()
            if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                rowVolume.visibility = View.GONE
                val qlp = queueSection.layoutParams as LinearLayout.LayoutParams
                qlp.height = dp((resources.configuration.screenHeightDp * 0.545f).toInt().coerceIn(200, 300))
                qlp.topMargin = dp(2)
                qlp.weight = 0f
                queueSection.layoutParams = qlp
            }
        } else {
            val cw = coverNormalDp(); lp.width = dp(cw); lp.height = dp(cw)
            lp.gravity = Gravity.CENTER_HORIZONTAL
            lp.topMargin = dp(16)
            tvTitle.gravity = Gravity.CENTER
            tvArtist.gravity = Gravity.CENTER
            val live = (controller?.duration ?: 0L) <= 0
            seekBar.visibility = if (live) View.GONE else View.VISIBLE
            rowTimes.visibility = if (live) View.GONE else View.VISIBLE
            if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                rowVolume.visibility = View.VISIBLE
                val qlp = queueSection.layoutParams as LinearLayout.LayoutParams
                qlp.height = 0
                qlp.weight = 1f
                queueSection.layoutParams = qlp
            }
        }
        ivArt.layoutParams = lp
        ivArt.requestLayout()
    }

    private fun refreshQueue() {
        val c = controller ?: return
        queueItems = (0 until c.mediaItemCount).mapNotNull {
            runCatching { c.getMediaItemAt(it) }.getOrNull()
        }
        (lvQueue.adapter as? QueueAdapter)?.notifyDataSetChanged()
        lvQueue.setSelection(c.currentMediaItemIndex.coerceAtLeast(0))
    }

    private fun updateQueueButtons() {
        val c = controller ?: return
        val accent = 0xFFFB7185.toInt()
        val grey = 0xFF9AA0A6.toInt()
        btnShuffle.setTextColor(if (c.shuffleModeEnabled) accent else grey)
        btnRepeat.text = when (c.repeatMode) {
            Player.REPEAT_MODE_ONE -> "🔁 1"
            Player.REPEAT_MODE_ALL -> "🔁 Все"
            else -> "🔁 Повтор"
        }
        btnRepeat.setTextColor(if (c.repeatMode != Player.REPEAT_MODE_OFF) accent else grey)
        val fav = c.currentMediaItem?.mediaId?.let { Catalog.isFavorite(it) } == true
        btnFav.text = if (fav) "❤️ Нравится" else "🤍 Нравится"
        btnFav.setTextColor(if (fav) accent else grey)
    }

    private fun toggleCurrentFavorite() {
        val c = controller ?: return
        val item = c.currentMediaItem ?: return
        val meta = item.mediaMetadata
        val url = item.localConfiguration?.uri?.toString().orEmpty()
        if (url.isEmpty()) {
            Toast.makeText(this, "Недоступно для этого источника", Toast.LENGTH_SHORT).show()
            return
        }
        val st = Station(
            item.mediaId,
            meta.title?.toString().orEmpty(),
            meta.artist?.toString().orEmpty(),
            url,
            meta.artworkUri?.toString(),
        )
        Catalog.toggleFavorite(st)
        updateQueueButtons()
    }

    private fun showLyrics() {
        val c = controller ?: return
        val meta = c.currentMediaItem?.mediaMetadata ?: return
        val title = meta.title?.toString().orEmpty()
        val artist = meta.artist?.toString().orEmpty()
        val durSec = if (c.duration > 0) c.duration / 1000 else 0
        Thread {
            var text = ""
            text = try {
                LyricsLookup.fetchLyrics(title, artist, durSec.toInt())
            } catch (e: Exception) {
                ""
            }
            val shown = text.ifBlank { "Текст не найден" }
            runOnUiThread {
                AlertDialog.Builder(this)
                    .setTitle(title.ifBlank { "Текст песни" })
                    .setMessage(shown)
                    .setPositiveButton("Закрыть", null)
                    .show()
            }
        }.start()
    }

    /** Последний ключ обложки, по которой уже построен фон (refreshMeta зовётся часто). */
    private var tintedArtKey: String? = null
    private var lastArtUri: android.net.Uri? = null

    /**
     * Liquid Glass фон от обложки: доминантный цвет кадра -> градиент корня
     * (яркий верх от обложки, глубокий низ) + акцент прогресс-бара.
     * Фон — не чистый чёрный, а живой цвет текущего медиа (стиль Apple TV).
     */
    private fun applyArtworkTint(artUri: android.net.Uri?) {
        val key = artUri?.toString()
        if (key == tintedArtKey) return
        tintedArtKey = key
        // Образы (Looks): 1=Тёмное (дефолтный градиент), 2=Минимал (нейтральная серость).
        when (getSharedPreferences("enginex", MODE_PRIVATE).getInt("glass_look", 0)) {
            1 -> {
                npRoot.background = getDrawable(R.drawable.bg_app_gradient)
                return
            }
            2 -> {
                npRoot.background = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(0xFF2A2E35.toInt(), 0xFF17191D.toInt(), 0xFF101216.toInt()),
                )
                return
            }
        }
        if (artUri == null) {
            npRoot.background = getDrawable(R.drawable.bg_app_gradient)
            return
        }
        Thread {
            val bmp = try {
                val stream = if (artUri.scheme == "http" || artUri.scheme == "https") {
                    java.net.URL(artUri.toString()).openStream()
                } else {
                    contentResolver.openInputStream(artUri)
                } ?: return@Thread
                stream.use {
                    val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 8 }
                    android.graphics.BitmapFactory.decodeStream(it, null, opts)
                }
            } catch (e: Exception) {
                null
            } ?: return@Thread
            val small = android.graphics.Bitmap.createScaledBitmap(bmp, 32, 32, true)
            var rSum = 0.0; var gSum = 0.0; var bSum = 0.0; var wSum = 0.0
            val hsv = FloatArray(3)
            for (y in 0 until small.height) {
                for (x in 0 until small.width) {
                    val px = small.getPixel(x, y)
                    android.graphics.Color.colorToHSV(px, hsv)
                    // Взвешиваем насыщенные пиксели: именно они задают характер обложки.
                    val w = hsv[1].toDouble() * (0.3 + hsv[2])
                    if (w <= 0.02) continue
                    rSum += android.graphics.Color.red(px) * w
                    gSum += android.graphics.Color.green(px) * w
                    bSum += android.graphics.Color.blue(px) * w
                    wSum += w
                }
            }
            if (wSum <= 0.0) return@Thread
            val dom = android.graphics.Color.rgb(
                (rSum / wSum).toInt(), (gSum / wSum).toInt(), (bSum / wSum).toInt(),
            )
            fun blend(to: Int, r: Float): Int = android.graphics.Color.argb(
                255,
                (android.graphics.Color.red(dom) * (1 - r) + android.graphics.Color.red(to) * r).toInt(),
                (android.graphics.Color.green(dom) * (1 - r) + android.graphics.Color.green(to) * r).toInt(),
                (android.graphics.Color.blue(dom) * (1 - r) + android.graphics.Color.blue(to) * r).toInt(),
            )
            val top = blend(android.graphics.Color.WHITE, 0.38f)   // яркий верх от обложки
            val mid = blend(android.graphics.Color.BLACK, 0.45f)   // глубокий середина
            val bottom = blend(android.graphics.Color.BLACK, 0.78f)
            val accent = blend(android.graphics.Color.WHITE, 0.15f)
            val grad = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(top, mid, bottom),
            )
            runOnUiThread {
                if (tintedArtKey != key) return@runOnUiThread
                npRoot.background = grad
                try {
                    seekBar.progressTintList =
                        android.content.res.ColorStateList.valueOf(accent)
                    seekBar.thumbTintList =
                        android.content.res.ColorStateList.valueOf(accent)
                } catch (_: Exception) {}
            }
        }.start()
    }

    /** Остановить Canvas и вернуть статичную обложку. */
    private fun stopCanvas() {
        canvasKey = null
        try {
            canvasPlayer?.stop()
            canvasPlayer?.clearMediaItems()
        } catch (_: Exception) {}
        canvasView?.visibility = android.view.View.GONE
        ivArt.visibility = android.view.View.VISIBLE
    }

    /**
     * Canvas для YouTube-аудио: глухой второй плеер крутит первые 10 секунд
     * видео-дорожки по кругу фоном вместо статической обложки (стиль Prism Canvas).
     * В видео-режиме не работает — там видео играет основной плеер.
     */
    private fun updateCanvas(mediaId: String?) {
        if (intent.getBooleanExtra("video_mode", false)) return
        val vid = mediaId?.removePrefix("yt:")
        if (vid == null || mediaId == vid || canvasKey == mediaId) {
            if (vid == null || mediaId == vid) stopCanvas()
            return
        }
        canvasKey = mediaId
        Thread {
            val tracks = try {
                Catalog.resolveYouTubeVideoTracks(vid)
            } catch (e: Exception) {
                Triple<String?, String?, String?>(null, null, null)
            }
            val vUrl = tracks.first
            runOnUiThread {
                if (canvasKey != mediaId) return@runOnUiThread
                if (vUrl.isNullOrEmpty()) {
                    stopCanvas()
                    return@runOnUiThread
                }
                try {
                    val p = canvasPlayer ?: androidx.media3.exoplayer.ExoPlayer.Builder(this).build()
                        .also { canvasPlayer = it }
                    canvasView?.player = p
                    val clipped = androidx.media3.common.MediaItem.Builder()
                        .setUri(vUrl)
                        .setClippingConfiguration(
                            androidx.media3.common.MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(0)
                                .setEndPositionMs(10_000)
                                .build()
                        )
                        .build()
                    p.setMediaItem(clipped)
                    p.repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE
                    p.volume = 0f
                    p.prepare()
                    p.play()
                    canvasView?.visibility = android.view.View.VISIBLE
                    ivArt.visibility = android.view.View.INVISIBLE
                } catch (e: Exception) {
                    android.util.Log.e("EngineXCanvas", "canvas start failed: ${e.message}")
                    stopCanvas()
                }
            }
        }.start()
    }

    private fun placeholderFor(title: String): android.graphics.drawable.GradientDrawable {
        val palette = intArrayOf(
            0xFF7C4DFF.toInt(), 0xFFFF2D55.toInt(), 0xFF00BFA5.toInt(), 0xFF0091EA.toInt(),
            0xFFFF6D00.toInt(), 0xFF00C853.toInt(), 0xFFD500F9.toInt(), 0xFFFF5722.toInt(),
        )
        val base = palette[Math.floorMod(title.hashCode(), palette.size)]
        fun blend(to: Int, r: Float): Int = android.graphics.Color.argb(
            255,
            (android.graphics.Color.red(base) * (1 - r) + android.graphics.Color.red(to) * r).toInt(),
            (android.graphics.Color.green(base) * (1 - r) + android.graphics.Color.green(to) * r).toInt(),
            (android.graphics.Color.blue(base) * (1 - r) + android.graphics.Color.blue(to) * r).toInt(),
        )
        val top = blend(android.graphics.Color.WHITE, 0.48f)
        val bottom = blend(android.graphics.Color.BLACK, 0.12f)
        return android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(top, bottom),
        ).apply {
            cornerRadius = 24 * resources.displayMetrics.density
            setStroke((1 * resources.displayMetrics.density).toInt(), 0x59FFFFFF.toInt())
        }
    }

    private var npArtistBase = ""
    private var npVideoId: String? = null
    private val npDislikeCache = mutableMapOf<String, Long>()

    private fun refreshDislikes(mediaId: String?) {
        val vid = SponsorBlock.youtubeVideoIdOf(mediaId)
        npVideoId = vid
        if (vid == null) return
        val cached = npDislikeCache[vid]
        if (cached != null) {
            applyDislikes(vid, cached)
            return
        }
        Thread {
            val count = DislikeCount.fetch(vid)
            if (count >= 0) npDislikeCache[vid] = count
            runOnUiThread { applyDislikes(vid, count) }
        }.start()
    }

    private fun applyDislikes(vid: String, count: Long) {
        if (npVideoId != vid || count < 0) return
        val suffix = " · Дизлайки: ${DislikeCount.formatCompact(count)}"
        tvArtist.text = (npArtistBase + suffix).trimStart(' ', '·')
    }

    private fun refreshMeta(meta: androidx.media3.common.MediaMetadata? = null) {
        val c = controller ?: return
        val itemMeta = c.currentMediaItem?.mediaMetadata
        val meta = meta ?: itemMeta ?: c.mediaMetadata
        val titleStr = meta.title?.toString()?.ifBlank { null }
            ?: itemMeta?.title?.toString()?.ifBlank { null } ?: "—"
        tvTitle.text = titleStr
        tvArtist.text = meta.artist?.toString()?.ifBlank { null }
            ?: itemMeta?.artist?.toString().orEmpty()
        npArtistBase = tvArtist.text?.toString().orEmpty()
        refreshDislikes(c.currentMediaItem?.mediaId)
        updateCanvas(c.currentMediaItem?.mediaId)
        val art = meta.artworkUri ?: itemMeta?.artworkUri
        lastArtUri = art
        if (art != null) {
            ivArt.background = placeholderFor(titleStr)
            ivArt.load(Catalog.artUrl(art.toString())) {
                crossfade(true)
                error(placeholderFor(titleStr))
            }
            applyArtworkTint(art)
        } else {
            ivArt.setImageDrawable(null)
            ivArt.background = placeholderFor(titleStr)
            applyArtworkTint(null)
        }
        btnPlay.text = if (c.isPlaying) "❚❚" else "▶"
        if (queueOpen) {
            refreshQueue()
            updateQueueButtons()
        }
    }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000).toInt()
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    override fun onDestroy() {
        setKeepScreenOn(false)
        try { canvasPlayer?.release() } catch (_: Exception) {}
        canvasPlayer = null
        canvasView?.player = null
        if (videoMode) {
            handler.removeCallbacks(videoTicker)
            handler.removeCallbacks(videoHideRunnable)
            videoPlayer?.release()
            videoPlayer = null
            vlcPlayer?.release()
            vlcPlayer = null
            vlc?.release()
            vlc = null
        }
        handler.removeCallbacks(ticker)
        controller?.removeListener(playerListener)
        controller?.release()
        controller = null
        super.onDestroy()
    }
}
