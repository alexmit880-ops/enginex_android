package com.subq.enginex

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.Lifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.FutureCallback
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.TimeUnit

/**
 * Автомобильное приложение (Android Auto / AAOS): отдельный значок
 * в лаунчере авто, списки категорий и станций, воспроизведение
 * через общий PlaybackService (MediaController).
 */
class EngineXCarAppService : CarAppService() {

    override fun onCreate() {
        super.onCreate()
        Catalog.init(applicationContext)
        Catalog.syncNow(applicationContext)
        Catalog.prewarmAutoBrowse()
    }

    override fun createHostValidator(): HostValidator =
        if ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            // debug: удобно для DHU/эмулятора; в релизе строгий список хостов
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(R.array.hosts_allowlist)
                .build()
        }

    override fun onCreateSession(): Session = EngineXCarSession()

    companion object {
        @Volatile
        var mediaController: MediaController? = null
            private set

        @Volatile
        private var controllerFuture: ListenableFuture<MediaController>? = null

        fun controller(context: Context): ListenableFuture<MediaController> {
            controllerFuture?.let { return it }
            synchronized(this) {
                controllerFuture?.let { return it }
                val token = SessionToken(
                    context.applicationContext,
                    ComponentName(context.applicationContext, PlaybackService::class.java),
                )
                val future = MediaController.Builder(context.applicationContext, token).buildAsync()
                Futures.addCallback(
                    future,
                    object : FutureCallback<MediaController> {
                        override fun onSuccess(result: MediaController) {
                            mediaController = result
                        }

                        override fun onFailure(t: Throwable) {
                            Log.e("EngineXCar", "controller connect failed: ${t.message}")
                        }
                    },
                    MoreExecutors.directExecutor(),
                )
                controllerFuture = future
                return future
            }
        }

        fun playList(context: Context, items: List<Station>, index: Int) {
            Thread {
                try {
                    val c = controller(context).get(10, TimeUnit.SECONDS)
                    c.setMediaItems(
                        items.mapIndexed { i, item ->
                            if (i == index) item.toMediaItem(Catalog.fallbackArtworkBytes(item))
                            else item.toMediaItem()
                        },
                        index, 0,
                    )
                    c.prepare()
                    PlaybackService.requestAudioFocus(context)
                    c.play()
                } catch (e: Exception) {
                    Log.e("EngineXCar", "play failed: ${e.message}")
                }
            }.start()
        }

        fun toggle(context: Context) {
            Thread {
                try {
                    val c = controller(context).get(5, TimeUnit.SECONDS)
                    if (c.isPlaying) c.pause() else {
                        PlaybackService.requestAudioFocus(context)
                        c.play()
                    }
                } catch (e: Exception) {
                    Log.e("EngineXCar", "toggle failed: ${e.message}")
                }
            }.start()
        }

        fun seekNext(context: Context) {
            Thread {
                try {
                    controller(context).get(5, TimeUnit.SECONDS).seekToNextMediaItem()
                } catch (e: Exception) {
                    Log.e("EngineXCar", "next failed: ${e.message}")
                }
            }.start()
        }

        fun seekPrev(context: Context) {
            Thread {
                try {
                    controller(context).get(5, TimeUnit.SECONDS).seekToPreviousMediaItem()
                } catch (e: Exception) {
                    Log.e("EngineXCar", "prev failed: ${e.message}")
                }
            }.start()
        }
    }
}

class EngineXCarSession : Session() {
    override fun onCreateScreen(intent: Intent): Screen {
        // Тап по медиа-карточке/иконке в компактном режиме AA: сразу Now Playing,
        // если в общем плеере что-то загружено; иначе корень библиотеки.
        val item = EngineXCarAppService.mediaController?.currentMediaItem
            ?: PlaybackService.playerRef?.currentMediaItem
        val id = item?.mediaId
        if (item != null && !id.isNullOrEmpty() && !id.startsWith("cat:") && id != Catalog.ROOT_ID) {
            val md = item.mediaMetadata
            val st = Station(
                id = id,
                title = md.title?.toString()?.takeIf { it.isNotBlank() }
                    ?: md.displayTitle?.toString()?.takeIf { it.isNotBlank() } ?: id,
                subtitle = md.artist?.toString() ?: "",
                streamUrl = "",
                artworkUrl = md.artworkUri?.toString(),
            )
            return NowPlayingCarScreen(carContext, st)
        }
        return CategoryScreen(carContext)
    }
}

