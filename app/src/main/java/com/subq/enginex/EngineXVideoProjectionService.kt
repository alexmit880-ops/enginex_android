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
import android.webkit.WebChromeClient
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
        Catalog.syncNow(applicationContext)
        // Гарантируем общую сессию PlaybackService: без неё видео играет локальным
        // плеером без MediaSession — виджет AA пустой, контролы на дашборде мертвы.
        // Подключение MediaController запускает сервис и ставит playerRef (как в Radio CarApp).
        try {
            EngineXCarAppService.controller(applicationContext)
        } catch (e: Exception) {
            Log.w("EngineXVideo", "shared session warmup failed: ${e.message}")
        }
    }

    override fun getCarActivity(): Class<out CarActivity> = EngineXVideoCarActivity::class.java
}

class EngineXVideoCarActivity : CarActivity() {

    private class Group(
        val title: String,
        val byFolder: Boolean = false,
        val web: String? = null,
        val rutube: Boolean = false,
        val books: Boolean = false,
        val memory: Boolean = false,
        val tiles: String = "",
        val load: () -> List<Station>,
    )

    private enum class Mode { GROUPS, FOLDERS, COLLECTIONS, BOOKGENRES, LIST, PLAYER, BROWSER, SECT_EDIT, SECT_ACT }

    private val handler = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var surface: Surface? = null
    private var groups: List<Group> = emptyList()
    /** Полный исходный список разделов (до применения порядка/скрытия из настроек). */
    private var baseGroups: List<Group> = emptyList()
    private var editSectionTitle: String = ""
    private var groupIndex = 0
    private var groupTitle = ""
    private var items: List<Station> = emptyList()
    private var folders: List<Pair<String, List<Station>>> = emptyList()
    private var collections: List<Catalog.OnlineCollection> = emptyList()
    private var tilesTitle = "RuTube"
    private var tilesWebRow = true
    private var prevCollections: List<Catalog.OnlineCollection> = emptyList()
    private var prevTilesTitle = ""
    private var prevTilesWebRow = true
    private var index = -1
    private var restorePaused = false
    private var akChapterIndex: Map<String, Int> = emptyMap()
    private var akBookUrl: String = ""
    private var akBookTitle: String = ""
    private var mode = Mode.GROUPS
    private var listParent = Mode.GROUPS
    private var prevList: List<Station> = emptyList()
    private var prevTitle = ""
    // Стек позиций списка плиток: showList ставит новый адаптер и скролл уезжает
    // наверх (на Главной сверху «🕘 История») — при возврате восстанавливаем место тапа.
    private val savedCollectionStack = mutableListOf<Pair<String, Int>>()
    private val bookGenres = listOf(
        "🔍 Поиск вручную",
        "Популярное",
        "Детектив",
        "Фантастика",
        "Классика",
        "Детские",
        "Ужасы",
        "Приключения",
        "История",
    )
    private var playing = false

    private lateinit var listView: ListView
    private lateinit var headerView: TextView
    private lateinit var playerPanel: FrameLayout
    private lateinit var surfaceView: SurfaceView
    private lateinit var videoCover: View
    private lateinit var artView: ImageView
    private lateinit var floatBack: TextView
    private lateinit var miniWidget: TextView
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var elapsedView: TextView
    private lateinit var remainingView: TextView
    private lateinit var playButton: TextView
    private lateinit var statusView: TextView
    private lateinit var browserPanel: FrameLayout
    private lateinit var browserColumn: LinearLayout
    private lateinit var browserChips: LinearLayout
    private lateinit var browserBookmarks: LinearLayout
    private lateinit var bookmarksList: ListView
    private lateinit var saveButton: TextView
    private val bookmarks = mutableListOf<Pair<String, String>>()
    private var browserFullscreen: View? = null
    private lateinit var webView: WebView

    private var loadRetryCount = 0
    private var pageLoading = false
    private var loadWatchdogFired = 0

    /** Анти-зависание браузера: страница не завершилась за 20 c — reload,
     *  ещё 20 c без финиша — пересоздание WebView (рендерер мог зависнуть без краша). */
    private val pageWatchdog = object : Runnable {
        override fun run() {
            if (mode != Mode.BROWSER || !pageLoading || !::webView.isInitialized) return
            Log.w(TAG, "page load watchdog: stage=$loadWatchdogFired url=${webView.url}")
            if (loadWatchdogFired == 0) {
                loadWatchdogFired = 1
                browserStatus.text = "Страница не отвечает, перезагружаю…"
                browserStatus.visibility = View.VISIBLE
                webView.reload()
                handler.postDelayed(this, 20_000)
            } else {
                loadWatchdogFired = 0
                pageLoading = false
                browserStatus.text = "Страница зависла, пересоздаю…"
                browserStatus.visibility = View.VISIBLE
                recoverWebView()
            }
        }
    }
    private var webViewRecoverCount = 0
    private var loadRetryUrl = ""

