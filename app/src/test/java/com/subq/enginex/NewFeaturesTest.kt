package com.subq.enginex

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NewFeaturesTest {

    private lateinit var ctx: Context

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        File(ctx.filesDir, "app_playlists.json").delete()
        ctx.getSharedPreferences("enginex_playlists", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("enginex_sleep", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("enginex", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        File(ctx.filesDir, "app_playlists.json").delete()
    }

    // ---------------- обложки на мобильных данных ----------------

    @Test
    fun smallArtworkUrl_wifiKeepsOriginal() {
        val yt = "https://i.ytimg.com/vi/abc/hqdefault.jpg"
        assertEquals(yt, smallArtworkUrl(yt, mobileData = false))
    }

    @Test
    fun smallArtworkUrl_mobileYtimgUsesMqdefault() {
        assertEquals(
            "https://i.ytimg.com/vi/abc/mqdefault.jpg",
            smallArtworkUrl("https://i.ytimg.com/vi/abc/hqdefault.jpg", mobileData = true),
        )
        assertEquals(
            "https://i.ytimg.com/vi/abc/mqdefault.webp",
            smallArtworkUrl("https://i.ytimg.com/vi/abc/maxresdefault.webp", mobileData = true),
        )
    }

    @Test
    fun smallArtworkUrl_mobileAppleAndSoundCloudCapped() {
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/Podcasts/300x300bb.jpg",
            smallArtworkUrl(
                "https://is1-ssl.mzstatic.com/image/thumb/Podcasts/600x600bb.jpg",
                mobileData = true,
            ),
        )
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/Podcasts/100x100bb.jpg",
            smallArtworkUrl(
                "https://is1-ssl.mzstatic.com/image/thumb/Podcasts/100x100bb.jpg",
                mobileData = true,
            ),
        )
        assertEquals(
            "https://i1.sndcdn.com/artworks-abc-t300x300.jpg",
            smallArtworkUrl("https://i1.sndcdn.com/artworks-abc-t500x500.jpg", mobileData = true),
        )
        val other = "https://example.com/cover.jpg"
        assertEquals(other, smallArtworkUrl(other, mobileData = true))
    }

    // ---------------- профили буфера и mute ----------------

    @Test
    fun bufferProfiles_haveExpectedLadderAndDefault() {
        assertEquals(5_000, BufferProfile.LOW.minBufferMs)
        assertEquals(30_000, BufferProfile.LOW.maxBufferMs)
        assertEquals(1_500, BufferProfile.LOW.bufferForPlaybackMs)
        assertEquals(3_000, BufferProfile.LOW.bufferForPlaybackAfterRebufferMs)
        assertEquals(300_000, BufferProfile.MAX.maxBufferMs)
        assertEquals(BufferProfile.HIGH, PlaybackTuning.profile(ctx))
        assertNotNull(PlaybackTuning.newLoadControl(ctx))

        assertEquals(BufferProfile.MAX, PlaybackTuning.cycle(ctx))
        assertEquals("Максимум", PlaybackTuning.profile(ctx).label)
        assertEquals(BufferProfile.LOW, PlaybackTuning.cycle(ctx))
        assertEquals(BufferProfile.STANDARD, PlaybackTuning.cycle(ctx))
        assertEquals(BufferProfile.HIGH, PlaybackTuning.cycle(ctx))
    }

    @Test
    fun autoPauseOnMute_defaultOnAndToggles() {
        assertTrue(PlaybackTuning.autoPauseOnMute(ctx))
        assertFalse(PlaybackTuning.toggleAutoPauseOnMute(ctx))
        assertFalse(PlaybackTuning.autoPauseOnMute(ctx))
        assertTrue(PlaybackTuning.toggleAutoPauseOnMute(ctx))
    }

    // ---------------- таймер сна ----------------

    @Test
    fun sleepTimer_cyclesThroughAllModes() {
        assertEquals(SleepTimer.Mode.OFF, SleepTimer.mode(ctx))
        assertEquals(SleepTimer.Mode.MIN15, SleepTimer.cycle(ctx))
        assertEquals(SleepTimer.Mode.MIN30, SleepTimer.cycle(ctx))
        assertEquals(SleepTimer.Mode.MIN45, SleepTimer.cycle(ctx))
        assertEquals(SleepTimer.Mode.MIN60, SleepTimer.cycle(ctx))
        assertEquals(SleepTimer.Mode.END_OF_TRACK, SleepTimer.cycle(ctx))
        assertEquals(SleepTimer.Mode.TRACKS_1, SleepTimer.cycle(ctx))
        assertEquals(SleepTimer.Mode.TRACKS_2, SleepTimer.cycle(ctx))
        assertEquals(SleepTimer.Mode.TRACKS_3, SleepTimer.cycle(ctx))
        assertEquals(SleepTimer.Mode.TRACKS_5, SleepTimer.cycle(ctx))
        assertEquals(SleepTimer.Mode.TRACKS_10, SleepTimer.cycle(ctx))
        assertEquals(SleepTimer.Mode.OFF, SleepTimer.cycle(ctx))
        assertTrue(SleepTimer.deadline(ctx) == 0L)
    }

    @Test
    fun sleepTimer_tracksCountOnlyAutoTransitions() {
        SleepTimer.set(ctx, SleepTimer.Mode.TRACKS_3)
        assertEquals(3, SleepTimer.tracksLeft(ctx))
        assertEquals("⏲ 3 тр.", SleepTimer.buttonLabel(ctx))
        // ручной пропуск не считается
        assertFalse(SleepTimer.consumeTrackTransition(ctx, auto = false))
        assertEquals(3, SleepTimer.tracksLeft(ctx))
        assertFalse(SleepTimer.consumeTrackTransition(ctx, auto = true))
        assertEquals(2, SleepTimer.tracksLeft(ctx))
        assertFalse(SleepTimer.consumeTrackTransition(ctx, auto = true))
        assertTrue(SleepTimer.consumeTrackTransition(ctx, auto = true))
        assertEquals(SleepTimer.Mode.OFF, SleepTimer.mode(ctx))
        // минутный дедлайн у трековых режимов не работает
        assertFalse(SleepTimer.consumeIfExpired(ctx, System.currentTimeMillis() + 3_600_000L))
    }

    @Test
    fun sleepTimer_minutesExpireOnce() {
        val now = System.currentTimeMillis()
        SleepTimer.set(ctx, SleepTimer.Mode.MIN15)
        assertTrue(SleepTimer.remainingMs(ctx, now) in 14 * 60_000L..15 * 60_000L)
        val label = SleepTimer.buttonLabel(ctx, now)
        assertTrue(label.matches(Regex("⏲ 1[45]:\\d\\d")))

        assertFalse(SleepTimer.consumeIfExpired(ctx, now + 60_000L))
        assertEquals(SleepTimer.Mode.MIN15, SleepTimer.mode(ctx))

        assertTrue(SleepTimer.consumeIfExpired(ctx, now + 16 * 60_000L))
        assertEquals(SleepTimer.Mode.OFF, SleepTimer.mode(ctx))
        assertFalse(SleepTimer.consumeIfExpired(ctx, now + 17 * 60_000L))
    }

    @Test
    fun sleepTimer_endOfTrackFiresOnce() {
        SleepTimer.set(ctx, SleepTimer.Mode.END_OF_TRACK)
        assertEquals("⏲ Трек", SleepTimer.buttonLabel(ctx))
        assertFalse(SleepTimer.consumeIfExpired(ctx, System.currentTimeMillis() + 60_000_000L))
        assertTrue(SleepTimer.consumeEndOfTrack(ctx))
        assertFalse(SleepTimer.consumeEndOfTrack(ctx))
        assertEquals("⏲ Сон", SleepTimer.buttonLabel(ctx))
    }

    // ---------------- плейлисты и быстрое добавление ----------------

    private fun station(id: String, title: String) = Station(
        id = id,
        title = title,
        subtitle = "Артист",
        streamUrl = if (id.startsWith("podcast:")) "https://cdn.example/ep.mp3" else "",
        artworkUrl = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
        folder = "f",
        group = "g",
        epgId = "e",
    )

    @Test
    fun quickAdd_createsPinnedDefaultAndDeduplicates() {
        val a = station("yt:abc", "Трек A")
        val (name, added) = AppPlaylists.quickAdd(ctx, a)
        assertEquals(AppPlaylists.DEFAULT_NAME, name)
        assertTrue(added)

        val list = AppPlaylists.all(ctx)
        assertEquals(1, list.size)
        val pl = list.single()
        assertTrue(pl.pinned)
        assertEquals(listOf(a), pl.songs)
        assertEquals(pl.id, AppPlaylists.quickId(ctx))
        assertEquals(listOf(pl), AppPlaylists.pinned(ctx))

        val (sameName, addedAgain) = AppPlaylists.quickAdd(ctx, a)
        assertEquals(AppPlaylists.DEFAULT_NAME, sameName)
        assertFalse(addedAgain)
        assertEquals(1, AppPlaylists.all(ctx).single().songs.size)
    }

    @Test
    fun playlist_addRemovePinRenameDeleteAndQuick() {
        val a = station("yt:a", "A")
        val b = station("podcast:10:20", "B")
        val def = AppPlaylists.quickAdd(ctx, a).let { AppPlaylists.all(ctx).single() }
        val road = AppPlaylists.create(ctx, "В дорогу", b)
        assertFalse(road.pinned)
        assertTrue(AppPlaylists.addStation(ctx, road.id, a))
        assertFalse(AppPlaylists.addStation(ctx, road.id, a))
        assertEquals(2, AppPlaylists.byId(ctx, road.id)!!.songs.size)

        assertTrue(AppPlaylists.togglePin(ctx, road.id))
        assertTrue(AppPlaylists.byId(ctx, road.id)!!.pinned)
        assertEquals(2, AppPlaylists.pinned(ctx).size)

        AppPlaylists.setQuick(ctx, road.id)
        assertEquals("В дорогу", AppPlaylists.quickPlaylistName(ctx))
        val c = station("radio:c", "C")
        assertEquals("В дорогу" to true, AppPlaylists.quickAdd(ctx, c))
        assertEquals(3, AppPlaylists.byId(ctx, road.id)!!.songs.size)

        AppPlaylists.rename(ctx, road.id, "Трасса")
        assertEquals("Трасса", AppPlaylists.byId(ctx, road.id)!!.name)

        assertTrue(AppPlaylists.removeStation(ctx, road.id, c.id))
        assertEquals(2, AppPlaylists.byId(ctx, road.id)!!.songs.size)

        // JSON переживает перечитывание с диска: все поля Station сохраняются.
        val saved = AppPlaylists.byId(ctx, road.id)!!.songs.first()
        assertEquals("podcast:10:20", saved.id)
        assertEquals("https://cdn.example/ep.mp3", saved.streamUrl)
        assertEquals("https://i.ytimg.com/vi/podcast:10:20/hqdefault.jpg", saved.artworkUrl)
        assertEquals("f", saved.folder)
        assertEquals("g", saved.group)
        assertEquals("e", saved.epgId)

        AppPlaylists.delete(ctx, road.id)
        assertEquals(listOf(def.id), AppPlaylists.all(ctx).map { it.id })
        assertEquals(null, AppPlaylists.quickId(ctx))
        assertEquals(AppPlaylists.DEFAULT_NAME, AppPlaylists.quickPlaylistName(ctx))
    }
}
