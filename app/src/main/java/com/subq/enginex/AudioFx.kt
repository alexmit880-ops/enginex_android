package com.subq.enginex

import android.content.Context
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.util.Log
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/**
 * DSP для плееров: эквалайзер, bass boost и усиление/нормализация.
 * Эффекты привязываются к аудио-сессии каждого ExoPlayer и общие для
 * медиа-приложения и видео (одна сессия в системе).
 */
object AudioFx {

    enum class Preset(val label: String) {
        OFF("Выкл"),
        POWER("Мощный"),
        BASS("Бас"),
        VOICE("Голос"),
        NIGHT("Ночь"),
        CINEMA("Кино"),
    }

    private const val PREFS = "enginex_dsp"
    private const val KEY = "preset"
    private const val TAG = "EngineXDsp"

    private class Chain {
        var eq: Equalizer? = null
        var bass: BassBoost? = null
        var loud: LoudnessEnhancer? = null
    }

    private val chains = java.util.concurrent.ConcurrentHashMap<Int, Chain>()

    @Volatile
    var preset: Preset = Preset.OFF
        private set

    fun load(context: Context) {
        val name = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        val stored = runCatching { Preset.valueOf(name ?: "") }.getOrDefault(Preset.OFF)
        // Эквалайзер — функция Pro: после деактивации лицензии пресет не применяется.
        preset = if (stored != Preset.OFF && !Pro.isPro(context)) Preset.OFF else stored
    }

    fun setPreset(context: Context, p: Preset) {
        if (p != Preset.OFF && !Pro.isPro(context)) {
            Log.i(TAG, "preset ${p.label} blocked: EngineX Pro required")
            return
        }
        preset = p
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, p.name).apply()
        Log.i(TAG, "preset: ${p.label}")
        chains.values.forEach { applyToChain(it) }
    }

    /** Освобождает все эффекты (вызывается при уничтожении сервиса плеера). */
    fun releaseAll() {
        chains.values.forEach { c ->
            runCatching { c.eq?.release() }
            runCatching { c.bass?.release() }
            runCatching { c.loud?.release() }
            c.eq = null
            c.bass = null
            c.loud = null
        }
        chains.clear()
    }

    fun next(): Preset {
        val all = Preset.entries
        return all[(preset.ordinal + 1) % all.size]
    }

    /** Подключает DSP к конкретному ExoPlayer (в т.ч. к общему из PlaybackService). */
    fun attach(player: ExoPlayer) {
        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                if (audioSessionId != 0) apply(audioSessionId)
            }
        })
        val id = player.audioSessionId
        if (id != 0) apply(id)
    }

    private fun apply(sessionId: Int) {
        val chain = chains.getOrPut(sessionId) { Chain() }
        if (chain.eq == null) {
            runCatching { chain.eq = Equalizer(0, sessionId).apply { enabled = true } }
                .onFailure { Log.w(TAG, "eq unavailable: ${it.message}") }
            runCatching { chain.bass = BassBoost(0, sessionId).apply { enabled = true } }
                .onFailure { Log.w(TAG, "bass unavailable: ${it.message}") }
            runCatching { chain.loud = LoudnessEnhancer(sessionId).apply { enabled = true } }
                .onFailure { Log.w(TAG, "loudness unavailable: ${it.message}") }
        }
        applyToChain(chain)
    }

    private fun applyToChain(c: Chain) {
        try {
            val on = preset != Preset.OFF
            c.eq?.enabled = on
            c.bass?.enabled = on
            c.loud?.enabled = on
            if (!on) return
            val (bassStrength, loudGain) = when (preset) {
                Preset.POWER -> 600 to 400
                Preset.BASS -> 900 to 200
                Preset.VOICE -> 0 to 300
                Preset.NIGHT -> 100 to 800
                Preset.CINEMA -> 500 to 600
                Preset.OFF -> 0 to 0
            }
            c.bass?.setStrength(bassStrength.toShort())
            c.loud?.setTargetGain(loudGain)

            val eq = c.eq ?: return
            val range = eq.bandLevelRange
            val min = range[0].toInt()
            val max = range[1].toInt()
            fun clampMb(db: Int): Short = (db * 100).coerceIn(min, max).toShort()
            for (i in 0 until eq.numberOfBands.toInt()) {
                val hz = eq.getCenterFreq(i.toShort()) / 1000
                val db = when (preset) {
                    Preset.BASS -> if (hz < 200) 8 else if (hz < 1000) 2 else 0
                    Preset.VOICE -> if (hz < 300) -3 else if (hz in 1000..3000) 5 else 1
                    Preset.NIGHT -> if (hz < 400) 3 else -2
                    Preset.CINEMA -> if (hz < 150) 6 else if (hz < 2000) 0 else 3
                    else -> if (hz < 150) 7 else if (hz < 1000) 1 else 2
                }
                eq.setBandLevel(i.toShort(), clampMb(db))
            }
        } catch (e: Exception) {
            Log.w(TAG, "apply failed: ${e.message}")
        }
    }
}