private fun categoryTitle(id: String): String = when (id) {
    Catalog.CAT_HOME -> "Главная"
    Catalog.CAT_WAVE -> "Моя волна"
    Catalog.CAT_YTM -> "YouTube Music"
    Catalog.CAT_CHART -> "Чарты"
    Catalog.CAT_RADIO -> "Радио Live"
    Catalog.CAT_SOMA -> "SomaFM"
    Catalog.CAT_IPTV -> "IPTV"
    Catalog.CAT_FAVS -> "Избранное"
    Catalog.CAT_SUBS -> "Подписки"
        Catalog.CAT_BOOKMEMORY -> "Продолжить слушать"
    Catalog.CAT_LOCAL_SONGS -> "Аудио"
    Catalog.CAT_LOCAL_VIDEOS -> "Видео"
    else -> when {
        id.startsWith(Catalog.CAT_BOOKGENRE_PREFIX) ->
            id.removePrefix(Catalog.CAT_BOOKGENRE_PREFIX).replaceFirstChar { it.uppercase() }
        else -> id.removePrefix(Catalog.IPTV_GROUP_PREFIX).ifEmpty { "Без жанра" }
    }
}

class CategoryScreen(carContext: CarContext) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        fun row(title: String, make: () -> Screen) {
            list.addItem(
                Row.Builder()
                    .setTitle(title)
                    .setOnClickListener { screenManager.push(make()) }
                    .build()
            )
        }
        // единая структура с видео-версией: Главная → Радио и ТВ → Медиатека →
        // Аудиокниги → Избранное → Подписки
        row("Главная") { FolderScreen(carContext, Catalog.CAT_HOME) }
        row("Радио и ТВ") { TilesCarScreen(carContext, "radiotv") }
        row("Медиатека") { TilesCarScreen(carContext, "library") }
        row("Аудиокниги") { BooksCarScreen(carContext) }
        if (Catalog.favorites().isNotEmpty()) {
            row("Избранное") { FolderScreen(carContext, Catalog.CAT_FAVS) }
        }
        if (Catalog.storedAuthorSubs().isNotEmpty()) {
            row("Подписки") { FolderScreen(carContext, Catalog.CAT_SUBS) }
        }
        return ListTemplate.Builder()
            .setTitle("EngineX Radio")
            .setSingleList(list.build())
            .build()
    }
}

class FolderScreen(carContext: CarContext, private val categoryId: String) : Screen(carContext) {

    private var stations: List<Station> = emptyList()
    private var groups: List<String> = emptyList()
    private var loaded = false
    private var started = false

    private fun stationsBlocking(): List<Station> = when (categoryId) {
        Catalog.CAT_WAVE -> Catalog.waveQueueCached()
        Catalog.CAT_YTM -> Catalog.youtubeMusicTop()
        Catalog.CAT_CHART -> Catalog.youtubeChartsTop()
        Catalog.CAT_RADIO -> Catalog.radioTop
        Catalog.CAT_HOME -> Catalog.homeStations()
        Catalog.CAT_BOOKMEMORY -> Catalog.memoryBookStations()
        Catalog.CAT_SUBS -> Catalog.authorSubscriptionStations(Catalog.storedAuthorSubs())
        Catalog.CAT_LOCAL_SONGS -> Catalog.loadLocalSongs()
        Catalog.CAT_LOCAL_VIDEOS -> Catalog.loadLocalVideos()
        else -> if (categoryId.startsWith(Catalog.CAT_BOOKGENRE_PREFIX)) {
            Catalog.archiveAudioSearch(categoryId.removePrefix(Catalog.CAT_BOOKGENRE_PREFIX))
        } else {
            stations
        }
    }