    /** Домены рекламы/трекеров, которые режем в WebView. */
    private val adHosts = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adservice.google.com", "2mdn.net", "adsrvr.org", "adnxs.com",
        "rubiconproject.com", "pubmatic.com", "openx.net", "criteo.com",
        "criteo.net", "taboola.com", "outbrain.com", "casalemedia.com",
        "scorecardresearch.com", "quantserve.com", "moatads.com",
        "adsafeprotected.com", "serving-sys.com", "flashtalking.com",
        "an.yandex.ru", "yabs.yandex.ru", "awaps.yandex.ru", "ads.adfox.ru",
        "adfox.ru", "ad.mail.ru", "top-fwz1.mail.ru", "rtb.my.com",
        "adriver.ru", "videonow.ru", "smi2.ru", "relap.io", "ladsp.com",
        "luxupadva.com", "adhigh.net", "zedo.com", "adform.net",
        "33across.com", "sharethrough.com", "mc.yandex.ru",
    )
    private val blockedRequests = java.util.concurrent.atomic.AtomicInteger(0)

    private fun isAdHost(host: String): Boolean =
        host.isNotEmpty() && adHosts.any { host == it || host.endsWith(".$it") }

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
    /** IPTV: один повторный старт при ошибке Exo до VLC-фолбэка. */
    private var iptvRetryDone = false

    /** Тосты статуса (подписка/избранное/EQ/сон): сами гаснут через 2.5 с, поверх видео не висят. */
    private val clearStatusRunnable = Runnable {
        if (::statusView.isInitialized) statusView.text = ""
    }

    private fun flashStatus(text: String) {
        if (!::statusView.isInitialized) return
        statusView.text = text
        handler.removeCallbacks(clearStatusRunnable)
        handler.postDelayed(clearStatusRunnable, 2_500)
    }
    private var radioLoading = false
    private var currentUrl = ""
    private var vlcFd: android.os.ParcelFileDescriptor? = null
    private var vlcGotVout = false
    private var vlcFallbackUsed = false
    private var sharedListenerAttached = false
    private var lastAspectW = 0
    /** Размер последнего видеокадра (для переприменения Fit/Fill без нового onVideoSizeChanged). */
    private var lastVideoW = 0
    private var lastVideoH = 0
    private var lastAspectH = 0
    private val posterCache = java.util.Collections.synchronizedMap(java.util.HashMap<String, ByteArray>())

    private var shuffle = false
    private var repeatMode = 0
    private var resIndex = 0
    private lateinit var eqButton: TextView
    private lateinit var subButton: TextView
    private lateinit var favButton: TextView
    private lateinit var shuffleButton: TextView
    private lateinit var repeatButton: TextView
    private lateinit var resolutionButton: TextView
    private lateinit var resizeButton: TextView
    private lateinit var topBar: LinearLayout
    private lateinit var centerControls: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var seekBar: SeekBar
    private lateinit var speedButton: TextView
    private lateinit var sleepButton: TextView
    private val speeds = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
    private var speedIdx = 1
    /** Таймер сна общий с телефоном (SleepTimer): тик раз в секунду до паузы. */
    private val sleepTick = object : Runnable {
        override fun run() {
            val ctx = this@EngineXVideoCarActivity
            if (SleepTimer.consumeIfExpired(ctx)) {
                Log.i(TAG, "sleep timer: pause")
                if (usingVlc) vlcPlayer?.pause() else (activePlayer())?.pause()
                flashStatus("Таймер сна: пауза")
            }
            if (::sleepButton.isInitialized) sleepButton.text = SleepTimer.buttonLabel(ctx)
            handler.postDelayed(this, 1_000)
        }
    }
    /** Долгий буфер видео (8 с) — ступенчато снижаем качество, как у SmartTube. */
    private val bufferWatchdog = Runnable {
        if (mode != Mode.PLAYER) return@Runnable
        val p = activePlayer() ?: return@Runnable
        if (p.playbackState != Player.STATE_BUFFERING || !p.playWhenReady) return@Runnable
        val st = items.getOrNull(index) ?: return@Runnable
        if (!st.id.startsWith("yt:") && !st.id.startsWith("rutube:")) return@Runnable
        val cur = qualityResolutions.getOrNull(resIndex) ?: 0
        val next = when (cur) {
            0, 1080 -> 720
            720 -> 360
            else -> return@Runnable
        }
        resIndex = qualityResolutions.indexOf(next)
        qualityBaseLabel = next.toString()
        if (::resolutionButton.isInitialized) resolutionButton.text = qualityBaseLabel
        try {
            getSharedPreferences("enginex", MODE_PRIVATE).edit().putInt(qualityPrefKey(), next).apply()
        } catch (_: Exception) {}
        applyQualityToPlayer(p, next)
        flashStatus("Долгий буфер — качество ${next}p")
        Log.i(TAG, "long buffering: downgrade to ${next}p (${st.title})")
    }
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
            Log.e(TAG, "player error: ${error.errorCodeName} ${error.message}")
            // 403 от источника (URL привязан к IP/протух; выход прокси ротируется):
            // сначала свежий резолв с ТОГО ЖЕ хоста (новый подписанный URL под текущий IP,
            // ~2 c) — помечать хост плохим сразу нельзя: остальные инстансы могут не ответить
            // за дедлайн, и экран висит 20 c. Пометка — только после второго 403 подряд.
            val cur = items.getOrNull(index)
            // Ошибка НЕ текущего элемента очереди (уже перешёл дальше): не воюем с
            // авто-пропуском PlaybackService — просто игнорируем устаревший сигнал.
            val playingId = try { (activePlayer())?.currentMediaItem?.mediaId } catch (_: Exception) { null }
            if (!playingId.isNullOrEmpty() && cur != null && playingId != cur.id) {
                Log.w(TAG, "player error for stale item $playingId (screen shows ${cur.id}) ignored")
                return
            }
            // LOADER_INIT_FAILED/NETWORK_CONNECTION_FAILED: URL мог быть пустым/протухшим
            // (восстановление после обновления, ротация выхода) — свежий резолв лечит и это.
            val retryableIo = error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                error.errorCodeName.contains("LOADER_INIT")
            if (!usingVlc && cur != null &&
                (cur.id.startsWith("yt:") || cur.id.startsWith("rutube:") || cur.id.startsWith("soundcloud:")) &&
                retryableIo
            ) {
                if (httpRetryForId != cur.id) {
                    httpRetryForId = cur.id
                    statusView.text = "Источник отклонил запрос, обновляю адрес…"
                    Log.w(TAG, "http 403 -> fresh re-resolve once: ${cur.id}")
                    if (cur.id.startsWith("yt:")) {
                        Catalog.invalidateYouTubeTracks(cur.id.removePrefix("yt:"))
                    }
                    handler.postDelayed({
                        if (mode == Mode.PLAYER && items.getOrNull(index)?.id == cur.id) playAt(index)
                    }, 800)
                    return
                }
                if (cur.id.startsWith("yt:")) {
                    Catalog.markInvidiousHostFailed(android.net.Uri.parse(currentUrl).host)
                }
            }
            // IPTV: потоки часто срываются транзиентно (сервер канала/сегменты).
            // Один повторный старт Exo перед VLC-фолбэком — канал не «вылетает» сразу.
            if (!usingVlc && cur != null && cur.id.startsWith("iptv:") && !iptvRetryDone) {
                iptvRetryDone = true
                statusView.text = "Канал недоступен, повторяю…"
                Log.w(TAG, "iptv exo error -> one restart: ${cur.id}")
                handler.postDelayed({
                    if (mode == Mode.PLAYER && items.getOrNull(index)?.id == cur.id) playAt(index)
                }, 800)
                return
            }
            statusView.text = "Ошибка источника: ${error.errorCodeName}"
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
                videoCover.visibility = View.GONE
                surfaceView.visibility = View.VISIBLE
                surface?.let { (activePlayer())?.setVideoSurface(it) }
                playerPanel.rootView?.invalidate()
                playerPanel.postInvalidateOnAnimation()
                lastVideoW = videoSize.width
                lastVideoH = videoSize.height
                applyAspect(videoSize.width, videoSize.height)
                // Фактическое разрешение кадра рядом с дефолтом качества (как пикеры конкурентов).
                if (::resolutionButton.isInitialized) {
                    resolutionButton.text = "$qualityBaseLabel·${videoSize.height}p"
                }
            } else {
                // аудио: обложка вместо чёрного экрана. Поверхность прячем и отвязываем
                // только для заведомо аудио-типов (книги/песни): для адаптивных видео
                // (YouTube/RuTube HLS) стартовый 0x0 иначе убивал рендер видео навсегда.
                artView.visibility = View.VISIBLE
                videoCover.visibility = View.GONE
                val curId = items.getOrNull(index)?.id.orEmpty()
                if (isAudioOnlyId(curId)) {
                    items.getOrNull(index)?.let { applySurfaceForItem(it) }
                }
            }
        }

        override fun onRenderedFirstFrame() {
            videoCover.visibility = View.GONE
            artView.visibility = View.GONE
            // Кадр пошёл — временные статусы/ошибки больше не нужны на экране.
            handler.removeCallbacks(clearStatusRunnable)
            if (::statusView.isInitialized) statusView.text = ""
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            playing = isPlaying
            playButton.text = if (isPlaying) "❚❚" else "▶"
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_BUFFERING) {
                handler.removeCallbacks(bufferWatchdog)
                handler.postDelayed(bufferWatchdog, 8_000L)
                return
            }
            handler.removeCallbacks(bufferWatchdog)
            if (state != Player.STATE_ENDED) return
            if (mode == Mode.PLAYER) {
                if (SleepTimer.consumeEndOfTrack(this@EngineXVideoCarActivity)) {
                    (activePlayer())?.pause()
                    flashStatus("Таймер сна: пауза после трека")
                    if (::sleepButton.isInitialized) {
                        sleepButton.text = SleepTimer.buttonLabel(this@EngineXVideoCarActivity)
                    }
                } else {
                    step(1, fromEnded = true)
                }
            } else {
                // Вне экрана плеера (список/минимум без панели): тихо идём дальше
                // по очереди плеера, не насилуя UI («Моя волна» не должна вспрыгивать).
                try {
                    val p = activePlayer()
                    if (p != null && p.hasNextMediaItem()) p.seekToNextMediaItem()
                } catch (_: Exception) {}
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // next/prev из виджета меняют элемент в общем плеере — синхронизируем всё:
            // index (по индексу очереди, устойчиво к дублям id), флаги, статус, постер,
            // поверхность, SponsorBlock-сегменты, текущий URL и прогресс книги предыдущего.
            val id = mediaItem?.mediaId ?: return
            val qIdx = try { (activePlayer())?.currentMediaItemIndex ?: -1 } catch (_: Exception) { -1 }
            val i = queueItemIndices.getOrNull(qIdx) ?: items.indexOfFirst { it.id == id }
            if (i >= 0 && i != index) {
                // Сохранить прогресс ПРЕДЫДУЩЕГО элемента до смены index.
                try { saveAkProgressCurrent() } catch (_: Exception) {}
                index = i
                playToken++
                httpRetryForId = null
                iptvRetryDone = false
                fallbackDone = false
                vlcFallbackUsed = false
                lastPosSaveMs = 0L
                lastAspectW = 0
                lastAspectH = 0
                enrichGeneration++
                if (usingVlc) stopVlc()
                currentUrl = mediaItem.localConfiguration?.uri?.toString()
                    ?: items[i].streamUrl
                loadSbSegments(items[i].id)
                handler.removeCallbacks(clearStatusRunnable)
                if (::statusView.isInitialized) statusView.text = ""
                Catalog.recordRecent(items[i])
                syncPlayerUi(i)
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
        // отладка WebView только при маркер-файле харнесса (для CDP с ПК)
        if (getExternalFilesDir(null)?.resolve("harness.on")?.exists() == true) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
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
            textSize = 24f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(20), dp(18), dp(20), dp(10))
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
                    if (!usingVlc) (activePlayer())?.setVideoSurface(surface)
                }

                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    surface = holder.surface
                    if (usingVlc) {
                        vlcPlayer?.vlcVout?.setWindowSize(width, height)
                    } else {
                        (activePlayer())?.setVideoSurface(surface)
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
            setOnClickListener { toggleControls() }
        }
        playerPanel.addView(videoCover)

        // карточка обложки (Apple Music): скруглённая, с тенью, по центру;
        // видна до первого кадра и для аудио-контента
        artView = ImageView(this).apply {
            // размер ограничен и по высоте: на плотных экранах (DHU/авто) 300dp может
            // превысить высоту панели и закрыть контролы
            val dm = resources.displayMetrics
            val artSize = minOf(
                (dm.widthPixels * 0.58f).toInt(),
                (dm.heightPixels * 0.42f).toInt(),
                dp(280),
            )
            layoutParams = FrameLayout.LayoutParams(artSize, artSize, Gravity.CENTER)
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, dp(18).toFloat())
                }
            }
            elevation = dp(6).toFloat()
            setBackgroundColor(Color.parseColor("#1B1E24"))
            // тап по обложке — как тап по видео: показать/скрыть контролы
            setOnClickListener { toggleControls() }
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
            elevation = dp(16).toFloat()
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
        // Apple Music минимализм: сверху только закрыть / список / свернуть;
        // заголовок и второстепенные режимы — в нижнем блоке плеера
        topBar.addView(overlayButton("✕") { closeVideo() })
        topBar.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        topBar.addView(overlayButton("☰", 44, 44, 15f) { openCurrentList() })
        topBar.addView(overlayButton("–", 44, 44, 18f) { minimizePlayer() })
        playerPanel.addView(topBar)

        // Apple Music: три крупные кнопки — назад / play (белый круг) / вперёд;
        // перемотка — ползунком в нижнем блоке
        centerControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6); bottomMargin = dp(4) }
        }
        val prevBtn = overlayButton("⏮", 64, 56, 20f) { step(-1) }
        attachHoldSeek(prevBtn, -10_000L)
        centerControls.addView(prevBtn)
        playButton = overlayButton("▶", 80, 80, 30f) { toggle() }
        playButton.apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
            setTextColor(Color.parseColor("#111318"))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        centerControls.addView(playButton)
        val nextBtn = overlayButton("⏭", 64, 56, 20f) { step(1) }
        attachHoldSeek(nextBtn, 10_000L)
        centerControls.addView(nextBtn)

        // нижний блок (Apple Music): заголовок, подзаголовок, ползунок со временем,
        // главные кнопки, тихая строка второстепенных режимов
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
            ).apply {
                leftMargin = dp(20)
                rightMargin = dp(20)
                bottomMargin = dp(12)
                topMargin = dp(28)
            }
            elevation = dp(16).toFloat()
            setPadding(dp(8), dp(20), dp(8), dp(10))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.TRANSPARENT, Color.parseColor("#B3000000")),
            )
        }
        titleView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 22f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        bottomBar.addView(titleView)
        subtitleView = TextView(this).apply {
            setTextColor(Color.parseColor("#C7CEDA"))
            textSize = 15f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2) }
        }
        bottomBar.addView(subtitleView)
        val timeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        elapsedView = TextView(this).apply {
            text = "0:00"
            setTextColor(Color.parseColor("#C7CEDA"))
            textSize = 12f
            minWidth = dp(44)
        }
        timeRow.addView(elapsedView)
        seekBar = SeekBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            max = 100
            progress = 0
            // стандартный тонкий сикбар с белым тинтом (кастомный LayerDrawable давал толстую полосу)
            progressTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#66FFFFFF"))
            thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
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
        timeRow.addView(seekBar)
        remainingView = TextView(this).apply {
            text = "-0:00"
            setTextColor(Color.parseColor("#C7CEDA"))
            textSize = 12f
            gravity = Gravity.END
            minWidth = dp(44)
        }
        timeRow.addView(remainingView)
        bottomBar.addView(timeRow)
        bottomBar.addView(centerControls)
        val secondaryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2) }
        }
        shuffleButton = overlayButton("S", 44, 40, 13f) {
            shuffle = !shuffle
            updateModeButtons()
        }
        secondaryRow.addView(shuffleButton)
        repeatButton = overlayButton("R", 44, 40, 13f) {
            repeatMode = (repeatMode + 1) % 3
            updateModeButtons()
        }
        secondaryRow.addView(repeatButton)
        resolutionButton = overlayButton("AUTO", 58, 40, 12f) { cycleResolution() }
        secondaryRow.addView(resolutionButton)
        // Fit/Fill: вписать видео целиком или заполнить экран с обрезкой краёв.
        resizeButton = overlayButton(
            if (getSharedPreferences("enginex", MODE_PRIVATE).getBoolean("aa_resize_fill", false)) "Fill" else "Fit",
            52, 40, 12f,
        ) { cycleResize() }
        secondaryRow.addView(resizeButton)
        secondaryRow.addView(overlayButton("⇄", 44, 40, 13f) { switchEngine() })
        eqButton = overlayButton("EQ", 64, 40, 12f) {
            if (!Pro.isPro(this)) {
                flashStatus(
                    "Эквалайзер — в EngineX Pro (${Pro.PRICE_LABEL}, активация на телефоне)"
                )
                showControls()
                return@overlayButton
            }
            AudioFx.setPreset(this, AudioFx.next())
            flashStatus("Звук: ${AudioFx.preset.label}")
            updateEqButton()
        }
        secondaryRow.addView(eqButton)
        favButton = overlayButton("♡", 52, 40, 16f) {
            val st = items.getOrNull(index)
            if (st != null) {
                val nowFav = Catalog.toggleFavorite(st)
                updateFavButton()
                flashStatus(if (nowFav) "В избранном: ${st.title}" else "Убрано из избранного")
                showControls()
            }
        }
        secondaryRow.addView(favButton)
        subButton = overlayButton("👤", 52, 40, 16f) {
            val st = items.getOrNull(index)
            val sub = st?.let { AuthorSubscriptions.subFromStation(it) }
            if (st == null || sub == null) {
                flashStatus("Автор не определён")
            } else {
                val (newSubs, added) =
                    AuthorSubscriptions.toggle(storedAuthorSubs(), sub)
                saveAuthorSubs(newSubs)
                updateSubButton()
                flashStatus(
                    if (added) "Подписка на автора «${sub.name}»"
                    else "Отписка от автора «${sub.name}»"
                )
            }
            showControls()
        }
        secondaryRow.addView(subButton)
        // Быстрое добавление текущего трека в плейлист (один тап, для машины).
        secondaryRow.addView(overlayButton("＋", 44, 40, 15f) {
            val st = items.getOrNull(index)
            if (st == null) {
                flashStatus("Нет трека для добавления")
            } else {
                val (name, added) = AppPlaylists.quickAdd(applicationContext, st)
                flashStatus(
                    if (added) "＋ В «$name»: ${st.title}"
                    else "Уже в «$name»: ${st.title}"
                )
            }
            showControls()
        })
        speedButton = overlayButton("1x", 52, 40, 13f) { cycleSpeed() }
        secondaryRow.addView(speedButton)
        // Книжные закладки: тап — добавить/убрать на текущей позиции, долгий —
        // список закладок этой книги (тап по пункту = переход).
        val bookmarkButton = overlayButton("🔖", 52, 40, 14f) { toggleBookBookmark() }
        bookmarkButton.setOnLongClickListener {
            showBookBookmarks()
            true
        }
        secondaryRow.addView(bookmarkButton)
        sleepButton = overlayButton(SleepTimer.buttonLabel(this), 60, 40, 12f) { cycleSleep() }
        secondaryRow.addView(sleepButton)
        secondaryRow.addView(overlayButton("⌫", 52, 40, 13f) { goBack() })
        bottomBar.addView(secondaryRow)
        playerPanel.addView(bottomBar)

        root.addView(playerPanel)

        browserPanel = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#111318"))
            visibility = View.GONE
        }
        browserColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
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
        browserBar.addView(browserButton("⌂") { loadHome() })
        browserBar.addView(browserButton("⌫") { goBack() })
        browserBar.addView(browserButton("⌨") {
            keyboard.visibility = if (keyboard.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        })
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
        saveButton = browserButton("☆", 48) { toggleSaveCurrent() }
        browserBar.addView(saveButton)
        browserBar.addView(browserButton("★", 48) { showBookmarks() })
        browserBar.addView(browserButton("🎤") { startVoiceSearch() })
        browserBar.addView(browserButton("➜") { search(searchBox.text.toString()) })
        browserBar.addView(browserButton("✕", 48) { leaveBrowser() })
        browserColumn.addView(browserBar)

        browserChips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#1B1E24"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)
            )
            setPadding(dp(6), 0, dp(6), 0)
        }
        fun chip(label: String, url: String) {
            browserChips.addView(
                TextView(this).apply {
                    text = label
                    setTextColor(Color.WHITE)
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setPadding(dp(10), 0, dp(10), 0)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
                    ).apply { marginEnd = dp(4) }
                    setOnClickListener {
                        browserBookmarks.visibility = View.GONE
                        webView.visibility = View.VISIBLE
                        if (url.contains("youtube") || url.contains("rutube")) {
                            // нативный поиск через API: тяжёлый сайт в WebView на ГУ не тянет,
                            // а его рендерер идёт мимо per-app VPN и часто пустой
                            webStart = url
                            searchBox.setText("")
                            searchBox.requestFocus()
                            keyboard.visibility = View.VISIBLE
                            browserStatus.text = if (url.contains("youtube"))
                                "Поиск на YouTube: запрос и ➜" else "Поиск на RuTube: запрос и ➜"
                            browserStatus.visibility = View.VISIBLE
                        } else {
                            webView.loadUrl(url)
                        }
                    }
                }
            )
        }
        chip("DuckDuckGo", "https://lite.duckduckgo.com/lite/")
        chip("YouTube", "https://m.youtube.com/")
        chip("RuTube", "https://rutube.ru/")
        chip("Зона", "https://zonafilms.digital/")
        chip("a-knigi", "https://a-knigi.com/")
        chip("Litres", "https://www.litres.ru/")
        chip("Spotify", "https://open.spotify.com/")
        browserColumn.addView(browserChips)

        browserStatus = TextView(this).apply {
            setTextColor(Color.parseColor("#FFB3BA"))
            textSize = 13f
            setPadding(dp(12), dp(4), dp(12), dp(4))
            visibility = View.GONE
        }
        browserColumn.addView(browserStatus)

        webView = createWebView()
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

        // избранное браузера: сохранение текущей страницы и быстрый переход
        browserBookmarks = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111318"))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            visibility = View.GONE
        }
        val bmBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1B1E24"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)
            )
        }
        bmBar.addView(TextView(this).apply {
            text = "Избранное"
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(dp(12), 0, 0, 0)
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        })
        bmBar.addView(browserButton("+") { toggleSaveCurrent() })
        bmBar.addView(browserButton("✕", 48) { browserBookmarks.visibility = View.GONE })
        browserBookmarks.addView(bmBar)
        bookmarksList = ListView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        bookmarksList.setOnItemClickListener { _, _, position, _ ->
            bookmarks.getOrNull(position)?.let { (_, url) ->
                browserBookmarks.visibility = View.GONE
                webView.visibility = View.VISIBLE
                webView.loadUrl(url)
            }
        }
        bookmarksList.setOnItemLongClickListener { _, _, position, _ ->
            if (position < bookmarks.size) {
                bookmarks.removeAt(position)
                saveBookmarks()
                refreshBookmarks()
                updateStar()
                browserStatus.text = "Удалено из избранного"
                browserStatus.visibility = View.VISIBLE
            }
            true
        }
        browserBookmarks.addView(bookmarksList)
        browserPanel.addView(browserBookmarks)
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

        // мини-виджет "Play now": виден, когда плеер свёрнут/закрыт, тап возвращает плеер
        miniWidget = TextView(this).apply {
            text = "▶ Play now"
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = glassBackground(Color.parseColor("#CC1B1E24"), dp(18))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END,
            ).apply {
                rightMargin = dp(16)
                bottomMargin = dp(16)
            }
            setOnClickListener { restorePlayer() }
            visibility = View.GONE
        }
        root.addView(miniWidget)

        setContentView(root)

        loadBookmarks()
        loadCatalog()
    }

    private fun createWebView(): WebView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            isFocusable = false
            isFocusableInTouchMode = false
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.mediaPlaybackRequiresUserGesture = false
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.databaseEnabled = true
            addJavascriptInterface(NavBridge(), "EngineXNav")
            // встраиваемые плееры (VK/OK/RuTube/YouTube) требуют сторонних cookie и http-вставок
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            val wv = this
            android.webkit.CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(wv, true)
            }
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    if (url != null && url != loadRetryUrl) {
                        loadRetryUrl = url
                        loadRetryCount = 0
                    }
                    pageLoading = true
                    loadWatchdogFired = 0
                    handler.removeCallbacks(pageWatchdog)
                    handler.postDelayed(pageWatchdog, 30_000)
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {                    if (request?.isForMainFrame != true) return
                    val failed = request.url?.toString().orEmpty()
                    Log.w(TAG, "webview error: ${error?.errorCode} ${error?.description} $failed")
                    if (loadRetryCount < 2 && failed.isNotEmpty() && !failed.startsWith("about:")) {
                        loadRetryCount++
                        val target = failed
                        handler.postDelayed({
                            if (::webView.isInitialized && mode == Mode.BROWSER) webView.loadUrl(target)
                        }, 1500L * loadRetryCount)
                        return
                    }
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

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    pageLoading = false
                    loadWatchdogFired = 0
                    handler.removeCallbacks(pageWatchdog)
                    // WebView на виртуальном дисплее не перерисовывается после навигации
                    view?.invalidate()
                    view?.postInvalidateOnAnimation()
                    webViewRecoverCount = 0
                    updateStar()
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest,
                ): android.webkit.WebResourceResponse? {
                    val host = request.url?.host?.lowercase().orEmpty()
                    if (!request.isForMainFrame && isAdHost(host)) {
                        blockedRequests.incrementAndGet()
                        return android.webkit.WebResourceResponse(
                            "text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0)),
                        )
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: android.webkit.WebResourceResponse?,
                ) {
                    super.onReceivedHttpError(view, request, errorResponse)
                    val req = request ?: return
                    if (req.isForMainFrame && (errorResponse?.statusCode ?: 0) >= 500 && loadRetryCount < 2) {
                        loadRetryCount++
                        val target = req.url?.toString().orEmpty()
                        if (target.isNotEmpty()) {
                            handler.postDelayed({
                                if (::webView.isInitialized && mode == Mode.BROWSER) webView.loadUrl(target)
                            }, 1500L * loadRetryCount)
                        }
                    }
                }

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: android.webkit.RenderProcessGoneDetail?,
                ): Boolean {
                    Log.e(TAG, "webview renderer gone: crashed=" + detail?.didCrash())
                    handler.post { recoverWebView() }
                    return true
                }
            }
            // software-слой: стабильная отрисовка на виртуальном дисплее AA
            // (аппаратный слой подвешивал WebView при прокрутке страниц)
            setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            // без WebChromeClient видео на страницах не разворачивается на весь экран
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    super.onProgressChanged(view, newProgress)
                    // страница фактически загрузилась (SPA/long-polling могут задерживать
                    // onPageFinished): watchdog больше не нужен
                    if (newProgress >= 100) {
                        pageLoading = false
                        loadWatchdogFired = 0
                        handler.removeCallbacks(pageWatchdog)
                    }
                }
                override fun onShowCustomView(view: View, callback: CustomViewCallback?) {
                    if (browserFullscreen != null) {
                        callback?.onCustomViewHidden()
                        return
                    }
                    browserFullscreen = view
                    browserColumn.visibility = View.GONE
                    browserPanel.addView(
                        view,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        ),
                    )
                }

                override fun onHideCustomView() {
                    val v = browserFullscreen ?: return
                    browserPanel.removeView(v)
                    browserFullscreen = null
                    browserColumn.visibility = View.VISIBLE
                }
            }
            setBackgroundColor(Color.WHITE)
            // тап в поле ввода страницы: показать экранную клавиатуру (фокус
            // с searchBox уходит в WebView, и клавиатура раньше гасла)
            setOnTouchListener { _, ev ->
                if (ev.action == android.view.MotionEvent.ACTION_DOWN) {
                    pageEditableFocused { inPage -> if (inPage) keyboard.visibility = View.VISIBLE }
                }
                false
            }
        }

    /** Система убила рендерер WebView (OOM): иначе экран чёрный и не реагирует. */
    private fun recoverWebView() {
        if (!::webView.isInitialized) return
        webViewRecoverCount++
        // fullscreen-custom-view умер вместе с рендерером: убрать висяк
        browserFullscreen?.let { fs ->
            (fs.parent as? ViewGroup)?.removeView(fs)
            browserFullscreen = null
            browserColumn.visibility = View.VISIBLE
        }
        val url = try { webView.url } catch (e: Exception) { null }
        try {
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        } catch (e: Exception) {
            Log.e(TAG, "webview destroy failed: ${e.message}")
        }
        val fresh = createWebView()
        webView = fresh
        val idx = browserColumn.indexOfChild(keyboard).let { if (it >= 0) it else browserColumn.childCount }
        browserColumn.addView(fresh, idx)
        // тот же URL, который уже убил рендерер, повторно грузим не больше 2 раз
        if (!url.isNullOrEmpty() && webViewRecoverCount <= 2) fresh.loadUrl(url) else loadHome()
        browserStatus.text = "Страница перезапущена (не хватило памяти)"
        browserStatus.visibility = View.VISIBLE
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun loadCatalog() {
        val token = ++catalogLoadToken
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
                if (token != catalogLoadToken) return@post
                val list = mutableListOf<Group>()
                // Единая структура корня: Главная (история + продолжить книги) →
                // Радио (все источники плитками) → Медиатека → Избранное/Подписки →
                // YouTube/RuTube/SoundCloud (подборки плитками) → Аудиокниги →
                // Internet Archive (плитки жанров) → Браузер.
                list.add(Group("Главная", tiles = "home") { emptyList() })
                list.add(Group("Радио и ТВ", tiles = "radiotv") { emptyList() })
                list.add(Group("Медиатека", tiles = "library") { emptyList() })
                list.add(Group("Избранное") { Catalog.favoriteStations() })
                list.add(Group("Подписки") { Catalog.authorSubscriptionStations(storedAuthorSubs()) })
                list.add(Group("YouTube", tiles = "youtube") { emptyList() })
                list.add(Group("RuTube", rutube = true) { emptyList() })
                list.add(Group("SoundCloud", tiles = "soundcloud") { emptyList() })
                list.add(Group("Аудиокниги", books = true) { emptyList() })
                list.add(Group("Подкасты", tiles = "podcasts") { emptyList() })
                list.add(Group("Мои плейлисты", tiles = "app_playlists") { emptyList() })
                // Internet Archive теперь папкой внутри «Аудиокниги» (audiokniga_root)
                list.add(Group("Браузер", web = "home") { emptyList() })
                baseGroups = list
                groups = applySectionPrefs(list)
                Log.i(TAG, "groups: ${groups.map { it.title }}")
                showGroups()
                val sp = getSharedPreferences("enginex", MODE_PRIVATE)
                if (sp.getString("car_surface", "") == "video_player") {
                    val lastId = sp.getString("last_video_id", "") ?: ""
                    if (lastId.isNotEmpty() && mode == Mode.GROUPS) {
                        val recent = Catalog.recentStations()
                        val station = recent.firstOrNull { it.id == lastId }
                            ?: Catalog.stationById(lastId)
                            ?: Station(
                                lastId,
                                sp.getString("last_video_title", lastId) ?: lastId,
                                "", "", null,
                            )
                        items = if (recent.any { it.id == lastId }) recent else listOf(station)
                        index = items.indexOfFirst { it.id == lastId }.coerceAtLeast(0)
                        restorePaused = true
                        playAt(index)
                    }
                }
            }
        }.start()
    }

    /**
     * Настройки разделов AA (как выбор папок у Prism): порядок и скрытие.
     * Порядок — строка через запятую в prefs, скрытые — строковый набор.
     * Неизвестные разделы сохраняют исходное относительное положение в конце.
     */
    private fun sectionOrder(): MutableList<String> {
        val saved = getSharedPreferences("enginex", MODE_PRIVATE)
            .getString("aa_group_order", "") ?: ""
        val out = saved.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        for (g in baseGroups) if (g.title !in out) out.add(g.title)
        return out
    }

    private fun hiddenSections(): MutableSet<String> =
        (getSharedPreferences("enginex", MODE_PRIVATE)
            .getStringSet("aa_group_hidden", emptySet()) ?: emptySet()).toMutableSet()

    private fun applySectionPrefs(all: List<Group>): List<Group> {
        if (all.isEmpty()) return all
        val order = sectionOrder()
        val hidden = hiddenSections()
        if (order.isEmpty()) return all
        return all.filter { it.title !in hidden }
            .sortedBy { order.indexOf(it.title).takeIf { i -> i >= 0 } ?: Int.MAX_VALUE }
    }

    private fun saveSectionPrefs(order: List<String>, hidden: Set<String>) {
        getSharedPreferences("enginex", MODE_PRIVATE).edit()
            .putString("aa_group_order", order.joinToString(","))
            .putStringSet("aa_group_hidden", hidden)
            .apply()
        groups = applySectionPrefs(baseGroups)
    }

    private fun showSectionsEditor() {
        mode = Mode.SECT_EDIT
        listParent = Mode.SECT_EDIT
        val order = sectionOrder()
        val hidden = hiddenSections()
        val rows = order.map { t ->
            val pos = order.indexOf(t) + 1
            if (t in hidden) "$pos. $t · скрыт" else "$pos. $t"
        }
        showList("Разделы AA", rows)
    }

    private fun showSectionActions(title: String) {
        editSectionTitle = title
        mode = Mode.SECT_ACT
        listParent = Mode.SECT_ACT
        val hiddenNow = title in hiddenSections()
        showList(
            title,
            listOf("⬆ Выше", "⬇ Ниже", if (hiddenNow) "Показать" else "Скрыть", "Готово"),
        )
    }

    private fun applySectionAction(pos: Int) {
        val title = editSectionTitle
        val order = sectionOrder()
        val hidden = hiddenSections()
        val idx = order.indexOf(title)
        when (pos) {
            0 -> if (idx > 0) {
                val tmp = order[idx - 1]; order[idx - 1] = order[idx]; order[idx] = tmp
            }
            1 -> if (idx in 0 until order.size - 1) {
                val tmp = order[idx + 1]; order[idx + 1] = order[idx]; order[idx] = tmp
            }
            2 -> if (title in hidden) hidden.remove(title) else hidden.add(title)
            else -> {
                showSectionsEditor()
                return
            }
        }
        saveSectionPrefs(order, hidden)
        showSectionsEditor()
    }

    private fun showGroups() {
        mode = Mode.GROUPS
        listParent = Mode.GROUPS
        // Корень: прежняя навигация больше не нужна, иначе «назад» из свежего
        // раздела (напр. Подкасты от корня) уводит в устаревший список плиток.
        prevCollections = emptyList()
        prevTilesTitle = ""
        prevTilesWebRow = false
        prevList = emptyList()
        prevTitle = ""
        savedCollectionStack.clear()
        playerPanel.visibility = View.GONE
        miniWidget.visibility = View.GONE
        (activePlayer())?.pause()
        (activePlayer())?.clearVideoSurface()
        showList("Видео", groups.map { it.title } + "⚙ Разделы: порядок и видимость")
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
        val raw = when {
            st.id.startsWith("local:") -> Catalog.songFolder(st)
            st.id.startsWith("iptv:") -> st.subtitle
            else -> st.folder
        }
        val clean = raw.ifBlank { "Без папки" }
        return clean.substringAfter("/storage/emulated/0/", clean)
    }

    private fun showList(title: String, rows: List<String>) {
        headerView.text = title
        listView.adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, rows) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                v.setTextColor(Color.WHITE)
                v.textSize = 19f
                v.setPadding(dp(20), dp(16), dp(20), dp(16))
                return v
            }
        }
        listView.visibility = View.VISIBLE
        listView.requestFocus()
        floatBack.visibility = View.VISIBLE
        // виртуальный дисплей AA может не перерисоваться сам: форсим кадр,
        // иначе поверх списка остаётся последний кадр видео
        listView.rootView?.invalidate()
    }

    private fun showStationList(title: String, stations: List<Station>) {
        headerView.text = title
        val rows = Catalog.dedupStations(stations)
        listView.adapter = object : ArrayAdapter<Station>(this, 0, rows) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView as? FrameLayout ?: FrameLayout(this@EngineXVideoCarActivity).apply {
                    setPadding(dp(16), dp(8), dp(16), dp(8))
                    addView(
                        ImageView(this@EngineXVideoCarActivity).apply {
                            tag = "art"
                            layoutParams = FrameLayout.LayoutParams(dp(56), dp(56))
                            scaleType = ImageView.ScaleType.CENTER_CROP
                            clipToOutline = true
                            outlineProvider = object : android.view.ViewOutlineProvider() {
                                override fun getOutline(v: View, outline: android.graphics.Outline) {
                                    outline.setRoundRect(0, 0, v.width, v.height, dp(10).toFloat())
                                }
                            }
                            background = glassBackground(Color.parseColor("#2A3444"), dp(10))
                        }
                    )
                    addView(
                        TextView(this@EngineXVideoCarActivity).apply {
                            tag = "letter"
                            textSize = 22f
                            typeface = android.graphics.Typeface.DEFAULT_BOLD
                            setTextColor(Color.WHITE)
                            gravity = Gravity.CENTER
                            layoutParams = FrameLayout.LayoutParams(dp(56), dp(56))
                        }
                    )
                    addView(
                        LinearLayout(this@EngineXVideoCarActivity).apply {
                            tag = "texts"
                            orientation = LinearLayout.VERTICAL
                            gravity = Gravity.CENTER_VERTICAL
                            layoutParams = FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                dp(56),
                            ).apply { leftMargin = dp(68) }
                            addView(
                                TextView(this@EngineXVideoCarActivity).apply {
                                    tag = "title"
                                    setTextColor(Color.WHITE)
                                    textSize = 17f
                                    maxLines = 2
                                    ellipsize = android.text.TextUtils.TruncateAt.END
                                }
                            )
                            addView(
                                TextView(this@EngineXVideoCarActivity).apply {
                                    tag = "sub"
                                    setTextColor(Color.parseColor("#93A0B4"))
                                    textSize = 13f
                                    maxLines = 1
                                    ellipsize = android.text.TextUtils.TruncateAt.END
                                }
                            )
                        }
                    )
                }
                val st = getItem(position)!!
                val art = row.findViewWithTag<ImageView>("art")
                val letter = row.findViewWithTag<TextView>("letter")
                val url = Catalog.posterUrl(st)
                if (url.isNullOrBlank()) {
                    art.setImageDrawable(null)
                    letter.text = st.title.firstOrNull()?.uppercase() ?: "?"
                    letter.visibility = View.VISIBLE
                } else {
                    letter.visibility = View.GONE
                    art.load(url)
                }
                row.findViewWithTag<TextView>("title").text = st.title
                row.findViewWithTag<TextView>("sub").text = st.subtitle + Catalog.epgSuffix(st)
                row.setOnLongClickListener {
                    showRowMenu(st)
                    true
                }
                // DHU/виртуальный дисплей: клик ListView по кастомным строкам не доходит —
                // вешаем обработчик прямо на строку, дети делаем некликабельными
                art.isClickable = false
                letter.isClickable = false
                row.findViewWithTag<View>("texts").isClickable = false
                row.findViewWithTag<TextView>("title").isClickable = false
                row.findViewWithTag<TextView>("sub").isClickable = false
                row.isClickable = true
                row.setOnClickListener { onListClick(position) }
                return row
            }
        }
        listView.visibility = View.VISIBLE
        listView.requestFocus()
        floatBack.visibility = View.VISIBLE
        // виртуальный дисплей AA может не перерисоваться сам: форсим кадр,
        // иначе поверх списка остаётся последний кадр видео
        listView.rootView?.invalidate()
    }

    private fun onListClick(pos: Int) {
        when (mode) {
            Mode.GROUPS -> {
                if (pos == groups.size) {
                    showSectionsEditor()
                    return
                }
                val group = groups.getOrNull(pos) ?: return
                groupIndex = pos
                groupTitle = group.title
                if (group.web != null) {
                    openBrowser(group.web)
                    return
                }
                if (group.books) {
                    openTiles("audiokniga_root")
                    return
                }
                if (group.memory) {
                    showMemoryBooks()
                    return
                }
                if (group.tiles.isNotEmpty()) {
                    openTiles(group.tiles)
                    return
                }
                if (group.rutube) {
                    openRutube()
                    return
                }
                if (group.byFolder) {
                    showList(group.title, emptyList())
                    headerView.text = "${group.title} · загрузка…"
                    val token = ++groupLoadToken
                    Thread {
                        val loaded = try {
                            group.load()
                        } catch (e: Exception) {
                            Log.e(TAG, "group load failed: ${e.message}")
                            emptyList()
                        }
                        handler.post {
                            if (token != groupLoadToken) return@post
                            showFolders(group.title, loaded)
                        }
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
                // Запоминаем, откуда тапнули: «назад» вернёт скролл на эту строку,
                // а не наверх списка («🕘 История» на Главной / первое шоу).
                savedCollectionStack.add(tilesTitle to pos)
                val offset = if (tilesWebRow) 1 else 0
                if (tilesWebRow && pos == 0) {
                    openBrowser("https://rutube.ru/")
                    return
                }
                val c = collections.getOrNull(pos - offset) ?: return
                if (c.kind == "tab_podcasts") {
                    prevCollections = collections
                    prevTilesTitle = tilesTitle
                    prevTilesWebRow = tilesWebRow
                    openTiles("podcasts")
                    return
                }
                if (c.kind == "noop") return
                if (c.kind == "app_playlist") {
                    val pl = AppPlaylists.byId(applicationContext, c.key)
                    if (pl == null) {
                        flashStatus("Плейлист не найден")
                        return
                    }
                    if (pl.songs.isEmpty()) {
                        flashStatus("Плейлист пуст — нажмите ＋ на плеере или добавьте треки на телефоне")
                        return
                    }
                    items = pl.songs
                    groupTitle = pl.name
                    listParent = Mode.COLLECTIONS
                    mode = Mode.LIST
                    showStationList(pl.name, items)
                    return
                }
                if (c.kind == "tab_radio") {
                    prevCollections = collections
                    prevTilesTitle = tilesTitle
                    prevTilesWebRow = tilesWebRow
                    openTiles("radio")
                    return
                }
                if (c.kind == "tab_iptv") {
                    Catalog.restoreEpgCache()
                    Catalog.ensureEpgLoaded()
                    showFolders("IPTV", Catalog.iptvChannels.toList())
                    return
                }
                if (c.kind == "tab_akonline" || c.kind == "tab_ia") {
                    prevCollections = collections
                    prevTilesTitle = tilesTitle
                    prevTilesWebRow = tilesWebRow
                    openTiles(if (c.kind == "tab_akonline") "audiokniga" else "archive")
                    return
                }
                if (c.kind == "local_videos" || c.kind == "local_songs") {
                    // Медиатека: сначала папки, как в локальных разделах корня
                    val title = if (c.kind == "local_videos") "Видео" else "Аудио"
                    showList(title, emptyList())
                    headerView.text = "$title · загрузка…"
                    val token2 = ++groupLoadToken
                    Thread {
                        val loaded = try {
                            if (c.kind == "local_videos") Catalog.localVideos.toList()
                            else Catalog.loadLocalSongs()
                        } catch (e: Exception) {
                            Log.e(TAG, "local load failed: ${e.message}")
                            emptyList()
                        }
                        handler.post {
                            if (token2 != groupLoadToken) return@post
                            showFolders(title, loaded)
                        }
                    }.start()
                    return
                }
                if (c.kind == "tab_radiotv" || c.kind == "tab_library") {
                    prevCollections = collections
                    prevTilesTitle = tilesTitle
                    prevTilesWebRow = tilesWebRow
                    openTiles(if (c.kind == "tab_radiotv") "radiotv" else "library")
                    return
                }
                if (c.kind == "home_books") {
                    openBookGenres()
                    return
                }
                if (c.kind == "home_continue") {
                    val contId = c.key
                    val st = Catalog.recentStations().firstOrNull { it.id == contId }
                        ?: Catalog.stationById(contId)
                        ?: Station(contId, c.title.removePrefix("▶ Продолжить: "), "", "", null)
                    items = listOf(st)
                    index = 0
                    playAt(0)
                    return
                }
                showList(c.title, emptyList())
                headerView.text = "${c.title} · загрузка…"
                val token = ++groupLoadToken
                Thread {
                    val loaded = try {
                        when (c.kind) {
                            "home_wave" -> Catalog.waveQueueCached()
                            "home_history" -> homeStations()
                            "rutube_search" -> Catalog.searchRutube(c.key)
                            "radio_wave" -> Catalog.waveQueueCached()
                            "radio_ytm" -> Catalog.youtubeMusicTop()
                            "radio_live" -> Catalog.radioStationsNow()
                            "radio_soma" -> Catalog.somaFm
                            "yt_charts" -> Catalog.youtubeChartsTop()
                            "yt_search" -> Catalog.searchYouTube(c.key)
                            "sc_search" -> Catalog.searchSoundCloud(c.key)
                            "podcast_feed" -> {
                                val cb = Podcasts.cachedTop(applicationContext)
                                    .firstOrNull { it.id == c.key }
                                val show = cb ?: PodcastShow(
                                    c.key, c.title.removePrefix("🎙 "), c.subtitle, "", "",
                                )
                                Podcasts.episodes(applicationContext, show)
                            }
                            "ia_search" -> Catalog.archiveAudioSearch(c.key)
                            "ak_continue" -> Catalog.akInProgressStations()
                            "ia_continue" -> Catalog.memoryBookStations()
                            "ak" -> Audiokniga.listingStations(Audiokniga.BASE + c.key)
                            "local_songs" -> Catalog.loadLocalSongs()
                            "local_videos" -> Catalog.localVideos.toList()
                            else -> Catalog.rutubeCategorySongs(c.key)
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "collection load failed: ${e.message}")
                        emptyList()
                    }
                    handler.post {
                        if (token != groupLoadToken) return@post
                        items = loaded
                        groupTitle = c.title
                        listParent = Mode.COLLECTIONS
                        mode = Mode.LIST
                        Log.i(TAG, "collection ${c.title}: ${items.size} items")
                        if (loaded.isEmpty()) {
                            showList(
                                c.title,
                                if (c.kind == "podcast_feed") listOf(
                                    "Выпуски не загрузились",
                                    "Проверьте сеть и попробуйте снова",
                                ) else listOf(
                                    "Пусто", "Источник не отдал треки — попробуйте другую подборку",
                                ),
                            )
                        } else {
                            showStationList(c.title, items)
                        }
                    }
                }.start()
            }
            Mode.BOOKGENRES -> {
                if (pos == 0) {
                    openBrowser("books")
                } else {
                    searchBooks(if (pos == 1) "" else bookGenres[pos].lowercase())
                }
            }
            Mode.LIST -> {
                val st = items.getOrNull(pos)
                if (st != null && st.id == "nav:wave") {
                    val waveGroup = groups.firstOrNull { it.title == "Моя волна" }
                    if (waveGroup != null) {
                        groupIndex = groups.indexOf(waveGroup)
                        loadGroup(waveGroup)
                    }
                } else if (st != null && st.id.startsWith("book:")) {
                    loadChapters(st)
                } else if (st != null && st.id.startsWith("akbook:")) {
                    loadAkChapters(st)
                } else if (st != null && st.id.startsWith("bookmark:")) {
                    // Переход к закладке книги: назад в плеер текущего элемента и seek.
                    val pos = st.id.removePrefix("bookmark:").toLongOrNull() ?: 0L
                    items = prevList.ifEmpty { items }
                    groupTitle = prevTitle.ifEmpty { groupTitle }
                    prevList = emptyList()
                    mode = Mode.PLAYER
                    listView.visibility = View.GONE
                    browserPanel.visibility = View.GONE
                    playerPanel.visibility = View.VISIBLE
                    miniWidget.visibility = View.GONE
                    playerMinimized = false
                    syncPlayerUi(index)
                    seekToMs(pos)
                    showControls()
                } else {
                    // Ручной тап по элементу — явное открытие плеера, не мини-режим.
                    playerMinimized = false
                    playAt(pos)
                }
            }
            Mode.SECT_EDIT -> {
                val order = sectionOrder()
                val t = order.getOrNull(pos) ?: return
                showSectionActions(t)
            }
            Mode.SECT_ACT -> applySectionAction(pos)
            Mode.PLAYER, Mode.BROWSER -> Unit
        }
    }

    @Volatile private var bookSearchToken: Long = 0L

    private fun searchBooks(q: String) {
        val label = q.ifEmpty { "популярное" }
        if (q.isNotEmpty()) searchBox.setText(q)
        keyboard.visibility = View.GONE
        browserStatus.text = "Ищу книги: $label"
        browserStatus.visibility = View.VISIBLE
        val token = ++bookSearchToken
        Thread {
            val res = try {
                Catalog.archiveAudioSearch(q)
            } catch (e: Exception) {
                Log.e(TAG, "book search failed: ${e.message}")
                emptyList()
            }
            handler.post {
                if (token != bookSearchToken) return@post
                items = res
                groupTitle = "Книги: $label"
                listParent = Mode.BOOKGENRES
                mode = Mode.LIST
                browserPanel.visibility = View.GONE
                webView.visibility = View.VISIBLE
                browserStatus.text = if (res.isEmpty()) "Ничего не найдено: $label" else ""
                browserStatus.visibility = if (res.isEmpty()) View.VISIBLE else View.GONE
                showStationList(groupTitle, items)
            }
        }.start()
    }

    private fun openBookGenres() {
        mode = Mode.BOOKGENRES
        showList("Аудиокниги", bookGenres)
    }

    /** Главная: сверху «Моя волна» (nav:wave), ниже — последние 10 медиа и книги. */
    private fun homeStations(): List<Station> = listOf(
        Station("nav:wave", "🌊 Моя волна", "подборка по вкусу", "", null),
    ) + Catalog.homeStations()

    private fun showMemoryBooks() {
        items = BookMemory.list(this).map {
            Station(
                id = "book:" + it.identifier,
                title = it.title,
                subtitle = it.lastFileTitle +
                    if (it.positionMs > 0) " · ${it.positionMs / 60_000} мин" else "",
                streamUrl = "",
                artworkUrl = it.artwork,
            )
        }
        groupTitle = "Продолжить слушать"
        listParent = Mode.GROUPS
        mode = Mode.LIST
        showStationList(groupTitle, items)
    }

    @Volatile private var chapterLoadToken: Long = 0L

    /** Сохраняет позицию audiokniga-книги (akbook:) в общем ak_progress (синкается с телефоном). */
    private fun saveAkProgressCurrent() {
        val url = akBookUrl.ifEmpty { return }
        val st = items.getOrNull(index) ?: return
        val idx = akChapterIndex[st.id] ?: return
        val pos = positionMs()
        if (pos <= 0) return
        try {
            val p = getSharedPreferences("enginex", MODE_PRIVATE)
            val updated = Audiokniga.progressUpdated(
                Audiokniga.parseProgress(p.getString("ak_progress", null)),
                url, idx, pos.toInt(),
                ts = System.currentTimeMillis(),
                title = akBookTitle,
            )
            p.edit().putString("ak_progress", Audiokniga.progressToJson(updated)).apply()
        } catch (e: Exception) {
            Log.w(TAG, "ak progress save failed: ${e.message}")
        }
    }

    private fun loadAkChapters(book: Station) {
        val url = book.id.removePrefix("akbook:")
        akBookUrl = url
        akBookTitle = book.title
        prevList = items
        prevTitle = groupTitle
        headerView.text = "${book.title} · загрузка…"
        val token = ++chapterLoadToken
        Thread {
            val chapters = try {
                Audiokniga.bookChapterStations(url).second
            } catch (e: Exception) {
                Log.e(TAG, "ak chapters failed: ${e.message}")
                emptyList()
            }
            handler.post {
                if (token != chapterLoadToken) return@post
                akChapterIndex = chapters.mapIndexed { i, ch -> ch.id to i }.toMap()
                items = chapters
                groupTitle = book.title
                mode = Mode.LIST
                if (chapters.isEmpty()) {
                    showList(book.title, listOf("Главы не найдены", "Источник не отдал главы книги"))
                } else {
                    val saved = try {
                        Audiokniga.parseProgress(
                            getSharedPreferences("enginex", MODE_PRIVATE)
                                .getString("ak_progress", null),
                        )[url]
                    } catch (e: Exception) {
                        null
                    }
                    val startIdx = saved?.idx?.takeIf { it in chapters.indices } ?: 0
                    showStationList(book.title, chapters)
                    playAt(startIdx)
                    if (saved != null && saved.idx == startIdx && saved.ms > 5_000) {
                        handler.postDelayed({
                            if (mode == Mode.PLAYER) {
                                (activePlayer())?.seekTo(saved.ms.toLong())
                                Log.i(TAG, "ak resume ${book.title} at ${saved.ms / 1000}s")
                            }
                        }, 800)
                    }
                }
            }
        }.start()
    }

    private fun loadChapters(book: Station) {
        val identifier = book.id.removePrefix("book:")
        prevList = items
        prevTitle = groupTitle
        headerView.text = "${book.title} · загрузка…"
        val token = ++chapterLoadToken
        Thread {
            val chapters = try {
                Catalog.archiveChapters(identifier)
            } catch (e: Exception) {
                Log.e(TAG, "chapters failed: ${e.message}")
                emptyList()
            }
            val desc = try {
                Catalog.archiveDescription(identifier)
            } catch (e: Exception) {
                ""
            }
            handler.post {
                if (token != chapterLoadToken) return@post
                items = chapters
                groupTitle = book.title
                mode = Mode.LIST
                showStationList(book.title, chapters)
                if (desc.isNotEmpty()) headerView.text = "${book.title}\n$desc"
                // память книги: продолжаем с последней слушанной главы
                val mem = BookMemory.byIdentifier(this@EngineXVideoCarActivity, identifier)
                val resumeIdx = if (mem != null) chapters.indexOfFirst { it.id == mem.lastFileId } else -1
                if (resumeIdx >= 0) {
                    Log.i(TAG, "resume book at chapter $resumeIdx")
                    playAt(resumeIdx)
                }
            }
        }.start()
    }

    private var rowMenuPanel: FrameLayout? = null
    private var rowMenuTitle: TextView? = null
    private var rowMenuFav: TextView? = null
    private var rowMenuSub: TextView? = null
    private var rowMenuAdd: TextView? = null
    private var rowMenuBlock: TextView? = null
    private var rowMenuStation: Station? = null

    @Volatile private var groupLoadToken: Long = 0L
    @Volatile private var playToken: Long = 0L
    /** Элемент, для которого уже был повторный резолв после HTTP 403 (анти-цикл). */
    @Volatile private var httpRetryForId: String? = null
    /** Последняя сохранённая позиция видео (периодический сейв раз в ~15 с в updateProgress). */
    @Volatile private var lastPosSaveMs: Long = 0L
    /** Индексы items в текущей очереди плеера (для точного резолва переходов при дублях id). */
    @Volatile private var queueItemIndices: List<Int> = emptyList()
    /** Поколение фонового обогащения очереди: каждый новый старт инвалидирует предыдущий. */
    @Volatile private var enrichGeneration: Long = 0L
    /** Плеер свёрнут в мини-виджет: авто-переходы не должны насильно разворачивать панель. */
    @Volatile private var playerMinimized: Boolean = false
    @Volatile private var catalogLoadToken: Long = 0L
    @Volatile private var rutubeToken: Long = 0L

    private fun storedAuthorSubs(): List<AuthorSub> =
        AuthorSubscriptions.parse(
            getSharedPreferences("enginex", MODE_PRIVATE)
                .getString("author_subscriptions", null),
        )

    private fun saveAuthorSubs(subs: List<AuthorSub>) {
        getSharedPreferences("enginex", MODE_PRIVATE).edit()
            .putString("author_subscriptions", AuthorSubscriptions.toJson(subs))
            .putLong("author_subs_ts", System.currentTimeMillis())
            .apply()
    }

    private fun menuButton(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(14), dp(20), dp(14))
            background = glassBackground(Color.parseColor("#333A4A"), dp(28))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
            setOnClickListener { onClick() }
        }

    private fun ensureRowMenu() {
        if (rowMenuPanel != null) return
        val panel = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#B3000000"))
            visibility = View.GONE
            setOnClickListener { visibility = View.GONE }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(20))
            background = glassBackground(Color.parseColor("#20242E"), dp(20))
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER,
            ).apply { leftMargin = dp(40); rightMargin = dp(40) }
        }
        rowMenuTitle = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 18f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            card.addView(
                this,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        rowMenuFav = menuButton("") {
            val st = rowMenuStation
            if (st != null) {
                Catalog.toggleFavorite(st)
                updateFavButton()
                panel.visibility = View.GONE
                if (groupTitle == "Избранное") {
                    items = Catalog.favoriteStations()
                    showStationList(groupTitle, items)
                }
            }
        }
        card.addView(rowMenuFav)
        rowMenuSub = menuButton("") {
            val st = rowMenuStation
            val sub = st?.let { AuthorSubscriptions.subFromStation(it) }
            if (st != null && sub != null) {
                val (newSubs, _) = AuthorSubscriptions.toggle(storedAuthorSubs(), sub)
                saveAuthorSubs(newSubs)
                panel.visibility = View.GONE
                if (groupTitle == "Подписки") {
                    groups.getOrNull(groupIndex)?.let { loadGroup(it) }
                }
            }
        }
        card.addView(rowMenuSub)
        rowMenuAdd = menuButton("") {
            val st = rowMenuStation
            if (st != null) {
                val (name, added) = AppPlaylists.quickAdd(applicationContext, st)
                panel.visibility = View.GONE
                flashStatus(
                    if (added) "＋ В «$name»: ${st.title}"
                    else "Уже в «$name»: ${st.title}"
                )
            }
        }
        card.addView(rowMenuAdd)
        rowMenuBlock = menuButton("") {
            val st = rowMenuStation
            if (st != null) {
                val blocked = Catalog.toggleBlockedArtist(st)
                panel.visibility = View.GONE
                flashStatus(
                    if (blocked) "Автор «${Catalog.songArtist(st)}» заблокирован"
                    else "Автор «${Catalog.songArtist(st)}» разблокирован"
                )
            }
        }
        card.addView(rowMenuBlock)
        card.addView(
            TextView(this).apply {
                text = "Нажмите вне меню, чтобы закрыть"
                setTextColor(Color.parseColor("#93A0B4"))
                textSize = 12f
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(12) }
            },
        )
        panel.addView(card)
        rowMenuPanel = panel
        (listView.parent as? ViewGroup)?.addView(
            panel,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    private fun showRowMenu(st: Station) {
        if (st.id == "nav:wave") return
        ensureRowMenu()
        rowMenuStation = st
        rowMenuTitle?.text = st.title
        rowMenuFav?.text =
            if (Catalog.isFavorite(st.id)) "Убрать из избранного" else "В избранное"
        val sub = AuthorSubscriptions.subFromStation(st)
        if (sub == null) {
            rowMenuSub?.visibility = View.GONE
        } else {
            rowMenuSub?.visibility = View.VISIBLE
            val subscribed = storedAuthorSubs().any { AuthorSubscriptions.matches(it, sub) }
            rowMenuSub?.text =
                if (subscribed) "Отписаться от автора: ${sub.name}"
                else "Подписаться на автора: ${sub.name}"
        }
        if (Catalog.blockedArtistKey(st).isEmpty()) {
            rowMenuBlock?.visibility = View.GONE
        } else {
            rowMenuBlock?.visibility = View.VISIBLE
            rowMenuBlock?.text =
                if (Catalog.isBlockedArtist(st)) "Разблокировать автора: ${Catalog.songArtist(st)}"
                else "Не показывать автора: ${Catalog.songArtist(st)}"
        }
        if (st.id.startsWith("podcastshow:")) {
            rowMenuAdd?.visibility = View.GONE
        } else {
            rowMenuAdd?.visibility = View.VISIBLE
            rowMenuAdd?.text = "＋ Быстрое добавление: «${
                AppPlaylists.quickPlaylistName(applicationContext)
            }»"
        }
        rowMenuPanel?.visibility = View.VISIBLE
        rowMenuPanel?.bringToFront()
    }

    private fun loadGroup(group: Group) {
        showList(group.title, emptyList())
        headerView.text = "${group.title} · загрузка…"
        val token = ++groupLoadToken
        Thread {
            val loaded = try {
                group.load()
            } catch (e: Exception) {
                Log.e(TAG, "group load failed: ${e.message}")
                emptyList()
            }
            handler.post {
                if (token != groupLoadToken) return@post
                items = loaded
                mode = Mode.LIST
                Log.i(TAG, "group ${group.title}: ${items.size} items")
                when {
                    group.title == "Подписки" && loaded.isEmpty() -> showList(
                        "Подписки",
                        listOf(
                            "Подписки пусты",
                            "Долгий тап по треку → «Подписаться на автора»",
                        ),
                    )
                    else -> showStationList(group.title, items)
                }
            }
        }.start()
    }

    private var sbSegments: List<SponsorBlock.Seg> = emptyList()
    private var sbVideoId: String? = null
    private var sbSkipped: MutableSet<Double> = mutableSetOf()

    private fun sbEnabled(): Boolean =
        getSharedPreferences("enginex", MODE_PRIVATE)
            .getBoolean("sponsorblock", true)

    private fun loadSbSegments(itemId: String) {
        val vid = SponsorBlock.youtubeVideoIdOf(itemId)
        sbVideoId = vid
        sbSegments = emptyList()
        sbSkipped = mutableSetOf()
        if (vid == null || !sbEnabled()) return
        Thread {
            val segs = SponsorBlock.fetchSegments(vid)
            handler.post {
                if (sbVideoId == vid) sbSegments = segs
            }
        }.start()
    }

    /** Видимость поверхности по типу элемента: аудио — прячем и отвязываем (иначе остаётся
     *  последний кадр предыдущего видео), видео-адаптивные — INVISIBLE до первого кадра (w>0 покажет). */
    /** Аудио-тип элемента: поверхность прячем и отвязываем (единый предикат для всех веток). */
    private fun isAudioOnlyId(id: String): Boolean =
        id.startsWith("bookfile:") || id.startsWith("local:") || id.startsWith("podcast:") ||
            id.startsWith("radio:") || id.startsWith("somafm:") || id.startsWith("soundcloud:")

    private fun applySurfaceForItem(st: Station) {
        if (isAudioOnlyId(st.id)) {
            surfaceView.visibility = View.GONE
            if (!usingVlc) (activePlayer())?.clearVideoSurface()
        } else {
            // DHU не перерисовывает INVISIBLE->VISIBLE: поверхность держим видимой,
            // стейл-кадр стираем чёрной заливкой холдера
            surfaceView.visibility = View.VISIBLE
            clearSurfaceFrame()
        }
    }

    /** Стереть последний кадр с поверхности (иначе DHU показывает чужое видео под аудио). */
    private fun clearSurfaceFrame() {
        val s = surface ?: return
        if (!s.isValid) return
        try {
            val canvas = surfaceView.holder.lockCanvas() ?: return
            try {
                canvas.drawColor(android.graphics.Color.BLACK)
            } finally {
                surfaceView.holder.unlockCanvasAndPost(canvas)
            }
        } catch (e: Exception) {
            Log.w(TAG, "clear surface frame failed: ${e.message}")
        }
    }

    private fun playAt(pos: Int) {
        if (items.isEmpty()) return
        handler.removeCallbacks(bufferWatchdog)
        if (!Pro.isPro(this)) {
            // Видео в Android Auto — платная функция Pro.
            showProPaywall()
            return
        }
        if (!Pro.videoWarningSeen(this)) {
            // Первое предупреждение: видео в машине — экспериментальная
            // функция только для стоянки/пассажира; повторный тап продолжает.
            Pro.markVideoWarningSeen(this)
            statusView.text = "Экспериментально: видео в машине — только на стоянке " +
                "и для пассажира. Не смотрите за рулём в движении. " +
                "Нажмите ещё раз, чтобы продолжить."
            // панель открываем сразу: иначе statusView в скрытой панели и тап выглядит мёртвым
            mode = Mode.PLAYER
            listView.visibility = View.GONE
            playerPanel.visibility = View.VISIBLE
            miniWidget.visibility = View.GONE
            floatBack.visibility = View.GONE
            showControls()
            return
        }
        saveAkProgressCurrent()
        val token = ++playToken
        val prevItemId = items.getOrNull(index)?.id
        index = pos.coerceIn(0, items.size - 1)
        val st = items[index]
        // Смена элемента — безусловный сброс per-item флагов повторов (иначе
        // iptvRetryDone/httpRetry жили до конца активности при httpRetryForId == null).
        if (prevItemId != st.id) {
            httpRetryForId = null
            iptvRetryDone = false
        }
        try {
            val spEdit = getSharedPreferences("enginex", MODE_PRIVATE)
            val ed = spEdit.edit()
                .putString("car_surface", "video_player")
                .putString("last_video_id", st.id)
                .putString("last_video_title", st.title)
            // Не затираем сохранённую позицию при повторном запуске того же элемента
            // (иначе resume всегда стартует с нуля). Для нового элемента позиция сбрасывается.
            if (spEdit.getString("last_video_id", "") != st.id) ed.putLong("last_video_pos", 0L)
            ed.apply()
        } catch (_: Exception) {}
        loadSbSegments(st.id)
        if (st.id.startsWith("bookfile:")) {
            val identifier = st.id.removePrefix("bookfile:").substringBefore('/')
            BookMemory.record(
                this, identifier, st.subtitle.ifEmpty { identifier }, "",
                st.artworkUrl, st.id, st.title,
            )
        }
        // полностью останавливаем предыдущий источник: иначе его звук/кадр
        // продолжает жить поверх нового ролика
        stopVlc()
        player?.stop()
        player?.clearMediaItems()
        // Общий плеер сессии: пауза на время резолва нового элемента (до 20 с),
        // иначе старый трек звучит под новым экраном. Очередь не трогаем.
        try { PlaybackService.playerRef?.pause() } catch (_: Exception) {}
        vlcFallbackUsed = false
        fallbackDone = false
        lastAspectW = 0
        lastAspectH = 0
        titleView.text = st.title
        subtitleView.text = st.subtitle + Catalog.epgSuffix(st)
        updateEqButton()
        updateFavButton()
        updateSubButton()
        applyArtworkBackdrop(null)
        handler.removeCallbacks(clearStatusRunnable)
        statusView.text = ""
        lastPosSaveMs = 0L
        mode = Mode.PLAYER
        listView.visibility = View.GONE
        // Свёрнутый мини-виджет не разворачиваем при авто-переходах (STATE_ENDED/повторы).
        playerPanel.visibility = if (playerMinimized) View.GONE else View.VISIBLE
        // аудио-типы сразу без поверхности: иначе на ней остаётся кадр прошлого видео
        applySurfaceForItem(st)
        miniWidget.visibility = if (playerMinimized) View.VISIBLE else View.GONE
        videoCover.visibility = View.VISIBLE
        floatBack.visibility = View.GONE
        showControls()
        artView.visibility = View.VISIBLE
        artView.load(Catalog.posterUrl(st) ?: android.R.drawable.ic_media_play)
        if (st.streamUrl.isEmpty()) {
            statusView.text = "Загрузка…"
            Log.i(TAG, "resolving: ${st.id} ${st.title}")
            Thread {
                // (url, отдельная аудио-дорожка для мерджа или null)
                val resolved: Pair<String?, String?> = try {
                    if (st.id.startsWith("yt:")) {
                        val vid = st.id.removePrefix("yt:")
                        // Раздельные дорожки: видео до 1080p + лучший аудио-поток (merge в плеере).
                        val tracksRef =
                            java.util.concurrent.atomic.AtomicReference<Triple<String?, String?, String?>?>()
                        val audioRef = java.util.concurrent.atomic.AtomicReference<String?>()
                        val done = java.util.concurrent.CountDownLatch(2)
                        Thread {
                            try { tracksRef.set(Catalog.resolveYouTubeVideoTracks(vid)) }
                            catch (_: Exception) {}
                            finally { done.countDown() }
                        }.start()
                        Thread {
                            try { audioRef.set(Catalog.resolveRemoteAudio(st.id)) }
                            catch (_: Exception) {}
                            finally { done.countDown() }
                        }.start()
                        // Даём видео приоритет: аудио стартует только если видео
                        // не пришло за 10с (позже watcher догонит видео и переключит).
                        val deadline = System.currentTimeMillis() + 20_000L
                        val videoGraceMs = 10_000L
                        val started = System.currentTimeMillis()
                        var chosenTracks: Triple<String?, String?, String?>? = null
                        var audioOnly = false
                        while (System.currentTimeMillis() < deadline) {
                            val t = tracksRef.get()
                            if (t?.first != null) { chosenTracks = t; break }
                            val a = audioRef.get()
                            if (a != null && System.currentTimeMillis() - started >= videoGraceMs) {
                                audioOnly = true
                                break
                            }
                            if (done.count == 0L) break
                            Thread.sleep(200)
                        }
                        val tracks = chosenTracks ?: tracksRef.get()
                        if (tracks?.first != null) {
                            tracks.first!! to tracks.second
                        } else if (audioOnly || audioRef.get() != null) {
                            val a = audioRef.get()
                            if (a != null && tracks?.first == null) {
                                // аудио ушло первым — догоняем видео, когда дозреет:
                                // иначе пользователь видит только постер вместо видео
                                Thread {
                                    done.await(25, java.util.concurrent.TimeUnit.SECONDS)
                                    val t = tracksRef.get()
                                    if (t?.first != null) {
                                        handler.post {
                                            if (token == playToken && items.getOrNull(index)?.id == st.id) {
                                                Log.i(TAG, "video arrived late, upgrading from audio: ${st.id}")
                                                start(st, t.first!!, loadPosterBytes(st), t.second)
                                            }
                                        }
                                    }
                                }.start()
                            }
                            a to null
                        } else {
                            null to null
                        }
                    } else {
                        Catalog.resolveRemoteAudio(st.id) to null
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "resolve failed: ${e.message}")
                    null to null
                }
                val url = resolved.first
                val audioUrl = resolved.second
                val art = if (url != null) loadPosterBytes(st) else null
                handler.post {
                    if (token != playToken) return@post
                    val stillCurrent = mode == Mode.PLAYER && index >= 0 && items.getOrNull(index)?.id == st.id
                    if (!stillCurrent) return@post
                    if (url != null) {
                        statusView.text = ""
                        start(st, url, art, audioUrl)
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
                    if (token != playToken) return@post
                    if (items.getOrNull(index)?.id == st.id && mode == Mode.PLAYER) {
                        start(st, st.streamUrl, art)
                    }
                }
            }.start()
        }
    }

    private fun start(st: Station, url: String, art: ByteArray? = null, audioUrl: String? = null) {
        Log.i(TAG, "playing: ${st.title}")
        currentUrl = url
        PlaybackService.requestAudioFocus(applicationContext)
        Catalog.recordRecent(st)
        // нет настоящей обложки — генерируем синтетическую, чтобы виджет AA не был пустым
        val effArt = art ?: Catalog.fallbackArtworkBytes(st)
        applyArtworkBackdrop(effArt)
        startExo(st, url, effArt, audioUrl)
        applyBookSpeed(st)
        if (restorePaused) {
            restorePaused = false
            (activePlayer())?.pause()
            val rp = getSharedPreferences("enginex", MODE_PRIVATE).getLong("last_video_pos", 0L)
            if (rp > 5_000) (activePlayer())?.seekTo(rp)
        }
    }

    private fun startExo(st: Station, url: String, art: ByteArray? = null, audioUrl: String? = null) {
        stopVlc()
        if (PlaybackService.playerRef == null) {
            // сессия умерла/не поднялась — перезапускаем; этот старт будет локальным плеером
            try { EngineXCarAppService.controller(applicationContext) } catch (_: Exception) {}
        }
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
            applyQualityToPlayer(shared, savedQualityHeight())
            applyResizeMode()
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
            // При merged-дорожках очередь не ставим: MediaItem не умеет merge,
            // очередь молча уронила бы аудио — идём в одиночный путь с merge.
            if (playable.size > 1 && pos >= 0 && audioUrl == null) {
                Log.i(TAG, "queue ${playable.size} items, start $pos")
                // Текущий элемент — со СВЕЖИМ url (не streamUrl из кэша каталога:
                // протухший подписанный URL иначе возвращал бы те же 403 на повторе)
                // и байтами обложки (art уже загружен в playAt).
                queueItemIndices = playable.map { it.first }
                val mediaItems = playable.mapIndexed { qp, pair ->
                    if (qp == pos) pair.second.copy(streamUrl = url).toMediaItem(art)
                    else pair.second.toMediaItem()
                }
                PlaybackService.directQueueGeneration++
                shared.setMediaItems(mediaItems, pos, savedPosFor(st))
                shared.prepare()
                shared.play()
                return
            }
        }
        surface?.let { p.setVideoSurface(it) }
        applyQualityToPlayer(p, savedQualityHeight())
        applyResizeMode()
        val mediaItem = MediaItem.Builder()
            .setMediaId(st.id)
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
        if (audioUrl != null) {
            // Раздельные дорожки YouTube: только-видео (до 1080p) + лучший аудио-поток.
            // DataSource тот же, что у плеера (OkHttp+DoH, UA Lavf) — иначе merge может не открыть.
            val httpFactory = OkHttpDataSource.Factory(
                okhttp3.OkHttpClient.Builder().dns(DohDns()).build()
            ).setUserAgent("Lavf62.7.100")
            val cacheFactory = androidx.media3.datasource.cache.CacheDataSource.Factory()
                .setCache(PlaybackService.mediaCache(applicationContext))
                .setUpstreamDataSourceFactory(httpFactory)
                .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            val factory = androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(
                DefaultDataSource.Factory(applicationContext, cacheFactory)
            )
            val merged = androidx.media3.exoplayer.source.MergingMediaSource(
                factory.createMediaSource(mediaItem),
                factory.createMediaSource(
                    androidx.media3.common.MediaItem.Builder()
                        .setMediaId(st.id).setUri(audioUrl).build()
                ),
            )
            p.setMediaSource(merged)
        } else {
            p.setMediaItem(mediaItem)
        }
        p.prepare()
        val savedPos = savedPosFor(st)
        if (savedPos > 5_000) {
            p.seekTo(savedPos)
            Log.i(TAG, "resume ${st.id} at ${savedPos / 1000}s")
        }
        p.play()
        // Семантика очереди: текущий список (подборка/поиск/сезон) — очередь виджета.
        // YouTube/RuTube/SoundCloud-элементы без streamUrl в playable-фильтр не попадали,
        // и next/prev по ним в машине не работали. Дорезовываем окно вокруг текущего
        // ([index-3, index+12]) в фоне и подменяем очередь с сохранением позиции.
        // Для merged-старта (audioUrl != null) не трогаем: очередь из MediaItem не умеет merge.
        if (audioUrl == null && shared != null && items.size > 1) {
            val sharedPlayer = shared
            val enrichToken = playToken
            val myGen = ++enrichGeneration
            val startIdx = index
            Thread {
                val from = maxOf(0, startIdx - 3)
                val to = minOf(items.size - 1, startIdx + 12)
                val built = mutableListOf<androidx.media3.common.MediaItem>()
                val builtIndices = mutableListOf<Int>()
                var posInQueue = -1
                for (i in from..to) {
                    val item = items.getOrNull(i) ?: continue
                    val u: String? = when {
                        i == startIdx -> url
                        item.streamUrl.isNotEmpty() -> item.streamUrl
                        item.id.startsWith("yt:") -> try {
                            Catalog.resolveYouTubeVideo(item.id.removePrefix("yt:"))
                        } catch (_: Exception) { null }
                        Catalog.isRemoteId(item.id) -> try {
                            Catalog.resolveRemoteAudio(item.id)
                        } catch (_: Exception) { null }
                        else -> null
                    }
                    if (!u.isNullOrEmpty()) {
                        if (i == startIdx) posInQueue = built.size
                        builtIndices += i
                        val copy = item.copy(streamUrl = u)
                        built += if (i == startIdx) copy.toMediaItem(art) else copy.toMediaItem()
                    }
                }
                if (built.size > 1 && posInQueue >= 0) {
                    handler.post {
                        if (enrichToken != playToken || myGen != enrichGeneration) return@post
                        if (mode != Mode.PLAYER || usingVlc) return@post
                        if (sharedPlayer !== PlaybackService.playerRef) return@post
                        if (items.getOrNull(index)?.id != st.id) return@post
                        val wasPlaying = sharedPlayer.isPlaying || sharedPlayer.playWhenReady
                        val posNow = sharedPlayer.currentPosition
                        val durNow = sharedPlayer.duration
                        // Трек почти кончился — подмена очереди поставит его в конец и скипнет.
                        if (durNow > 0 && durNow - posNow < 2_000L) return@post
                        queueItemIndices = builtIndices.toList()
                        PlaybackService.directQueueGeneration++
                        sharedPlayer.setMediaItems(built, posInQueue, posNow)
                        sharedPlayer.prepare()
                        // Не воскрешаем воспроизведение, если пользователь поставил паузу.
                        if (wasPlaying) sharedPlayer.play()
                        Log.i(TAG, "queue enriched: ${built.size} items around ${st.id}")
                    }
                }
            }.start()
        }
    }

    /** Сохранённая позиция книги/песни: те же prefs, что читает PlaybackService
     *  в onSetMediaItems — но видео ставит очередь напрямую в плеер, мимо колбэка сессии. */
    /** Сохраняет экран возврата для Android Auto: что играло и на какой позиции. */
    private fun saveVideoState(surface: String) {
        val st = items.getOrNull(index) ?: return
        try {
            val pos = positionMs()
            val dur = durationMs()
            // Правило истории: последние 5% = просмотрено, позиция сбрасывается;
            // короткое видео (<10 мин)resume не хранит — стартует сначала.
            val storablePos = when {
                dur > 0 && pos > dur * 95 / 100 -> 0L
                dur in 1..600_000L -> 0L
                else -> pos
            }
            getSharedPreferences("enginex", MODE_PRIVATE).edit()
                .putString("car_surface", surface)
                .putString("last_video_id", st.id)
                .putString("last_video_title", st.title)
                .putLong("last_video_pos", storablePos)
                .apply()
            lastPosSaveMs = pos
        } catch (_: Exception) {}
    }

    private fun savedPosFor(st: Station): Long {
        if (st.id.startsWith("bookfile:") || st.id.startsWith("local:")) {
            return try {
                getSharedPreferences("enginex_progress", MODE_PRIVATE).getLong("pos:${st.id}", 0L)
            } catch (e: Exception) {
                0L
            }
        }
        // Видео (YouTube/RuTube/локальные): позиция из last_video_*, если элемент тот же.
        val resumable = st.id.startsWith("yt:") || st.id.startsWith("rutube:") ||
            st.id.startsWith("localvideo:")
        if (!resumable) return 0L
        return try {
            val sp = getSharedPreferences("enginex", MODE_PRIVATE)
            if (sp.getString("last_video_id", "") == st.id) sp.getLong("last_video_pos", 0L) else 0L
        } catch (e: Exception) {
            0L
        }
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
        enrichGeneration++
        try {
            (activePlayer())?.pause()
            player?.clearVideoSurface()
            PlaybackService.playerRef?.clearVideoSurface()
            usingVlc = true
            surfaceView.visibility = View.VISIBLE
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
                        // карточку тоже прячем: иначе обложка остаётся поверх VLC-видео
                        handler.post {
                            videoCover.visibility = View.GONE
                            artView.visibility = View.GONE
                        }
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
                        } else {
                            // Нормальный конец через VLC — тот же автопереход, что у Exo.
                            handler.post {
                                if (usingVlc && mode == Mode.PLAYER) {
                                    if (SleepTimer.consumeEndOfTrack(this@EngineXVideoCarActivity)) {
                                        vlcPlayer?.pause()
                                        flashStatus("Таймер сна: пауза после трека")
                                        if (::sleepButton.isInitialized) {
                                            sleepButton.text = SleepTimer.buttonLabel(this@EngineXVideoCarActivity)
                                        }
                                    } else {
                                        step(1, fromEnded = true)
                                    }
                                }
                            }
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
        val cacheFactory = androidx.media3.datasource.cache.CacheDataSource.Factory()
            .setCache(PlaybackService.mediaCache(applicationContext))
            .setUpstreamDataSourceFactory(httpFactory)
            .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val dataFactory = DefaultDataSource.Factory(applicationContext, cacheFactory)
        val p = ExoPlayer.Builder(applicationContext)
            .setLoadControl(PlaybackTuning.newLoadControl(applicationContext))
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataFactory))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                // handleAudioFocus=false: отказ фокуса в DHU/AA не должен ставить паузу на старте
                false,
            )
            .build()
        p.addListener(videoListener)
        AudioFx.attach(p)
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
                        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                        c.connectTimeout = 5_000
                        c.readTimeout = 8_000
                        c.instanceFollowRedirects = true
                        c.inputStream
                    } else {
                        null
                    }
                    input?.use { bmp = android.graphics.BitmapFactory.decodeStream(it) }
                }
            }
            if (bmp == null && st.streamUrl.isNotEmpty() &&
                !st.streamUrl.contains(".m3u8") && !st.streamUrl.contains(".mpd")
            ) {
                // Для локальных файлов: берём кадр из самого файла
                val local = st.streamUrl.startsWith("content://") || st.streamUrl.startsWith("/")
                if (local) {
                    val retriever = android.media.MediaMetadataRetriever()
                    try {
                        when {
                            st.streamUrl.startsWith("content://") ->
                                retriever.setDataSource(this, android.net.Uri.parse(st.streamUrl))
                            else ->
                                retriever.setDataSource(this, android.net.Uri.fromFile(java.io.File(st.streamUrl)))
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
        // крошечный JPEG = битая/пустая картинка: не публикуем как обложку (виджет AA пустой)
        if (bytes.size < 2500) {
            Log.w(TAG, "poster too small (${bytes.size}b), skip: ${st.title}")
            return null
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
        // Fill: поверхность на всю панель (рендер растянется/обрежется под экран).
        val fill = getSharedPreferences("enginex", MODE_PRIVATE).getBoolean("aa_resize_fill", false)
        if (fill) { w = cw; h = ch }
        // повторный ресайз той же Surface пересоздаёт её и может заморозить кадр
        if (w == lastAspectW && h == lastAspectH) return
        lastAspectW = w
        lastAspectH = h
        Log.i(TAG, "aspect $videoWidth:$videoHeight -> ${w}x$h in ${cw}x$ch")
        surfaceView.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
        surfaceView.requestLayout()
    }

    /** Активный плеер: при игре через общую сессию PlaybackService - она, иначе локальный. */
    private fun activePlayer(): ExoPlayer? =
        if (usingShared) (PlaybackService.playerRef ?: player)
        else (player ?: PlaybackService.playerRef)

    private fun toggle() {
        if (usingVlc) {
            val mp = vlcPlayer ?: return
            if (mp.isPlaying) mp.pause() else {
                PlaybackService.requestAudioFocus(applicationContext)
                mp.play()
            }
            return
        }
        val p = activePlayer() ?: return
        if (p.isPlaying) p.pause() else {
            PlaybackService.requestAudioFocus(applicationContext)
            p.play()
        }
    }

    private fun closeVideo() {
        Log.i(TAG, "close video")
        saveVideoState("video_list")
        saveAkProgressCurrent()
        if (usingVlc) vlcPlayer?.pause() else (activePlayer())?.pause()
        if (!usingVlc) (activePlayer())?.clearVideoSurface()
        artView.visibility = View.GONE
        mode = Mode.LIST
        playerPanel.visibility = View.GONE
        miniWidget.visibility = View.VISIBLE
        showStationList(groupTitle, items)
        if (listParent == Mode.PLAYER) listParent = Mode.GROUPS
    }

    /** Заглушка вместо платного контента: экран в машине с подсказкой, как активировать ключ. */
    private fun showProPaywall() {
        (activePlayer())?.pause()
        (activePlayer())?.clearVideoSurface()
        vlcPlayer?.pause()
        mode = Mode.PLAYER
        listView.visibility = View.GONE
        browserPanel.visibility = View.GONE
        miniWidget.visibility = View.GONE
        floatBack.visibility = View.GONE
        playerPanel.visibility = View.VISIBLE
        artView.visibility = View.GONE
        videoCover.visibility = View.GONE
        titleView.text = "EngineX Pro"
        subtitleView.text = "Видео в Android Auto, IPTV и эквалайзер"
        statusView.text = "Функция EngineX Pro — ${Pro.PRICE_LABEL} навсегда.\n" +
            "Активируйте ключ на телефоне: Профиль → EngineX Pro,\n" +
            "затем откройте этот раздел заново."
        showControls()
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
        updateEqButton()
        updateFavButton()
        updateSubButton()
        handler.removeCallbacks(progressTick)
        handler.post(progressTick)
        // виртуальный дисплей DHU/AA не перерисовывается от одной смены видимости:
        // одноразовый invalidate (предыдущий бесконечный цикл убран в v143)
        playerPanel.rootView?.invalidate()
        playerPanel.postInvalidateOnAnimation()
    }

    private fun toggleControls() {
        if (controlsVisible) {
            handler.removeCallbacks(hideControls)
            hideControls.run()
        } else {
            showControls()
        }
    }

    /** Синхронизация UI плеера с элементом items[i] (переходы очереди, restore). */
    private fun syncPlayerUi(i: Int) {
        val item = items.getOrNull(i) ?: return
        if (mode == Mode.PLAYER) {
            titleView.text = item.title
            subtitleView.text = item.subtitle + Catalog.epgSuffix(item)
            updateFavButton()
            updateSubButton()
            videoCover.visibility = View.VISIBLE
            artView.visibility = View.VISIBLE
            artView.load(Catalog.posterUrl(item) ?: android.R.drawable.ic_media_play)
            applySurfaceForItem(item)
            applyArtworkBackdrop(null)
            if (::resolutionButton.isInitialized) resolutionButton.text = qualityBaseLabel
        }
    }

    /** Свернуть плеер в мини-виджет: воспроизведение не прерывается. */
    private fun minimizePlayer() {
        if (playerPanel.visibility != View.VISIBLE) return
        playerMinimized = true
        playerPanel.visibility = View.GONE
        floatBack.visibility = View.GONE
        miniWidget.visibility = View.VISIBLE
    }

    /** Вернуть плеер из мини-виджета. */
    private fun restorePlayer() {
        playerMinimized = false
        miniWidget.visibility = View.GONE
        mode = Mode.PLAYER
        listView.visibility = View.GONE
        browserPanel.visibility = View.GONE
        playerPanel.visibility = View.VISIBLE
        syncPlayerUi(index)
        showControls()
    }

    private fun positionMs(): Long =
        if (usingVlc) (vlcPlayer?.time ?: 0L)
        else ((activePlayer())?.currentPosition ?: 0L)

    private fun durationMs(): Long =
        if (usingVlc) (vlcPlayer?.length ?: 0L)
        else ((activePlayer())?.duration ?: 0L)

    private fun seekToMs(ms: Long) {
        if (usingVlc) {
            vlcPlayer?.time = ms
        } else {
            (activePlayer())?.seekTo(ms)
        }
    }

    private fun fmtTime(ms: Long): String {
        val s = (ms.coerceAtLeast(0L) / 1000L).toInt()
        val h = s / 3600
        return if (h > 0) "%d:%02d:%02d".format(h, (s % 3600) / 60, s % 60)
        else "%d:%02d".format(s / 60, s % 60)
    }

    private fun updateProgress() {
        if (mode != Mode.PLAYER || !::seekBar.isInitialized) return
        val sb = sbSegments
        if (sb.isNotEmpty() && sbEnabled()) {
            SponsorBlock.skipTarget(positionMs() / 1000.0, sb, sbSkipped)?.let { target ->
                sbSkipped.add(target)
                seekToMs((target * 1000).toLong() + 50)
                Log.i(TAG, "sponsorblock: skip to $target")
            }
        }
        val dur = durationMs()
        val pos = positionMs()
        if (::elapsedView.isInitialized) elapsedView.text = fmtTime(pos)
        if (::remainingView.isInitialized) {
            remainingView.text = if (dur > 0) "-" + fmtTime(dur - pos) else "-0:00"
        }
        if (dur > 0) {
            seekBar.visibility = View.VISIBLE
            seekBar.max = dur.toInt()
            seekBar.progress = pos.toInt()
        } else {
            // live-поток: длительности нет, полоса не имеет смысла
            seekBar.visibility = View.GONE
        }
        // Периодический сейв позиции (resume после обновления/падения), раз в ~15 с.
        if (pos > 0 && pos - lastPosSaveMs >= 15_000L) saveVideoState("video_player")
    }

    // Качество по типу сети (как дефолты Wi-Fi/mobile у конкурентов):
    // кнопка AUTO/1080/720/360 сохраняет дефолт для ТЕКУЩЕЙ сети; на кнопке рядом —
    // фактически декодированное разрешение текущего кадра.
    private val qualityResolutions = listOf(0, 1080, 720, 360)
    private var qualityBaseLabel: String = "AUTO"

    private fun isWifiNetwork(): Boolean = try {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true ||
            caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) == true
    } catch (_: Exception) {
        false
    }

    private fun qualityPrefKey(): String = if (isWifiNetwork()) "quality_wifi" else "quality_mobile"

    private fun savedQualityHeight(): Int =
        getSharedPreferences("enginex", MODE_PRIVATE).getInt(qualityPrefKey(), 0)

    private fun applyQualityToPlayer(p: androidx.media3.common.Player, h: Int) {
        resIndex = qualityResolutions.indexOf(h).coerceAtLeast(0)
        qualityBaseLabel = if (h == 0) "AUTO" else h.toString()
        if (::resolutionButton.isInitialized) resolutionButton.text = qualityBaseLabel
        p.trackSelectionParameters = p.trackSelectionParameters
            .buildUpon()
            .setMaxVideoSize(
                if (h == 0) Int.MAX_VALUE else h * 16 / 9,
                if (h == 0) Int.MAX_VALUE else h,
            )
            .build()
    }

    /** Fit (целиком, с полями) ↔ Fill (на весь экран, края обрезаны). Выбор запоминается. */
    private fun cycleResize() {
        val sp = getSharedPreferences("enginex", MODE_PRIVATE)
        val fill = !sp.getBoolean("aa_resize_fill", false)
        sp.edit().putBoolean("aa_resize_fill", fill).apply()
        resizeButton.text = if (fill) "Fill" else "Fit"
        applyResizeMode()
    }

    private fun applyResizeMode() {
        val fill = getSharedPreferences("enginex", MODE_PRIVATE).getBoolean("aa_resize_fill", false)
        if (::resizeButton.isInitialized) resizeButton.text = if (fill) "Fill" else "Fit"
        // Fill/Fit у нас — через размер поверхности (applyAspect): Fill = на всю панель.
        lastAspectW = 0
        lastAspectH = 0
        if (lastVideoW > 0 && lastVideoH > 0) applyAspect(lastVideoW, lastVideoH)
    }

    private fun cycleResolution() {
        resIndex = (resIndex + 1) % qualityResolutions.size
        val h = qualityResolutions[resIndex]
        // запоминаем выбор как дефолт для текущей сети (Wi-Fi/mobile раздельно)
        try {
            getSharedPreferences("enginex", MODE_PRIVATE).edit().putInt(qualityPrefKey(), h).apply()
        } catch (_: Exception) {}
        qualityBaseLabel = if (h == 0) "AUTO" else h.toString()
        if (::resolutionButton.isInitialized) resolutionButton.text = qualityBaseLabel
        val p = activePlayer() ?: return
        applyQualityToPlayer(p, h)
        Log.i(TAG, "max video height: $h (net=${qualityPrefKey()})")
    }

    private fun step(delta: Int, fromEnded: Boolean = false) {
        if (items.isEmpty()) return
        // Ручные next/prev — явное действие пользователя: разворачиваем плеер
        // и идём дальше даже в repeat-one (иначе кнопки «вперёд» мёртвые).
        if (!fromEnded) playerMinimized = false
        if (fromEnded && repeatMode == 1) {
            playAt(index)
            return
        }
        val next = if (shuffle && delta > 0) {
            // Случайно, но не текущий элемент (иначе «next» выглядит как повтор).
            if (items.size > 1) {
                var r = items.indices.random()
                while (r == index) r = items.indices.random()
                r
            } else {
                index
            }
        } else {
            index + delta
        }
        if (next !in items.indices) {
            val last = items.lastOrNull()
            if (delta > 0 && last != null && last.id.startsWith("yt:")) {
                extendRadioAndPlay()
                return
            }
            if (repeatMode == 2) {
                playAt(if (delta > 0) 0 else items.size - 1)
            }
        } else {
            playAt(next)
        }
    }

    /** Конец списка YouTube: добираем похожие и продолжаем, как live-станция. */
    @Volatile private var radioExtendToken: Long = 0L

    private fun extendRadioAndPlay() {
        if (radioLoading) return
        val seedItem = items.lastOrNull() ?: return
        if (!seedItem.id.startsWith("yt:")) return
        val seed = seedItem.id.removePrefix("yt:")
        radioLoading = true
        statusView.text = "Подгружаю похожие…"
        val token = ++radioExtendToken
        Thread {
            val more = try {
                Catalog.youtubeRadio(seed)
            } catch (e: Exception) {
                Log.e(TAG, "radio extend failed: ${e.message}")
                emptyList()
            }
            handler.post {
                if (token != radioExtendToken) return@post
                radioLoading = false
                statusView.text = ""
                val fresh = more.filter { m -> items.none { it.id == m.id } }
                if (fresh.isEmpty()) {
                    statusView.text = "Похожие не найдены"
                    return@post
                }
                val startIdx = items.size
                items = items + fresh
                Log.i(TAG, "radio extended: +${fresh.size} (total ${items.size})")
                if (mode != Mode.PLAYER) {
                    // пользователь уже вышел из плеера — насильно не возвращаем
                    Log.i(TAG, "radio extended while not in player, skip autoplay")
                    return@post
                }
                playAt(startIdx)
            }
        }.start()
    }

    /** Список текущей директории прямо из плеера: выбрать другой файл, не выходя из неё. */
    private fun openCurrentList() {
        if (items.isEmpty()) return
        listParent = Mode.PLAYER
        mode = Mode.LIST
        (activePlayer())?.clearVideoSurface()
        artView.visibility = View.GONE
        playerPanel.visibility = View.GONE
        miniWidget.visibility = View.VISIBLE
        showStationList(groupTitle, items)
    }

    private fun seekBy(deltaMs: Long) {
        if (usingVlc) {
            val mp = vlcPlayer ?: return
            mp.time = (mp.time + deltaMs).coerceAtLeast(0)
        } else {
            val p = activePlayer() ?: return
            p.seekTo((p.currentPosition + deltaMs).coerceAtLeast(0))
        }
    }

    /** Ключ книги для per-book настроек (скорость/закладки); null для не-книг. */
    private fun bookKeyOf(st: Station): String? = when {
        st.id.startsWith("bookfile:") ->
            "bookfile:" + st.id.removePrefix("bookfile:").substringBefore("/")
        st.id.startsWith("akbook:") ->
            "akbook:" + st.id.removePrefix("akbook:").substringBefore("#").substringBefore("?")
        else -> null
    }

    /** Применить запомненную скорость этой книги (если есть). */
    private fun applyBookSpeed(st: Station) {
        val bk = bookKeyOf(st) ?: return
        val saved = getSharedPreferences("enginex", MODE_PRIVATE).getFloat("speed_$bk", speeds[speedIdx])
        speedIdx = speeds.indexOf(saved).coerceAtLeast(0)
        val s = speeds[speedIdx]
        if (::speedButton.isInitialized) speedButton.text = if (s == 1f) "1x" else "${s}x"
        if (!usingVlc) (activePlayer())?.setPlaybackSpeed(s)
    }

    private fun cycleSpeed() {
        speedIdx = (speedIdx + 1) % speeds.size
        val s = speeds[speedIdx]
        speedButton.text = if (s == 1f) "1x" else "${s}x"
        if (usingVlc) {
            vlcPlayer?.rate = s
        } else {
            (activePlayer())?.setPlaybackSpeed(s)
        }
        // Per-book память скорости: выбранная на книге скорость — для этой книги.
        items.getOrNull(index)?.let { st ->
            bookKeyOf(st)?.let { bk ->
                getSharedPreferences("enginex", MODE_PRIVATE).edit().putFloat("speed_$bk", s).apply()
            }
        }
        Log.i(TAG, "speed: $s")
    }

    /** Закладки книги: (позиция мс, подпись). */
    private fun bookBookmarks(bookKey: String): MutableList<Pair<Long, String>> {
        val out = mutableListOf<Pair<Long, String>>()
        try {
            val raw = getSharedPreferences("enginex", MODE_PRIVATE)
                .getString("bookmarks_$bookKey", "") ?: ""
            val arr = org.json.JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(o.optLong("p") to o.optString("t"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "bookmarks load failed: ${e.message}")
        }
        return out
    }

    private fun saveBookBookmarks(bookKey: String, list: List<Pair<Long, String>>) {
        val arr = org.json.JSONArray()
        list.forEach { (p, t) -> arr.put(org.json.JSONObject().put("p", p).put("t", t)) }
        getSharedPreferences("enginex", MODE_PRIVATE).edit()
            .putString("bookmarks_$bookKey", arr.toString()).apply()
    }

    private fun toggleBookBookmark() {
        val st = items.getOrNull(index)
        val bk = st?.let { bookKeyOf(it) }
        if (st == null || bk == null) {
            flashStatus("Закладки — только для аудиокниг")
            showControls()
            return
        }
        val pos = positionMs()
        val list = bookBookmarks(bk)
        val near = list.indexOfFirst { kotlin.math.abs(it.first - pos) < 3_000L }
        if (near >= 0) {
            list.removeAt(near)
            flashStatus("Закладка убрана")
        } else {
            list.add(pos to st.title)
            list.sortBy { it.first }
            flashStatus("Закладка: ${fmtTime(pos)}")
        }
        saveBookBookmarks(bk, list)
        showControls()
    }

    private fun showBookBookmarks() {
        val st = items.getOrNull(index)
        val bk = st?.let { bookKeyOf(it) }
        if (st == null || bk == null) {
            flashStatus("Закладки — только для аудиокниг")
            showControls()
            return
        }
        val list = bookBookmarks(bk)
        if (list.isEmpty()) {
            flashStatus("У этой книги закладок нет")
            showControls()
            return
        }
        prevList = items
        prevTitle = groupTitle
        items = list.map { (p, t) ->
            Station("bookmark:$p", t, "Закладка · ${fmtTime(p)}", "", null)
        }
        groupTitle = "Закладки книги"
        mode = Mode.LIST
        listParent = Mode.LIST
        playerPanel.visibility = View.GONE
        miniWidget.visibility = View.VISIBLE
        showStationList(groupTitle, items)
    }

    /** Удержание next/prev в машине = перемотка (как в Prism): долгое нажатие
     *  циклически двигает позицию, обычный тап остаётся шагом по очереди. */
    private var holdSeekRunnable: Runnable? = null
    private var holdSeekDeltaMs: Long = 0L
    private var holdSeekStarted: Boolean = false

    private fun attachHoldSeek(view: android.view.View, deltaMs: Long) {
        view.setOnTouchListener { _, ev ->
            when (ev.action) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    holdSeekDeltaMs = deltaMs
                    holdSeekStarted = false
                    val r = object : Runnable {
                        override fun run() {
                            holdSeekStarted = true
                            seekToMs((positionMs() + holdSeekDeltaMs).coerceAtLeast(0L))
                            handler.postDelayed(this, 500)
                        }
                    }
                    holdSeekRunnable = r
                    handler.postDelayed(r, 450)
                    false
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    holdSeekRunnable?.let { handler.removeCallbacks(it) }
                    holdSeekRunnable = null
                    val consumed = holdSeekStarted
                    holdSeekStarted = false
                    // Перемотка реально началась — обычный клик (шаг очереди) не выполняем.
                    consumed && ev.action == android.view.MotionEvent.ACTION_UP
                }
                else -> false
            }
        }
    }

    private fun cycleSleep() {
        val m = SleepTimer.cycle(this)
        if (::sleepButton.isInitialized) sleepButton.text = SleepTimer.buttonLabel(this)
        flashStatus(SleepTimer.status(this))
        if (m == SleepTimer.Mode.OFF) statusView.text = ""
        Log.i(TAG, "sleep timer: ${m.name}")
    }

    /** Подпись кнопки EQ = текущий пресет (или просто «EQ», когда выключен). */
    private fun updateEqButton() {
        if (!::eqButton.isInitialized) return
        val p = AudioFx.preset
        eqButton.text = if (p == AudioFx.Preset.OFF) "EQ" else p.label
        eqButton.setTextColor(
            if (p == AudioFx.Preset.OFF) Color.WHITE else Color.parseColor("#4DD0E1"),
        )
    }

    private fun updateSubButton() {
        if (!::subButton.isInitialized) return
        val st = items.getOrNull(index)
        val sub = st?.let { AuthorSubscriptions.subFromStation(it) }
        val subscribed =
            sub != null && storedAuthorSubs().any { AuthorSubscriptions.matches(it, sub) }
        subButton.setTextColor(
            when {
                subscribed -> Color.parseColor("#4DD0E1")
                sub != null -> Color.WHITE
                else -> Color.parseColor("#93A0B4")
            },
        )
    }

    private fun updateFavButton() {
        if (!::favButton.isInitialized) return
        val st = items.getOrNull(index)
        val fav = st != null && Catalog.isFavorite(st.id)
        favButton.text = if (fav) "♥" else "♡"
        favButton.setTextColor(if (fav) Color.parseColor("#FF2D55") else Color.WHITE)
    }

    private fun updateModeButtons() {        val on = Color.parseColor("#4DD0E1")
        shuffleButton.setTextColor(if (shuffle) on else Color.WHITE)
        repeatButton.setTextColor(if (repeatMode > 0) on else Color.WHITE)
        repeatButton.text = when (repeatMode) {
            1 -> "R1"
            2 -> "R*"
            else -> "R"
        }
        // Единый источник правды — локальные флаги: shuffle пушим в плеер,
        // repeat плеера держим OFF (иначе STATE_ENDED/step() и плеер расходятся).
        try {
            activePlayer()?.shuffleModeEnabled = shuffle
            activePlayer()?.repeatMode = androidx.media3.common.Player.REPEAT_MODE_OFF
        } catch (_: Exception) {}
    }

    /** Фон плеера в стиле Apple Music: градиент от доминирующего цвета обложки. */
    private fun backdropDrawable(top: Int, bottom: Int): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(top, bottom),
        )

    private fun applyArtworkBackdrop(art: ByteArray?) {
        if (!::playerPanel.isInitialized) return
        var top = Color.parseColor("#1B1E24")
        val bottom = Color.parseColor("#0B0D10")
        // Образ (Looks): 0=Яркое (от обложки), 1=Тёмное (дефолт), 2=Минимал (нейтраль).
        val look = getSharedPreferences("enginex", MODE_PRIVATE).getInt("glass_look", 0)
        if (look == 2) top = Color.parseColor("#23262B")
        if (art != null && look == 0) {
            try {
                val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 16 }
                val bmp = android.graphics.BitmapFactory.decodeByteArray(art, 0, art.size, opts)
                if (bmp != null) {
                    var r = 0L; var g = 0L; var b = 0L; var n = 0L
                    val w = bmp.width; val h = bmp.height
                    var x = 0
                    while (x < w) {
                        var y = 0
                        while (y < h) {
                            val px = bmp.getPixel(x, y)
                            val pr = Color.red(px); val pg = Color.green(px); val pb = Color.blue(px)
                            val mx = maxOf(pr, pg, pb); val mn = minOf(pr, pg, pb)
                            if (mx - mn > 40 && mx in 24..220) { r += pr; g += pg; b += pb; n++ }
                            y += 2
                        }
                        x += 2
                    }
                    bmp.recycle()
                    if (n > 0) {
                        val scale = 0.5f
                        top = Color.rgb((r / n * scale).toInt(), (g / n * scale).toInt(), (b / n * scale).toInt())
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "backdrop color failed: ${e.message}")
            }
        }
        playerPanel.background = backdropDrawable(top, bottom)
        if (::videoCover.isInitialized) videoCover.background = backdropDrawable(top, bottom)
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
                enrichGeneration++
                saveAkProgressCurrent()
                saveVideoState("video_list")
                (activePlayer())?.pause()
                (activePlayer())?.clearVideoSurface()
                vlcPlayer?.pause()
                artView.visibility = View.GONE
                mode = Mode.LIST
                playerPanel.visibility = View.GONE
                miniWidget.visibility = View.VISIBLE
                showStationList(groupTitle, items)
                // цикл «плеер↔список»: список из openCurrentList вёл listParent=PLAYER,
                // следующий back возвращал в плеер вечно — после выхода сбрасываем в GROUPS
                if (listParent == Mode.PLAYER) listParent = Mode.GROUPS
            }
            Mode.LIST -> if (prevList.isNotEmpty()) {
                items = prevList
                groupTitle = prevTitle
                prevList = emptyList()
                showStationList(groupTitle, items)
            } else when (listParent) {
                Mode.PLAYER -> {
                    mode = Mode.PLAYER
                    listView.visibility = View.GONE
                    playerPanel.visibility = View.VISIBLE
                    miniWidget.visibility = View.GONE
                    floatBack.visibility = View.GONE
                    playerMinimized = false
                    syncPlayerUi(index)
                }
                Mode.FOLDERS -> {
                    mode = Mode.FOLDERS
                    showList(groupTitle, folders.map { "${it.first} · ${it.second.size}" })
                }
                Mode.COLLECTIONS -> {
                    mode = Mode.COLLECTIONS
                    showCollections()
                }
                Mode.BOOKGENRES -> {
                    mode = Mode.BOOKGENRES
                    showList("Аудиокниги", bookGenres)
                }
                else -> showGroups()
            }
            Mode.SECT_ACT -> showSectionsEditor()
            Mode.SECT_EDIT -> {
                groups = applySectionPrefs(baseGroups)
                showGroups()
            }
            Mode.FOLDERS, Mode.BOOKGENRES -> showGroups()
            Mode.COLLECTIONS -> if (prevCollections.isNotEmpty()) {
                collections = prevCollections
                tilesTitle = prevTilesTitle
                tilesWebRow = prevTilesWebRow
                prevCollections = emptyList()
                mode = Mode.COLLECTIONS
                showCollections()
            } else {
                showGroups()
            }
            Mode.BROWSER -> if (webView.visibility != View.VISIBLE) {
                // ручной поиск книг: WebView скрыт, его история не видна — сразу выход,
                // иначе ⌫ бесконечно «назад» по невидимой истории (ловушка)
                leaveBrowser()
            } else if (webView.canGoBack()) webView.goBack() else leaveBrowser()
            Mode.GROUPS -> exitToMenu()
        }
    }

    private fun exitToMenu() {
        Log.i(TAG, "exit to AA menu")
        (activePlayer())?.pause()
        super.onBackPressed()
    }

    private var webStart = "https://duckduckgo.com/"
    private var lastQuery = ""

    private fun openBrowser(startUrl: String) {
        if (!Pro.isPro(this)) {
            showProPaywall()
            return
        }
        mode = Mode.BROWSER
        webStart = startUrl
        (activePlayer())?.pause()
        playerPanel.visibility = View.GONE
        miniWidget.visibility = View.GONE
        listView.visibility = View.GONE
        browserPanel.visibility = View.VISIBLE
        browserBookmarks.visibility = View.GONE
        searchBox.setText("")
        floatBack.visibility = View.GONE
        browserStatus.visibility = View.GONE
        if (startUrl == "home") {
            webView.visibility = View.VISIBLE
            loadHome()
        } else if (startUrl == "books") {
            // режим поиска аудиокниг: WebView не нужен, только строка и клавиатура
            webView.visibility = View.GONE
            keyboard.visibility = View.VISIBLE
            searchBox.requestFocus()
            browserStatus.text = "Поиск аудиокниг на archive.org"
            browserStatus.visibility = View.VISIBLE
        } else if (!webView.url.orEmpty().startsWith(startUrl.trimEnd('/'))) {
            webView.visibility = View.VISIBLE
            webView.loadUrl(startUrl)
        } else {
            webView.visibility = View.VISIBLE
        }
    }

    /** Домашняя: лёгкая DDG-страница; быстрые ссылки - нативные плитки над WebView. */
    /** Мост стартовой страницы (локальные плитки) с нативным браузером. */
    inner class NavBridge {
        @android.webkit.JavascriptInterface
        fun openWeb(url: String) {
            handler.post {
                webStart = url
                searchBox.setText("")
                browserBookmarks.visibility = View.GONE
                webView.visibility = View.VISIBLE
                webView.loadUrl(url)
            }
        }

        @android.webkit.JavascriptInterface
        fun searchNative(kind: String) {
            handler.post {
                webStart = if (kind == "youtube") "https://m.youtube.com/" else "https://rutube.ru/"
                searchBox.setText("")
                searchBox.requestFocus()
                keyboard.visibility = View.VISIBLE
                browserStatus.text =
                    if (kind == "youtube") "Поиск на YouTube: запрос и ➜" else "Поиск на RuTube: запрос и ➜"
                browserStatus.visibility = View.VISIBLE
            }
        }
    }

    private fun loadHome() {
        searchBox.setText("")
        if (::browserBookmarks.isInitialized) browserBookmarks.visibility = View.GONE
        webView.visibility = View.VISIBLE
        // локальная стартовая страница: поиск один — верхняя строка браузера
        webView.loadDataWithBaseURL(null, START_PAGE_HTML, "text/html", "utf-8", null)
    }

    // ---------------- избранное браузера ----------------

    private fun bookmarksPrefs() = getSharedPreferences("enginex", MODE_PRIVATE)

    private fun loadBookmarks() {
        bookmarks.clear()
        try {
            val raw = bookmarksPrefs().getString("browser_bookmarks", "") ?: ""
            if (raw.isNotEmpty()) {
                val arr = org.json.JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val u = o.optString("u")
                    if (u.isNotEmpty()) bookmarks.add(o.optString("t").ifEmpty { u } to u)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "bookmarks load failed: ${e.message}")
        }
    }

    private fun saveBookmarks() {
        try {
            val arr = org.json.JSONArray()
            bookmarks.forEach { (t, u) ->
                arr.put(org.json.JSONObject().put("t", t).put("u", u))
            }
            bookmarksPrefs().edit().putString("browser_bookmarks", arr.toString()).apply()
        } catch (e: Exception) {
            Log.e(TAG, "bookmarks save failed: ${e.message}")
        }
    }

    private fun refreshBookmarks() {
        if (!::bookmarksList.isInitialized) return
        bookmarksList.adapter = object : ArrayAdapter<String>(
            this,
            android.R.layout.simple_list_item_1,
            bookmarks.map { it.first },
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                v.setTextColor(Color.WHITE)
                v.textSize = 17f
                v.setPadding(dp(16), dp(14), dp(16), dp(14))
                return v
            }
        }
    }

    private fun updateStar() {
        if (!::saveButton.isInitialized) return
        val url = webView.url
        saveButton.text = if (url != null && bookmarks.any { it.second == url }) "★" else "☆"
    }

    /** Сохранить/убрать текущую страницу из избранного. */
    private fun toggleSaveCurrent() {
        val url = webView.url ?: return
        if (!url.startsWith("http")) return
        val existing = bookmarks.indexOfFirst { it.second == url }
        if (existing >= 0) {
            bookmarks.removeAt(existing)
            browserStatus.text = "Убрано из избранного"
        } else {
            val title = webView.title?.takeIf { it.isNotBlank() } ?: url
            bookmarks.add(0, title to url)
            browserStatus.text = "Сохранено: $title"
        }
        browserStatus.visibility = View.VISIBLE
        saveBookmarks()
        refreshBookmarks()
        updateStar()
    }

    private fun showBookmarks() {
        loadBookmarks()
        refreshBookmarks()
        updateStar()
        browserBookmarks.visibility = View.VISIBLE
    }

    private fun leaveBrowser() {
        Log.i(TAG, "leave browser")
        pageLoading = false
        handler.removeCallbacks(pageWatchdog)
        keyboard.visibility = View.GONE
        webView.stopLoading()
        browserPanel.visibility = View.GONE
        browserBookmarks.visibility = View.GONE
        showGroups()
    }

    private fun openTiles(kind: String) {
        mode = Mode.COLLECTIONS
        listParent = Mode.COLLECTIONS
        (activePlayer())?.pause()
        playerPanel.visibility = View.GONE
        miniWidget.visibility = View.GONE
        browserPanel.visibility = View.GONE
        tilesWebRow = false
        collections = when (kind) {
            "home" -> {
                tilesTitle = "Главная"
                val homeTiles = mutableListOf(
                    Catalog.OnlineCollection("home:wave", "home_wave", "▶ Моя волна", "подборка по вкусу", "#ff2d55", ""),
                    Catalog.OnlineCollection("home:history", "home_history", "🕘 История", "треки и радио из истории", "#0091ea", ""),
                    Catalog.OnlineCollection("home:radiotv", "tab_radiotv", "📻 Радио и ТВ", "радио и IPTV", "#ff5722", ""),
                    Catalog.OnlineCollection("home:library", "tab_library", "🎧 Медиатека", "аудио и видео с телефона", "#00bfa5", ""),
                    Catalog.OnlineCollection("home:books", "home_books", "📚 Аудиокниги", "книги и продолжить слушать", "#8d6e63", ""),
                )
                // Закреплённые плейлисты — сразу на Главной AA (pins как у SimpMusic).
                for (pl in AppPlaylists.pinned(applicationContext).asReversed()) {
                    homeTiles.add(
                        1,
                        Catalog.OnlineCollection(
                            "home:pl:${pl.id}", "app_playlist",
                            "📌 ${pl.name} · ${pl.songs.size}",
                            "плейлист · ${pl.songs.size} треков", "#00897b", pl.id,
                        ),
                    )
                }
                homeTiles.add(
                    Catalog.OnlineCollection(
                        "home:podcasts", "tab_podcasts", "🎙 Подкасты",
                        "топ России · Apple Podcasts", "#7c3aed", "",
                    ),
                )
                // Continue watching для видео: последний элемент с сохранённой позицией.
                try {
                    val sp = getSharedPreferences("enginex", MODE_PRIVATE)
                    val contId = sp.getString("last_video_id", "") ?: ""
                    val contPos = sp.getLong("last_video_pos", 0L)
                    val contTitle = sp.getString("last_video_title", "") ?: ""
                    val resumableId = contId.startsWith("yt:") || contId.startsWith("rutube:") ||
                        contId.startsWith("localvideo:") || contId.startsWith("bookfile:")
                    if (resumableId && contPos >= 15_000L) {
                        homeTiles.add(
                            1,
                            Catalog.OnlineCollection(
                                "home:continue", "home_continue",
                                "▶ Продолжить: ${contTitle.ifEmpty { contId }}",
                                "с места остановки", "#4dd0e1", contId,
                            ),
                        )
                    }
                } catch (_: Exception) {}
                homeTiles
            }
            "radiotv" -> {
                tilesTitle = "Радио и ТВ"
                listOf(
                    Catalog.OnlineCollection(
                        "tv:radio", "tab_radio", "📻 Радио",
                        "Моя волна, YouTube Music, Radio Live, SomaFM", "#ff2d55", "",
                    ),
                    Catalog.OnlineCollection(
                        "tv:iptv", "tab_iptv", "📺 IPTV",
                        "каналы по группам плейлистов", "#ff5722", "",
                    ),
                )
            }
            "radio" -> {
                tilesTitle = "Радио"
                listOf(

                    Catalog.OnlineCollection("radio:live", "radio_live", "Радио Live", "все станции", "#0091ea", ""),
                    Catalog.OnlineCollection("radio:soma2", "radio_soma", "SomaFM", "все каналы SomaFM", "#ff6d00", "soma"),
                )
            }
            "podcasts" -> {
                tilesTitle = "Подкасты · топ России"
                val shows = Podcasts.cachedTop(applicationContext)
                if (!Podcasts.isCacheFresh(applicationContext)) {
                    Thread {
                        val fresh = runCatching { Podcasts.topShows(applicationContext) }
                            .getOrDefault(emptyList())
                        handler.post {
                            if (mode == Mode.COLLECTIONS && tilesTitle == "Подкасты · топ России" &&
                                fresh.isNotEmpty()
                            ) {
                                collections = fresh.map { s ->
                                    Catalog.OnlineCollection(
                                        "pod:${s.id}", "podcast_feed", "🎙 ${s.title}",
                                        listOf(s.artist, s.genre)
                                            .filter { it.isNotBlank() }
                                            .distinct().joinToString(" · "),
                                        "#7c3aed", s.id,
                                    )
                                }
                                showCollections()
                            }
                        }
                    }.start()
                }
                shows.map { s ->
                    Catalog.OnlineCollection(
                        "pod:${s.id}", "podcast_feed", "🎙 ${s.title}",
                        listOf(s.artist, s.genre)
                            .filter { it.isNotBlank() }
                            .distinct().joinToString(" · "),
                        "#7c3aed", s.id,
                    )
                }
            }
            "app_playlists" -> {
                tilesTitle = "Мои плейлисты"
                val pls = AppPlaylists.all(applicationContext)
                if (pls.isEmpty()) {
                    listOf(
                        Catalog.OnlineCollection(
                            "apl:none", "noop", "Пока нет плейлистов",
                            "＋ на плеере или долгий тап по треку → в плейлист",
                            "#00897b", "",
                        ),
                    )
                } else {
                    pls.map { pl ->
                        Catalog.OnlineCollection(
                            "apl:${pl.id}", "app_playlist",
                            (if (pl.pinned) "📌 " else "🎵 ") + "${pl.name} · ${pl.songs.size}",
                            "плейлист · ${pl.songs.size} треков", "#00897b", pl.id,
                        )
                    }
                }
            }
            "library" -> {
                tilesTitle = "Медиатека"
                val out = mutableListOf<Catalog.OnlineCollection>()
                out.add(
                    Catalog.OnlineCollection(
                        "lib:songs", "local_songs", "Аудио",
                        "локальные песни", "#00bfa5", "",
                    ),
                )
                if (Catalog.localVideos.isNotEmpty()) {
                    out.add(
                        Catalog.OnlineCollection(
                            "lib:videos", "local_videos", "Видео",
                            "локальные видео", "#7c4dff", "",
                        ),
                    )
                }
                out
            }
            "youtube" -> {
                tilesTitle = "YouTube"
                listOf(
                    Catalog.OnlineCollection("yt:charts", "yt_charts", "Чарты", "сегодня в тренде", "#ff2d55", ""),
                    Catalog.OnlineCollection("yt:music", "yt_search", "Музыка", "клипы и треки", "#ff0000", "музыка клипы"),
                    Catalog.OnlineCollection("yt:cinema", "yt_search", "Кино", "трейлеры и фильмы", "#7c4dff", "кино трейлеры"),
                    Catalog.OnlineCollection("yt:games", "yt_search", "Игры", "игровые видео", "#00bfa5", "игры"),
                    Catalog.OnlineCollection("yt:sport", "yt_search", "Спорт", "спорт и обзоры", "#ff6d00", "спорт"),
                    Catalog.OnlineCollection("yt:news", "yt_search", "Новости", "новости дня", "#0091ea", "новости"),
                )
            }
            "soundcloud" -> {
                tilesTitle = "SoundCloud"
                listOf(
                    Catalog.OnlineCollection("sc:pop", "sc_search", "Популярное", "SoundCloud · популярное", "#ff5500", "popular"),
                    Catalog.OnlineCollection("sc:lofi", "sc_search", "Лоу-фай", "SoundCloud · lofi", "#ff5500", "lofi"),
                    Catalog.OnlineCollection("sc:house", "sc_search", "Хаус", "SoundCloud · house", "#ff5500", "house music"),
                    Catalog.OnlineCollection("sc:ambient", "sc_search", "Эмбиент", "SoundCloud · ambient", "#ff5500", "ambient"),
                    Catalog.OnlineCollection("sc:techno", "sc_search", "Техно", "SoundCloud · techno", "#ff5500", "techno"),
                    Catalog.OnlineCollection("sc:rock", "sc_search", "Рок", "SoundCloud · rock", "#ff5500", "rock"),
                )
            }
            "audiokniga_root" -> {
                tilesTitle = "Аудиокниги"
                listOf(
                    Catalog.OnlineCollection(
                        "ak:online", "tab_akonline", "📚 Audiokniga-online",
                        "разделы и подборки audiokniga-online.ru", "#f59e0b", "",
                    ),
                    Catalog.OnlineCollection(
                        "ak:ia", "tab_ia", "🌐 Internet Archive",
                        "аудиокниги archive.org по жанрам", "#8d6e63", "",
                    ),
                )
            }
            "audiokniga" -> {
                tilesTitle = "Аудиокниги"
                val secs = Audiokniga.sectionsAsCollections()
                val cont = Catalog.akInProgressStations()
                if (cont.isNotEmpty()) {
                    listOf(
                        Catalog.OnlineCollection(
                            "ak:continue", "ak_continue", "▶ Продолжить",
                            "непрослушанные книги", "#4dd0e1", "",
                        ),
                    ) + secs
                } else {
                    secs
                }
            }
            else -> {
                tilesTitle = "Internet Archive"
                val genres = bookGenres.drop(1).map { g ->
                    Catalog.OnlineCollection(
                        "ia:$g", "ia_search", g,
                        "Internet Archive · аудиокниги", "#8d6e63", g.lowercase(),
                    )
                }
                if (Catalog.memoryBookStations().isNotEmpty()) {
                    listOf(
                        Catalog.OnlineCollection(
                            "ia:continue", "ia_continue", "▶ Продолжить",
                            "книги из памяти", "#4dd0e1", "",
                        ),
                    ) + genres
                } else {
                    genres
                }
            }
        }
        showCollections()
    }

    private fun showCollections() {
        mode = Mode.COLLECTIONS
        val rows = (if (tilesWebRow) listOf("🔍 Поиск") else emptyList()) +
            collections.map { it.title }
        showList(tilesTitle, rows)
        val top = savedCollectionStack.lastOrNull()
        if (top != null && top.first == tilesTitle && top.second in rows.indices) {
            savedCollectionStack.removeAt(savedCollectionStack.lastIndex)
            val target = top.second
            listView.post {
                try {
                    listView.setSelection(target)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun openRutube() {
        val token = ++rutubeToken
        mode = Mode.COLLECTIONS
        listParent = Mode.COLLECTIONS
        (activePlayer())?.pause()
        playerPanel.visibility = View.GONE
        miniWidget.visibility = View.GONE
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
                if (token != rutubeToken) return@post
                collections = cats
                tilesTitle = "RuTube"
                tilesWebRow = true
                mode = Mode.COLLECTIONS
                Log.i(TAG, "rutube collections: ${cats.size}")
                showCollections()
            }
        }.start()
    }

    @Volatile private var searchToken: Long = 0L

    private fun search(text: String) {
        val q = text.trim()
        if (q.isEmpty()) return
        if (::browserBookmarks.isInitialized) browserBookmarks.visibility = View.GONE
        webView.visibility = View.VISIBLE
        if (webStart == "books") {
            searchBooks(q)
            return
        }
        val isRutube = webStart.contains("rutube")
        val isYoutube = webStart.contains("youtube")
        // Домашняя страница браузера: поиск везде (YouTube+RuTube+SoundCloud одним запросом);
        // запрос с точкой без пробелов считаем адресом сайта и не перехватываем.
        val isHome = webStart == "home"
        val homeUrlLike = isHome && q.contains(".") && !q.contains(" ")
        if (((isRutube || isYoutube) || (isHome && !homeUrlLike)) && !q.startsWith("http")) {
            // нативный поиск: WebView в projection-окне не рисует, а API работает
            searchBox.setText(q)
            browserStatus.text = "Поиск: $q"
            browserStatus.visibility = View.VISIBLE
            val token = ++searchToken
            Thread {
                val res = try {
                    when {
                        isHome && !isYoutube && !isRutube -> Catalog.searchEverywhere(q)
                        isYoutube -> Catalog.searchYouTube(q)
                        else -> Catalog.searchRutube(q)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "search failed: ${e.message}")
                    emptyList()
                }
                handler.post {
                    if (token != searchToken) return@post
                    items = res
                    groupTitle = when {
                        isHome && !isYoutube && !isRutube -> "Поиск везде: "
                        isYoutube -> "YouTube: "
                        else -> "RuTube: "
                    } + q
                    listParent = Mode.GROUPS
                    mode = Mode.LIST
                    browserPanel.visibility = View.GONE
                    keyboard.visibility = View.GONE
                    browserStatus.text = if (res.isEmpty()) "Ничего не найдено: $q" else ""
                    browserStatus.visibility = if (res.isEmpty()) View.VISIBLE else View.GONE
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
            // CarActivity — не Activity, системный диалог из машины не показать:
            // разрешение запрашивается в телефонном приложении (REQ_LOCAL)
            browserStatus.text = "Нет доступа к микрофону: разрешите его в приложении на телефоне"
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
        bottom.addView(key(".", 1.2f) { appendToSearch(".") })
        bottom.addView(key("␣", 3f) { appendToSearch(" ") })
        bottom.addView(key("/", 1.2f) { appendToSearch("/") })
        bottom.addView(key("⌫", 1.2f) { backspaceSearch() })
        bottom.addView(key("▾", 1.2f) { keyboard.visibility = View.GONE })
        bottom.addView(key("➜", 1.2f) { submit() })
        keyboard.addView(bottom)
    }

    private fun appendToSearch(s: String) {
        pageEditableFocused { inPage ->
            if (inPage) {
                insertIntoPage(s)
            } else {
                searchBox.setText(searchBox.text.toString() + s)
                searchBox.setSelection(searchBox.text.length)
            }
        }
    }

    /** В странице ли сейчас фокус в поле ввода (input/textarea/contenteditable). */
    private fun pageEditableFocused(cb: (Boolean) -> Unit) {
        // зависший JS страницы не должен хоронить клавиатуру: таймаут 800 мс → «не в поле»
        val answered = java.util.concurrent.atomic.AtomicBoolean(false)
        fun done(v: Boolean) {
            if (answered.compareAndSet(false, true)) cb(v)
        }
        handler.postDelayed({ done(false) }, 800)
        try {
            webView.evaluateJavascript(
                "(function(){var e=document.activeElement;if(!e)return false;" +
                    "var t=e.tagName;return (t=='INPUT'&&e.type!='hidden')||t=='TEXTAREA'||e.isContentEditable;})()",
            ) { v -> done(v == "true") }
        } catch (e: Exception) {
            done(false)
        }
    }

    /** ➜: если фокус на странице - шлём Enter в её поле/форму, иначе ищем по строке. */
    private fun submit() {
        val q = searchBox.text.toString().trim()
        pageEditableFocused { inPage ->
            if (inPage) {
                pageSubmit()
            } else if (q.isNotEmpty()) {
                search(q)
            }
        }
    }

    /**
     * Enter в поле на странице: шлём keydown/keypress/keyup, затем submit формы
     * или клик по кнопке поиска. Синтетического keydown мало для большинства сайтов.
     */
    private fun pageSubmit() {
        webView.evaluateJavascript(
            """
            (function(){
              var el=document.activeElement; if(!el) return 'no-el';
              function fire(t){
                var ev;
                try { ev=new KeyboardEvent(t,{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true,cancelable:true}); }
                catch(e){ ev=document.createEvent('Event'); ev.initEvent(t,true,true); ev.keyCode=13; ev.which=13; }
                return el.dispatchEvent(ev);
              }
              var ok=fire('keydown'); fire('keypress'); fire('keyup');
              if(!ok) return 'prevented';
              var f=el.form||(el.closest&&el.closest('form'));
              if(f){ if(f.requestSubmit) f.requestSubmit(); else f.submit(); return 'form'; }
              var scope=(el.closest&&el.closest('form,search,[role=search]'))||document;
              var btn=scope.querySelector('button[type=submit],input[type=submit],button[aria-label*=search i],button[aria-label*=поиск i],button[title*=search i]');
              if(btn){ btn.click(); return 'button'; }
              return 'fired';
            })()
            """.trimIndent(),
            null,
        )
    }

    /** Ввод в поле веб-страницы: системной IME на экране ГУ нет, пишем через JS. */
    private fun insertIntoPage(s: String) {        val js = if (s == "\b") {
            "(function(){var el=document.activeElement;if(!el)return;" +
                "if('value' in el){el.value=el.value.slice(0,-1);" +
                "el.dispatchEvent(new Event('input',{bubbles:true}));}" +
                "else{document.execCommand('delete');}})()"
        } else {
            val q = org.json.JSONObject.quote(s)
            "(function(t){var el=document.activeElement;if(!el)return;" +
                "if('value' in el){el.value+=t;" +
                "el.dispatchEvent(new Event('input',{bubbles:true}));}" +
                "else{document.execCommand('insertText',false,t);}})($q)"
        }
        webView.evaluateJavascript(js, null)
    }

    private fun backspaceSearch() {
        pageEditableFocused { inPage ->
            if (inPage) {
                insertIntoPage("\b")
            } else {
                val t = searchBox.text.toString()
                if (t.isNotEmpty()) {
                    searchBox.setText(t.dropLast(1))
                    searchBox.setSelection(searchBox.text.length)
                }
            }
        }
    }

    override fun onBackPressed() {
        if (mode == Mode.GROUPS) {
            super.onBackPressed()
        } else {
            goBack()
        }
    }

    /** Enter в браузере работает, даже если фокус ушёл с поля поиска (после смены вкладки). */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (mode == Mode.BROWSER &&
            (keyCode == android.view.KeyEvent.KEYCODE_ENTER ||
                keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER)
        ) {
            submit()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onResume() {
        super.onResume()
        // пара к onPause: без onResume WebView замерзает после сворачивания/возврата
        if (::webView.isInitialized) webView.onResume()
        handler.removeCallbacks(sleepTick)
        handler.post(sleepTick)
        if (::sleepButton.isInitialized) sleepButton.text = SleepTimer.buttonLabel(this)
        // возврат тапом по карточке/иконке виджета: свёрнутый плеер показываем сразу
        if (mode == Mode.PLAYER && ::playerPanel.isInitialized &&
            playerPanel.visibility != View.VISIBLE
        ) {
            restorePlayer()
        }
    }

    override fun onPause() {
        // музыка должна продолжать играть, когда приложение скрыто.
        // Но при играющем fullscreen-видео WebView НЕ паузим: onPause ставит
        // HTML5-видео на паузу (фильмы на Зоне «сразу паузились» при потере фокуса)
        if (::webView.isInitialized && browserFullscreen == null) webView.onPause()
        saveVideoState(if (mode == Mode.PLAYER) "video_player" else "video_list")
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
        handler.removeCallbacksAndMessages(null)
        if (::webView.isInitialized) {
            try {
                webView.destroy()
            } catch (e: Exception) {
                Log.e(TAG, "webview destroy failed: ${e.message}")
            }
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "EngineXVideo"

        /** Локальная стартовая страница браузера: плитки вместо чужой формы поиска. */
        private const val START_PAGE_HTML = """
<!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1">
<style>
html,body{margin:0;background:#111318;color:#fff;font-family:system-ui,sans-serif}
.wrap{padding:20px}
h1{font-size:22px;margin:4px 0 14px}
.grid{display:grid;grid-template-columns:1fr 1fr;gap:12px}
.tile{background:#1B1E24;border:1px solid #2A3444;border-radius:16px;padding:18px 14px;font-size:17px;font-weight:600}
.tile small{display:block;color:#93A0B4;font-weight:400;font-size:12px;margin-top:4px}
</style></head><body><div class="wrap">
<h1>Старт</h1><div class="grid">
<div class="tile" onclick="EngineXNav.openWeb('https://lite.duckduckgo.com/lite/')">DuckDuckGo<small>поиск в интернете</small></div>
<div class="tile" onclick="EngineXNav.searchNative('youtube')">YouTube<small>поиск видео</small></div>
<div class="tile" onclick="EngineXNav.searchNative('rutube')">RuTube<small>поиск видео</small></div>
<div class="tile" onclick="EngineXNav.openWeb('https://zonafilms.digital/')">Зона<small>фильмы и сериалы</small></div>
<div class="tile" onclick="EngineXNav.openWeb('https://a-knigi.com/')">a-knigi<small>аудиокниги</small></div>
<div class="tile" onclick="EngineXNav.openWeb('https://www.litres.ru/')">Litres<small>книги</small></div>
<div class="tile" onclick="EngineXNav.openWeb('https://open.spotify.com/')">Spotify<small>музыка</small></div>
</div></div></body></html>
"""
    }
}
