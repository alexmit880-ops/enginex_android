package com.subq.enginex

import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import coil.load
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.google.android.apps.auto.sdk.CarActivity
import com.google.android.apps.auto.sdk.CarActivityService
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import android.Manifest
import android.content.Intent
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Видео в Android Auto по образцу Fermata Mirror: projection-сервис
 * (CATEGORY_PROJECTION) из Android Auto SDK и CarActivity с SurfaceView,
 * в который ExoPlayer выводит кадры IPTV/локального видео.
 * Оболочка: группы -> папки (для локальных) -> список -> плеер
 * (⌫ назад, ⏮, ▶/❚❚, ⏭, ✕ выход). Пропорции кадра сохраняются.
 * Только для стоянки и пассажиров.
 */
class EngineXVideoProjectionService : CarActivityService() {

    override fun onCreate() {
        super.onCreate()
        Catalog.init(applicationContext)
    }

    override fun getCarActivity(): Class<out CarActivity> = EngineXVideoCarActivity::class.java
}

class EngineXVideoCarActivity : CarActivity() {

    private class Group(
        val title: String,
        val byFolder: Boolean = false,
        val web: String? = null,
        val rutube: Boolean = false,
        val load: () -> List<Station>,
    )

    private enum class Mode { GROUPS, FOLDERS, COLLECTIONS, LIST, PLAYER, BROWSER }

    private val handler = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var surface: Surface? = null
    private var groups: List<Group> = emptyList()
    private var groupIndex = 0
    private var groupTitle = ""
    private var items: List<Station> = emptyList()
    private var folders: List<Pair<String, List<Station>>> = emptyList()
    private var collections: List<Catalog.OnlineCollection> = emptyList()
    private var index = -1
    private var mode = Mode.GROUPS
    private var listParent = Mode.GROUPS
    private var playing = false

    private lateinit var listView: ListView
    private lateinit var headerView: TextView
    private lateinit var playerPanel: FrameLayout
    private lateinit var surfaceView: SurfaceView
    private lateinit var videoCover: View
    private lateinit var artView: ImageView
    private lateinit var floatBack: TextView
    private lateinit var titleView: TextView
    private lateinit var playButton: TextView
    private lateinit var statusView: TextView
    private lateinit var browserPanel: FrameLayout
    private lateinit var webView: WebView
    private lateinit var searchBox: EditText
    private lateinit var browserStatus: TextView
    private lateinit var keyboard: LinearLayout
    private var kbRu = false
    private var recognizer: SpeechRecognizer? = null
    private var libVlc: LibVLC? = null
    private var vlcPlayer: MediaPlayer? = null
    private var usingVlc = false
    private var usingShared = false
    private var fallbackDone = false
    private var currentUrl = ""
    private var vlcFd: android.os.ParcelFileDescriptor? = null
    private var vlcGotVout = false
    private var vlcFallbackUsed = false
    private var sharedListenerAttached = false
    private var lastAspectW = 0
    private var lastAspectH = 0
    private val posterCache = java.util.HashMap<String, ByteArray>()

    private var shuffle = false
    private var repeatMode = 0
    private var resIndex = 0
    private lateinit var shuffleButton: TextView
    private lateinit var repeatButton: TextView
    private lateinit var resolutionButton: TextView
    private lateinit var topBar: LinearLayout
    private lateinit var centerControls: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var seekBar: SeekBar
    private var controlsVisible = true
    private val hideControls = Runnable {
        topBar.visibility = View.GONE
        centerControls.visibility = View.GONE
        bottomBar.visibility = View.GONE
        controlsVisible = false
        handler.removeCallbacks(progressTick)
    }
    private val progressTick = object : Runnable {
        override fun run() {
            updateProgress()
            handler.postDelayed(this, 1_000)
        }
    }