    private fun startLoad() {
        if (started) return
        started = true
        Thread {
            try {
                // 1) мгновенный рендер из кеша/снапшота — без ожидания сетевой пробы
                stations = when (categoryId) {
                    Catalog.CAT_WAVE -> Catalog.waveCachePeek()
                    Catalog.CAT_YTM -> Catalog.ytMusicCachePeek()
                    Catalog.CAT_CHART -> Catalog.chartCachePeek()
                    Catalog.CAT_RADIO -> Catalog.radioStationsNow()
                    Catalog.CAT_SOMA -> Catalog.somaFm
                    Catalog.CAT_FAVS -> Catalog.favoriteStations()
                    Catalog.CAT_HOME -> Catalog.homeStations()
                    Catalog.CAT_BOOKMEMORY -> Catalog.memoryBookStations()
                    Catalog.CAT_SUBS -> Catalog.authorSubscriptionStations(Catalog.storedAuthorSubs())
                    Catalog.CAT_LOCAL_SONGS -> Catalog.loadLocalSongs()
                    Catalog.CAT_LOCAL_VIDEOS -> Catalog.loadLocalVideos()
                    Catalog.CAT_IPTV -> emptyList()
                    else -> if (categoryId.startsWith(Catalog.IPTV_GROUP_PREFIX)) {
                        Catalog.iptvInGroup(categoryId.removePrefix(Catalog.IPTV_GROUP_PREFIX))
                    } else {
                        emptyList()
                    }
                }
                if (categoryId == Catalog.CAT_IPTV) {
                    groups = Catalog.iptvGroups()
                }
                loaded = true
                invalidate()
                // 2) фоновая догрузка свежих данных и перерисовка
                try {
                    Catalog.ensureLoaded()
                } catch (e: Exception) {
                    Log.e("EngineXCar", "ensureLoaded failed: ${e.message}")
                }
                val fresh = stationsBlocking()
                if (fresh.isNotEmpty()) stations = fresh
                invalidate()
            } catch (e: Exception) {
                Log.e("EngineXCar", "folder load failed: ${e.message}")
                loaded = true
                invalidate()
            }
        }.start()
    }

    override fun onGetTemplate(): Template {
        startLoad()
        if (!loaded) {
            return ListTemplate.Builder()
                .setTitle(categoryTitle(categoryId))
                .setHeaderAction(Action.BACK)
                .setLoading(true)
                .build()
        }
        val list = ItemList.Builder()
        if (categoryId == Catalog.CAT_IPTV) {
            for (g in groups) {
                val gid = Catalog.IPTV_GROUP_PREFIX + g
                list.addItem(
                    Row.Builder()
                        .setTitle(g.ifEmpty { "Без жанра" })
                        .setOnClickListener { screenManager.push(FolderScreen(carContext, gid)) }
                        .build()
                )
            }
        } else {
            if (categoryId == Catalog.CAT_HOME) {
                // «Моя волна» — первая строка Главной, ниже история (последние 10 медиа)
                list.addItem(
                    Row.Builder()
                        .setTitle("Моя волна")
                        .addText("подборка по вкусу")
                        .setOnClickListener {
                            screenManager.push(FolderScreen(carContext, Catalog.CAT_WAVE))
                        }
                        .build(),
                )
            }
            stations.forEachIndexed { index, st ->
                list.addItem(
                    Row.Builder()
                        .setTitle(st.title)
                        .addText(st.subtitle)
                        .setOnClickListener {
                            if (st.id.startsWith("book:")) {
                                screenManager.push(ChaptersCarScreen(carContext, st))
                            } else if (st.id.startsWith("akbook:")) {
                                screenManager.push(AkChaptersCarScreen(carContext, st))
                            } else {
                                EngineXCarAppService.playList(carContext, stations, index)
                                screenManager.push(NowPlayingCarScreen(carContext, st))
                            }
                        }
                        .build()
                )
            }
        }
        return ListTemplate.Builder()
            .setTitle(categoryTitle(categoryId))
            .setHeaderAction(Action.BACK)
            .setSingleList(list.build())
            .build()
    }
}

