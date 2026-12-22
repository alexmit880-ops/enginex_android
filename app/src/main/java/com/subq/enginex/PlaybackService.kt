package com.subq.enginex

import android.content.Context
import android.content.Intent
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * MediaLibraryService для Android Auto и телефона.
 * Дерево: корень -> Радио Live / SomaFM / IPTV (по группам) / Избранное.
 * YouTube-пункты приходят без URI и резолвятся в onSetMediaItems (Invidious).
 * Видео-треки отключены: это аудио-приложение, в Android Auto видео при
 * движении всё равно заблокировано системой.
 */
class PlaybackService : MediaLibraryService() {

    private var session: MediaLibrarySession? = null
    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var lastSearchResults: List<MediaItem> = emptyList()

    companion object {
        /** Единая медиа-сессия приложения: видео играет через тот же плеер. */
        @Volatile var playerRef: ExoPlayer? = null
            private set

        /**
         * Поколение прямых очередей видео-сервиса: ставится при setMediaItems из UI.
         * onSetMediaItems сверяется с ним — устаревший асинхронный резолв не должен
         * затирать очередь, уже поставленную проекционным экраном.
         */
        @Volatile var directQueueGeneration: Long = 0L

        /** Перезапуск плеера после смены профиля буфера (регистрируется сервисом). */
        @Volatile private var bufferReloader: (() -> Unit)? = null

        fun reloadForBuffer() {
            bufferReloader?.invoke()
        }

        /**
         * Общий дисковый кэш медиа (200 МБ): буферизованные сегменты не качаются
         * заново при повторах/переходах очереди — переходы становятся бесшовными.
         * Один экземпляр на процесс (SimpleCache не допускает два на каталог).
         */
        @Volatile private var mediaCacheInstance: androidx.media3.datasource.cache.SimpleCache? = null

        fun mediaCache(context: Context): androidx.media3.datasource.cache.SimpleCache {
            mediaCacheInstance?.let { return it }
            synchronized(this) {
                mediaCacheInstance?.let { return it }
                val created = androidx.media3.datasource.cache.SimpleCache(
                    java.io.File(context.cacheDir, "media_cache"),
                    androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor(200L * 1024 * 1024),
                    androidx.media3.database.StandaloneDatabaseProvider(context),
                )
                mediaCacheInstance = created
                return created
            }
        }

        private const val PROGRESS_PREFS = "enginex_progress"

        /** Кому разрешено читать каталог через MediaBrowser: AA, Assistant, SystemUI, Bluetooth. */
        private val TRUSTED_BROWSERS = setOf(
            "com.google.android.projection.gearhead",
            "com.google.android.googlequicksearchbox",
            "com.android.systemui",
            "com.android.bluetooth",
        )

        /**
         * Ручной запрос аудиофокуса (результат игнорируем): с handleAudioFocus=false
         * плеер не встаёт на паузу при DENIED, но без держателя фокуса Gearhead/AA
         * не открывает аудиоканал в машине (тишина при играющем видео).
         */
        fun requestAudioFocus(context: Context) {
            try {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                val attrs = android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
                val req = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .build()
                am.requestAudioFocus(req)
            } catch (e: Exception) {
                android.util.Log.w("EngineXAudio", "focus request failed: ${e.message}")
            }
        }
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val progressSaver = object : Runnable {
        override fun run() {
            saveProgress()
            handler.postDelayed(this, 10_000)
        }
    }

    private fun savedPosition(mediaId: String): Long =
        getSharedPreferences(PROGRESS_PREFS, MODE_PRIVATE).getLong("pos:$mediaId", 0L)

    /**
     * Позиция: local/bookfile — всегда; остальные записи от 10 минут (паритет с
     * десктопом 1.2.61: длинные записи/подкасты продолжают с места остановки).
     * Сбрасываем в конце файла.
     */
    private fun saveProgress() {
        val p = playerRef ?: return
        val id = p.currentMediaItem?.mediaId ?: return
        val dur = p.duration
        val bookOrLocal = id.startsWith("local:") || id.startsWith("bookfile:")
        if (!bookOrLocal && dur < 600_000L) return
        val pos = p.currentPosition
        if (id.startsWith("bookfile:")) BookMemory.updatePosition(this, id, pos)
        val prefs = getSharedPreferences(PROGRESS_PREFS, MODE_PRIVATE)
        if (dur > 0 && pos >= dur - 5_000) {
            prefs.edit().remove("pos:$id").apply()
        } else if (pos > 5_000) {
            prefs.edit().putLong("pos:$id", pos).apply()
        }
    }

    private var exo: ExoPlayer? = null
    private var wasMediaMuted: Boolean? = null
    private var pausedByMute: Boolean = false

    private val playerListener = object : Player.Listener {
        private var consecutiveErrors = 0
        private var readySinceMs = 0L

        override fun onPlayerError(error: PlaybackException) {
            val p = exo ?: return
            val item = p.currentMediaItem
            android.util.Log.e(
                "EngineXPlay",
                "error id=${item?.mediaId} uri=${item?.localConfiguration?.uri} " +
                    "code=${error.errorCodeName} cause=${error.cause?.javaClass?.simpleName}:${error.cause?.message?.take(160)}",
            )
            // IPTV не скипаем как радио: HLS даёт транзиентные ошибки,
            // канал надо показать ошибкой, а не перескочить на следующий.
            // Видео-типы (yt/rutube/soundcloud/localvideo) принадлежат
            // videoListener проекционного сервиса (резолв/VLC-фолбэк там) —
            // авто-скип здесь воевал бы с ним за каждый элемент очереди.
            val errId = item?.mediaId.orEmpty()
            if (errId.startsWith("iptv:") || errId.startsWith("yt:") ||
                errId.startsWith("rutube:") || errId.startsWith("soundcloud:") ||
                errId.startsWith("localvideo:")
            ) {
                return
            }
            // Счётчик сбрасывается только после устойчивого READY (>3 с):
            // ready-then-error элементы иначе скипались бы бесконечно.
            if (readySinceMs > 0 && System.currentTimeMillis() - readySinceMs > 3_000L) {
                consecutiveErrors = 0
            }
            readySinceMs = 0L
            consecutiveErrors++
            if (consecutiveErrors <= 3 && p.hasNextMediaItem()) {
                p.seekToNextMediaItem()
                p.prepare()
                p.play()
            }
        }

        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            exo?.let { DubPref.applyToPlayer(it, this@PlaybackService) }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            readySinceMs = 0L
            val id = mediaItem?.mediaId
            if (!id.isNullOrEmpty() && !id.startsWith("cat:") && id != Catalog.ROOT_ID) {
                mediaItem?.let { Catalog.recordRecentItem(it) }
                session?.notifyChildrenChanged(Catalog.CAT_RECENT, 0, null)
            }
            // Таймер сна «конец трека»/по трекам: следующий трек не играет.
            // Ручной пропуск (не AUTO) треки не считает.
            val auto = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
            if (auto && (SleepTimer.consumeEndOfTrack(this@PlaybackService) ||
                SleepTimer.consumeTrackTransition(this@PlaybackService, auto = true))
            ) {
                exo?.let { if (it.playWhenReady || it.isPlaying) it.pause() }
                android.util.Log.i("EngineXPlay", "sleep timer: pause after track")
            }
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_READY && readySinceMs == 0L) {
                readySinceMs = System.currentTimeMillis()
            }
            if (state != Player.STATE_READY) readySinceMs = 0L
            if (state == Player.STATE_ENDED && SleepTimer.consumeEndOfTrack(this@PlaybackService)) {
                exo?.let { if (it.playWhenReady) it.pause() }
            }
        }
    }

    /** Таймер сна (дедлайн) и автопауза при выключенном медиа-потоке (mute). */
    private val timerTicker = object : Runnable {
        override fun run() {
            val svc = this@PlaybackService
            val p = playerRef
            if (SleepTimer.consumeIfExpired(svc)) {
                p?.let {
                    if (it.playWhenReady || it.isPlaying) {
                        it.pause()
                        android.util.Log.i("EngineXPlay", "sleep timer: pause")
                    }
                }
            }
            val muted = PlaybackTuning.isMediaMuted(svc)
            val was = wasMediaMuted
            wasMediaMuted = muted
            if (was != muted) {
                if (muted) {
                    if (PlaybackTuning.autoPauseOnMute(svc) && p != null && p.isPlaying) {
                        pausedByMute = true
                        p.pause()
                        android.util.Log.i("EngineXPlay", "mute on: paused")
                    } else {
                        pausedByMute = false
                    }
                } else if (pausedByMute) {
                    pausedByMute = false
                    val cur = playerRef
                    if (cur != null && cur.playbackState != Player.STATE_IDLE &&
                        cur.playbackState != Player.STATE_ENDED
                    ) {
                        requestAudioFocus(svc)
                        cur.play()
                        android.util.Log.i("EngineXPlay", "mute off: resumed")
                    }
                }
            }
            if (pausedByMute && p?.isPlaying == true) pausedByMute = false
            handler.postDelayed(this, 700)
        }
    }

    private fun buildPlayer(): ExoPlayer {
        // UA как у ffmpeg/mpv: часть стримов (SomaFM) режет запросы с чужими UA (403).
        // DNS через DoH: в этой сети системный DNS не резолвит youtube/googlevideo.
        val okClient = okhttp3.OkHttpClient.Builder().dns(DohDns()).build()
        val httpFactory = androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(okClient)
            .setUserAgent("Lavf62.7.100")
        val cacheFactory = androidx.media3.datasource.cache.CacheDataSource.Factory()
            .setCache(mediaCache(this))
            .setUpstreamDataSourceFactory(httpFactory)
            .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val dataFactory = androidx.media3.datasource.DefaultDataSource.Factory(this, cacheFactory)
        val player = ExoPlayer.Builder(this)
            .setLoadControl(PlaybackTuning.newLoadControl(this))
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(dataFactory))
            .setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder()
                    // USAGE_MEDIA обязателен: C.AUDIO_CONTENT_TYPE_MUSIC (=2) как usage —
                    // это USAGE_VOICE_COMMUNICATION, звук уходил в телефонный тракт
                    .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                    .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                false, // фокус в AA ведёт Gearhead; телефонный DENIED не должен паузить машину
            )
            .build()
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true)
            .setPreferredAudioLanguages("ru", "en")
            .setPreferredTextLanguages("ru", "en")
            .build()
        player.addListener(playerListener)
        return player
    }

    /** Применить новый профиль буфера: пересоздаём ExoPlayer с той же очередью и позицией. */
    private fun reloadForBufferProfile() {
        val old = exo ?: return
        val ses = session ?: return
        val items = (0 until old.mediaItemCount).map { old.getMediaItemAt(it) }
        val idx = old.currentMediaItemIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        val pos = old.currentPosition.coerceAtLeast(0L)
        val wasPlaying = old.isPlaying
        val pwr = old.playWhenReady
        saveProgress()
        val fresh = buildPlayer()
        exo = fresh
        if (items.isNotEmpty()) {
            fresh.setMediaItems(items, idx, pos)
            fresh.prepare()
        }
        fresh.playWhenReady = pwr
        ses.setPlayer(fresh)
        playerRef = fresh
        AudioFx.attach(fresh)
        old.removeListener(playerListener)
        old.release()
        if (wasPlaying) fresh.play()
        android.util.Log.i("EngineXPlay", "buffer profile: ${PlaybackTuning.profile(this).label}")
    }

    override fun onCreate() {
        super.onCreate()
        Catalog.init(this)
        Catalog.syncNow(this)
        val player = buildPlayer()
        exo = player
        val sessionIntent = android.app.PendingIntent.getActivity(
            this, 0,
            android.content.Intent(this, MainActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                android.app.PendingIntent.FLAG_IMMUTABLE,
        )
        session = MediaLibrarySession.Builder(this, player, LibraryCallback())
            .setSessionActivity(sessionIntent)
            .build()
        playerRef = player
        AudioFx.load(this)
        AudioFx.attach(player)
        Catalog.onFavoritesChanged = {
            session?.notifyChildrenChanged(Catalog.ROOT_ID, 0, null)
            session?.notifyChildrenChanged(Catalog.CAT_FAVS, 0, null)
        }
        Catalog.prewarmAutoBrowse()
        bufferReloader = { reloadForBufferProfile() }
        handler.postDelayed(progressSaver, 10_000)
        handler.postDelayed(timerTicker, 700)
    }

    private fun isTrustedBrowser(controllerInfo: MediaSession.ControllerInfo): Boolean {
        // Легаси-контроллер без RemoteUserInfo (uid неизвестен): пускаем только
        // известные AA/SystemUI/Bluetooth пакеты, а не любого вызывающего.
        if (controllerInfo.uid < 0) return controllerInfo.packageName in TRUSTED_BROWSERS
        if (controllerInfo.uid == android.os.Process.myUid()) return true
        if (controllerInfo.isTrusted) return true
        if (controllerInfo.packageName in TRUSTED_BROWSERS) return true
        // приложения, подписанные нашим ключом (например, тестовый APK)
        return try {
            packageManager.getPackagesForUid(controllerInfo.uid)?.any { pkg ->
                packageManager.checkSignatures(packageName, pkg) ==
                    android.content.pm.PackageManager.SIGNATURE_MATCH
            } == true
        } catch (e: Exception) {
            android.util.Log.w("EngineXBrowse", "signature check failed: ${e.message}")
            false
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        if (!isTrustedBrowser(controllerInfo)) {
            android.util.Log.w("EngineXBrowse", "session denied for ${controllerInfo.packageName}")
            return null
        }
        return session
    }

    override fun onDestroy() {
        AudioFx.releaseAll()
        Catalog.onFavoritesChanged = null
        handler.removeCallbacks(progressSaver)
        handler.removeCallbacks(timerTicker)
        bufferReloader = null
        wasMediaMuted = null
        pausedByMute = false
        saveProgress()
        if (playerRef === session?.player) playerRef = null
        session?.let {
            it.player.release()
            it.release()
        }
        session = null
        executor.shutdown()
        super.onDestroy()
    }

    inner class LibraryCallback : MediaLibrarySession.Callback {

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            if (!isTrustedBrowser(browser)) {
                Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            } else {
                Futures.immediateFuture(LibraryResult.ofItem(Catalog.rootItem(), params))
            }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val task = Callable {
                try {
                    // без синхронного ensureLoaded: голова не ждёт пробу станций,
                    // радио отдаётся из кеша/снапшота, догрузка идёт фоном (prewarm)
                    LibraryResult.ofItemList(
                        pageSlice(Catalog.childrenOf(parentId), page, pageSize),
                        params,
                    )
                } catch (e: Exception) {
                    // голова должна получить пустой список, а не ошибку/вечную загрузку
                    android.util.Log.w("EngineXBrowse", "children($parentId) failed: ${e.message}", e)
                    LibraryResult.ofItemList(ImmutableList.of(), params)
                }
            }
            return Futures.submit(task, executor)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val task = Callable {
                try {
                    if (mediaId.startsWith("radio:")) Catalog.ensureLoaded()
                    LibraryResult.ofItem(Catalog.itemById(mediaId) ?: Catalog.rootItem(), null)
                } catch (e: Exception) {
                    android.util.Log.w("EngineXBrowse", "item($mediaId) failed: ${e.message}", e)
                    LibraryResult.ofItem(Catalog.rootItem(), null)
                }
            }
            return Futures.submit(task, executor)
        }

        override fun onSetMediaItems(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            requestAudioFocus(this@PlaybackService)
            val genAtEntry = directQueueGeneration
            val startId = mediaItems.getOrNull(startIndex)?.mediaId
            // IPTV — только с лицензией EngineX Pro (в т.ч. при запуске из Android Auto).
            if (!Pro.isPro(this@PlaybackService)) {
                mediaItems.removeAll { it.mediaId.startsWith("iptv:") }
                if (mediaItems.isEmpty()) {
                    return Futures.immediateFuture(
                        MediaSession.MediaItemsWithStartPosition(mediaItems, 0, 0)
                    )
                }
            }
            // Индекс пересчитываем по id выбранного элемента (Pro-фильтр мог сдвинуть список).
            val fixedStartIndex = if (startId != null) {
                mediaItems.indexOfFirst { it.mediaId == startId }.coerceAtLeast(0)
            } else {
                startIndex.coerceIn(0, mediaItems.size - 1)
            }
            val hasRemote = mediaItems.any { Catalog.isRemoteId(it.mediaId) }
            if (!hasRemote) {
                // резюме аудиокниг: продолжаем с сохранённой позиции
                val id = mediaItems.getOrNull(fixedStartIndex)?.mediaId
                val saved = if (id != null) savedPosition(id) else 0L
                val pos = if (startPositionMs > 0) startPositionMs else saved
                if (saved > 5_000) {
                    android.util.Log.i("EngineXBook", "resume $id at ${saved / 1000}s")
                }
                return Futures.immediateFuture(
                    MediaSession.MediaItemsWithStartPosition(mediaItems, fixedStartIndex, pos)
                )
            }
            val pool = Executors.newFixedThreadPool(4)
            val resultFuture =
                com.google.common.util.concurrent.SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            executor.execute {
                try {
                    val futures = mediaItems.map { item ->
                        if (!Catalog.isRemoteId(item.mediaId)) {
                            Futures.immediateFuture(item)
                        } else {
                            pool.submit<MediaItem> {
                                val url = Catalog.resolveRemoteAudio(item.mediaId)
                                if (url != null) item.buildUpon().setUri(url).build() else item
                            }
                        }
                    }
                    val resolved = mediaItems.mapIndexed { idx, item ->
                        if (!Catalog.isRemoteId(item.mediaId)) {
                            item
                        } else {
                            try {
                                futures[idx].get(35, java.util.concurrent.TimeUnit.SECONDS)
                            } catch (e: Exception) {
                                item
                            }
                        }
                    }
                    if (genAtEntry != directQueueGeneration) {
                        // Видео-сервис уже поставил свою очередь напрямую — отменяем future
                        // (cancelled future -> Media3 1.11.1 RESULT_INFO_SKIPPED, плеер не трогается).
                        resultFuture.cancel(false)
                    } else {
                        // Длинные записи от 10 мин: продолжаем с сохранённой позиции (десктоп 1.2.61).
                        val resumePos = if (startPositionMs > 0) startPositionMs
                            else savedPosition(resolved.getOrNull(fixedStartIndex)?.mediaId.orEmpty())
                        resultFuture.set(
                            MediaSession.MediaItemsWithStartPosition(
                                resolved, fixedStartIndex, resumePos,
                            )
                        )
                    }
                } catch (e: Exception) {
                    if (genAtEntry != directQueueGeneration) {
                        resultFuture.cancel(false)
                    } else {
                        resultFuture.setException(e)
                    }
                } finally {
                    pool.shutdown()
                }
            }
            return resultFuture
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            val task = Callable {
                try {
                    Catalog.ensureLoaded()
                    val local = Catalog.search(query)
                    // живой поиск по YouTube: AA-шная лупа должна находить и ютуб,
                    // а не только уже закэшированные станции
                    val yt = try {
                        YoutubeResolver.search(query).take(10).map { it.toMediaItem() }
                    } catch (e: Exception) {
                        android.util.Log.w("EngineXBrowse", "youtube search failed: ${e.message}")
                        emptyList()
                    }
                    lastSearchResults = (local + yt).distinctBy { it.mediaId }
                } catch (e: Exception) {
                    android.util.Log.w("EngineXBrowse", "search($query) failed: ${e.message}", e)
                    lastSearchResults = emptyList()
                }
                LibraryResult.ofVoid()
            }
            return Futures.submit(task, executor)
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val task = Callable {
                LibraryResult.ofItemList(
                    pageSlice(lastSearchResults, page, pageSize),
                    params,
                )
            }
            return Futures.submit(task, executor)
        }

        private fun pageSlice(all: List<MediaItem>, page: Int, pageSize: Int): ImmutableList<MediaItem> {
            if (pageSize <= 0) return ImmutableList.copyOf(all)
            val from = page * pageSize
            if (from >= all.size) return ImmutableList.of()
            return ImmutableList.copyOf(all.subList(from, minOf(all.size, from + pageSize)))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_STICKY
    }
}
