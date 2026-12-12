package com.subq.enginex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class CatalogAutoTest {

    private fun st(id: String, title: String, sub: String, url: String = "http://x/$id") =
        Station(id, title, sub, url, null)

    @Before
    fun setUp() {
        Catalog.init(RuntimeEnvironment.getApplication())
        Catalog.radioTop = listOf(
            st("radio:ru1", "Шансон Радио", "Russian Federation · шансон"),
            st("radio:ru2", "Русское Радио", "Russian Federation · pop"),
            st("radio:us1", "Rock FM", "United States · rock"),
            st("radio:us2", "Dance Wave", "United States · dance"),
            st("radio:us3", "News Talk", "United States · talk,news"),
            st("radio:us4", "Chill Ambient", "United States · ambient,chill"),
        )
    }

    // --- Этап 6: жанровая классификация ---
    @Test
    fun radioGroupOf_classifies() {
        assertEquals("Шансон", Catalog.radioGroupOf(st("r:1", "Шансон Радио", "")))
        assertEquals("Рок", Catalog.radioGroupOf(st("r:2", "Rock FM", "")))
        assertEquals("Разговорные", Catalog.radioGroupOf(st("r:3", "News24", "")))
        assertEquals("Танцевальная", Catalog.radioGroupOf(st("r:4", "Dance Wave", "")))
        assertEquals("Электроника", Catalog.radioGroupOf(st("r:5", "Chill", "ambient")))
        assertEquals("Поп", Catalog.radioGroupOf(st("r:6", "Pop Hits", "")))
        val grouped = Station("r:7", "Any", "", "http://x", null, group = "Рок")
        assertEquals("Рок", Catalog.radioGroupOf(grouped))
    }

    // --- Этап 6: поиск (пустой запрос, регистронезависимость) ---
    @Test
    fun search_emptyQuery_returnsEmpty() {
        assertTrue(Catalog.search("   ").isEmpty())
    }

    @Test
    fun search_localCaseInsensitive() {
        val res = Catalog.search("groove")
        assertTrue(res.any { it.mediaMetadata.title?.toString()?.contains("Groove") == true })
        assertTrue(res.all { it.mediaMetadata.isPlayable == true })
    }

    // --- Этап 2: флаги дерева (папки не playable, станции playable) ---
    @Test
    fun rootChildren_areFoldersNotPlayable() {
        val root = Catalog.childrenOf(Catalog.ROOT_ID)
        assertTrue(root.isNotEmpty())
        assertTrue(root.all { it.mediaMetadata.isPlayable != true })
        assertTrue(root.any { it.mediaId == Catalog.CAT_RADIO })
    }

    @Test
    fun radioSubtree_ruAndGenres() {
        val radioKids = Catalog.childrenOf(Catalog.CAT_RADIO)
        assertTrue(radioKids.any { it.mediaId == Catalog.CAT_RADIO_RU })
        assertTrue(radioKids.any { it.mediaId == Catalog.CAT_RADIO_ALL })
        assertTrue(radioKids.any { it.mediaId == Catalog.RADIO_GENRE_PREFIX + "Шансон" })

        val ru = Catalog.childrenOf(Catalog.CAT_RADIO_RU)
        assertEquals(setOf("Шансон Радио", "Русское Радио"), ru.map { it.mediaMetadata.title.toString() }.toSet())
        assertTrue(ru.all { it.mediaMetadata.isPlayable == true })

        val all = Catalog.childrenOf(Catalog.CAT_RADIO_ALL)
        assertEquals(6, all.size)

        val shanson = Catalog.childrenOf(Catalog.RADIO_GENRE_PREFIX + "Шансон")
        assertEquals(listOf("Шансон Радио"), shanson.map { it.mediaMetadata.title.toString() })
    }

    // --- Этап 4: избранное уведомляет сервис (notifyChildrenChanged) ---
    @Test
    fun toggleFavorite_notifiesAndFlips() {
        var notified = 0
        Catalog.onFavoritesChanged = { notified++ }
        val station = st("radio:ru1", "Шансон Радио", "Russian Federation · шансон")
        val nowFav = Catalog.toggleFavorite(station)
        assertTrue(nowFav)
        assertTrue(Catalog.isFavorite("radio:ru1"))
        assertEquals(1, notified)
        assertFalse(Catalog.toggleFavorite(station))
        assertEquals(2, notified)
        Catalog.onFavoritesChanged = null
    }

    // --- Этап 4: недавние (порядок, дедуп, лимит) ---
    @Test
    fun recent_dedupOrderAndLimit() {
        Catalog.recordRecent("radio:ru1")
        Catalog.recordRecent("radio:us1")
        Catalog.recordRecent("radio:ru1")
        assertEquals(listOf("radio:ru1", "radio:us1"), Catalog.recentIds().take(2))
        for (i in 0 until 25) Catalog.recordRecent("radio:x$i")
        assertEquals(20, Catalog.recentIds().size)
        assertTrue(Catalog.recentStations().isEmpty() || Catalog.recentStations().first().id.startsWith("radio:"))
    }
}