/** Плиточный промежуточный экран корня радио: «Радио и ТВ» / «Радио» / «Медиатека». */
class TilesCarScreen(carContext: CarContext, private val kind: String) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        fun row(title: String, subtitle: String = "", make: () -> Screen) {
            list.addItem(
                Row.Builder()
                    .setTitle(title)
                    .addText(subtitle)
                    .setOnClickListener { screenManager.push(make()) }
                    .build()
            )
        }
        val title = when (kind) {
            "radiotv" -> {
                row("📻 Радио", "Radio Live, SomaFM") {
                    TilesCarScreen(carContext, "radio")
                }
                row("📺 IPTV", "каналы по группам плейлистов") {
                    FolderScreen(carContext, Catalog.CAT_IPTV)
                }
                "Радио и ТВ"
            }
            "radio" -> {
                row("Радио Live") { FolderScreen(carContext, Catalog.CAT_RADIO) }
                row("SomaFM") { FolderScreen(carContext, Catalog.CAT_SOMA) }
                "Радио"
            }
            else -> {
                row("Аудио", "локальные песни") { FolderScreen(carContext, Catalog.CAT_LOCAL_SONGS) }
                if (Catalog.localVideos.isNotEmpty()) {
                    row("Видео", "локальные видео") { FolderScreen(carContext, Catalog.CAT_LOCAL_VIDEOS) }
                }
                "Медиатека"
            }
        }
        return ListTemplate.Builder()
            .setTitle(title)
            .setHeaderAction(Action.BACK)
            .setSingleList(list.build())
            .build()
    }
}

/** Аудиокниги: хаб из двух источников — audiokniga-online и Internet Archive. */
class BooksCarScreen(carContext: CarContext) : Screen(carContext) {
    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        list.addItem(
            Row.Builder()
                .setTitle("📚 Audiokniga-online")
                .addText("подборки и жанры audiokniga-online.ru")
                .setOnClickListener { screenManager.push(AkSectionsCarScreen(carContext)) }
                .build(),
        )
        list.addItem(
            Row.Builder()
                .setTitle("🌐 Internet Archive")
                .addText("аудиокниги archive.org по жанрам")
                .setOnClickListener { screenManager.push(GenresCarScreen(carContext)) }
                .build(),
        )
        return ListTemplate.Builder()
            .setTitle("Аудиокниги")
            .setHeaderAction(Action.BACK)
            .setSingleList(list.build())
            .build()
    }
}

/** Internet Archive: «Продолжить» (IA-книги из памяти) + жанры → книги → главы. */
class GenresCarScreen(carContext: CarContext) : Screen(carContext) {
    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        if (Catalog.memoryBookStations().isNotEmpty()) {
            list.addItem(
                Row.Builder()
                    .setTitle("▶ Продолжить слушать")
                    .setOnClickListener {
                        screenManager.push(FolderScreen(carContext, Catalog.CAT_BOOKMEMORY))
                    }
                    .build(),
            )
        }
        for (genre in listOf(
            "Популярное", "Детектив", "Фантастика", "Классика",
            "Детские", "Ужасы", "Приключения", "История",
        )) {
            list.addItem(
                Row.Builder()
                    .setTitle(genre)
                    .setOnClickListener {
                        screenManager.push(
                            FolderScreen(
                                carContext,
                                Catalog.CAT_BOOKGENRE_PREFIX + genre.lowercase(),
                            ),
                        )
                    }
                    .build(),
            )
        }
        return ListTemplate.Builder()
            .setTitle("Internet Archive")
            .setHeaderAction(Action.BACK)
            .setSingleList(list.build())
            .build()
    }
}

/** Аудиокниги audiokniga-online.ru: разделы/подборки → книги → главы (как на десктопе). */
class AkSectionsCarScreen(carContext: CarContext) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        Audiokniga.parseProgress(
            carContext.getSharedPreferences("enginex", android.content.Context.MODE_PRIVATE)
                .getString("ak_progress", null)
        ).entries.maxByOrNull { it.value.ts }?.let { (url, p) ->
            list.addItem(
                Row.Builder()
                    .setTitle("▶ Продолжить")
                    .addText("${p.title.ifBlank { "книга" }} · глава ${p.idx + 1}")
                    .setOnClickListener {
                        screenManager.push(
                            AkChaptersCarScreen(
                                carContext,
                                Station(
                                    id = "akbook:$url",
                                    title = p.title.ifBlank { "Аудиокнига" },
                                    subtitle = "", streamUrl = "", artworkUrl = null,
                                ),
                                autoPlayIdx = p.idx,
                            )
                        )
                    }
                    .build()
            )
        }
        for ((title, path) in Audiokniga.SECTIONS) {
            list.addItem(
                Row.Builder()
                    .setTitle(title)
                    .addText("Аудиокниги")
                    .setOnClickListener {
                        screenManager.push(AkCategoryCarScreen(carContext, title, path))
                    }
                    .build()
            )
        }
        return ListTemplate.Builder()
            .setTitle("Аудиокниги")
            .setHeaderAction(Action.BACK)
            .setSingleList(list.build())
            .build()
    }
}

