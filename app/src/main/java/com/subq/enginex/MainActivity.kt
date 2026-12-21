package com.subq.enginex

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.os.Build
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.graphics.Outline
import android.util.TypedValue
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.GridView
import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import coil.load
import com.google.common.util.concurrent.MoreExecutors

/** Буферизация видео/IPTV: профиль из настроек (по умолчанию старт 2.5 c, ребуфер 5 c). */
fun iptvLoadControl(context: Context): androidx.media3.exoplayer.LoadControl =
    PlaybackTuning.newLoadControl(context)


class MainActivity : Activity() {

    private enum class Mode { HOME, RADIO, LIBRARY, IPTV, YOUTUBE, RUTUBE, SOUNDCLOUD, AUDIUS, ARCHIVE, JAMENDO, WAVE, FAVS, SUBS, REPLAY, PLAYLISTS, PLAYLIST_ITEMS, PODCASTS, PODCAST_EPISODES }

    private var controller: MediaController? = null
    private var mode = Mode.HOME
    private var appPlaylistId: String = ""
    private var appPlaylistTitle: String = ""
    private var podcastShows: List<PodcastShow> = emptyList()
    private var podcastEpisodes: List<Station> = emptyList()
    private var podcastShowId: String = ""
    private var podcastShowTitle: String = ""
    private var podcastLoading: Boolean = false
    private var libraryVideo = false
    private var videoFolder: String? = null // null = все папки (сегмент Видео)
    private var videoOnlyRu = false // только видео с русской озвучкой (бейдж из DubPref)
    private var libTab = 0 // 0 песни, 1 артисты, 2 папки, 3 плейлисты, 4 загруженные, 5 подборки, 6 аудиокниги
    private var libSort = 0 // 0 название, 1 артист, 2 альбом, 3 папка
    private var libGroupKind = 0 // 0 нет, 1 артист, 2 папка, 3 плейлист, 4 подборка
    private var libGroupKey = ""
    private var libGroupTitle = ""
    private var libQuery = ""
    private var libCollectionSongs: List<Station> = emptyList()
    private var filteredCollections: List<Catalog.OnlineCollection> = emptyList()
    private lateinit var gvCollections: GridView
    private var items: List<Station> = emptyList()
    private var akListingCache: List<Station> = emptyList()
    private var akSongs: List<Station> = emptyList()
    private var akChapterIndex: Map<String, Pair<String, Int>> = emptyMap()
    private var akBookTitle: String = ""
    private var akPlayIdxAfterLoad: Int = -1
    private var ytResults: List<Station> = emptyList()
    private var rutubeResults: List<Station> = emptyList()
    private var scResults: List<Station> = emptyList()
    private var audiusResults: List<Station> = emptyList()
    private var archiveResults: List<Station> = emptyList()
    private var jamendoResults: List<Station> = emptyList()
    private var waveItems: List<Station> = emptyList()
    private var subsCache: List<Station> = emptyList()
    private var subsLoading = false
    private var prevStation: Station? = null
    private var prevStartedAtMs = 0L
    private var prevVia = ""

    private lateinit var status: TextView
    private lateinit var listView: ListView
    private lateinit var stationAdapter: StationAdapter
    private lateinit var spinGroup: Spinner
    private lateinit var spinPlaylist: Spinner
    private lateinit var spinRadioGroup: Spinner
    private lateinit var featuredRow: LinearLayout
    private lateinit var tvNow: TextView
    private lateinit var ivNow: ImageView
    private lateinit var sectionTitle: TextView
    private lateinit var playerView: PlayerView
    private lateinit var videoContainer: FrameLayout
    private lateinit var controlsOverlay: View
    private lateinit var btnPlayCenter: Button
    private lateinit var seekBar: SeekBar
    private lateinit var seekVolume: SeekBar
    private lateinit var tvTimeCur: TextView
    private lateinit var tvTimeDur: TextView
    private lateinit var channelPanel: View
    private lateinit var spinGroupFull: Spinner
    private lateinit var listChannelsFull: ListView
    private lateinit var btnChannels: Button
    private var panelChannels: List<Station> = emptyList()
    private val seekHandler = Handler(Looper.getMainLooper())
    private var seekDragging = false
    private val seekUpdater = object : Runnable {
        override fun run() {
            val lp = localPlayer
            if (videoFullscreen && lp != null) {
                val dur = lp.duration
                if (dur > 0) {
                    seekBar.max = dur.toInt()
                    if (!seekDragging) seekBar.progress = lp.currentPosition.toInt()
                    tvTimeCur.text = formatTime(lp.currentPosition)
                    tvTimeDur.text = formatTime(dur)
                }
                seekHandler.postDelayed(this, 500)
            }
        }
    }
    private var videoFullscreen = false
    private val fsHideHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val hideControlsRunnable = Runnable {
        if (isInPictureInPictureMode || videoFullscreen) {
            controlsOverlay.visibility = View.GONE
            if (::channelPanel.isInitialized) channelPanel.visibility = View.GONE
        }
    }
    private var fsOrientationListener: android.view.OrientationEventListener? = null
    private var fsSeenLandscape = false
    private var fsPortraitSinceMs = 0L
    private var fsLastPortraitZone = false
    private val fsPortraitExitRunnable = Runnable {
        if (videoFullscreen && fsSeenLandscape && fsLastPortraitZone) {
            exitVideoFullscreen()
        }
    }
    private var origParent: ViewGroup? = null
    private var origIndex = -1
    private var origLp: ViewGroup.LayoutParams? = null
    private var origPlayerLp: ViewGroup.LayoutParams? = null
    private var localPlayer: ExoPlayer? = null

    // ---------------- автосинхронизация избранного ----------------

    private var syncRunning = false

    private fun syncPrefs() = getSharedPreferences("sync_prefs", MODE_PRIVATE)

    private fun storedSyncUri(): Uri? =
        syncPrefs().getString("sync_uri", null)?.let { Uri.parse(it) }

    private fun rememberSyncUri(uri: Uri) {
        // persistable grant нужен, чтобы автосинхронизация работала без пикера каждый раз
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        syncPrefs().edit().putString("sync_uri", uri.toString()).apply()
    }

    private fun forgetSyncUri() {
        syncPrefs().edit().remove("sync_uri").apply()
    }

    /** Автосинхронизация: при старте/возврате в приложение и после лайков (троттлинг 60 c). */
    private fun maybeAutoSync(force: Boolean = false) {
        runOnUiThread {
            if (syncRunning) return@runOnUiThread
            val uri = storedSyncUri() ?: return@runOnUiThread
            val last = syncPrefs().getLong("sync_last_ms", 0L)
            if (!force && System.currentTimeMillis() - last < 60_000L) return@runOnUiThread
            syncLibrary(uri, auto = true)
        }
    }

    private val palette = listOf(
        "#f43f5e", "#7c4dff", "#0091ea", "#00bfa5", "#ff9100", "#e040fb", "#304ffe",
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Catalog.init(this)
        Catalog.onFavoriteToggled = { maybeAutoSync(force = true) }
        setContentView(R.layout.activity_main)

        val root = findViewById<View>(R.id.root_layout)
        val density = resources.displayMetrics.density
        val baseL = (16 * density).toInt()
        val baseT = (16 * density).toInt()
        val baseR = (16 * density).toInt()
        root.setOnApplyWindowInsetsListener { v, insets ->
            val left: Int
            val top: Int
            val right: Int
            val bottom: Int
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
                left = bars.left
                top = bars.top
                right = bars.right
                bottom = bars.bottom
            } else {
                @Suppress("DEPRECATION")
                left = insets.systemWindowInsetLeft
                @Suppress("DEPRECATION")
                top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                right = insets.systemWindowInsetRight
                @Suppress("DEPRECATION")
                bottom = insets.systemWindowInsetBottom
            }
            val landscape = v.resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE
            val baseB = ((if (landscape) 12 else 40) * density).toInt()
            v.setPadding(baseL + left, baseT + top, baseR + right, baseB + bottom)
            insets
        }
        root.requestApplyInsets()

