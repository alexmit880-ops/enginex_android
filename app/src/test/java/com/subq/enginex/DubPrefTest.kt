package com.subq.enginex

import androidx.media3.common.C
import androidx.media3.common.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Таблица случаев для выбора русской дорожки: нормализация языка, бейдж и
 * ранжирование (дубляж > многоголосый > одноголосый, без AD/комментариев,
 * память по серии, каналы/кодек как tie-break).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DubPrefTest {

    private fun fmt(
        lang: String? = null,
        label: String? = null,
        channels: Int = 2,
        mime: String? = null,
        codecs: String? = null,
        flags: Int = 0,
    ): Format = Format.Builder()
        .setLanguage(lang)
        .setLabel(label)
        .setChannelCount(channels)
        .setSampleMimeType(mime)
        .setCodecs(codecs)
        .setSelectionFlags(flags)
        .build()

    @Test
    fun normalizeLang_russianAndUnknownVariants() {
        assertEquals("ru", DubPref.normalizeLang("ru"))
        assertEquals("ru", DubPref.normalizeLang("rus"))
        assertEquals("ru", DubPref.normalizeLang("Russian"))
        assertEquals("ru", DubPref.normalizeLang("ru-RU"))
        assertEquals("ru", DubPref.normalizeLang("русский"))
        assertEquals("en", DubPref.normalizeLang("en-US"))
        assertEquals("de", DubPref.normalizeLang("de"))
        assertEquals("", DubPref.normalizeLang("und"))
        assertEquals("", DubPref.normalizeLang("unknown"))
        assertEquals("", DubPref.normalizeLang("zxx"))
        assertEquals("", DubPref.normalizeLang(null))
        assertEquals("", DubPref.normalizeLang("  "))
    }

    @Test
    fun buildBadge_russianDubAndChannels() {
        assertEquals("RU · Дубляж · 5.1", DubPref.buildBadge(fmt("ru", "Дубляж", 6)))
        assertEquals("RU · многоголосый · 7.1", DubPref.buildBadge(fmt("und", "Русский многоголосый", 8)))
        assertEquals("RU · одноголосый", DubPref.buildBadge(fmt("rus", "Одноголосый", 2)))
        assertEquals("RU", DubPref.buildBadge(fmt("ru", null, 2)))
        assertEquals("", DubPref.buildBadge(fmt("en", "English", 6)))
        assertEquals("", DubPref.buildBadge(fmt(null, null, 2)))
    }

    @Test
    fun score_russianBeatsEnglish() {
        val ru = DubPref.scoreAudio(fmt("ru", "Русский"), "", "")
        val en = DubPref.scoreAudio(fmt("en", "English"), "", "")
        assertTrue("ru=$ru en=$en", ru > en)
    }

    @Test
    fun score_dubBeatsMultiBeatsOneVoice() {
        val dub = DubPref.scoreAudio(fmt("ru", "Дубляж"), "", "")
        val multi = DubPref.scoreAudio(fmt("ru", "Многоголосый"), "", "")
        val one = DubPref.scoreAudio(fmt("ru", "Одноголосый"), "", "")
        assertTrue("dub=$dub multi=$multi one=$one", dub > multi && multi > one)
    }

    @Test
    fun score_audioDescriptionAndCommentsPenalized() {
        val plain = DubPref.scoreAudio(fmt("ru", "Дубляж"), "", "")
        val ad = DubPref.scoreAudio(fmt("ru", "Дубляж, audio description"), "", "")
        val comment = DubPref.scoreAudio(fmt("ru", "Дубляж, комментарий"), "", "")
        assertTrue("plain=$plain ad=$ad", plain > ad)
        assertTrue("plain=$plain comment=$comment", plain > comment)
    }

    @Test
    fun score_memoryByLanguageAndTitleWins() {
        val remembered = DubPref.scoreAudio(fmt("ru", "Многоголосый"), "ru", "многоголосый")
        val dub = DubPref.scoreAudio(fmt("ru", "Дубляж"), "", "")
        assertTrue("remembered=$remembered dub=$dub", remembered > dub)
    }

    @Test
    fun score_twoRussian_tieBreakByChannelsAndCodec() {
        val stereo = DubPref.scoreAudio(fmt("ru", "Дубляж", 2, "audio/mp4a-latm"), "", "")
        val surround = DubPref.scoreAudio(fmt("ru", "Дубляж", 6, "audio/mp4a-latm"), "", "")
        val ac3 = DubPref.scoreAudio(fmt("ru", "Дубляж", 6, "audio/ac3"), "", "")
        assertTrue("stereo=$stereo surround=$surround", surround > stereo)
        assertTrue("surround=$surround ac3=$ac3", ac3 > surround)
        val default = DubPref.scoreAudio(
            fmt("ru", "Дубляж", 6, "audio/ac3", flags = C.SELECTION_FLAG_DEFAULT), "", ""
        )
        assertTrue("default=$default ac3=$ac3", default > ac3)
    }
}