class AkCategoryCarScreen(
    carContext: CarContext,
    private val sectionTitle: String,
    private val path: String,
) : Screen(carContext) {

    private var books: List<Station> = emptyList()
    private var loaded = false

    override fun onGetTemplate(): Template {
        if (!loaded && books.isEmpty()) {
            Thread {
                books = try {
                    Audiokniga.listingStations(Audiokniga.BASE + path)
                } catch (e: Exception) {
                    Log.e("EngineXCar", "ak listing failed: ${e.message}")
                    emptyList()
                }
                loaded = true
                invalidate()
            }.start()
        }
        if (!loaded) {
            return ListTemplate.Builder()
                .setTitle(sectionTitle)
                .setHeaderAction(Action.BACK)
                .setLoading(true)
                .build()
        }
        val list = ItemList.Builder()
        books.forEach { book ->
            list.addItem(
                Row.Builder()
                    .setTitle(book.title)
                    .addText(book.subtitle)
                    .setOnClickListener {
                        screenManager.push(AkChaptersCarScreen(carContext, book))
                    }
                    .build()
            )
        }
        return ListTemplate.Builder()
            .setTitle(sectionTitle)
            .setHeaderAction(Action.BACK)
            .setSingleList(list.build())
            .build()
    }
}

class AkChaptersCarScreen(
    carContext: CarContext,
    private val book: Station,
    private var autoPlayIdx: Int = -1,
) : Screen(carContext) {

    private var chapters: List<Station> = emptyList()
    private var loaded = false
    private var lastIdx = -1
    private val bookUrl: String = book.id.removePrefix("akbook:")

    private fun prefs() =
        carContext.getSharedPreferences("enginex", android.content.Context.MODE_PRIVATE)

    private fun saveProgress(idx: Int, positionMs: Long) {
        if (positionMs <= 0) return
        val p = prefs()
        val prog = Audiokniga.progressUpdated(
            Audiokniga.parseProgress(p.getString("ak_progress", "")),
            bookUrl, idx, positionMs.toInt(),
            ts = System.currentTimeMillis(), title = book.title,
        )
        p.edit().putString("ak_progress", Audiokniga.progressToJson(prog)).apply()
    }

    private fun resumeSeek(idx: Int) {
        val saved = Audiokniga.parseProgress(prefs().getString("ak_progress", ""))[bookUrl]
            ?: return
        if (saved.idx != idx || saved.ms <= 5000) return
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            EngineXCarAppService.mediaController?.seekTo(saved.ms.toLong())
        }, 800)
    }

    private fun playChapter(index: Int) {
        val ch = chapters.getOrNull(index) ?: return
        if (lastIdx >= 0 && lastIdx != index) {
            saveProgress(
                lastIdx,
                EngineXCarAppService.mediaController?.currentPosition ?: 0L,
            )
        }
        lastIdx = index
        EngineXCarAppService.playList(carContext, chapters, index)
        resumeSeek(index)
        screenManager.push(NowPlayingCarScreen(carContext, ch))
    }

    override fun onGetTemplate(): Template {
        if (!loaded && chapters.isEmpty()) {
            Thread {
                chapters = try {
                    Audiokniga.bookChapterStations(bookUrl).second
                } catch (e: Exception) {
                    Log.e("EngineXCar", "ak chapters failed: ${e.message}")
                    emptyList()
                }
                loaded = true
                invalidate()
                val auto = autoPlayIdx
                if (auto >= 0 && auto < chapters.size) {
                    autoPlayIdx = -1
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        playChapter(auto)
                    }, 300)
                }
            }.start()
        }
        if (!loaded) {
            return ListTemplate.Builder()
                .setTitle(book.title)
                .setHeaderAction(Action.BACK)
                .setLoading(true)
                .build()
        }
        val list = ItemList.Builder()
        chapters.forEachIndexed { index, ch ->
            list.addItem(
                Row.Builder()
                    .setTitle(ch.title)
                    .addText(ch.subtitle)
                    .setOnClickListener { playChapter(index) }
                    .build()
            )
        }
        return ListTemplate.Builder()
            .setTitle(book.title)
            .setHeaderAction(Action.BACK)
            .setSingleList(list.build())
            .build()
    }
}