        status = findViewById(R.id.status)
        listView = findViewById(R.id.list_stations)
        spinGroup = findViewById(R.id.spin_group)
        spinPlaylist = findViewById(R.id.spin_playlist)
        spinRadioGroup = findViewById(R.id.spin_radio_group)
        val radioSpinAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            Catalog.radioGroupsAll,
        )
        radioSpinAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinRadioGroup.adapter = radioSpinAdapter
        spinRadioGroup.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (mode == Mode.RADIO) refreshList()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        featuredRow = findViewById(R.id.featured_row)
        tvNow = findViewById(R.id.tv_now)
        ivNow = findViewById(R.id.iv_now)
        roundArt(ivNow)
        sectionTitle = findViewById(R.id.section_title)
        playerView = findViewById(R.id.player_view)
        localPlayer = ExoPlayer.Builder(this)
            .setLoadControl(iptvLoadControl(this))
            .setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder()
                    .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                    .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true,
            )
            .build()
        localPlayer?.trackSelectionParameters = localPlayer!!.trackSelectionParameters
            .buildUpon()
            .setPreferredAudioLanguages("ru", "en")
            .setPreferredTextLanguages("ru", "en")
            .build()
        playerView.player = localPlayer
        videoContainer = findViewById(R.id.video_container)
        controlsOverlay = findViewById(R.id.video_controls_overlay)
        btnPlayCenter = findViewById(R.id.btn_play_center)
        btnPlayCenter.setOnClickListener {
            val lp = localPlayer ?: return@setOnClickListener
            if (lp.isPlaying) lp.pause() else lp.play()
        }
        findViewById<Button>(R.id.btn_skip_back).setOnClickListener {
            localPlayer?.let { it.seekTo(maxOf(0L, it.currentPosition - 5000)) }
        }
        findViewById<Button>(R.id.btn_skip_fwd).setOnClickListener {
            localPlayer?.let { it.seekTo(it.currentPosition + 5000) }
        }
        controlsOverlay.setOnClickListener { controlsOverlay.visibility = View.GONE }
        armControlsAutoHide()
        channelPanel = findViewById(R.id.channel_panel)
        spinGroupFull = findViewById(R.id.spin_group_full)
        listChannelsFull = findViewById(R.id.list_channels_full)
        btnChannels = findViewById(R.id.btn_channels)
        btnChannels.setOnClickListener {
            if (channelPanel.visibility == View.VISIBLE) {
                channelPanel.visibility = View.GONE
            } else {
                refreshChannelPanel()
                channelPanel.visibility = View.VISIBLE
            }
        }
        channelPanel.setOnClickListener { }
        spinGroupFull.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                refreshChannelPanelList()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        listChannelsFull.setOnItemClickListener { _, _, position, _ ->
            val st = panelChannels.getOrNull(position) ?: return@setOnItemClickListener
            val direct = panelChannels.filter { it.streamUrl.isNotEmpty() }
            val idx = direct.indexOf(st)
            channelPanel.visibility = View.GONE
            if (idx >= 0) playWithVideo(st, direct, idx)
        }
        playerView.setOnClickListener {
            if (isInPictureInPictureMode) {
                showControls()
                return@setOnClickListener
            }
            // тап по строке списка мог "протечь" во вновь появившееся видео - сразу в ФС не уходим
            if (android.os.SystemClock.uptimeMillis() - videoShownAtMs < 900) {
                return@setOnClickListener
            }
            if (videoFullscreen) {
                showControls()
            } else {
                enterVideoFullscreen()
            }
        }
        seekBar = findViewById(R.id.seek_bar)
        seekVolume = findViewById(R.id.seek_volume)
        tvTimeCur = findViewById(R.id.tv_time_cur)
        tvTimeDur = findViewById(R.id.tv_time_dur)
        findViewById<Button>(R.id.btn_close_full).setOnClickListener { exitVideoFullscreen() }
        findViewById<Button>(R.id.btn_pip).setOnClickListener { enterPiP() }
        findViewById<Button>(R.id.btn_quality).setOnClickListener { showQualityDialog() }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) = Unit
            override fun onStartTrackingTouch(bar: SeekBar?) {
                seekDragging = true
            }
            override fun onStopTrackingTouch(bar: SeekBar?) {
                seekDragging = false
                localPlayer?.seekTo(bar?.progress?.toLong() ?: 0L)
            }
        })
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        seekVolume.max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        seekVolume.progress = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        seekVolume.post {
            seekVolume.pivotX = seekVolume.width / 2f
            seekVolume.pivotY = seekVolume.height / 2f
        }
        seekVolume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, progress, 0)
                }
            }
            override fun onStartTrackingTouch(bar: SeekBar?) = Unit
            override fun onStopTrackingTouch(bar: SeekBar?) = Unit
        })
        val cornerRadius = 14 * resources.displayMetrics.density
        playerView.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, cornerRadius)
            }
        }
        playerView.clipToOutline = true
        localPlayer?.addListener(object : androidx.media3.common.Player.Listener {
            override fun onMediaItemTransition(
                mediaItem: androidx.media3.common.MediaItem?,
                reason: Int,
            ) {
                val title = mediaItem?.mediaMetadata?.title?.toString()
                if (!title.isNullOrBlank()) {
                    tvNow.text = title
                    status.text = "Играет: $title"
                    val art = mediaItem?.mediaMetadata?.artworkUri
                    if (art != null) {
                        ivNow.setBackgroundColor(Color.TRANSPARENT)
                        ivNow.load(Catalog.artUrl(art.toString())) { crossfade(true) }
                    } else {
                        ivNow.setImageDrawable(null)
                        ivNow.setBackgroundColor(Color.parseColor(paletteColor(title)))
                    }
                }
            }

            override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) {
                val t = mediaMetadata.title?.toString()
                if (!t.isNullOrBlank()) tvNow.text = t
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                localPlayer?.let { DubPref.applyToPlayer(it, this@MainActivity) }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (::btnPlayCenter.isInitialized) {
                    btnPlayCenter.text = if (isPlaying) "❚❚" else "▶"
                }
                updatePlayPauseIcon(isPlaying)
            }

            private var errorStreak = 0

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                android.util.Log.e("EngineXVid", "local player error: ${error.message}", error)
                // без авто-перескока: транзиентная ошибка HLS ≠ мёртвый канал
                val title = localPlayer?.currentMediaItem?.mediaMetadata?.title?.toString() ?: ""
                status.text = "Поток недоступен (${error.errorCodeName}): $title"
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == androidx.media3.common.Player.STATE_READY) errorStreak = 0
                if (state == androidx.media3.common.Player.STATE_ENDED &&
                    (mode == Mode.WAVE || mode == Mode.YOUTUBE)
                ) {
                    val idx = items.indexOfFirst { it.id == prevStation?.id }
                    if (idx >= 0 && idx + 1 < items.size) {
                        playAt(idx + 1)
                    } else {
                        finalizePrev()
                    }
                }
                applyLandscapeLayout()
            }
        })
        stationAdapter = StationAdapter()
        listView.adapter = stationAdapter

        findViewById<View>(R.id.btn_profile).setOnClickListener { showProfileMenu(it) }
        findViewById<Button>(R.id.btn_tab_home).setOnClickListener { setMode(Mode.HOME) }
        findViewById<Button>(R.id.btn_tab_radio).setOnClickListener { setMode(Mode.RADIO) }
        findViewById<Button>(R.id.btn_tab_library).setOnClickListener { setMode(Mode.LIBRARY) }
        findViewById<Button>(R.id.btn_tab_iptv).setOnClickListener { setMode(Mode.IPTV) }
        findViewById<Button>(R.id.btn_tab_youtube).setOnClickListener { setMode(Mode.YOUTUBE) }
        findViewById<Button>(R.id.btn_tab_wave).setOnClickListener { setMode(Mode.WAVE) }
        findViewById<Button>(R.id.btn_tab_rutube).setOnClickListener { setMode(Mode.RUTUBE) }
        findViewById<Button>(R.id.btn_tab_soundcloud).setOnClickListener { setMode(Mode.SOUNDCLOUD) }
        findViewById<Button>(R.id.btn_tab_audius).setOnClickListener { setMode(Mode.AUDIUS) }
        findViewById<Button>(R.id.btn_tab_archive).setOnClickListener { setMode(Mode.ARCHIVE) }
        findViewById<Button>(R.id.btn_tab_jamendo).setOnClickListener { setMode(Mode.JAMENDO) }
        findViewById<Button>(R.id.btn_tab_replay).setOnClickListener { setMode(Mode.REPLAY) }
        findViewById<Button>(R.id.btn_tab_favs).setOnClickListener { setMode(Mode.FAVS) }
        findViewById<Button>(R.id.btn_tab_subs).setOnClickListener { setMode(Mode.SUBS) }
        findViewById<Button>(R.id.btn_lib_music).setOnClickListener {
            libraryVideo = false
            styleLibrarySegment()
            ensureLibraryLoaded()
            refreshList()
        }
        findViewById<Button>(R.id.btn_lib_video).setOnClickListener {
            libraryVideo = true
            styleLibrarySegment()
            ensureLibraryLoaded()
            refreshList()
        }

        gvCollections = findViewById(R.id.gv_collections)
        gvCollections.adapter = CollectionsAdapter()
        gvCollections.setOnItemClickListener { _, _, position, _ ->
            filteredCollections.getOrNull(position)?.let { openCollection(it) }
        }
        // Back обрабатывает override onBackPressed() ниже (класс — обычный Activity,
        // onBackPressedDispatcher недоступен)
        val libSearch = findViewById<EditText>(R.id.ed_lib_search)
        libSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                libQuery = s?.toString()?.trim().orEmpty()
                if (mode == Mode.LIBRARY && !libraryVideo) refreshList()
            }
        })
        val tabIds = listOf(
            R.id.btn_libtab_songs, R.id.btn_libtab_artists, R.id.btn_libtab_folders,
            R.id.btn_libtab_playlists, R.id.btn_libtab_downloaded, R.id.btn_libtab_collections,
            R.id.btn_libtab_books,
        )
        tabIds.forEachIndexed { idx, id ->
            findViewById<Button>(id).setOnClickListener {
                libTab = idx
                libGroupKind = 0
                libGroupKey = ""
                if (libSearch.text.isNotEmpty()) libSearch.setText("") else refreshList()
                styleLibTabs()
            }
        }
        findViewById<Button>(R.id.btn_lib_sort).setOnClickListener {
            libSort = (libSort + 1) % 4
            styleLibTabs()
            refreshList()
        }

        val ytQuery = findViewById<EditText>(R.id.ed_yt_query)
        ytQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                runYtSearch(ytQuery.text.toString())
                true
            } else {
                false
            }
        }
        findViewById<Button>(R.id.btn_yt_search).setOnClickListener {
            runYtSearch(ytQuery.text.toString())
        }

        findViewById<Button>(R.id.btn_iptv_url).setOnClickListener { askIptvUrl() }
        findViewById<Button>(R.id.btn_iptv_file).setOnClickListener { pickIptvFile() }
        spinPlaylist.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val name = Catalog.iptvPlaylistNames.getOrNull(position) ?: return
                if (name != Catalog.activeIptvPlaylist) {
                    Catalog.setActiveIptvPlaylist(name)
                    if (mode == Mode.IPTV) refreshList()
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        findViewById<Button>(R.id.btn_iptv_del).setOnClickListener { confirmDeleteIptvPlaylist() }
        spinGroup.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (mode == Mode.IPTV) refreshList()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        listView.setOnItemClickListener { _, _, position, _ -> playAt(position) }
        listView.setOnItemLongClickListener { _, view, position, _ ->
            val st = items.getOrNull(position) ?: return@setOnItemLongClickListener true
            if (mode == Mode.PLAYLISTS && st.id.startsWith("apppl:")) {
                showPlaylistMenu(st.id.removePrefix("apppl:"))
            } else if (mode == Mode.PLAYLISTS && st.id == "appplnew") {
                askNewPlaylist(null)
            } else {
                showStationPopup(view, st)
            }
            true
        }

        findViewById<Button>(R.id.btn_playpause).setOnClickListener {
            val lp = localPlayer
            val playingNow: Boolean
            if (lp != null && videoContainer.visibility == View.VISIBLE) {
                playingNow = lp.isPlaying
                if (playingNow) lp.pause() else lp.play()
            } else {
                val c = controller ?: return@setOnClickListener
                playingNow = c.isPlaying
                if (playingNow) c.pause() else c.play()
            }
            val title = tvNow.text?.toString().orEmpty()
            status.text = if (playingNow) "Пауза: $title" else "Играет: $title"
        }
        findViewById<Button>(R.id.btn_prev).setOnClickListener {
            val lp = localPlayer
            if (lp != null && videoContainer.visibility == View.VISIBLE) lp.seekToPreviousMediaItem()
            else controller?.seekToPreviousMediaItem()
        }
        findViewById<Button>(R.id.btn_next).setOnClickListener {
            val lp = localPlayer
            if (lp != null && videoContainer.visibility == View.VISIBLE) lp.seekToNextMediaItem()
            else controller?.seekToNextMediaItem()
        }
        findViewById<Button>(R.id.btn_stop).setOnClickListener {
            if (videoFullscreen) exitVideoFullscreen()
            localPlayer?.stop()
            videoContainer.visibility = View.GONE
            controller?.stop()
            tvNow.text = "Остановлено"
            status.text = "Остановлено"
            clearNowArt()
            setTransportVisible(false)
            updatePlayPauseIcon(false)
            applyLandscapeLayout()
        }
        findViewById<View>(R.id.row_nowplay).setOnClickListener {
            if (videoContainer.visibility != View.VISIBLE) {
                startActivity(Intent(this, NowPlayingActivity::class.java))
            }
        }

        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        future.addListener(
            {
                controller = future.get()
                controller?.addListener(object : androidx.media3.common.Player.Listener {
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                        status.text = "Поток недоступен (${error.errorCodeName})"
                    }

                    override fun onMediaMetadataChanged(metadata: androidx.media3.common.MediaMetadata) {
                        val t = metadata.title?.toString()
                        if (!t.isNullOrBlank()) {
                            tvNow.text = t
                            setTransportVisible(true)
                        }
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        updatePlayPauseIcon(isPlaying)
                        if (isPlaying) setTransportVisible(true)
                    }

                    override fun onMediaItemTransition(
                        mediaItem: androidx.media3.common.MediaItem?,
                        reason: Int,
                    ) {
                        val title = mediaItem?.mediaMetadata?.title?.toString()
                        if (!title.isNullOrBlank()) {
                            tvNow.text = title
                            setTransportVisible(true)
                            status.text = "Играет: $title"
                            val art = mediaItem?.mediaMetadata?.artworkUri
                            if (art != null) {
                                ivNow.setBackgroundColor(Color.TRANSPARENT)
                                ivNow.load(Catalog.artUrl(art.toString())) { crossfade(true) }
                            } else {
                                ivNow.setImageDrawable(null)
                                ivNow.setBackgroundColor(Color.parseColor(paletteColor(title)))
                            }
                        }
                        applyLandscapeLayout()
                    }
                })
                refreshList() // статус по режиму, а не служебное сообщение
            },
            MoreExecutors.directExecutor(),
        )

        applyLandscapeLayout()
        Thread {
            Catalog.ensureLoaded()
            runOnUiThread {
                if (mode == Mode.HOME || mode == Mode.RADIO) refreshList()
            }
        }.start()

        setMode(Mode.HOME)
    }

    // ---------------- режимы и списки ----------------

    private fun setMode(newMode: Mode) {
        if (newMode == Mode.IPTV && !Pro.isPro(this)) {
            showProPaywall()
            return
        }
        mode = newMode
        if (newMode == Mode.RADIO || newMode == Mode.HOME) {
            if (videoFullscreen) exitVideoFullscreen()
            videoContainer.visibility = View.GONE
            localPlayer?.pause()
        }
        if (newMode == Mode.LIBRARY) ensureLibraryLoaded()
        if (newMode == Mode.RADIO) {
            Catalog.probeRadioAsync { if (mode == Mode.RADIO) refreshList() }
        }
        if (newMode == Mode.WAVE && waveItems.isEmpty()) {
            Thread {
                val q = Catalog.waveQueue()
                runOnUiThread {
                    waveItems = q
                    if (mode == Mode.WAVE) refreshList()
                }
            }.start()
        }
        if (newMode == Mode.SUBS && !subsLoading) {
            subsLoading = true
            subsCache = emptyList()
            Thread {
                val loaded = Catalog.authorSubscriptionStations(storedAuthorSubs())
                runOnUiThread {
                    subsCache = loaded
                    subsLoading = false
                    if (mode == Mode.SUBS) refreshList()
                }
            }.start()
        }
        if (newMode == Mode.PODCASTS && !podcastLoading) {
            podcastLoading = true
            if (podcastShows.isEmpty()) podcastShows = Podcasts.cachedTop(this)
            Thread {
                val shows = Podcasts.topShows(applicationContext)
                runOnUiThread {
                    podcastShows = shows
                    podcastLoading = false
                    if (mode == Mode.PODCASTS) refreshList()
                }
            }.start()
        }
        findViewById<View>(R.id.row_youtube).visibility =
            if (mode == Mode.YOUTUBE || mode == Mode.RUTUBE || mode == Mode.SOUNDCLOUD || mode == Mode.AUDIUS || mode == Mode.ARCHIVE || mode == Mode.JAMENDO) View.VISIBLE else View.GONE
        findViewById<View>(R.id.row_iptv).visibility =
            if (mode == Mode.IPTV) View.VISIBLE else View.GONE
        findViewById<View>(R.id.row_radio).visibility =
            if (mode == Mode.RADIO) View.VISIBLE else View.GONE
        findViewById<android.widget.EditText>(R.id.ed_yt_query).hint = when (mode) {
            Mode.RUTUBE -> "Поиск на Rutube"
            Mode.SOUNDCLOUD -> "Поиск на SoundCloud"
            Mode.AUDIUS -> "Поиск на Audius"
            Mode.ARCHIVE -> "Поиск в Internet Archive"
            Mode.JAMENDO -> "Поиск на Jamendo"
            else -> "Поиск на YouTube"
        }
        findViewById<View>(R.id.row_library).visibility =
            if (mode == Mode.LIBRARY) View.VISIBLE else View.GONE
        findViewById<View>(R.id.featured_scroll).visibility =
            if (mode == Mode.HOME &&
                resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
            ) View.VISIBLE else View.GONE
        sectionTitle.text = when (mode) {
            Mode.HOME -> "Быстрый старт"
            Mode.RADIO -> "Станции"
            Mode.LIBRARY -> "Медиатека"
            Mode.IPTV -> "Каналы"
            Mode.YOUTUBE -> "Результаты"
            Mode.RUTUBE -> "Rutube"
            Mode.SOUNDCLOUD -> "SoundCloud"
            Mode.AUDIUS -> "Audius"
            Mode.ARCHIVE -> "Internet Archive"
            Mode.JAMENDO -> "Jamendo"
            Mode.WAVE -> "Моя волна"
            Mode.FAVS -> "Избранное"
            Mode.SUBS -> "Подписки"
            Mode.REPLAY -> "Replay · топ за 30 дней"
            Mode.PLAYLISTS -> "Мои плейлисты"
            Mode.PLAYLIST_ITEMS -> appPlaylistTitle.ifBlank { "Плейлист" }
            Mode.PODCASTS -> "Подкасты · топ России"
            Mode.PODCAST_EPISODES -> podcastShowTitle.ifBlank { "Подкаст" }
        }
        val tabs = listOf(
            R.id.btn_tab_home to Mode.HOME,
            R.id.btn_tab_radio to Mode.RADIO,
            R.id.btn_tab_library to Mode.LIBRARY,
            R.id.btn_tab_iptv to Mode.IPTV,
            R.id.btn_tab_youtube to Mode.YOUTUBE,
            R.id.btn_tab_wave to Mode.WAVE,
            R.id.btn_tab_rutube to Mode.RUTUBE,
            R.id.btn_tab_soundcloud to Mode.SOUNDCLOUD,
            R.id.btn_tab_audius to Mode.AUDIUS,
            R.id.btn_tab_archive to Mode.ARCHIVE,
            R.id.btn_tab_jamendo to Mode.JAMENDO,
            R.id.btn_tab_favs to Mode.FAVS,
            R.id.btn_tab_subs to Mode.SUBS,
            R.id.btn_tab_replay to Mode.REPLAY,
        )
        val tabScroll = findViewById<android.widget.HorizontalScrollView?>(R.id.tab_bar_scroll)
        for ((id, m) in tabs) {
            val b = findViewById<Button>(id)
            val active = m == mode
            b.setTextColor(android.graphics.Color.parseColor(if (active) "#f43f5e" else "#9aa0a6"))
            b.setTypeface(
                null,
                if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL,
            )
            if (active && tabScroll != null) {
                b.post {
                    val target = (b.left - (tabScroll.width - b.width) / 2).coerceAtLeast(0)
                    tabScroll.smoothScrollTo(target, 0)
                }
            }
        }
        styleLibrarySegment()
        applyLandscapeLayout()
        if ((newMode == Mode.HOME || newMode == Mode.RADIO) && Catalog.radioTop.isEmpty()) {
            Thread {
                Catalog.ensureLoaded()
                runOnUiThread {
                    if (mode == Mode.HOME || mode == Mode.RADIO) refreshList()
                }
            }.start()
        }
        refreshList()
    }

    private fun styleLibrarySegment() {
        findViewById<Button>(R.id.btn_lib_music).setBackgroundResource(
            if (!libraryVideo) R.drawable.bg_chip_selected else R.drawable.bg_chip
        )
        findViewById<Button>(R.id.btn_lib_video).setBackgroundResource(
            if (libraryVideo) R.drawable.bg_chip_selected else R.drawable.bg_chip
        )
        val showLibTabs = mode == Mode.LIBRARY && !libraryVideo
        findViewById<View>(R.id.row_lib_tabs).visibility =
            if (showLibTabs) View.VISIBLE else View.GONE
        findViewById<View>(R.id.row_video_folders).visibility =
            if (mode == Mode.LIBRARY && libraryVideo) View.VISIBLE else View.GONE
        findViewById<View>(R.id.ed_lib_search).visibility =
            if (showLibTabs) View.VISIBLE else View.GONE
        styleLibTabs()
        applyLandscapeLayout()
    }

    private fun styleLibTabs() {
        if (!::gvCollections.isInitialized) return
        val ids = listOf(
            R.id.btn_libtab_songs, R.id.btn_libtab_artists, R.id.btn_libtab_folders,
            R.id.btn_libtab_playlists, R.id.btn_libtab_downloaded, R.id.btn_libtab_collections,
            R.id.btn_libtab_books,
        )
        ids.forEachIndexed { idx, id ->
            val b = findViewById<Button>(id)
            if (idx == libTab) {
                b.setBackgroundResource(R.drawable.bg_chip_selected)
                b.setTextColor(0xFFFFFFFF.toInt())
            } else {
                b.setBackgroundResource(R.drawable.bg_glass_btn)
                b.setTextColor(0xFF9AA0A6.toInt())
            }
        }
        val sortNames = listOf("По названию", "По артисту", "По альбому", "По папке")
        findViewById<Button>(R.id.btn_lib_sort).text = "⇅ " + sortNames[libSort]
    }

    private fun refreshVideoFolderChips() {
        val row = findViewById<LinearLayout>(R.id.row_video_folders_inner) ?: return
        row.removeAllViews()
        val dp = resources.displayMetrics.density
        fun chip(label: String, selected: Boolean, onClick: () -> Unit) {
            row.addView(Button(this).apply {
                text = label
                isAllCaps = false
                textSize = 12f
                minWidth = 0
                setTextColor(if (selected) 0xFFFFFFFF.toInt() else 0xFF9AA0A6.toInt())
                setBackgroundResource(
                    if (selected) R.drawable.bg_chip_selected else R.drawable.bg_glass_btn
                )
                setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = (8 * dp).toInt() }
                setOnClickListener { onClick() }
            })
        }
        chip("Только с RU-озвучкой", videoOnlyRu) {
            videoOnlyRu = !videoOnlyRu
            refreshList()
        }
        chip("Все папки (${Catalog.localVideos.size})", videoFolder == null) {
            videoFolder = null
            refreshList()
        }
        for ((name, count) in Catalog.videoFolders()) {
            chip("$name · $count", videoFolder == name) {
                videoFolder = name
                refreshList()
            }
        }
    }

    private fun sortedSongs(list: List<Station>): List<Station> = when (libSort) {
        1 -> list.sortedWith(
            compareBy({ Catalog.songArtist(it).lowercase() }, { it.title.lowercase() })
        )
        2 -> list.sortedWith(
            compareBy({ Catalog.songAlbum(it).lowercase() }, { it.title.lowercase() })
        )
        3 -> list.sortedWith(
            compareBy({ Catalog.folderName(Catalog.songFolder(it)).lowercase() }, { it.title.lowercase() })
        )
        else -> list.sortedBy { it.title.lowercase() }
    }

    private fun filterByQuery(list: List<Station>): List<Station> {
        if (libQuery.isBlank()) return list
        val q = libQuery.lowercase()
        return list.filter {
            it.title.lowercase().contains(q) || it.subtitle.lowercase().contains(q)
        }
    }

    private fun groupSongsList(): List<Station> = when (libGroupKind) {
        1 -> Catalog.localSongs.filter {
            Catalog.songArtist(it).ifBlank { "Неизвестный артист" } == libGroupKey
        }
        2 -> Catalog.localSongs.filter { Catalog.songFolder(it) == libGroupKey }
        3 -> Catalog.localPlaylists().firstOrNull { it.id.toString() == libGroupKey }?.songs.orEmpty()
        4 -> libCollectionSongs
        5 -> akListingCache
        6 -> akSongs
        else -> emptyList()
    }

    private fun libBackStep(): Boolean {
        if (mode != Mode.LIBRARY || libGroupKind == 0) return false
        if (libTab == 6 && libGroupKind == 6) {
            libGroupKind = 5
        } else {
            libGroupKind = 0
            libGroupKey = ""
        }
        refreshList()
        return true
    }

    private fun backLabel(): String = when (libGroupKind) {
        1 -> "← Все артисты"
        2 -> "← Все папки"
        3 -> "← Все плейлисты"
        4 -> "← Все подборки"
        5 -> "← Все разделы"
        6 -> "← Книги раздела"
        else -> "← Назад"
    }

    private fun libraryMusicItems(): List<Station> {
        if (libGroupKind != 0) {
            val back = Station("libback", backLabel(), "", "", null)
            return listOf(back) + sortedSongs(filterByQuery(groupSongsList()))
        }
        return when (libTab) {
            1 -> {
                val groups = Catalog.localSongs.groupBy {
                    Catalog.songArtist(it).ifBlank { "Неизвестный артист" }
                }
                filterByQuery(groups.entries.sortedBy { it.key.lowercase() }.map { (name, list) ->
                    Station("libgroup:artist:$name", name, "${list.size} песен", "", null)
                })
            }
            2 -> {
                val groups = Catalog.localSongs.groupBy { Catalog.songFolder(it) }
                filterByQuery(
                    groups.entries.sortedBy { Catalog.folderName(it.key).lowercase() }
                        .map { (path, list) ->
                            Station(
                                "libgroup:folder:$path",
                                Catalog.folderName(path).ifBlank { path },
                                "${list.size} песен", "", null,
                            )
                        }
                )
            }
            3 -> filterByQuery(Catalog.localPlaylists().map { pl ->
                Station("libplaylist:${pl.id}", pl.name, "${pl.songs.size} треков", "", null)
            })
            4 -> sortedSongs(filterByQuery(Catalog.downloadedSongs()))
            5 -> emptyList()
            6 -> emptyList()
            else -> sortedSongs(filterByQuery(Catalog.localSongs))
        }
    }

    private fun libStatusLabel(): String {
        if (libGroupKind != 0) return libGroupTitle
        return when (libTab) {
            1 -> "Артистов"
            2 -> "Папок"
            3 -> "Плейлистов"
            4 -> "Загруженных"
            5 -> "Подборок"
            6 -> "Аудиокниг"
            else -> "Песен"
        }
    }

    private fun refreshCollectionsGrid() {
        val radios = Catalog.radioGenreCollections()
        val cached = Catalog.cachedRutubeCategories()
        val all = if (cached != null) cached + radios else radios
        filteredCollections = if (libQuery.isBlank()) all else all.filter {
            it.title.lowercase().contains(libQuery.lowercase()) ||
                it.subtitle.lowercase().contains(libQuery.lowercase())
        }
        (gvCollections.adapter as? CollectionsAdapter)?.notifyDataSetChanged()
        if (cached == null) {
            Thread {
                Catalog.rutubeCategories()
                runOnUiThread {
                    if (mode == Mode.LIBRARY && libTab == 5 && libGroupKind == 0 && !libraryVideo) {
                        refreshList() // обновит и грид, и статус («Подборок: N»)
                    }
                }
            }.start()
        }
    }

    private fun refreshBooksGrid() {
        val all = Audiokniga.sectionsAsCollections()
        filteredCollections = if (libQuery.isBlank()) all else all.filter {
            it.title.lowercase().contains(libQuery.lowercase()) ||
                it.subtitle.lowercase().contains(libQuery.lowercase())
        }
        val prog = Audiokniga.parseProgress(
            getSharedPreferences("enginex", MODE_PRIVATE).getString("ak_progress", null)
        )
        prog.entries.maxByOrNull { it.value.ts }?.let { (url, p) ->
            val cont = Catalog.OnlineCollection(
                "akcontinue:$url", "ak_continue", "▶ Продолжить",
                "${p.title.ifBlank { "книга" }} · глава ${p.idx + 1}",
                "#f59e0b", url,
            )
            filteredCollections = listOf(cont) + filteredCollections
        }
        (gvCollections.adapter as? CollectionsAdapter)?.notifyDataSetChanged()
    }

    private fun continueAkBook(col: Catalog.OnlineCollection) {
        val prog = Audiokniga.parseProgress(
            getSharedPreferences("enginex", MODE_PRIVATE).getString("ak_progress", null)
        )
        val p = prog[col.key] ?: return
        akPlayIdxAfterLoad = p.idx
        openAkBook(
            Station(
                id = "akbook:${col.key}",
                title = p.title.ifBlank { "Аудиокнига" },
                subtitle = "", streamUrl = "", artworkUrl = null,
            )
        )
    }

    private fun openAkCategory(col: Catalog.OnlineCollection) {
        libGroupKind = 5
        libGroupKey = col.key
        libGroupTitle = col.title
        akListingCache = emptyList()
        refreshList()
        status.text = "Загружаю раздел: ${col.title}…"
        Thread {
            val songs = runCatching {
                Audiokniga.listingStations(Audiokniga.BASE + col.key)
            }.getOrDefault(emptyList())
            runOnUiThread {
                akListingCache = songs
                if (mode == Mode.LIBRARY && libGroupKind == 5) refreshList()
            }
        }.start()
    }

    private fun openAkBook(st: Station) {
        val url = st.id.removePrefix("akbook:")
        libGroupKind = 6
        libGroupKey = url
        libGroupTitle = st.title
        akBookTitle = st.title
        akSongs = emptyList()
        refreshList()
        status.text = "Загружаю аудиокнигу: ${st.title}…"
        Thread {
            val chapters = runCatching {
                Audiokniga.bookChapterStations(url).second
            }.getOrDefault(emptyList())
            runOnUiThread {
                akSongs = chapters
                akChapterIndex = chapters.mapIndexed { i, ch -> ch.id to (url to i) }.toMap()
                if (mode == Mode.LIBRARY && libGroupKind == 6) refreshList()
                val autoIdx = akPlayIdxAfterLoad
                akPlayIdxAfterLoad = -1
                if (autoIdx >= 0) {
                    val ch = chapters.getOrNull(autoIdx)
                    if (ch != null) {
                        val pos = items.indexOfFirst { it.id == ch.id }
                        if (pos >= 0) playAt(pos)
                    }
                }
            }
        }.start()
    }

    private fun saveAkProgressOf(st: Station, positionMs: Long) {
        if (positionMs <= 0) return
        val info = akChapterIndex[st.id] ?: return
        val prefs = getSharedPreferences("enginex", MODE_PRIVATE)
        val prog = Audiokniga.progressUpdated(
            Audiokniga.parseProgress(prefs.getString("ak_progress", "")),
            info.first, info.second, positionMs.toInt(),
            ts = System.currentTimeMillis(), title = akBookTitle,
        )
        prefs.edit().putString("ak_progress", Audiokniga.progressToJson(prog)).apply()
    }

    private fun resumeAkChapter(st: Station) {
        val info = akChapterIndex[st.id] ?: return
        val prefs = getSharedPreferences("enginex", MODE_PRIVATE)
        val saved = Audiokniga.parseProgress(prefs.getString("ak_progress", ""))[info.first]
            ?: return
        if (saved.idx != info.second || saved.ms <= 5000) return
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (prevStation?.id == st.id) controller?.seekTo(saved.ms.toLong())
        }, 800)
    }

    private fun openCollection(col: Catalog.OnlineCollection) {
        if (col.kind == "ak_continue") {
            continueAkBook(col)
            return
        }
        if (col.kind == "ak") {
            openAkCategory(col)
            return
        }
        libGroupKind = 4
        libGroupKey = col.id
        libGroupTitle = col.title
        libCollectionSongs = emptyList()
        refreshList()
        status.text = "Загружаю подборку: ${col.title}…"
        Thread {
            val songs = when (col.kind) {
                "rutube" -> Catalog.rutubeCategorySongs(col.key)
                "rutube_search" -> Catalog.searchYouTube(col.key)
                "radio_soma" -> Catalog.somaFm
                else -> Catalog.fetchRadioByTag(col.key)
            }
            runOnUiThread {
                libCollectionSongs = songs
                if (mode == Mode.LIBRARY && libGroupKind == 4) refreshList()
            }
        }.start()
    }

    private inner class CollectionsAdapter : android.widget.BaseAdapter() {
        override fun getCount(): Int = filteredCollections.size
        override fun getItem(position: Int): Catalog.OnlineCollection = filteredCollections[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val col = filteredCollections[position]
            val dp = resources.displayMetrics.density
            val layout = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.BOTTOM
                setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
                layoutParams = android.widget.AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (110 * dp).toInt())
            }
            layout.removeAllViews()
            val base = android.graphics.Color.parseColor(col.colorHex)
            fun blend(to: Int, r: Float): Int = android.graphics.Color.argb(
                255,
                (android.graphics.Color.red(base) * (1 - r) + android.graphics.Color.red(to) * r).toInt(),
                (android.graphics.Color.green(base) * (1 - r) + android.graphics.Color.green(to) * r).toInt(),
                (android.graphics.Color.blue(base) * (1 - r) + android.graphics.Color.blue(to) * r).toInt(),
            )
            val top = blend(android.graphics.Color.WHITE, 0.30f)
            val bottom = blend(android.graphics.Color.BLACK, 0.30f)
            layout.background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(top, bottom),
            ).apply {
                cornerRadius = 18 * dp
                setStroke((1 * dp).toInt(), 0x59FFFFFF.toInt())
            }
            layout.elevation = 4 * dp
            layout.addView(TextView(this@MainActivity).apply {
                text = col.title
                setTextColor(0xFFFFFFFF.toInt())
                textSize = 15f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                maxLines = 2
            })
            layout.addView(TextView(this@MainActivity).apply {
                text = col.subtitle
                setTextColor(0xCCFFFFFF.toInt())
                textSize = 11f
                maxLines = 1
            })
            return layout
        }
    }

    private fun ensureLibraryLoaded() {
        if (libraryVideo) {
            if (hasVideoPermission()) {
                Thread {
                    Catalog.loadLocalVideos()
                    runOnUiThread { if (mode == Mode.LIBRARY) refreshList() }
                }.start()
            } else {
                requestVideoPermission()
            }
        } else {
            if (hasLocalPermission()) {
                Thread {
                    Catalog.loadLocalSongs()
                    runOnUiThread { if (mode == Mode.LIBRARY) refreshList() }
                }.start()
            } else {
                requestLocalPermission()
            }
        }
    }

    private fun refreshList() {
        items = when (mode) {
            Mode.HOME -> Catalog.somaFm + Catalog.radioTop
            Mode.RADIO -> Catalog.radioInGroup(
                if (::spinRadioGroup.isInitialized) spinRadioGroup.selectedItem?.toString().orEmpty() else ""
            )
            Mode.LIBRARY -> if (libraryVideo) Catalog.localVideos
                .filter { videoFolder == null || it.folder.ifBlank { "Без папки" } == videoFolder }
                .map { st ->
                    val badge = DubPref.badgeFor(this, st.streamUrl)
                    if (badge.isNotEmpty() && !st.subtitle.contains(badge)) {
                        st.copy(subtitle = listOf(st.subtitle, badge).filter { it.isNotEmpty() }.joinToString(" · "))
                    } else st
                }
                .filter { !videoOnlyRu || DubPref.badgeFor(this, it.streamUrl).isNotEmpty() }
            else libraryMusicItems()
            Mode.IPTV -> {
                val plNames = Catalog.iptvPlaylistNames
                val plAdapter = ArrayAdapter(
                    this,
                    android.R.layout.simple_spinner_item,
                    plNames.ifEmpty { listOf("— нет плейлистов —") },
                )
                plAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                spinPlaylist.adapter = plAdapter
                val plIdx = plNames.indexOf(Catalog.activeIptvPlaylist)
                if (plIdx >= 0) spinPlaylist.setSelection(plIdx)
                val groups = Catalog.iptvGroups()
                val spinAdapter = ArrayAdapter(
                    this,
                    android.R.layout.simple_spinner_item,
                    groups.ifEmpty { listOf("— плейлист не загружен —") },
                )
                spinAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                val prev = spinGroup.selectedItemPosition
                spinGroup.adapter = spinAdapter
                if (prev in groups.indices) spinGroup.setSelection(prev)
                val group = groups.getOrNull(spinGroup.selectedItemPosition).orEmpty()
                Catalog.iptvInGroup(group)
            }
            Mode.YOUTUBE -> ytResults
            Mode.RUTUBE -> rutubeResults
            Mode.SOUNDCLOUD -> scResults
            Mode.AUDIUS -> audiusResults
            Mode.ARCHIVE -> archiveResults
            Mode.JAMENDO -> jamendoResults
            Mode.WAVE -> waveItems
            Mode.FAVS -> Catalog.favoriteStations()
            Mode.SUBS -> subsCache
            Mode.REPLAY -> Catalog.replayStations(30)
            Mode.PLAYLISTS -> appPlaylistRows()
            Mode.PLAYLIST_ITEMS -> AppPlaylists.byId(this, appPlaylistId)?.songs.orEmpty()
            Mode.PODCASTS -> podcastShows.map { it.toStation() }
            Mode.PODCAST_EPISODES -> podcastEpisodes
        }
        val showGrid = mode == Mode.LIBRARY && !libraryVideo && (libTab == 5 || libTab == 6) && libGroupKind == 0
        val showEmpty = !showGrid && items.isEmpty()
        val emptyView = findViewById<TextView>(R.id.empty_view)
        gvCollections.visibility = if (showGrid) View.VISIBLE else View.GONE
        emptyView.visibility = if (showEmpty) View.VISIBLE else View.GONE
        if (showEmpty) emptyView.text = emptyTextForMode()
        listView.visibility = if (showGrid || showEmpty) View.GONE else View.VISIBLE
        if (showGrid) {
            if (libTab == 6) refreshBooksGrid() else refreshCollectionsGrid()
        }
        if (mode == Mode.LIBRARY && libraryVideo) refreshVideoFolderChips()
        stationAdapter.notifyDataSetChanged()
        if (mode == Mode.HOME) refreshFeatured()
        status.text = when (mode) {
            Mode.HOME -> "Станций: ${items.size} — тап = играть, долгий тап = избранное"
            Mode.RADIO -> "Станций: ${items.size} — тап = играть, долгий тап = избранное"
            Mode.LIBRARY -> if (libraryVideo) {
                if (items.isEmpty()) "Нет локального видео (или нет доступа)"
                else if (videoFolder != null) "Видео · $videoFolder: ${items.size}"
                else "Видео: ${items.size} (папок: ${Catalog.videoFolders().size})"
            } else {
                if (libTab == 6 && libGroupKind == 0) {
                    "Разделы аудиокниг: ${filteredCollections.size}"
                } else if (libTab == 5 && libGroupKind == 0) {
                    if (filteredCollections.isEmpty()) "Загружаю подборки…" else "Подборок: ${filteredCollections.size}"
                } else if (items.isEmpty()) {
                    if (libQuery.isNotBlank()) "Ничего не найдено по запросу" else "Пусто: ${libStatusLabel().lowercase()}"
                } else {
                    "${libStatusLabel()}: ${items.size}"
                }
            }
            Mode.IPTV -> if (items.isEmpty()) "IPTV пуст: загрузите плейлист (URL или файл)"
                else "Каналов: ${items.size} · ${Catalog.activeIptvPlaylist}"
            Mode.YOUTUBE -> if (items.isEmpty()) "Поиск на YouTube" else "Найдено: ${items.size}"
            Mode.RUTUBE -> if (items.isEmpty()) "Поиск на Rutube" else "Найдено: ${items.size}"
            Mode.SOUNDCLOUD -> if (items.isEmpty()) "Поиск на SoundCloud" else "Найдено: ${items.size}"
            Mode.AUDIUS -> if (items.isEmpty()) "Поиск на Audius" else "Найдено: ${items.size}"
            Mode.ARCHIVE -> if (items.isEmpty()) "Поиск в Internet Archive" else "Найдено: ${items.size}"
            Mode.JAMENDO -> if (items.isEmpty()) "Поиск на Jamendo" else "Найдено: ${items.size}"
            Mode.WAVE -> if (items.isEmpty()) "Собираю волну по вашим вкусам…"
                else "Моя волна: ${items.size} треков — тап = играть, долгий тап = лайк"
            Mode.FAVS -> if (items.isEmpty()) "Избранное пусто: долгий тап по станции" else "В избранном: ${items.size}"
            Mode.SUBS -> if (items.isEmpty()) "Подписки: загружаю свежие треки авторов…" else "Подписки: ${items.size} треков — долгий тап = подписка/отписка"
            Mode.REPLAY -> if (items.isEmpty()) "Replay пуст: послушайте что-нибудь за последние 30 дней"
                else "Replay за 30 дней: ${items.size} треков по времени прослушивания"
            Mode.PLAYLISTS -> "Плейлистов: ${items.count { it.id.startsWith("apppl:") }} · 📌 закреплённые видны на главной AA · долгий тап = меню"
            Mode.PLAYLIST_ITEMS -> if (items.isEmpty()) "Плейлист пуст" else "${appPlaylistTitle}: ${items.size} треков"
            Mode.PODCASTS -> if (podcastLoading && items.isEmpty()) "Загружаю подкасты…" else "Топ подкастов России: ${items.size} · тап = свежие выпуски"
            Mode.PODCAST_EPISODES -> if (items.isEmpty()) "Выпусков нет" else "$podcastShowTitle: ${items.size} выпусков"
        }
    }

    private fun emptyTextForMode(): String = when (mode) {
        Mode.FAVS ->
            "♥\n\nВ избранном пока пусто\nДолгий тап по станции или треку — добавить сюда"
        Mode.SUBS ->
            "✦\n\nПодписки пусты\nДолгий тап по треку → «Подписаться на автора»"
        Mode.YOUTUBE, Mode.RUTUBE, Mode.SOUNDCLOUD, Mode.AUDIUS, Mode.ARCHIVE, Mode.JAMENDO ->
            "▶\n\nВведите запрос в строке поиска\nи нажмите «Найти»"
        Mode.WAVE ->
            "≋\n\nСобираю «Мою волну»…\nПодборка появится через несколько секунд"
        Mode.IPTV ->
            "▣\n\nПлейлист не загружен\nДобавьте ссылку (URL…) или файл (Файл…)"
        Mode.LIBRARY ->
            if (libQuery.isNotBlank()) "♫\n\nНичего не найдено\nПопробуйте изменить запрос"
            else "♫\n\nЗдесь пока пусто"
        Mode.RADIO, Mode.HOME ->
            "◉\n\nЗагружаю станции…"
        Mode.REPLAY ->
            "📊\n\nЗа последние 30 дней пока ничего не послушано\nСтатистика появится после прослушивания"
        Mode.PLAYLIST_ITEMS ->
            "🎵\n\nПлейлист пока пуст\nДолгий тап по треку → «В плейлист…»"
        Mode.PODCASTS ->
            "🎙\n\nПодкасты загружаются…\nЕсли сети нет — появится сохранённый список"
        Mode.PODCAST_EPISODES ->
            "🎙\n\nВыпусков пока нет\nПопробуйте открыть подкаст позже"
        Mode.PLAYLISTS ->
            "🎵\n\nПлейлистов пока нет\nНажмите «＋ Новый плейлист»"
    }

    // ---------------- карточки «как на главной YouTube Music» ----------------

    private fun refreshFeatured() {
        featuredRow.removeAllViews()
        val dp = resources.displayMetrics.density
        fun card(
            title: String,
            subtitle: String,
            colorHex: String,
            artworkUrl: String? = null,
            onClick: () -> Unit,
        ) {
            val box = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    (168 * dp).toInt(), (150 * dp).toInt(),
                ).apply { marginEnd = (12 * dp).toInt() }
                val base = Color.parseColor(colorHex)
                fun blend(to: Int, r: Float): Int = Color.argb(
                    255,
                    (Color.red(base) * (1 - r) + Color.red(to) * r).toInt(),
                    (Color.green(base) * (1 - r) + Color.green(to) * r).toInt(),
                    (Color.blue(base) * (1 - r) + Color.blue(to) * r).toInt(),
                )
                val lightTop = blend(Color.WHITE, 0.30f)
                val darkBottom = blend(Color.BLACK, 0.32f)
                val bg = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(
                        Color.argb(242, Color.red(lightTop), Color.green(lightTop), Color.blue(lightTop)),
                        Color.argb(214, Color.red(darkBottom), Color.green(darkBottom), Color.blue(darkBottom)),
                    ),
                ).apply {
                    cornerRadius = 20 * dp
                    setStroke((1 * dp).toInt(), 0x59FFFFFF.toInt())
                }
                background = bg
                elevation = 6 * dp
                clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(
                        view: View,
                        outline: android.graphics.Outline,
                    ) {
                        outline.setRoundRect(0, 0, view.width, view.height, 20 * dp)
                    }
                }
                setOnClickListener { onClick() }
            }
            if (!artworkUrl.isNullOrBlank()) {
                val iv = ImageView(this).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    )
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    load(Catalog.artUrl(artworkUrl)) { crossfade(true) }
                }
                box.addView(iv)
            }
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.BOTTOM
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                )
                setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt())
                if (!artworkUrl.isNullOrBlank()) setBackgroundColor(0x66000000)
            }
            val t = TextView(this).apply {
                text = title
                setTextColor(Color.WHITE)
                textSize = 15f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                maxLines = 2
            }
            val s = TextView(this).apply {
                text = subtitle
                setTextColor(0xCCFFFFFF.toInt())
                textSize = 11f
                maxLines = 2
            }
            texts.addView(t)
            texts.addView(s)
            box.addView(texts)
            featuredRow.addView(box)
        }

        val groups = Catalog.iptvGroups()
        if (groups.isEmpty()) {
            card("IPTV", "Загрузить плейлист", "#0091ea") { setMode(Mode.IPTV) }
        } else {
            card(
                "IPTV · ${groups.first()}",
                "каналов: ${Catalog.iptvInGroup(groups.first()).size}",
                "#0091ea",
                Catalog.iptvInGroup(groups.first()).firstOrNull()?.artworkUrl,
            ) {
                setMode(Mode.IPTV)
            }
        }
        val favCount = Catalog.favorites().size
        card("Избранное", if (favCount == 0) "долгий тап — добавить" else "станций: $favCount", "#00bfa5") {
            setMode(Mode.FAVS)
        }
        card("Моя волна", "подборка по вашим вкусам", "#f43f5e") { setMode(Mode.WAVE) }
        for ((pickTitle, pickQuery) in Catalog.youtubePicks) {
            card(pickTitle, "подборка YouTube", "#ff0000") {
                setMode(Mode.YOUTUBE)
                runYtSearch(pickQuery)
            }
        }
        val shows = podcastShows.ifEmpty { runCatching { Podcasts.cachedTop(this) }.getOrDefault(emptyList()) }
        card(
            "🎙 Подкасты",
            if (shows.isEmpty()) "топ России" else "топ России · ${shows.size} шоу",
            "#7c3aed",
            shows.firstOrNull()?.artworkUrl,
        ) { setMode(Mode.PODCASTS) }
        val playlists = AppPlaylists.all(this)
        val firstArt = playlists.firstOrNull()?.songs?.firstOrNull()?.artworkUrl
        card(
            "🎵 Мои плейлисты",
            if (playlists.isEmpty()) "создать и закрепить в AA"
            else "${playlists.size} · 📌 ${playlists.count { it.pinned }} на главной AA",
            "#00897b",
            firstArt,
        ) { setMode(Mode.PLAYLISTS) }
    }

    // ---------------- воспроизведение ----------------

    private fun setTransportVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        for (id in intArrayOf(R.id.btn_prev, R.id.btn_playpause, R.id.btn_next, R.id.btn_stop)) {
            findViewById<View>(id).visibility = v
        }
    }

    private fun clearNowArt() {
        ivNow.setImageDrawable(null)
        ivNow.setBackgroundColor(Color.TRANSPARENT)
    }

    private fun updatePlayPauseIcon(isPlaying: Boolean) {
        (findViewById<View>(R.id.btn_playpause) as? Button)?.text = if (isPlaying) "❚❚" else "▶"
    }

    private fun setNowPlaying(st: Station) {
        tvNow.text = st.title
        setTransportVisible(true)
        val art = st.artworkUrl
        if (!art.isNullOrBlank()) {
            ivNow.setBackgroundColor(Color.TRANSPARENT)
            ivNow.load(Catalog.artUrl(art)) { crossfade(true) }
        } else {
            ivNow.setImageDrawable(null)
            ivNow.setBackgroundColor(Color.parseColor(paletteColor(st.title)))
        }
        applyLandscapeLayout()
    }

    private fun paletteColor(seed: String): String =
        palette[Math.floorMod(seed.hashCode(), palette.size)]

    private fun hideKeyboard() {
        val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
            as? android.view.inputmethod.InputMethodManager
        imm?.hideSoftInputFromWindow(
            currentFocus?.windowToken ?: window.decorView.windowToken, 0
        )
    }

    private var videoShownAtMs: Long = 0

    private fun finalizePrev() {
        val p = prevStation ?: return
        val sec = ((System.currentTimeMillis() - prevStartedAtMs) / 1000L).toInt()
        if (sec >= 3) {
            Catalog.recordEvent(p, if (sec >= 30) "complete" else "skip", sec, prevVia)
        }
        saveAkProgressOf(p, controller?.currentPosition ?: 0L)
        prevStation = null
    }

    private fun markStarted(st: Station) {
        finalizePrev()
        prevStation = st
        prevStartedAtMs = System.currentTimeMillis()
        prevVia = when (mode) {
            Mode.WAVE -> "wave"
            Mode.YOUTUBE -> "search"
            Mode.RUTUBE -> "rutube"
            Mode.SOUNDCLOUD -> "soundcloud"
            Mode.AUDIUS -> "audius"
            Mode.ARCHIVE -> "archive"
            Mode.JAMENDO -> "jamendo"
            Mode.HOME -> "home"
            Mode.RADIO -> "radio"
            Mode.LIBRARY -> "library"
            Mode.IPTV -> "iptv"
            Mode.FAVS -> "fav"
            Mode.SUBS -> "subs"
            Mode.REPLAY -> "replay"
            Mode.PLAYLISTS, Mode.PLAYLIST_ITEMS -> "playlist"
            Mode.PODCASTS, Mode.PODCAST_EPISODES -> "podcast"
        }
        Catalog.recordEvent(st, "play", 0, prevVia)
        if (st.id.startsWith("radio:")) Catalog.reportRadioClick(st)
    }

    private fun playWithVideo(st: Station, playlist: List<Station>, index: Int) {
        hideKeyboard()
        localPlayer?.stop()
        controller?.stop()
        Catalog.npVideoItems = playlist
        Catalog.npVideoIndex = index.coerceIn(0, maxOf(0, playlist.size - 1))
        Catalog.npVideoPositionMs = 0L
        val intent = android.content.Intent(this, NowPlayingActivity::class.java)
        intent.putExtra("video_mode", true)
        startActivity(intent)
        status.text = "Играет: ${st.title}"
    }

    private fun playAudioList(st: Station, playlist: List<Station>, index: Int) {
        hideKeyboard()
        val c = controller ?: return
        if (videoFullscreen) exitVideoFullscreen()
        videoContainer.visibility = View.GONE
        localPlayer?.pause()
        c.setMediaItems(playlist.map { it.toMediaItem() }, index, 0)
        c.prepare()
        c.play()
        setNowPlaying(st)
        status.text = "Играет: ${st.title}"
    }

    private fun showProPaywall() {
        ProUi.show(this) {
            if (mode == Mode.IPTV) {
                // Лицензия могла быть активирована или деактивирована из диалога.
                if (Pro.isPro(this)) refreshList() else setMode(Mode.RADIO)
            }
        }
    }

    private fun playStation(st: Station) {
        if (st.id.startsWith("iptv:") && !Pro.isPro(this)) {
            showProPaywall()
            return
        }
        status.text = "Играет: ${st.title}"
        setNowPlaying(st)
        markStarted(st); Catalog.recordRecent(st)
        if (Catalog.isRemoteId(st.id)) {
            playWithVideo(st, listOf(st), 0)
        } else if (st.id.startsWith("iptv:")) {
            playWithVideo(st, listOf(st), 0)
        } else {
            playAudioList(st, listOf(st), 0)
        }
    }

    private fun playAt(position: Int) {
        val st = items.getOrNull(position) ?: return
        if (st.id.startsWith("iptv:") && !Pro.isPro(this)) {
            showProPaywall()
            return
        }
        if (st.id == "appplnew") {
            askNewPlaylist(null)
            return
        }
        if (st.id.startsWith("apppl:")) {
            openAppPlaylist(st.id.removePrefix("apppl:"))
            return
        }
        if (st.id.startsWith("podcastshow:")) {
            openPodcast(st)
            return
        }
        if (st.id == "libback") {
            libBackStep()
            return
        }
        if (st.id.startsWith("libgroup:")) {
            val rest = st.id.removePrefix("libgroup:")
            val sep = rest.indexOf(':')
            if (sep > 0) {
                libGroupKind = if (rest.substring(0, sep) == "artist") 1 else 2
                libGroupKey = rest.substring(sep + 1)
                libGroupTitle = st.title
                refreshList()
            }
            return
        }
        if (st.id.startsWith("libplaylist:")) {
            libGroupKind = 3
            libGroupKey = st.id.removePrefix("libplaylist:")
            libGroupTitle = st.title
            refreshList()
            return
        }
        if (st.id.startsWith("akbook:")) {
            openAkBook(st)
            return
        }
        if (Catalog.isRemoteId(st.id)) {
            setNowPlaying(st)
            markStarted(st); Catalog.recordRecent(st)
            // резолв — лениво внутри NP-видео (гонка NewPipe∥Invidious + кэш)
            playWithVideo(st, items, position)
            return
        }
        val direct = items.filter { it.streamUrl.isNotEmpty() }
        val idx = direct.indexOf(st)
        if (idx < 0) return
        markStarted(st); Catalog.recordRecent(st)
        if (mode == Mode.IPTV || (mode == Mode.LIBRARY && libraryVideo) ||
            st.id.startsWith("iptv:") || st.id.startsWith("localvideo:")
        ) {
            playWithVideo(st, direct, idx)
        } else {
            playAudioList(st, direct, idx)
            resumeAkChapter(st)
        }
    }

    private fun runYtSearch(queryRaw: String) {
        val query = queryRaw.trim()
        if (query.isEmpty()) return
        val rutube = mode == Mode.RUTUBE
        val soundcloud = mode == Mode.SOUNDCLOUD
        val audius = mode == Mode.AUDIUS
        val archive = mode == Mode.ARCHIVE
        val jamendo = mode == Mode.JAMENDO
        status.text = when {
            rutube -> "Ищу на Rutube: $query…"
            soundcloud -> "Ищу на SoundCloud: $query…"
            audius -> "Ищу на Audius: $query…"
            archive -> "Ищу в Internet Archive: $query…"
            jamendo -> "Ищу на Jamendo: $query…"
            else -> "Ищу на YouTube: $query…"
        }
        Thread {
            val results = try {
                when {
                    rutube -> Catalog.searchRutube(query)
                    soundcloud -> Catalog.searchSoundCloud(query)
                    audius -> Catalog.searchAudius(query)
                    archive -> Catalog.searchArchive(query)
                    jamendo -> Catalog.searchJamendo(query)
                    else -> Catalog.searchYouTube(query)
                }
            } catch (e: Exception) {
                android.util.Log.e("EngineXSearch", "search failed: ${e.message}")
                emptyList()
            }
            if (rutube) {
                rutubeResults = results
            } else if (soundcloud) {
                scResults = results
            } else if (audius) {
                audiusResults = results
            } else if (archive) {
                archiveResults = results
            } else if (jamendo) {
                jamendoResults = results
            } else {
                ytResults = results
            }
            runOnUiThread {
                if (mode == Mode.YOUTUBE || mode == Mode.RUTUBE || mode == Mode.SOUNDCLOUD || mode == Mode.AUDIUS || mode == Mode.ARCHIVE || mode == Mode.JAMENDO) refreshList()
                status.text = if (results.isEmpty()) {
                    when {
                        rutube -> "Ничего не нашлось на Rutube"
                        soundcloud -> "Ничего не нашлось на SoundCloud"
                        audius -> "Ничего не нашлось на Audius"
                        archive -> "Ничего не нашлось в Internet Archive"
                        jamendo -> "Ничего не нашлось на Jamendo"
                        else -> "Ничего не нашлось (YouTube недоступен?)"
                    }
                } else {
                    "Найдено: ${results.size}"
                }
            }
        }.start()
    }

    // ---------------- IPTV ----------------

    private fun confirmDeleteIptvPlaylist() {
        val name = Catalog.activeIptvPlaylist
        if (name.isEmpty()) {
            status.text = "Нет плейлиста для удаления"
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Удалить плейлист?")
            .setMessage("«$name» будет удалён полностью.")
            .setPositiveButton("Удалить") { _, _ ->
                Catalog.deleteIptvPlaylist(name)
                refreshList()
                status.text = "Плейлист удалён: $name"
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun askIptvUrl() {
        val nameEdit = EditText(this)
        nameEdit.hint = "Название плейлиста"
        val urlEdit = EditText(this)
        urlEdit.hint = "https://…/playlist.m3u"
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val d = resources.displayMetrics.density
            setPadding((24 * d).toInt(), (8 * d).toInt(), (24 * d).toInt(), 0)
            addView(nameEdit)
            addView(urlEdit)
        }
        AlertDialog.Builder(this)
            .setTitle("Новый плейлист IPTV")
            .setView(box)
            .setPositiveButton("Загрузить") { _, _ ->
                val url = urlEdit.text.toString().trim()
                if (url.isNotEmpty()) {
                    val name = nameEdit.text.toString().trim().ifEmpty { "Плейлист" }
                    loadIptvAsync { Catalog.addIptvPlaylistFromUrl(name, url) }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun pickIptvFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "*/*"
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_PICK_IPTV)
    }

    // ---------------- синхронизация избранного через OneDrive ----------------

    // ---------------- свои плейлисты и подкасты ----------------

    private fun appPlaylistRows(): List<Station> {
        val out = mutableListOf<Station>()
        out += Station(
            id = "appplnew",
            title = "＋ Новый плейлист",
            subtitle = "Создать плейлист для телефона и Android Auto",
            streamUrl = "",
            artworkUrl = null,
            folder = "app_playlists",
        )
        val quickId = AppPlaylists.quickPlaylist(this)?.id
        for (pl in AppPlaylists.all(this)) {
            val firstArt = pl.songs.firstOrNull { !it.artworkUrl.isNullOrBlank() }?.artworkUrl
            val marks = buildList {
                if (pl.pinned) add("📌 на главной AA")
                if (pl.id == quickId) add("＋ быстрое добавление")
            }
            out += Station(
                id = "apppl:" + pl.id,
                title = pl.name,
                subtitle = "${pl.songs.size} треков" +
                    (if (marks.isEmpty()) "" else " · " + marks.joinToString(" · ")),
                streamUrl = "",
                artworkUrl = firstArt,
                folder = "app_playlists",
            )
        }
        return out
    }

    private fun openAppPlaylist(id: String) {
        val pl = AppPlaylists.byId(this, id)
        if (pl == null) {
            status.text = "Плейлист не найден"
            refreshList()
            return
        }
        appPlaylistId = id
        appPlaylistTitle = pl.name
        setMode(Mode.PLAYLIST_ITEMS)
    }

    private fun openPodcast(st: Station) {
        val showId = st.id.removePrefix(PodcastShow.SHOW_ID_PREFIX)
        val show = podcastShows.firstOrNull { it.id == showId }
            ?: PodcastShow(showId, st.title, st.subtitle, "", st.artworkUrl.orEmpty())
        podcastShowId = showId
        podcastShowTitle = st.title
        podcastEpisodes = emptyList()
        setMode(Mode.PODCAST_EPISODES)
        status.text = "Загружаю выпуски: ${st.title}…"
        Thread {
            val eps = Podcasts.episodes(applicationContext, show)
            runOnUiThread {
                if (mode == Mode.PODCAST_EPISODES && podcastShowId == showId) {
                    podcastEpisodes = eps
                    refreshList()
                    if (eps.isEmpty()) status.text = "Выпуски не загрузились (нет сети?)"
                }
            }
        }.start()
    }

    private fun askNewPlaylist(station: Station?) {
        val edit = EditText(this)
        edit.hint = "Название плейлиста"
        edit.inputType = android.text.InputType.TYPE_CLASS_TEXT
        AlertDialog.Builder(this)
            .setTitle(if (station == null) "Новый плейлист" else "В новый плейлист")
            .setView(edit)
            .setPositiveButton("Создать") { _, _ ->
                val pl = AppPlaylists.create(this, edit.text.toString(), station)
                status.text = if (station == null) "Создан плейлист: ${pl.name}"
                    else "Создан «${pl.name}» и добавлен трек: ${station.title}"
                if (mode == Mode.PLAYLISTS || mode == Mode.PLAYLIST_ITEMS) refreshList()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun askRenamePlaylist(pl: AppPlaylist) {
        val edit = EditText(this)
        edit.setText(pl.name)
        edit.inputType = android.text.InputType.TYPE_CLASS_TEXT
        AlertDialog.Builder(this)
            .setTitle("Переименовать плейлист")
            .setView(edit)
            .setPositiveButton("Сохранить") { _, _ ->
                AppPlaylists.rename(this, pl.id, edit.text.toString())
                if (appPlaylistId == pl.id) appPlaylistTitle = edit.text.toString().trim().ifEmpty { pl.name }
                status.text = "Плейлист переименован"
                refreshList()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun confirmDeletePlaylist(pl: AppPlaylist) {
        AlertDialog.Builder(this)
            .setTitle("Удалить плейлист «${pl.name}»?")
            .setMessage("Треки останутся в медиатеке и избранном, удалится только этот список.")
            .setPositiveButton("Удалить") { _, _ ->
                AppPlaylists.delete(this, pl.id)
                status.text = "Удалён плейлист: ${pl.name}"
                if (appPlaylistId == pl.id) setMode(Mode.PLAYLISTS) else refreshList()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun addToPlaylistDialog(st: Station) {
        val playlists = AppPlaylists.all(this)
        val labels = playlists.map { "${it.name} (${it.songs.size})" } + "＋ Новый плейлист…"
        AlertDialog.Builder(this)
            .setTitle("Добавить: ${st.title}")
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == playlists.size) {
                    askNewPlaylist(st)
                } else {
                    val pl = playlists[which]
                    val added = AppPlaylists.addStation(this, pl.id, st)
                    status.text = if (added) "Добавлено в «${pl.name}»: ${st.title}"
                        else "Уже в «${pl.name}»: ${st.title}"
                    if (mode == Mode.PLAYLISTS) refreshList()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showPlaylistMenu(id: String) {
        val pl = AppPlaylists.byId(this, id) ?: return
        val quick = AppPlaylists.quickPlaylist(this)?.id == id
        val actions = listOf(
            "Открыть",
            if (pl.pinned) "Открепить от главной AA" else "📌 Закрепить на главной AA",
            if (quick) "＋ Быстрое добавление ✓" else "＋ Сделать плейлистом быстрого добавления",
            "Переименовать",
            "Удалить",
        )
        AlertDialog.Builder(this)
            .setTitle("${pl.name} · ${pl.songs.size} треков")
            .setItems(actions.toTypedArray()) { _, which ->
                when (which) {
                    0 -> openAppPlaylist(pl.id)
                    1 -> {
                        val pinned = AppPlaylists.togglePin(this, pl.id)
                        status.text = if (pinned) "Закреплён на главной AA: ${pl.name}"
                            else "Откреплён: ${pl.name}"
                        refreshList()
                    }
                    2 -> {
                        AppPlaylists.setQuick(this, pl.id)
                        status.text = "Быстрое добавление → «${pl.name}»"
                        refreshList()
                    }
                    3 -> askRenamePlaylist(pl)
                    4 -> confirmDeletePlaylist(pl)
                }
            }
            .show()
    }

    private fun showStationPopup(anchor: View, st: Station) {
        val popup = android.widget.PopupMenu(this, anchor)
        val nowFav = Catalog.isFavorite(st.id)
        popup.menu.add(
            0, 1, 0,
            if (nowFav) "Убрать из избранного" else "В избранное",
        )
        val sub = AuthorSubscriptions.subFromStation(st)
        if (sub != null) {
            val subscribed = storedAuthorSubs().any {
                AuthorSubscriptions.matches(it, sub)
            }
            popup.menu.add(
                0, 2, 0,
                if (subscribed) "Отписаться от автора: ${sub.name}"
                else "Подписаться на автора: ${sub.name}",
            )
        }
        if (!st.id.startsWith(PodcastShow.SHOW_ID_PREFIX)) {
            popup.menu.add(0, 3, 0, "＋ В плейлист…")
        }
        if (mode == Mode.PLAYLIST_ITEMS) {
            popup.menu.add(0, 4, 0, "Убрать из этого плейлиста")
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    val fav = Catalog.toggleFavorite(st)
                    Catalog.recordEvent(st, if (fav) "like" else "unlike", 0, "fav")
                    status.text =
                        if (fav) "В избранном: ${st.title}"
                        else "Убрано из избранного: ${st.title}"
                    if (mode == Mode.FAVS) refreshList()
                }
                2 -> {
                    if (sub != null) {
                        val (newSubs, added) =
                            AuthorSubscriptions.toggle(storedAuthorSubs(), sub)
                        saveAuthorSubs(newSubs)
                        subsCache = emptyList()
                        status.text =
                            if (added) "Подписка на автора «${sub.name}»"
                            else "Отписка от автора «${sub.name}»"
                        if (mode == Mode.SUBS) setMode(Mode.SUBS)
                    }
                }
                3 -> addToPlaylistDialog(st)
                4 -> {
                    val removed = AppPlaylists.removeStation(this, appPlaylistId, st.id)
                    status.text = if (removed) "Убрано из «$appPlaylistTitle»: ${st.title}"
                        else "Трек уже отсутствует в плейлисте"
                    refreshList()
                }
            }
            true
        }
        popup.show()
    }

    private fun storedAuthorSubs(): List<AuthorSub> =
        AuthorSubscriptions.parse(
            getSharedPreferences("enginex", MODE_PRIVATE)
                .getString("author_subscriptions", null)
        )

    private fun saveAuthorSubs(subs: List<AuthorSub>) {
        getSharedPreferences("enginex", MODE_PRIVATE).edit()
            .putString("author_subscriptions", AuthorSubscriptions.toJson(subs))
            .putLong("author_subs_ts", System.currentTimeMillis())
            .apply()
    }

    private fun askPlaylistUrl() {
        val edit = EditText(this)
        edit.hint = "Ссылка на плейлист YouTube или его ID"
        edit.inputType = android.text.InputType.TYPE_CLASS_TEXT
        AlertDialog.Builder(this)
            .setTitle("Импортировать плейлист по ссылке")
            .setView(edit)
            .setPositiveButton("Загрузить") { _, _ ->
                val pid = AuthorSubscriptions.extractPlaylistId(edit.text.toString())
                if (pid.isEmpty()) {
                    status.text = "Не нашёл ID плейлиста в ссылке"
                    return@setPositiveButton
                }
                status.text = "Загружаю плейлист…"
                Thread {
                    val stations = try {
                        Catalog.importPlaylistStations(pid)
                    } catch (e: Exception) {
                        emptyList()
                    }
                    runOnUiThread {
                        if (stations.isEmpty()) {
                            status.text = "Плейлист пуст или недоступен"
                        } else {
                            ytResults = stations
                            setMode(Mode.YOUTUBE)
                            sectionTitle.text = "Плейлист · ${stations.size} треков"
                        }
                    }
                }.start()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showProfileMenu(anchor: View) {
        val popup = android.widget.PopupMenu(this, anchor)
        val hasStored = storedSyncUri() != null
        popup.menu.add(0, 5, 0, if (Pro.isPro(this)) "EngineX Pro ✓" else "EngineX Pro")
        popup.menu.add(
            0, 1, 1,
            if (hasStored) "Синхронизация OneDrive (авто)" else "Синхронизация OneDrive",
        )
        var nextOrder = 2
        if (hasStored) popup.menu.add(0, 3, nextOrder++, "Отключить автосинхронизацию")
        popup.menu.add(0, 4, nextOrder++, "Состояние источников YouTube")
        popup.menu.add(0, 6, nextOrder++, "Импортировать плейлист по ссылке…")
        val buf = PlaybackTuning.profile(this)
        popup.menu.add(0, 7, nextOrder++, "Буфер: ${buf.label} (${buf.summary})")
        popup.menu.add(
            0, 8, nextOrder++,
            "Автопауза при mute: ${if (PlaybackTuning.autoPauseOnMute(this)) "вкл" else "выкл"}",
        )
        popup.menu.add(0, 2, nextOrder, "О приложении")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                5 -> showProPaywall()
                1 -> pickSyncFile()
                4 -> showSourcesStatus()
                6 -> askPlaylistUrl()
                7 -> {
                    val p = PlaybackTuning.cycle(this)
                    PlaybackService.reloadForBuffer()
                    status.text = "Буфер: ${p.label} · ${p.summary}"
                }
                8 -> {
                    val on = PlaybackTuning.toggleAutoPauseOnMute(this)
                    status.text = if (on) "Автопауза при выключенном звуке: вкл"
                        else "Автопауза при выключенном звуке: выкл"
                }
                3 -> {
                    forgetSyncUri()
                    status.text = "Автосинхронизация отключена"
                }
                2 -> AlertDialog.Builder(this)
                    .setTitle("EngineX Radio")
                    .setMessage(
                        "Версия ${packageManager.getPackageInfo(packageName, 0).versionName}\n" +
                            "Избранное синхронизируется с компьютером через общий файл " +
                            "enginex_library.json в OneDrive."
                    )
                    .setPositiveButton("ОК", null)
                    .show()
            }
            true
        }
        popup.show()
    }

    private fun showSourcesStatus() {
        status.text = "Проверяю источники…"
        Catalog.checkInvidiousHostsAsync {
            runOnUiThread {
                val statuses = Catalog.invidiousStatus()
                val lines = statuses.joinToString("\n") { st ->
                    val mark = if (st.current) " ← сейчас" else ""
                    val state = when (st.ok) {
                        true -> "OK · ${st.latencyMs} мс"
                        false -> "недоступен"
                        null -> "не проверялся"
                    }
                    "$state · ${st.host}$mark"
                }
                val hint = if (statuses.isNotEmpty() && statuses.none { it.ok == true }) {
                    "\n\nВсе источники недоступны: попробуйте VPN или прокси. " +
                        "Радио, свои файлы и избранное работают без YouTube."
                } else {
                    ""
                }
                AlertDialog.Builder(this)
                    .setTitle("Источники YouTube (Invidious)")
                    .setMessage((if (lines.isEmpty()) "Список инстансов пуст" else lines) + hint)
                    .setPositiveButton("Проверить снова") { _, _ -> showSourcesStatus() }
                    .setNegativeButton("Закрыть", null)
                    .show()
                status.text = "Источники проверены"
            }
        }
    }

    private fun pickSyncFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf("application/json", "text/json", "text/plain", "application/octet-stream"),
            )
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQ_SYNC)
    }

    /** Слияние избранного с общим файлом в OneDrive и запись обратно. */
    private fun syncLibrary(uri: Uri, auto: Boolean = false) {
        if (syncRunning) return
        syncRunning = true
        if (!auto) status.text = "Синхронизация…"
        Thread {
            val result = runCatching {
                // общее ядро синка (лайки + подписки) живёт в Catalog
                val o = Catalog.syncNowFile(applicationContext, uri)
                Triple(o.total, o.applied, o.writeError)
            }
            runOnUiThread {
                syncRunning = false
                result.fold(
                    onSuccess = { (total, applied, writeError) ->
                        syncPrefs().edit()
                            .putLong("sync_last_ms", System.currentTimeMillis()).apply()
                        refreshList()
                        if (!auto || applied > 0) {
                            status.text = if (writeError == null) {
                                "Синхронизация: $total треков, применено $applied"
                            } else {
                                "Синхронизация: прочитано $total, применено $applied " +
                                    "(запись недоступна: ${writeError.message})"
                            }
                        }
                    },
                    onFailure = { e ->
                        if (auto && (e is SecurityException || e is java.io.FileNotFoundException)) {
                            forgetSyncUri()
                            status.text =
                                "Автосинхронизация: доступ к файлу потерян, выберите его снова в меню профиля (E)"
                        } else if (!auto) {
                            status.text = "Ошибка синхронизации: ${e.message}"
                        }
                    },
                )
            }
        }.start()
    }

    @Deprecated("старый API выбора файла")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SYNC && resultCode == RESULT_OK) {
            data?.data?.let {
                rememberSyncUri(it)
                syncLibrary(it)
            }
            return
        }
        if (requestCode != REQ_PICK_IPTV || resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        val nameEdit = EditText(this)
        nameEdit.hint = "Название плейлиста"
        AlertDialog.Builder(this)
            .setTitle("Новый плейлист IPTV")
            .setView(nameEdit)
            .setPositiveButton("Загрузить") { _, _ ->
                val name = nameEdit.text.toString().trim().ifEmpty { "Плейлист" }
                loadIptvAsync {
                    val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: throw IllegalStateException("не читается файл")
                    Catalog.addIptvPlaylistFromText(name, text)
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun loadIptvAsync(loader: () -> Int) {
        status.text = "Загружаю IPTV…"
        Thread {
            val result = runCatching(loader)
            runOnUiThread {
                result.fold(
                    onSuccess = { added ->
                        refreshList()
                        status.text = "IPTV: ${Catalog.activeIptvPlaylist} — каналов: ${Catalog.iptvChannels.size}"
                    },
                    onFailure = { e ->
                        status.text = "Ошибка загрузки IPTV: ${e.message}"
                    },
                )
            }
        }.start()
    }

    // ---------------- адаптер списка с миниатюрами ----------------

    private class RowHolder(val title: TextView, val sub: TextView, val art: ImageView)

    private inner class StationAdapter : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Station = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val holder: RowHolder
            val view: View
            if (convertView == null) {
                view = layoutInflater.inflate(R.layout.row_station, parent, false)
                holder = RowHolder(
                    view.findViewById(R.id.tv_title),
                    view.findViewById(R.id.tv_sub),
                    view.findViewById(R.id.iv_art),
                )
                view.tag = holder
                roundArt(holder.art)
            } else {
                view = convertView
                holder = convertView.tag as RowHolder
            }
            val st = items[position]
            holder.title.text = st.title
            holder.sub.text = st.subtitle
            val iv = holder.art
            val art = st.artworkUrl
            // IPTV: логотипы не грузим - медленные/битые URL тормозят скролл
            if (!st.id.startsWith("iptv:") && !art.isNullOrBlank()) {
                iv.setBackgroundColor(Color.TRANSPARENT)
                iv.load(Catalog.artUrl(art)) { crossfade(true) }
            } else {
                iv.setImageDrawable(null)
                iv.setBackgroundColor(Color.parseColor(paletteColor(st.title)))
            }
            return view
        }
    }

    private fun roundArt(v: ImageView) {
        v.clipToOutline = true
        v.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val r = TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_DIP, 10f, resources.displayMetrics
                )
                outline.setRoundRect(0, 0, view.width, view.height, r)
            }
        }
    }

    private fun refreshChannelPanel() {
        val groups = Catalog.iptvGroups()
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            groups.ifEmpty { listOf("—") },
        )
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        val prev = spinGroupFull.selectedItemPosition
        spinGroupFull.adapter = adapter
        if (prev in groups.indices) spinGroupFull.setSelection(prev)
        refreshChannelPanelList()
    }

    private fun refreshChannelPanelList() {
        val group = Catalog.iptvGroups().getOrNull(spinGroupFull.selectedItemPosition).orEmpty()
        panelChannels = Catalog.iptvInGroup(group)
        listChannelsFull.adapter = ArrayAdapter<Station>(
            this,
            android.R.layout.simple_list_item_1,
            panelChannels,
        )
    }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000).toInt()
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    private fun enterPiP() {
        if (videoContainer.visibility != View.VISIBLE) return
        try {
            enterPictureInPictureMode(
                PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()
            )
        } catch (e: Exception) {
            status.text = "Картинка в картинке недоступна: ${e.message}"
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (videoContainer.visibility == View.VISIBLE && localPlayer?.isPlaying == true) {
            enterPiP()
        }
    }

    private fun showQualityDialog() {
        val lp = localPlayer ?: return
        val groups = lp.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
        if (groups.isEmpty()) {
            status.text = "Вариантов видео нет"
            return
        }
        val labels = mutableListOf("Авто")
        val options = mutableListOf<Pair<androidx.media3.common.TrackGroup, Int>?>(null)
        for (group in groups) {
            for (i in 0 until group.length) {
                val fmt = group.getTrackFormat(i)
                val label = when {
                    fmt.height > 0 && fmt.bitrate > 0 ->
                        "${fmt.height}p · ${fmt.bitrate / 1000} кбит"
                    fmt.height > 0 -> "${fmt.height}p"
                    fmt.bitrate > 0 -> "${fmt.bitrate / 1000}кбит"
                    else -> "Трек ${options.size}"
                }
                labels.add(label)
                options.add(group.mediaTrackGroup to i)
            }
        }
        AlertDialog.Builder(this)
            .setTitle("Качество / поток")
            .setItems(labels.toTypedArray()) { _, which ->
                val builder = lp.trackSelectionParameters.buildUpon()
                if (which == 0) {
                    builder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                } else {
                    options[which - 1]?.let { (trackGroup, trackIndex) ->
                        builder.setOverrideForType(
                            TrackSelectionOverride(trackGroup, listOf(trackIndex))
                        )
                    }
                }
                lp.trackSelectionParameters = builder.build()
            }
            .show()
    }

    private fun videoPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun hasVideoPermission(): Boolean =
        checkSelfPermission(videoPermission()) == PackageManager.PERMISSION_GRANTED

    private fun requestVideoPermission() {
        requestPermissions(arrayOf(videoPermission()), REQ_VIDEO)
    }

    private fun localPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun hasLocalPermission(): Boolean =
        checkSelfPermission(localPermission()) == PackageManager.PERMISSION_GRANTED

    private fun requestLocalPermission() {
        // RECORD_AUDIO здесь же: голосовой поиск браузера в Android Auto
        requestPermissions(arrayOf(localPermission(), Manifest.permission.RECORD_AUDIO), REQ_LOCAL)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOCAL) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                Thread {
                    Catalog.loadLocalSongs()
                    runOnUiThread { if (mode == Mode.LIBRARY && !libraryVideo) refreshList() }
                }.start()
            } else {
                status.text = "Нужен доступ к аудиофайлам на устройстве"
            }
        } else if (requestCode == REQ_VIDEO) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                Thread {
                    Catalog.loadLocalVideos()
                    runOnUiThread { if (mode == Mode.LIBRARY && libraryVideo) refreshList() }
                }.start()
            } else {
                status.text = "Нужен доступ к видеофайлам на устройстве"
            }
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (::controlsOverlay.isInitialized) {
            if (isInPictureInPictureMode) {
                val factor = (newConfig.smallestScreenWidthDp / 400f).coerceIn(0.35f, 1f)
                controlsOverlay.post {
                    controlsOverlay.pivotX = controlsOverlay.width / 2f
                    controlsOverlay.pivotY = controlsOverlay.height / 2f
                    controlsOverlay.scaleX = factor
                    controlsOverlay.scaleY = factor
                }
                scheduleControlsHide()
            } else {
                controlsOverlay.scaleX = 1f
                controlsOverlay.scaleY = 1f
                fsHideHandler.removeCallbacks(hideControlsRunnable)
            }
        }
        if (!isInPictureInPictureMode) applyLandscapeLayout()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (isInPictureInPictureMode) return
        applyLandscapeLayout()
        val landscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (landscape && videoContainer.visibility == View.VISIBLE &&
            android.os.SystemClock.uptimeMillis() - videoShownAtMs >= 900
        ) {
            val wasFullscreen = videoFullscreen
            enterVideoFullscreen()
            if (videoFullscreen && !wasFullscreen) {
                // вошли в ФС поворотом телефона: разрешаем поворот обратно в портрет (выход из ФС)
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            }
        } else if (!landscape && videoFullscreen) {
            exitVideoFullscreen()
        }
    }

    private fun applyLandscapeLayout() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        findViewById<View>(R.id.section_title).visibility =
            if (landscape) View.GONE else View.VISIBLE
        // лента карточек только на главной и не в альбомной ориентации:
        // на остальных вкладках она съедает пол-экрана и путает с содержимым раздела
        findViewById<View>(R.id.featured_scroll).visibility =
            if (landscape || mode != Mode.HOME) View.GONE else View.VISIBLE
        findViewById<View>(R.id.status).visibility =
            if (landscape && mode == Mode.LIBRARY) View.GONE else View.VISIBLE
        // пустой now-play в ландшафте прячем - списку нужнее место
        val cState = controller?.playbackState
        val idleNow = ((::tvNow.isInitialized &&
            (tvNow.text?.toString() == "Ничего не играет" || tvNow.text?.toString() == "Остановлено")) ||
            cState == androidx.media3.common.Player.STATE_IDLE ||
            cState == androidx.media3.common.Player.STATE_ENDED) &&
            localPlayer?.isPlaying != true
        findViewById<View>(R.id.row_nowplay).visibility =
            if (landscape && idleNow) View.GONE else View.VISIBLE
        // в альбомной медиатеке строки чипов/поиска съедают всю высоту - список важнее
        val libTabsView = findViewById<View>(R.id.row_lib_tabs)
        val libSearchView = findViewById<View>(R.id.ed_lib_search)
        val videoFoldersView = findViewById<View>(R.id.row_video_folders)
        if (landscape && mode == Mode.LIBRARY) {
            libTabsView.visibility = View.GONE
            libSearchView.visibility = View.GONE
            videoFoldersView.visibility = View.GONE
        } else {
            val showLibTabs = mode == Mode.LIBRARY && !libraryVideo
            libTabsView.visibility = if (showLibTabs) View.VISIBLE else View.GONE
            libSearchView.visibility = if (showLibTabs) View.VISIBLE else View.GONE
            videoFoldersView.visibility =
                if (mode == Mode.LIBRARY && libraryVideo) View.VISIBLE else View.GONE
        }
        if (!videoFullscreen) {
            val lp = playerView.layoutParams
            val hDp = minOf(232, (resources.configuration.screenHeightDp * 0.38f).toInt())
            lp.height = (hDp * resources.displayMetrics.density).toInt()
            playerView.layoutParams = lp
        }
    }

    private fun scheduleControlsHide() {
        if (!videoFullscreen && !isInPictureInPictureMode) return
        fsHideHandler.removeCallbacks(hideControlsRunnable)
        fsHideHandler.postDelayed(hideControlsRunnable, 3000)
    }

    private fun showControls() {
        if (!videoFullscreen && !isInPictureInPictureMode) return
        controlsOverlay.visibility = View.VISIBLE
        scheduleControlsHide()
    }

    private fun armControlsAutoHide() {
        fun walk(v: View) {
            v.setOnTouchListener { _, ev ->
                if (ev.action == android.view.MotionEvent.ACTION_DOWN) scheduleControlsHide()
                false
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(controlsOverlay)
    }

    private fun startFsOrientationWatch() {
        if (fsOrientationListener != null) return
        fsSeenLandscape =
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        fsPortraitSinceMs = 0L
        val listener = object : android.view.OrientationEventListener(
            this,
            android.hardware.SensorManager.SENSOR_DELAY_NORMAL,
        ) {
            override fun onOrientationChanged(deg: Int) {
                if (deg == ORIENTATION_UNKNOWN || !videoFullscreen) return
                val landscapeZone = deg in 46..134 || deg in 226..314
                val portraitZone = deg in 315..360 || deg in 0..45 || deg in 135..225
                if (landscapeZone) {
                    fsSeenLandscape = true
                    fsLastPortraitZone = false
                    fsHideHandler.removeCallbacks(fsPortraitExitRunnable)
                    return
                }
                if (portraitZone) {
                    fsLastPortraitZone = true
                    if (fsSeenLandscape) {
                        // неподвижное устройство больше событий не пришлёт - проверяем по таймеру
                        fsHideHandler.removeCallbacks(fsPortraitExitRunnable)
                        fsHideHandler.postDelayed(fsPortraitExitRunnable, 700)
                    }
                }
            }
        }
        if (listener.canDetectOrientation()) {
            listener.enable()
            fsOrientationListener = listener
        }
    }

    private fun stopFsOrientationWatch() {
        fsOrientationListener?.disable()
        fsOrientationListener = null
        fsPortraitSinceMs = 0L
        fsLastPortraitZone = false
        fsHideHandler.removeCallbacks(fsPortraitExitRunnable)
    }

    private fun enterVideoFullscreen() {
        if (!videoFullscreen) {
            val parent = videoContainer.parent as? ViewGroup ?: return
            origParent = parent
            origIndex = parent.indexOfChild(videoContainer)
            origLp = videoContainer.layoutParams
            origPlayerLp = playerView.layoutParams
            playerView.layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
            parent.removeView(videoContainer)
            val contentRoot = findViewById<ViewGroup>(android.R.id.content)
            contentRoot.addView(
                videoContainer,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
            videoFullscreen = true
        }
        // полный экран - всегда ландшафт, как в обычных плеерах
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        showControls()
        startFsOrientationWatch()
        seekHandler.removeCallbacks(seekUpdater)
        seekHandler.post(seekUpdater)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars())
        }
    }

    private fun exitVideoFullscreen() {
        stopFsOrientationWatch()
        fsHideHandler.removeCallbacks(hideControlsRunnable)
        videoShownAtMs = android.os.SystemClock.uptimeMillis()
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        seekHandler.removeCallbacks(seekUpdater)
        val contentRoot = findViewById<ViewGroup>(android.R.id.content)
        contentRoot.removeView(videoContainer)
        val parent = origParent
        val lp = origLp
        if (parent != null && lp != null) {
            parent.addView(videoContainer, origIndex.coerceAtLeast(0), lp)
        }
        origPlayerLp?.let { playerView.layoutParams = it }
        videoFullscreen = false
        controlsOverlay.visibility = View.GONE
        channelPanel.visibility = View.GONE
        WindowCompat.getInsetsController(window, window.decorView)
            .show(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars())
        applyLandscapeLayout()
    }

    override fun onBackPressed() {
        // Свои разделы: сначала шаг назад внутри плейлистов/подкастов.
        if (mode == Mode.PODCAST_EPISODES) {
            setMode(Mode.PODCASTS)
            return
        }
        if (mode == Mode.PLAYLIST_ITEMS) {
            setMode(Mode.PLAYLISTS)
            return
        }
        // В группе библиотеки Back = шаг назад по спискам, как строка «libback»
        if (!libBackStep()) super.onBackPressed()
    }

    override fun onResume() {
        super.onResume()
        maybeAutoSync()
        if (controller?.playbackState == androidx.media3.common.Player.STATE_IDLE &&
            tvNow.text != "Ничего не играет"
        ) {
            tvNow.text = "Остановлено"
            status.text = "Остановлено"
            clearNowArt()
            setTransportVisible(false)
            updatePlayPauseIcon(false)
        }
    }

    override fun onDestroy() {
        localPlayer?.release()
        localPlayer = null
        controller?.release()
        controller = null
        super.onDestroy()
    }

    private companion object {
        const val REQ_PICK_IPTV = 42
        const val REQ_LOCAL = 43
        const val REQ_VIDEO = 44
        const val REQ_SYNC = 45
    }
}
