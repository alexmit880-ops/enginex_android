from pathlib import Path

# --- Catalog: мгновенный снапшот + peek-кеши wave/ytm/chart ---
p = Path("app/src/main/java/com/subq/enginex/Catalog.kt")
s = p.read_text(encoding="utf-8")
done, failed = [], []


def rep(label, old, new):
    global s
    n = s.count(old)
    if n != 1:
        failed.append(f"{label} ({n})")
        return
    s = s.replace(old, new)
    done.append(label)


rep(
    "radio_now",
    "    fun radioInGroup(group: String): List<Station> {",
    "    /** Станции для мгновенного browse: загруженные или bundled-снапшот (без сети). */\n"
    "    fun radioStationsNow(): List<Station> =\n"
    "        radioTop.ifEmpty { loadRadioSnapshot() }\n\n"
    "    fun radioInGroup(group: String): List<Station> {",
)
rep(
    "peek_caches",
    "    fun waveQueueCached(): List<Station> {",
    "    /** Только кеш, без сети (для мгновенного рендера автомобильных экранов). */\n"
    "    fun waveCachePeek(): List<Station> = waveCache\n\n"
    "    fun ytMusicCachePeek(): List<Station> = ytMusicCache\n\n"
    "    fun chartCachePeek(): List<Station> = chartCache\n\n"
    "    fun waveQueueCached(): List<Station> {",
)
rep(
    "children_radio_now",
    "        ) + radioGroupsAll.drop(1)\n"
    "            .filter { g -> radioTop.any { radioGroupOf(it) == g } }\n"
    "            .map { categoryItem(RADIO_GENRE_PREFIX + it, it) }\n"
    "        CAT_RADIO_ALL -> radioTop.map { it.toMediaItem() }\n"
    '        CAT_RADIO_RU -> radioTop.filter { "Russian Federation" in it.subtitle }\n'
    "            .map { it.toMediaItem() }\n",
    "        ) + radioGroupsAll.drop(1)\n"
    "            .filter { g -> radioStationsNow().any { radioGroupOf(it) == g } }\n"
    "            .map { categoryItem(RADIO_GENRE_PREFIX + it, it) }\n"
    "        CAT_RADIO_ALL -> radioStationsNow().map { it.toMediaItem() }\n"
    '        CAT_RADIO_RU -> radioStationsNow().filter { "Russian Federation" in it.subtitle }\n'
    "            .map { it.toMediaItem() }\n",
)
rep(
    "children_genre_now",
    "                radioTop.filter { radioGroupOf(it) == g }.map { it.toMediaItem() }\n",
    "                radioStationsNow().filter { radioGroupOf(it) == g }.map { it.toMediaItem() }\n",
)
p.write_text(s, encoding="utf-8")
print("catalog done:", done, "failed:", failed or "none")

# --- PlaybackService: без синхронной загрузки в browse ---
p2 = Path("app/src/main/java/com/subq/enginex/PlaybackService.kt")
s2 = p2.read_text(encoding="utf-8")
old2 = (
    "                try {\n"
    '                    if (parentId.startsWith("cat:radio")) Catalog.ensureLoaded()\n'
    "                    LibraryResult.ofItemList(\n"
)
new2 = (
    "                try {\n"
    "                    // без синхронного ensureLoaded: голова не ждёт пробу станций,\n"
    "                    // радио отдаётся из кеша/снапшота, догрузка идёт фоном (prewarm)\n"
    "                    LibraryResult.ofItemList(\n"
)
assert s2.count(old2) == 1, s2.count(old2)
p2.write_text(s2.replace(old2, new2), encoding="utf-8")
print("service ok")

# --- FolderScreen: мгновенный рендер + фоновая догрузка ---
p3 = Path("app/src/main/java/com/subq/enginex/EngineXCarAppService.kt")
s3 = p3.read_text(encoding="utf-8")
old3 = """    private fun startLoad() {
        if (started) return
        started = true
        Thread {
            try {
                Catalog.ensureLoaded()
            } catch (e: Exception) {
                Log.e("EngineXCar", "ensureLoaded failed: ${e.message}")
            }
            stations = when (categoryId) {
                Catalog.CAT_WAVE -> Catalog.waveQueueCached()
                Catalog.CAT_YTM -> Catalog.youtubeMusicTop()
                Catalog.CAT_CHART -> Catalog.youtubeChartsTop()
                Catalog.CAT_RADIO -> Catalog.radioTop
                Catalog.CAT_SOMA -> Catalog.somaFm
                Catalog.CAT_FAVS -> Catalog.favoriteStations()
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
        }.start()
    }"""
new3 = """    private fun stationsBlocking(): List<Station> = when (categoryId) {
        Catalog.CAT_WAVE -> Catalog.waveQueueCached()
        Catalog.CAT_YTM -> Catalog.youtubeMusicTop()
        Catalog.CAT_CHART -> Catalog.youtubeChartsTop()
        Catalog.CAT_RADIO -> Catalog.radioTop
        else -> stations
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
    }"""
assert s3.count(old3) == 1, s3.count(old3)
p3.write_text(s3.replace(old3, new3), encoding="utf-8")
print("carapp ok")