    /** Один listener и для своего, и для общего плеера PlaybackService. */
    private val videoListener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            statusView.text = "Ошибка источника: ${error.errorCodeName}"
            Log.e(TAG, "player error: ${error.errorCodeName} ${error.message}")
            // per-file fallback: Exo не осилил -> VLC, один раз (без цикла).
            // Только для локальных/IPTV: YouTube/RuTube URL VLC всё равно не откроет.
            val st = items.getOrNull(index)
            val canFallback = st != null && (st.id.startsWith("localvideo:") || st.id.startsWith("iptv:"))
            if (!usingVlc && !fallbackDone && currentUrl.isNotEmpty() && canFallback) {
                fallbackDone = true
                Log.i(TAG, "exo failed -> vlc fallback")
                playVlc(currentUrl)
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                artView.visibility = View.GONE
                applyAspect(videoSize.width, videoSize.height)
            } else {
                // аудио: показываем обложку вместо чёрного экрана
                artView.visibility = View.VISIBLE
                videoCover.visibility = View.GONE
            }
        }

        override fun onRenderedFirstFrame() {
            videoCover.visibility = View.GONE
            artView.visibility = View.GONE
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            playing = isPlaying
            playButton.text = if (isPlaying) "❚❚" else "▶"
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) step(1)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // next/prev из виджета меняют элемент в общем плеере - синхронизируем index
            val id = mediaItem?.mediaId ?: return
            val i = items.indexOfFirst { it.id == id }
            if (i >= 0 && i != index) {
                index = i
                titleView.text = items[i].title
                videoCover.visibility = View.VISIBLE
                artView.visibility = View.VISIBLE
                artView.load(Catalog.posterUrl(items[i]) ?: android.R.drawable.ic_media_play)
            }
        }
    }

    /** VLC не шлёт EncounteredError на обрезанных файлах: watchdog первого кадра. */
    private val vlcWatchdog = Runnable {
        if (!usingVlc || vlcGotVout) return@Runnable
        Log.e(TAG, "engine=vlc error=NO_FRAME_TIMEOUT")
        val st = items.getOrNull(index)
        if (!vlcFallbackUsed && st != null && st.streamUrl.isNotEmpty()) {
            vlcFallbackUsed = true
            statusView.text = "Ошибка источника: VLC не выдал кадр · пробую ExoPlayer"
            stopVlc()
            startExo(st, st.streamUrl)
        } else {
            statusView.text = "Ошибка источника: VLC не выдал кадр"
            videoCover.visibility = View.GONE
        }
    }

    private fun vlcMedia(vlc: LibVLC, url: String): Media {
        if (!url.startsWith("content://")) return Media(vlc, url)
        val pfd = contentResolver.openFileDescriptor(android.net.Uri.parse(url), "r")
            ?: return Media(vlc, url)
        vlcFd = pfd
        return Media(
            vlc,
            android.content.res.AssetFileDescriptor(
                pfd,
                0,
                android.content.res.AssetFileDescriptor.UNKNOWN_LENGTH,
            ),
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            isFocusable = true
            isFocusableInTouchMode = true
        }

        listView = ListView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#111318"))
            divider = null
            setOnItemClickListener { _, _, pos, _ -> onListClick(pos - headerViewsCount) }
        }
        headerView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 18f
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setBackgroundColor(Color.parseColor("#111318"))
        }
        listView.addHeaderView(headerView, null, false)
        root.addView(listView)

        playerPanel = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        surfaceView = SurfaceView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
            setOnClickListener { toggleControls() }
            holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    Log.i(TAG, "surface created ${holder.surfaceFrame.width()}x${holder.surfaceFrame.height()}")
                    surface = holder.surface
                    if (!usingVlc) (player ?: PlaybackService.playerRef)?.setVideoSurface(surface)
                }

                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    surface = holder.surface
                    if (usingVlc) {
                        vlcPlayer?.vlcVout?.setWindowSize(width, height)
                    } else {
                        (player ?: PlaybackService.playerRef)?.setVideoSurface(surface)
                    }
                }

                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    Log.i(TAG, "surface destroyed")
                    // отвязать от ОБОИХ плееров: иначе рендерер падает с DECODING_FAILED
                    // на мёртвой Surface и останавливает звук
                    if (!usingVlc) {
                        player?.clearVideoSurface()
                        PlaybackService.playerRef?.clearVideoSurface()
                    }
                    surface = null
                }
            })
        }
        playerPanel.addView(surfaceView)

        // Чёрная шторка поверх Surface: старый кадр не должен висеть,
        // пока грузится новый поток. Убирается по первому отрисованному кадру.
        videoCover = View(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        playerPanel.addView(videoCover)

        // обложка для аудио: видна, пока не появился видео-кадр
        artView = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.BLACK)
        }
        playerPanel.addView(artView)

        statusView = TextView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
            setTextColor(Color.parseColor("#FFB3BA"))
            textSize = 16f
        }
        playerPanel.addView(statusView)

        fun overlayButton(
            label: String,
            width: Int = 56,
            height: Int = 48,
            textSize: Float = 18f,
            onClick: () -> Unit,
        ): TextView = TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            this.textSize = textSize
            gravity = Gravity.CENTER
            background = glassBackground(Color.parseColor("#66000000"), dp(height / 2))
            layoutParams = LinearLayout.LayoutParams(dp(width), dp(height)).apply { marginEnd = dp(8) }
            setOnClickListener {
                showControls()
                onClick()
            }
        }

        // верхняя строка: закрыть слева, по центру заголовок, справа режимы
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP
            ).apply {
                topMargin = dp(16)
                leftMargin = dp(8)
                rightMargin = dp(8)
            }
        }
        topBar.addView(overlayButton("✕") { closeVideo() })
        titleView = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setTextColor(Color.WHITE)
            textSize = 15f
            maxLines = 2
        }
        topBar.addView(titleView)
        shuffleButton = overlayButton("S", 44, 44, 15f) {
            shuffle = !shuffle
            updateModeButtons()
        }
        topBar.addView(shuffleButton)
        repeatButton = overlayButton("R", 44, 44, 15f) {
            repeatMode = (repeatMode + 1) % 3
            updateModeButtons()
        }
        topBar.addView(repeatButton)
        resolutionButton = overlayButton("AUTO", 60, 44, 13f) { cycleResolution() }
        topBar.addView(resolutionButton)
        topBar.addView(overlayButton("⇄", 44, 44, 15f) { switchEngine() })
        topBar.addView(overlayButton("☰", 44, 44, 15f) { openCurrentList() })
        playerPanel.addView(topBar)

        // центр: play/pause посередине, по бокам стрелки треков и перемотки
        centerControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
            )
        }
        centerControls.addView(overlayButton("⏮", 60, 56) { step(-1) })
        centerControls.addView(overlayButton("◀◀", 60, 56) { seekBy(-10_000) })
        playButton = overlayButton("▶", 96, 80, 28f) { toggle() }
        centerControls.addView(playButton)
        centerControls.addView(overlayButton("▶▶", 60, 56) { seekBy(10_000) })
        centerControls.addView(overlayButton("⏭", 60, 56) { step(1) })
        playerPanel.addView(centerControls)

        // низ: полоса перемещения по видео + backspace справа
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
            ).apply {
                leftMargin = dp(12)
                rightMargin = dp(12)
                bottomMargin = dp(10)
            }
        }
        seekBar = SeekBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            max = 100
            progress = 0
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) = Unit
                override fun onStartTrackingTouch(sb: SeekBar?) {
                    handler.removeCallbacks(progressTick)
                }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    seekToMs(sb?.progress?.toLong() ?: 0L)
                    handler.post(progressTick)
                }
            })
        }
        bottomBar.addView(seekBar)
        bottomBar.addView(overlayButton("⌫", 64, 48) { goBack() })
        playerPanel.addView(bottomBar)

        root.addView(playerPanel)

        browserPanel = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#111318"))
            visibility = View.GONE
        }
        val browserColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val browserBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1B1E24"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)
            )
        }
        fun browserButton(label: String, width: Int = 52, onClick: () -> Unit): TextView =
            TextView(this).apply {
                text = label
                setTextColor(Color.WHITE)
                textSize = 20f
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(width), ViewGroup.LayoutParams.MATCH_PARENT)
                setOnClickListener { onClick() }
            }
        browserBar.addView(browserButton("⌫") { goBack() })
        searchBox = EditText(this).apply {
            hint = "Поиск или адрес"
            setHintTextColor(Color.parseColor("#8899AA"))
            setTextColor(Color.WHITE)
            textSize = 15f
            setSingleLine(true)
            setShowSoftInputOnFocus(false)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_GO
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            setOnEditorActionListener { _, _, _ ->
                search(searchBox.text.toString())
                true
            }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == android.view.KeyEvent.ACTION_DOWN &&
                    (keyCode == android.view.KeyEvent.KEYCODE_ENTER ||
                        keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER ||
                        keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER)
                ) {
                    search(text.toString())
                    true
                } else {
                    false
                }
            }
        }
        browserBar.addView(searchBox)
        browserBar.addView(browserButton("🎤") { startVoiceSearch() })
        browserBar.addView(browserButton("➜") { search(searchBox.text.toString()) })
        browserBar.addView(browserButton("✕", 48) { leaveBrowser() })
        browserColumn.addView(browserBar)

        browserStatus = TextView(this).apply {
            setTextColor(Color.parseColor("#FFB3BA"))
            textSize = 13f
            setPadding(dp(12), dp(4), dp(12), dp(4))
            visibility = View.GONE
        }
        browserColumn.addView(browserStatus)

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.mediaPlaybackRequiresUserGesture = false
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            webViewClient = object : WebViewClient() {
                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    if (request?.isForMainFrame != true) return
                    val failed = request.url?.toString().orEmpty()
                    Log.w(TAG, "webview error: ${error?.errorCode} ${error?.description} $failed")
                    if (lastQuery.isNotEmpty() && !failed.contains("duckduckgo", true)) {
                        // адрес не открылся - ищем этот текст в поиске
                        browserStatus.text = "Сайт недоступен, ищу: $lastQuery"
                        browserStatus.visibility = View.VISIBLE
                        val q = lastQuery
                        lastQuery = ""
                        webView.loadUrl(
                            "https://lite.duckduckgo.com/lite/?q=" + android.net.Uri.encode(q)
                        )
                    } else {
                        browserStatus.text = "Не удалось открыть: ${error?.description}"
                        browserStatus.visibility = View.VISIBLE
                    }
                }
            }
            // аппаратный слой: нужен для видео внутри страниц (software гасит медиа)
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            setBackgroundColor(Color.WHITE)
            loadUrl("https://lite.duckduckgo.com/lite/")
        }
        browserColumn.addView(webView)

        keyboard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1B1E24"))
            visibility = View.GONE
        }
        browserColumn.addView(keyboard)
        buildKeyboard()
        searchBox.setOnFocusChangeListener { _, hasFocus ->
            keyboard.visibility = if (hasFocus) View.VISIBLE else View.GONE
        }
        searchBox.setOnClickListener { keyboard.visibility = View.VISIBLE }

        browserPanel.addView(browserColumn)
        root.addView(browserPanel)

        // плавающая кнопка «назад»: на ГУ системный back не всегда доступен
        floatBack = TextView(this).apply {
            text = "←"
            setTextColor(Color.WHITE)
            textSize = 24f
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#99000000"))
            layoutParams = FrameLayout.LayoutParams(dp(56), dp(56), Gravity.BOTTOM or Gravity.START).apply {
                leftMargin = dp(12)
                bottomMargin = dp(12)
            }
            setOnClickListener { goBack() }
            visibility = View.GONE
        }
        root.addView(floatBack)

        setContentView(root)

        loadCatalog()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun loadCatalog() {
        showList("Загрузка…", emptyList())
        Thread {
            try {
                Catalog.loadLocalVideos()
            } catch (e: Exception) {
                Log.e(TAG, "catalog load failed: ${e.message}")
            }
            val iptv = Catalog.iptvChannels.toList()
            val local = Catalog.localVideos.toList()
            handler.post {
                val list = mutableListOf<Group>()
                if (iptv.isNotEmpty()) list.add(Group("IPTV · ${iptv.size} каналов") { iptv })
                if (local.isNotEmpty()) {
                    list.add(Group("Локальные видео · ${local.size} файлов", byFolder = true) { local })
                }
                list.add(Group("Локальные песни", byFolder = true) { Catalog.loadLocalSongs() })
                list.add(Group("Моя волна") { Catalog.waveQueueCached() })
                list.add(Group("YouTube Music") { Catalog.youtubeMusicTop() })
                list.add(Group("Чарты") { Catalog.youtubeChartsTop() })
                list.add(Group("Радио Live") { Catalog.radioStationsNow() })
                list.add(Group("RuTube", rutube = true) { emptyList() })
                list.add(Group("YouTube", web = "https://m.youtube.com/") { emptyList() })
                list.add(Group("Избранное") { Catalog.favoriteStations() })
                list.add(Group("Браузер", web = "https://duckduckgo.com/") { emptyList() })
                groups = list
                Log.i(TAG, "groups: ${groups.map { it.title }}")
                showGroups()
            }
        }.start()
    }

    private fun showGroups() {
        mode = Mode.GROUPS
        listParent = Mode.GROUPS
        playerPanel.visibility = View.GONE
        player?.pause()
        showList("Видео", groups.map { it.title })
    }

    private fun showFolders(name: String, stations: List<Station>) {
        mode = Mode.FOLDERS
        listParent = Mode.FOLDERS
        groupTitle = name
        folders = stations
            .groupBy { folderLabel(it) }
            .entries
            .sortedByDescending { it.value.size }
            .map { it.key to it.value }
        Log.i(TAG, "folders of $name: ${folders.size}")
        showList(name, folders.map { "${it.first} · ${it.second.size}" })
    }

    private fun folderLabel(st: Station): String {
        val raw = if (st.id.startsWith("local:")) Catalog.songFolder(st) else st.folder
        val clean = raw.ifBlank { "Без папки" }
        return clean.substringAfter("/storage/emulated/0/", clean)
    }

    private fun showList(title: String, rows: List<String>) {
        headerView.text = title
        listView.adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, rows) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                v.setTextColor(Color.WHITE)
                v.textSize = 16f
                v.setPadding(dp(16), dp(12), dp(16), dp(12))
                return v
            }
        }
        listView.visibility = View.VISIBLE
        listView.requestFocus()
        floatBack.visibility = View.VISIBLE
    }

    private fun showStationList(title: String, stations: List<Station>) {
        headerView.text = title
        val rows = Catalog.dedupStations(stations)
        listView.adapter = object : ArrayAdapter<Station>(this, 0, rows) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView as? FrameLayout ?: FrameLayout(this@EngineXVideoCarActivity).apply {
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    addView(
                        ImageView(this@EngineXVideoCarActivity).apply {
                            tag = "art"
                            layoutParams = FrameLayout.LayoutParams(dp(48), dp(48))
                            scaleType = ImageView.ScaleType.CENTER_CROP
                        }
                    )
                    addView(
                        TextView(this@EngineXVideoCarActivity).apply {
                            tag = "letter"
                            textSize = 20f
                            setTextColor(Color.WHITE)
                            gravity = Gravity.CENTER
                            layoutParams = FrameLayout.LayoutParams(dp(48), dp(48))
                        }
                    )
                    addView(
                        TextView(this@EngineXVideoCarActivity).apply {
                            tag = "title"
                            setTextColor(Color.WHITE)
                            textSize = 15f
                            maxLines = 2
                            layoutParams = FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                            ).apply { leftMargin = dp(60) }
                        }
                    )
                }
                val st = getItem(position)!!
                val art = row.findViewWithTag<ImageView>("art")
                val letter = row.findViewWithTag<TextView>("letter")
                val url = Catalog.posterUrl(st)
                if (url.isNullOrBlank()) {
                    art.setImageDrawable(null)
                    art.setBackgroundColor(Color.parseColor("#223344"))
                    letter.text = st.title.firstOrNull()?.uppercase() ?: "?"
                    letter.visibility = View.VISIBLE
                } else {
                    art.setBackgroundColor(Color.TRANSPARENT)
                    letter.visibility = View.GONE
                    art.load(url)
                }
                row.findViewWithTag<TextView>("title").text = st.title
                return row
            }
        }
        listView.visibility = View.VISIBLE
        listView.requestFocus()
        floatBack.visibility = View.VISIBLE
    }

    private fun onListClick(pos: Int) {
        when (mode) {
            Mode.GROUPS -> {
                val group = groups.getOrNull(pos) ?: return
                groupIndex = pos
                groupTitle = group.title
                if (group.web != null) {
                    openBrowser(group.web)
                    return
                }
                if (group.rutube) {
                    openRutube()
                    return
                }
                if (group.byFolder) {
                    showList(group.title, emptyList())
                    headerView.text = "${group.title} · загрузка…"
                    Thread {
                        val loaded = try {
                            group.load()
                        } catch (e: Exception) {
                            Log.e(TAG, "group load failed: ${e.message}")
                            emptyList()
                        }
                        handler.post { showFolders(group.title, loaded) }
                    }.start()
                } else {
                    loadGroup(group)
                }
            }
            Mode.FOLDERS -> {
                val pair = folders.getOrNull(pos) ?: return
                items = pair.second
                mode = Mode.LIST
                showStationList(pair.first, items)
            }
            Mode.COLLECTIONS -> {
                if (pos == 0) {
                    openBrowser("https://rutube.ru/")
                    return
                }
                val c = collections.getOrNull(pos - 1) ?: return
                showList(c.title, emptyList())
                headerView.text = "${c.title} · загрузка…"
                Thread {
                    val loaded = try {
                        if (c.kind == "rutube_search") Catalog.searchRutube(c.key)
                        else Catalog.rutubeCategorySongs(c.key)
                    } catch (e: Exception) {
                        Log.e(TAG, "rutube load failed: ${e.message}")
                        emptyList()
                    }
                    handler.post {
                        items = loaded
                        groupTitle = c.title
                        listParent = Mode.COLLECTIONS
                        mode = Mode.LIST
                        Log.i(TAG, "rutube ${c.title}: ${items.size} items")
                        showStationList(c.title, items)
                    }
                }.start()
            }
            Mode.LIST -> playAt(pos)
            Mode.PLAYER, Mode.BROWSER -> Unit
        }
    }

    private fun loadGroup(group: Group) {
        showList(group.title, emptyList())
        headerView.text = "${group.title} · загрузка…"
        Thread {
            val loaded = try {
                group.load()
            } catch (e: Exception) {
                Log.e(TAG, "group load failed: ${e.message}")
                emptyList()
            }
            handler.post {
                items = loaded
                mode = Mode.LIST
                Log.i(TAG, "group ${group.title}: ${items.size} items")
                showStationList(group.title, items)
            }
        }.start()
    }

    private fun playAt(pos: Int) {
        if (items.isEmpty()) return
        index = pos.coerceIn(0, items.size - 1)
        val st = items[index]
        // полностью останавливаем предыдущий источник: иначе его звук/кадр
        // продолжает жить поверх нового ролика
        stopVlc()
        player?.stop()
        player?.clearMediaItems()
        vlcFallbackUsed = false
        fallbackDone = false
        lastAspectW = 0
        lastAspectH = 0
        titleView.text = st.title
        statusView.text = ""
        mode = Mode.PLAYER
        listView.visibility = View.GONE
        playerPanel.visibility = View.VISIBLE
        videoCover.visibility = View.VISIBLE
        floatBack.visibility = View.GONE
        showControls()
        artView.visibility = View.VISIBLE
        artView.load(Catalog.posterUrl(st) ?: android.R.drawable.ic_media_play)
        if (st.streamUrl.isEmpty()) {
            statusView.text = "Загрузка…"
            Log.i(TAG, "resolving: ${st.id} ${st.title}")
            Thread {
                val url = try {
                    if (st.id.startsWith("yt:")) {
                        Catalog.resolveYouTubeVideo(st.id.removePrefix("yt:"))
                            ?: Catalog.resolveRemoteAudio(st.id)
                    } else {
                        Catalog.resolveRemoteAudio(st.id)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "resolve failed: ${e.message}")
                    null
                }
                val art = if (url != null) loadPosterBytes(st) else null
                handler.post {
                    if (index < 0 || items.getOrNull(index)?.id != st.id) return@post
                    if (url != null) {
                        statusView.text = ""
                        start(st, url, art)
                    } else {
                        val src = st.id.substringBefore(':')
                        statusView.text = "Нет адреса потока ($src): видео недоступно или скрыто"
                        Log.w(TAG, "empty stream url: id=${st.id} title=${st.title}")
                    }
                }
            }.start()
        } else {
            Thread {
                val art = loadPosterBytes(st)
                handler.post {
                    if (items.getOrNull(index)?.id == st.id && mode == Mode.PLAYER) {
                        start(st, st.streamUrl, art)
                    }
                }
            }.start()
        }
    }

    private fun start(st: Station, url: String, art: ByteArray? = null) {
        Log.i(TAG, "playing: ${st.title}")
        currentUrl = url
        startExo(st, url, art)
    }

    private fun startExo(st: Station, url: String, art: ByteArray? = null) {
        stopVlc()
        val shared = PlaybackService.playerRef
        usingShared = shared != null
        val p = shared ?: ensurePlayer()
        if (shared != null) {
            // та же сессия, что у медиа-приложения: виджет AA покажет видео
            Log.i(TAG, "video via shared PlaybackService session")
            shared.trackSelectionParameters = shared.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                .build()
            if (!sharedListenerAttached) {
                shared.addListener(videoListener)
                sharedListenerAttached = true
            }
            surface?.let { shared.setVideoSurface(it) }
            // очередь из текущей папки: иначе в виджете AA нет next/prev
            val playable = items.mapIndexedNotNull { i, item ->
                if (item.streamUrl.isNotEmpty()) i to item else null
            }
            val pos = playable.indexOfFirst { it.first == index }
            if (playable.size > 1 && pos >= 0) {
                Log.i(TAG, "queue ${playable.size} items, start $pos")
                shared.setMediaItems(playable.map { it.second.toMediaItem() }, pos, 0L)
                shared.prepare()
                shared.play()
                return
            }
        }
        surface?.let { p.setVideoSurface(it) }
        p.setMediaItem(
            MediaItem.Builder()
                .setUri(url)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(st.title)
                        .setArtist(st.subtitle.ifEmpty { "EngineX Video" })
                        .apply {
                            st.artworkUrl?.takeIf { it.isNotBlank() }?.let {
                                setArtworkUri(android.net.Uri.parse(it))
                            }
                            art?.let {
                                setArtworkData(it, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                            }
                        }
                        .build()
                )
                .build()
        )
        p.prepare()
        p.play()
    }

    /** Ручной выбор движка для текущего файла (артефакты не ловятся как ошибка). */
    private fun switchEngine() {
        val st = items.getOrNull(index) ?: return
        if (st.streamUrl.isEmpty()) return
        Log.i(TAG, "switch engine, usingVlc=$usingVlc for ${st.title}")
        if (usingVlc) {
            stopVlc()
            startExo(st, st.streamUrl)
        } else {
            playVlc(st.streamUrl)
        }
    }

    /** Локальные файлы играем в VLC: ExoPlayer не тянет XviD/DivX, WMV и старые контейнеры.
     *  Рецепт из рабочей сборки: софтовый avcodec-декодер + setVideoView(SurfaceView). */
    private fun playVlc(url: String) {
        try {
            player?.pause()
            player?.clearVideoSurface()
            PlaybackService.playerRef?.clearVideoSurface()
            usingVlc = true
            val vlc = libVlc ?: LibVLC(
                applicationContext,
                arrayListOf("--codec=avcodec", "--avcodec-hw=none", "--aout=opensles"),
            ).also { libVlc = it }
            val mp = vlcPlayer ?: MediaPlayer(vlc).also { vlcPlayer = it }
            mp.setEventListener { e ->
                when (e.type) {
                    MediaPlayer.Event.Vout -> {
                        vlcGotVout = true
                        handler.removeCallbacks(vlcWatchdog)
                        handler.post { videoCover.visibility = View.GONE }
                    }
                    MediaPlayer.Event.EncounteredError -> {
                        handler.removeCallbacks(vlcWatchdog)
                        handler.post {
                            // та же экранная ошибка, что и у ExoPlayer, а не молчание
                            statusView.text = "Ошибка источника: VLC"
                            videoCover.visibility = View.GONE
                        }
                    }
                    MediaPlayer.Event.EndReached -> {
                        handler.removeCallbacks(vlcWatchdog)
                        if (!vlcGotVout) {
                            // «закончилось» без единого кадра = битый файл, а не норм. конец
                            handler.post { statusView.text = "Ошибка источника: VLC не выдал кадр" }
                        }
                    }
                    else -> Unit
                }
            }
            mp.vlcVout.setVideoView(surfaceView)
            mp.vlcVout.setWindowSize(
                surfaceView.width.coerceAtLeast(1),
                surfaceView.height.coerceAtLeast(1),
            )
            if (!mp.vlcVout.areViewsAttached()) mp.vlcVout.attachViews()
            val media = vlcMedia(vlc, url)
            media.addOption(":codec=avcodec")
            media.addOption(":avcodec-hw=none")
            mp.media = media
            media.release()
            mp.play()
            vlcGotVout = false
            handler.postDelayed(vlcWatchdog, 8_000)
            handler.postDelayed({ videoCover.visibility = View.GONE }, 800)
        } catch (e: Exception) {
            Log.e(TAG, "vlc failed: ${e.message}")
        }
    }

    private fun stopVlc() {
        if (!usingVlc) return
        handler.removeCallbacks(vlcWatchdog)
        vlcGotVout = true
        usingVlc = false
        try {
            vlcPlayer?.stop()
            vlcPlayer?.vlcVout?.detachViews()
        } catch (e: Exception) {
            Log.e(TAG, "vlc stop failed: ${e.message}")
        }
        try {
            vlcFd?.close()
        } catch (e: Exception) {
            Log.e(TAG, "vlc fd close failed: ${e.message}")
        }
        vlcFd = null
    }

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val okClient = okhttp3.OkHttpClient.Builder().dns(DohDns()).build()
        val httpFactory = OkHttpDataSource.Factory(okClient)
            .setUserAgent("Lavf62.7.100")
        val dataFactory = DefaultDataSource.Factory(applicationContext, httpFactory)
        val p = ExoPlayer.Builder(applicationContext)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataFactory))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true,
            )
            .build()
        p.addListener(videoListener)
        player = p
        return p
    }

    /** Вписывает SurfaceView в экран с сохранением пропорций кадра (letterbox). */
    /** Постер для карточки AA: кадр видео (2-я секунда) или обложка, JPEG-байтами,
     *  чтобы арт ехал вместе с метаданными и не зависел от доступа AA к нашему content://. */
    private fun loadPosterBytes(st: Station): ByteArray? {
        posterCache[st.id]?.let { return it }
        var bmp: android.graphics.Bitmap? = null
        try {
            if (st.id.startsWith("localvideo:")) {
                val retriever = android.media.MediaMetadataRetriever()
                try {
                    retriever.setDataSource(this, android.net.Uri.parse(st.streamUrl))
                    bmp = retriever.getFrameAtTime(
                        2_000_000,
                        android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    )
                } finally {
                    retriever.release()
                }
            }
            if (bmp == null) {
                val url = Catalog.posterUrl(st)
                if (!url.isNullOrBlank()) {
                    val input = if (url.startsWith("content://")) {
                        contentResolver.openInputStream(android.net.Uri.parse(url))
                    } else if (url.startsWith("http")) {
                        java.net.URL(url).openStream()
                    } else {
                        null
                    }
                    input?.use { bmp = android.graphics.BitmapFactory.decodeStream(it) }
                }
            }
            if (bmp == null && st.streamUrl.isNotEmpty() &&
                !st.streamUrl.contains(".m3u8") && !st.streamUrl.contains(".mpd")
            ) {
                // постера нет вообще: берём кадр из самого видео
                val retriever = android.media.MediaMetadataRetriever()
                try {
                    when {
                        st.streamUrl.startsWith("content://") ->
                            retriever.setDataSource(this, android.net.Uri.parse(st.streamUrl))
                        st.streamUrl.startsWith("/") ->
                            retriever.setDataSource(this, android.net.Uri.fromFile(java.io.File(st.streamUrl)))
                        else -> retriever.setDataSource(st.streamUrl, HashMap())
                    }
                    bmp = retriever.getFrameAtTime(
                        2_000_000,
                        android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    )
                    Log.i(TAG, "poster from frame: ${st.title}")
                } finally {
                    retriever.release()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "poster load failed for ${st.title}: ${e.message}")
        }
        val b = bmp ?: return null
        val f = 512f / maxOf(b.width, b.height)
        val scaled = if (f < 1f) {
            android.graphics.Bitmap.createScaledBitmap(b, (b.width * f).toInt(), (b.height * f).toInt(), true)
        } else {
            b
        }
        val bytes = java.io.ByteArrayOutputStream().use { out ->
            scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out)
            out.toByteArray()
        }
        if (posterCache.size > 100) posterCache.clear()
        posterCache[st.id] = bytes
        Log.i(TAG, "poster: ${st.title} ${bytes.size} bytes")
        return bytes
    }

    private fun applyAspect(videoWidth: Int, videoHeight: Int) {
        if (videoWidth <= 0 || videoHeight <= 0) return
        val cw = playerPanel.width
        val ch = playerPanel.height
        if (cw == 0 || ch == 0) return
        var w = cw
        var h = (cw.toFloat() * videoHeight / videoWidth).toInt()
        if (h > ch) {
            h = ch
            w = (ch.toFloat() * videoWidth / videoHeight).toInt()
        }
        // повторный ресайз той же Surface пересоздаёт её и может заморозить кадр
        if (w == lastAspectW && h == lastAspectH) return
        lastAspectW = w
        lastAspectH = h
        Log.i(TAG, "aspect $videoWidth:$videoHeight -> ${w}x$h in ${cw}x$ch")
        surfaceView.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
        surfaceView.requestLayout()
    }

    private fun toggle() {
        if (usingVlc) {
            val mp = vlcPlayer ?: return
            if (mp.isPlaying) mp.pause() else mp.play()
            return
        }
        val p = player ?: PlaybackService.playerRef ?: return
        if (p.isPlaying) p.pause() else p.play()
    }

    private fun closeVideo() {
        Log.i(TAG, "close video")
        if (usingVlc) vlcPlayer?.pause() else (player ?: PlaybackService.playerRef)?.pause()
        mode = Mode.LIST
        playerPanel.visibility = View.GONE
        showStationList(groupTitle, items)
    }

    /** Панель как у Apple TV: тап по видео показывает/скрывает, автоскрытие 4 с. */
    private fun showControls(autoHide: Boolean = true) {
        if (!::topBar.isInitialized) return
        topBar.visibility = View.VISIBLE
        centerControls.visibility = View.VISIBLE
        bottomBar.visibility = View.VISIBLE
        controlsVisible = true
        handler.removeCallbacks(hideControls)
        if (autoHide) handler.postDelayed(hideControls, 4_000)
        handler.removeCallbacks(progressTick)
        handler.post(progressTick)
    }

    private fun toggleControls() {
        if (controlsVisible) {
            handler.removeCallbacks(hideControls)
            hideControls.run()
        } else {
            showControls()
        }
    }

    private fun positionMs(): Long =
        if (usingVlc) (vlcPlayer?.time ?: 0L)
        else ((player ?: PlaybackService.playerRef)?.currentPosition ?: 0L)

    private fun durationMs(): Long =
        if (usingVlc) (vlcPlayer?.length ?: 0L)
        else ((player ?: PlaybackService.playerRef)?.duration ?: 0L)

    private fun seekToMs(ms: Long) {
        if (usingVlc) {
            vlcPlayer?.time = ms
        } else {
            (player ?: PlaybackService.playerRef)?.seekTo(ms)
        }
    }

    private fun updateProgress() {
        if (mode != Mode.PLAYER || !::seekBar.isInitialized) return
        val dur = durationMs()
        if (dur > 0) {
            seekBar.visibility = View.VISIBLE
            seekBar.max = dur.toInt()
            seekBar.progress = positionMs().toInt()
        } else {
            // live-поток: длительности нет, полоса не имеет смысла
            seekBar.visibility = View.GONE
        }
    }

    private fun cycleResolution() {
        val resolutions = listOf(0, 1080, 720, 360)
        resIndex = (resIndex + 1) % resolutions.size
        val h = resolutions[resIndex]
        resolutionButton.text = if (h == 0) "AUTO" else h.toString()
        val p = player ?: PlaybackService.playerRef ?: return
        p.trackSelectionParameters = p.trackSelectionParameters
            .buildUpon()
            .setMaxVideoSize(
                if (h == 0) Int.MAX_VALUE else h * 16 / 9,
                if (h == 0) Int.MAX_VALUE else h,
            )
            .build()
        Log.i(TAG, "max video height: $h")
    }

    private fun step(delta: Int) {
        if (items.isEmpty()) return
        if (repeatMode == 1) {
            playAt(index)
            return
        }
        val next = if (shuffle) {
            items.indices.random()
        } else {
            index + delta
        }
        if (next !in items.indices) {
            if (repeatMode == 2) {
                playAt(if (delta > 0) 0 else items.size - 1)
            }
        } else {
            playAt(next)
        }
    }

    /** Список текущей директории прямо из плеера: выбрать другой файл, не выходя из неё. */
    private fun openCurrentList() {
        if (items.isEmpty()) return
        listParent = Mode.PLAYER
        mode = Mode.LIST
        playerPanel.visibility = View.GONE
        showStationList(groupTitle, items)
    }

    private fun seekBy(deltaMs: Long) {
        if (usingVlc) {
            val mp = vlcPlayer ?: return
            mp.time = (mp.time + deltaMs).coerceAtLeast(0)
        } else {
            val p = player ?: PlaybackService.playerRef ?: return
            p.seekTo((p.currentPosition + deltaMs).coerceAtLeast(0))
        }
    }

    private fun updateModeButtons() {
        val on = Color.parseColor("#4DD0E1")
        shuffleButton.setTextColor(if (shuffle) on else Color.WHITE)
        repeatButton.setTextColor(if (repeatMode > 0) on else Color.WHITE)
        repeatButton.text = when (repeatMode) {
            1 -> "R1"
            2 -> "R*"
            else -> "R"
        }
    }

    private fun glassBackground(color: Int, radius: Int): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius.toFloat()
            setStroke(dp(1), Color.parseColor("#33FFFFFF"))
        }

    private fun goBack() {
        when (mode) {
            Mode.PLAYER -> {
                player?.pause()
                vlcPlayer?.pause()
                mode = Mode.LIST
                playerPanel.visibility = View.GONE
                showStationList(groupTitle, items)
            }
            Mode.LIST -> when (listParent) {
                Mode.PLAYER -> {
                    mode = Mode.PLAYER
                    listView.visibility = View.GONE
                    playerPanel.visibility = View.VISIBLE
                    floatBack.visibility = View.GONE
                }
                Mode.FOLDERS -> {
                    mode = Mode.FOLDERS
                    showList(groupTitle, folders.map { "${it.first} · ${it.second.size}" })
                }
                Mode.COLLECTIONS -> {
                    mode = Mode.COLLECTIONS
                    showCollections()
                }
                else -> showGroups()
            }
            Mode.FOLDERS, Mode.COLLECTIONS -> showGroups()
            Mode.BROWSER -> if (webView.canGoBack()) webView.goBack() else leaveBrowser()
            Mode.GROUPS -> exitToMenu()
        }
    }

    private fun exitToMenu() {
        Log.i(TAG, "exit to AA menu")
        player?.pause()
        super.onBackPressed()
    }

    private var webStart = "https://duckduckgo.com/"
    private var lastQuery = ""

    private fun openBrowser(startUrl: String) {
        mode = Mode.BROWSER
        webStart = startUrl
        player?.pause()
        playerPanel.visibility = View.GONE
        listView.visibility = View.GONE
        browserPanel.visibility = View.VISIBLE
        searchBox.setText("")
        floatBack.visibility = View.GONE
        browserStatus.visibility = View.GONE
        if (!webView.url.orEmpty().startsWith(startUrl.trimEnd('/'))) {
            webView.loadUrl(startUrl)
        }
    }

    private fun leaveBrowser() {
        Log.i(TAG, "leave browser")
        keyboard.visibility = View.GONE
        webView.stopLoading()
        browserPanel.visibility = View.GONE
        showGroups()
    }

    private fun showCollections() {
        mode = Mode.COLLECTIONS
        showList("RuTube", listOf("🔍 Поиск") + collections.map { it.title })
    }

    private fun openRutube() {
        mode = Mode.COLLECTIONS
        listParent = Mode.COLLECTIONS
        player?.pause()
        playerPanel.visibility = View.GONE
        browserPanel.visibility = View.GONE
        showList("RuTube", emptyList())
        headerView.text = "RuTube · загрузка…"
        Thread {
            val cats = try {
                Catalog.rutubeCategories()
            } catch (e: Exception) {
                Log.e(TAG, "rutube categories failed: ${e.message}")
                emptyList()
            }
            handler.post {
                collections = cats
                mode = Mode.COLLECTIONS
                Log.i(TAG, "rutube collections: ${cats.size}")
                showCollections()
            }
        }.start()
    }

    private fun search(text: String) {
        val q = text.trim()
        if (q.isEmpty()) return
        val isRutube = webStart.contains("rutube")
        val isYoutube = webStart.contains("youtube")
        if ((isRutube || isYoutube) && !q.startsWith("http")) {
            // нативный поиск: WebView в projection-окне не рисует, а API работает
            searchBox.setText(q)
            browserStatus.text = "Поиск: $q"
            browserStatus.visibility = View.VISIBLE
            Thread {
                val res = try {
                    if (isYoutube) YoutubeResolver.search(q) else Catalog.searchRutube(q)
                } catch (e: Exception) {
                    Log.e(TAG, "search failed: ${e.message}")
                    emptyList()
                }
                handler.post {
                    items = res
                    groupTitle = (if (isYoutube) "YouTube: " else "RuTube: ") + q
                    listParent = Mode.GROUPS
                    mode = Mode.LIST
                    browserPanel.visibility = View.GONE
                    keyboard.visibility = View.GONE
                    Log.i(TAG, "search '$q': ${items.size} items")
                    showStationList(groupTitle, items)
                }
            }.start()
            return
        }
        browserStatus.visibility = View.GONE
        searchBox.setText(q)
        lastQuery = q
        val url = when {
            q.startsWith("http://") || q.startsWith("https://") -> q
            q.contains(" ") || !q.contains(".") ->
                "https://lite.duckduckgo.com/lite/?q=" + android.net.Uri.encode(q)
            else -> "https://$q"
        }
        Log.i(TAG, "browser: ${android.net.Uri.parse(url).host}")
        webView.loadUrl(url)
    }

    private fun startVoiceSearch() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            browserStatus.text = "Нет разрешения на микрофон"
            browserStatus.visibility = View.VISIBLE
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            browserStatus.text = "Распознавание речи недоступно"
            browserStatus.visibility = View.VISIBLE
            return
        }
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(this).also { rec ->
            rec.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    val text = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                    Log.i(TAG, "voice: $text")
                    browserStatus.visibility = View.GONE
                    if (!text.isNullOrBlank()) search(text)
                }

                override fun onError(error: Int) {
                    Log.w(TAG, "voice error: $error")
                    browserStatus.text = "Ошибка распознавания: $error"
                    browserStatus.visibility = View.VISIBLE
                }

                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            recognizer = rec
            rec
        }
        browserStatus.text = "Говорите…"
        browserStatus.visibility = View.VISIBLE
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
        r.startListening(intent)
    }

    private fun buildKeyboard() {
        keyboard.removeAllViews()
        fun key(label: String, weight: Float, onClick: () -> Unit): TextView =
            TextView(this).apply {
                text = label
                setTextColor(Color.WHITE)
                textSize = 18f
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, dp(44), weight)
                setOnClickListener { onClick() }
            }
        fun keyRow(chars: String) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in chars) row.addView(key(c.toString(), 1f) { appendToSearch(c.toString()) })
            keyboard.addView(row)
        }
        keyRow("1234567890")
        val rows = if (kbRu) {
            listOf("йцукенгшщзхъ", "фывапролджэ", "ячсмитьбю")
        } else {
            listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        }
        rows.forEach { keyRow(it) }
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bottom.addView(
            key(if (kbRu) "EN" else "АБВ", 1.2f) {
                kbRu = !kbRu
                buildKeyboard()
            }
        )
        bottom.addView(key("␣", 4f) { appendToSearch(" ") })
        bottom.addView(key("⌫", 1.2f) { backspaceSearch() })
        bottom.addView(key("➜", 1.2f) { search(searchBox.text.toString()) })
        keyboard.addView(bottom)
    }

    private fun appendToSearch(s: String) {
        searchBox.setText(searchBox.text.toString() + s)
        searchBox.setSelection(searchBox.text.length)
    }

    private fun backspaceSearch() {
        val t = searchBox.text.toString()
        if (t.isNotEmpty()) {
            searchBox.setText(t.dropLast(1))
            searchBox.setSelection(searchBox.text.length)
        }
    }

    override fun onBackPressed() {
        if (mode == Mode.GROUPS) {
            super.onBackPressed()
        } else {
            goBack()
        }
    }

    override fun onPause() {
        // музыка должна продолжать играть, когда приложение скрыто
        webView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        // общий плеер принадлежит PlaybackService - его не релизим,
        // только отвязываем от нашей Surface и слушателя
        if (sharedListenerAttached) {
            PlaybackService.playerRef?.removeListener(videoListener)
            sharedListenerAttached = false
        }
        PlaybackService.playerRef?.clearVideoSurface()
        player?.release()
        player = null
        vlcPlayer?.release()
        vlcPlayer = null
        libVlc?.release()
        libVlc = null
        recognizer?.destroy()
        recognizer = null
        webView.destroy()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "EngineXVideo"
    }
}
