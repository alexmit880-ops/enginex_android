package com.subq.enginex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AudioknigaTest {

    private val listingHtml = """
        <div class="short-item">
          <a class="short-img" href="https://audiokniga-online.ru/popadancy/2334-tom-5.html">
            <img data-src="/uploads/posts/2026-12/10.jpg"></a>
          <a class="short-title fx-1" href="https://audiokniga-online.ru/popadancy/2334-tom-5.html">Хозяин Стужи. Том 5</a>
          <div class="short-meta-item"><span class="fa fa-clock-o"></span>07:55:53</div>
          <div class="short-meta-item"><a href="https://audiokniga-online.ru/xfsearch/avtor/%D0%9C/">Максим Петров</a></div>
          <div class="short-meta-item"><a href="https://audiokniga-online.ru/xfsearch/ispolnitel/%D0%94/">Денис Офицеров</a></div>
        </div>
        <div class="short-item">
          <a class="short-title" href="https://audiokniga-online.ru/fjentezi/9-drugaya.html">Другая книга</a>
        </div>
    """.trimIndent()

    private val bookHtml = """
        <h1 class="short-title">Убивать, чтобы жить</h1>
        <div class="fimg"><img data-src="/uploads/posts/x.jpg"></div>
        <div><span>Жанр:</span> <a href="/fjentezi/">Фэнтези</a></div>
        <div><span>Время:</span> 25:14:10</div>
        <div><span>Автор:</span> <a href="/a1/">Борис Винокуров</a></div>
        <div><span>Читает:</span> <a href="/narr/">Игорь Князев</a></div>
        <div><span>Цикл:</span> <a href="/c1/">Убивать, чтобы жить</a></div>
        <script>new Playerjs({file:"/f/audiobooks123/Bor/playlist.txt.php"});</script>
    """.trimIndent()

    @Test
    fun parseListingExtractsBooks() {
        val songs = Audiokniga.parseListing(listingHtml)
        assertEquals(2, songs.size)
        val first = songs[0]
        assertEquals("Хозяин Стужи. Том 5", first.title)
        assertEquals("Максим Петров · Денис Офицеров", first.subtitle)
        assertTrue(first.id.startsWith("akbook:https://audiokniga-online.ru/popadancy/"))
        assertEquals("https://audiokniga-online.ru/uploads/posts/2026-12/10.jpg", first.artworkUrl)
        assertEquals(1, Audiokniga.parseListing(listingHtml, limit = 1).size)
        assertTrue(Audiokniga.parseListing("").isEmpty())
    }

    @Test
    fun parseBookPageFields() {
        val meta = Audiokniga.parseBookPage(bookHtml)!!
        assertEquals("Убивать, чтобы жить", meta["title"])
        assertEquals("https://audiokniga-online.ru/f/audiobooks123/Bor/playlist.txt.php", meta["playlistUrl"])
        assertEquals("Борис Винокуров", meta["author"])
        assertEquals("Игорь Князев", meta["narrator"])
        assertEquals("25:14:10", meta["duration"])
        assertEquals("Фэнтези", meta["genres"])
        assertEquals("Убивать, чтобы жить", meta["series"])
    }

    @Test
    fun parseBookPageWithoutPlayerIsNull() {
        assertNull(Audiokniga.parseBookPage("<h1>Нет плеера</h1>"))
        assertNull(Audiokniga.parseBookPage(""))
    }

    @Test
    fun parsePlaylistJsonAndGarbage() {
        val out = Audiokniga.parsePlaylist(
            """[{"title":"Глава 1","file":"https://ak/f/1.mp3"},{"file":"/f/2.mp3"},{"title":"NoFile"}]"""
        )
        assertEquals(listOf("Глава 1", "Глава 2"), out.map { it.first })
        assertEquals("https://audiokniga-online.ru/f/2.mp3", out[1].second)
        assertTrue(Audiokniga.parsePlaylist("not json").isEmpty())
        assertTrue(Audiokniga.parsePlaylist("{}").isEmpty())
    }

    @Test
    fun progressRoundtripAndCap() {
        assertTrue(Audiokniga.parseProgress("").isEmpty())
        assertTrue(Audiokniga.parseProgress("{bad").isEmpty())
        assertTrue(Audiokniga.parseProgress("[1,2]").isEmpty())
        var prog = Audiokniga.progressUpdated(emptyMap(), "book1", 2, 12345, ts = 777L, title = "Книга")
        assertEquals(Audiokniga.AkProgress(2, 12345, 777L, "Книга"), prog["book1"])
        prog = Audiokniga.progressUpdated(prog, "book1", 3, 999, ts = 888L)
        assertEquals(Audiokniga.AkProgress(3, 999, 888L, ""), prog["book1"])
        val round = Audiokniga.parseProgress(Audiokniga.progressToJson(prog))
        assertEquals(prog, round)
        // легаси-формат из двух элементов
        val legacy = Audiokniga.parseProgress("""{"b": [1, 2000]}""")
        assertEquals(Audiokniga.AkProgress(1, 2000, 0L, ""), legacy["b"])
        var big: Map<String, Audiokniga.AkProgress> =
            (0 until 25).associate { "b$it" to Audiokniga.AkProgress(0, 0, it.toLong(), "") }
        big = Audiokniga.progressUpdated(big, "new", 0, 1, cap = 20)
        assertEquals(20, big.size)
        assertTrue(big.containsKey("new"))
    }

    @Test
    fun mergeProgressLwwByTs() {
        val local = mapOf(
            "b1" to Audiokniga.AkProgress(1, 1000, 1000L, "К"),
            "b2" to Audiokniga.AkProgress(0, 300, 3000L, "Д"),
        )
        val remote = mapOf(
            "b1" to Audiokniga.AkProgress(2, 5000, 2000L, "К"),
            "b3" to Audiokniga.AkProgress(4, 100, 500L, "Т"),
        )
        val merged = Audiokniga.mergeProgress(local, remote)
        assertEquals(Audiokniga.AkProgress(2, 5000, 2000L, "К"), merged["b1"])
        assertEquals(Audiokniga.AkProgress(0, 300, 3000L, "Д"), merged["b2"])
        assertEquals(4, merged["b3"]!!.idx)
        val tie = Audiokniga.mergeProgress(
            mapOf("b" to Audiokniga.AkProgress(0, 9000, 100L)),
            mapOf("b" to Audiokniga.AkProgress(0, 1000, 100L)),
        )
        assertEquals(9000, tie["b"]!!.ms)
    }

    @Test
    fun sectionsCoverGenresAndCollections() {
        val paths = Audiokniga.SECTIONS.map { it.second }.toSet()
        assertTrue("/fjentezi/" in paths)
        assertTrue("/podborki/stalker/" in paths)
        assertEquals(Audiokniga.GENRES.size + Audiokniga.COLLECTIONS.size, Audiokniga.SECTIONS.size)
        assertEquals(Audiokniga.SECTIONS.size, Audiokniga.sectionsAsCollections().size)
        assertTrue(Audiokniga.sectionsAsCollections().all { it.kind == "ak" })
    }
}