/** Главы аудиокниги: загрузка в фоне, дальше общий Now Playing радио. */
class ChaptersCarScreen(carContext: CarContext, private val book: Station) : Screen(carContext) {

    private var chapters: List<Station> = emptyList()
    private var loaded = false

    override fun onGetTemplate(): Template {
        if (!loaded && chapters.isEmpty()) {
            Thread {
                chapters = try {
                    Catalog.archiveChapters(book.id.removePrefix("book:"))
                } catch (e: Exception) {
                    Log.e("EngineXCar", "chapters load failed: ${e.message}")
                    emptyList()
                }
                loaded = true
                invalidate()
            }.start()
        }
        if (!loaded) {
            return ListTemplate.Builder()
                .setTitle(book.title)
                .setHeaderAction(Action.BACK)
                .setLoading(true)
                .build()
        }
        val list = ItemList.Builder()
        chapters.forEachIndexed { index, ch ->
            list.addItem(
                Row.Builder()
                    .setTitle(ch.title)
                    .addText(ch.subtitle)
                    .setOnClickListener {
                        EngineXCarAppService.playList(carContext, chapters, index)
                        screenManager.push(NowPlayingCarScreen(carContext, ch))
                    }
                    .build()
            )
        }
        return ListTemplate.Builder()
            .setTitle(book.title)
            .setHeaderAction(Action.BACK)
            .setSingleList(list.build())
            .build()
    }
}

class NowPlayingCarScreen(carContext: CarContext, private val station: Station) : Screen(carContext) {

    private var controllerListener: Player.Listener? = null

    init {
        lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    val listener = object : Player.Listener {
                        override fun onIsPlayingChanged(isPlaying: Boolean) { invalidate() }
                        override fun onPlaybackStateChanged(state: Int) { invalidate() }
                        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { invalidate() }
                    }
                    controllerListener = listener
                    Thread {
                        try {
                            EngineXCarAppService.controller(carContext).get(5, TimeUnit.SECONDS)
                                .addListener(listener)
                        } catch (e: Exception) {
                            Log.e("EngineXCar", "np listener attach failed: ${e.message}")
                        }
                    }.start()
                }
                Lifecycle.Event.ON_STOP -> {
                    controllerListener?.let { EngineXCarAppService.mediaController?.removeListener(it) }
                    controllerListener = null
                }
                else -> Unit
            }
        })
    }

    override fun onGetTemplate(): Template {
        val controller = EngineXCarAppService.mediaController
        val playing = controller?.isPlaying == true
        val meta = controller?.currentMediaItem?.mediaMetadata
        val title = meta?.displayTitle?.toString()?.takeIf { it.isNotBlank() }
            ?: meta?.title?.toString()?.takeIf { it.isNotBlank() }
            ?: station.title
        val subtitle = meta?.artist?.toString()?.takeIf { it.isNotBlank() } ?: station.subtitle
        val strip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle("⏮")
                    .setOnClickListener {
                        EngineXCarAppService.seekPrev(carContext)
                        invalidate()
                    }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setTitle(if (playing) "❚❚" else "▶")
                    .setOnClickListener {
                        EngineXCarAppService.toggle(carContext)
                        invalidate()
                    }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setTitle("⏭")
                    .setOnClickListener {
                        EngineXCarAppService.seekNext(carContext)
                        invalidate()
                    }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setTitle(
                        if (AudioFx.preset == AudioFx.Preset.OFF) "EQ" else AudioFx.preset.label,
                    )
                    .setOnClickListener {
                        if (Pro.isPro(carContext)) {
                            AudioFx.setPreset(carContext, AudioFx.next())
                        }
                        invalidate()
                    }
                    .build()
            )
            .build()
        val pane = Pane.Builder()
            .addRow(
                Row.Builder()
                    .setTitle(title)
                    .addText(subtitle)
                    .build()
            )
            .build()
        return PaneTemplate.Builder(pane)
            .setTitle(title)
            .setHeaderAction(Action.BACK)
            .setActionStrip(strip)
            .build()
    }
}
