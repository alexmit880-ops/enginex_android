package com.subq.enginex

import android.content.Context
import android.media.AudioManager
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl

/**
 * Профили буфера ExoPlayer и поведение при выключенном звуке.
 * Профили повторяют идею SmartTube: меньше буфер — быстрее старт на слабой сети,
 * больше буфер — устойчивее воспроизведение на хорошей.
 */
enum class BufferProfile(
    val label: String,
    val minBufferMs: Int,
    val maxBufferMs: Int,
    val bufferForPlaybackMs: Int,
    val bufferForPlaybackAfterRebufferMs: Int,
) {
    LOW("Эконом", 5_000, 30_000, 1_500, 3_000),
    STANDARD("Стандарт", 15_000, 60_000, 2_500, 5_000),
    HIGH("Высокий", 15_000, 120_000, 2_500, 5_000),
    MAX("Максимум", 50_000, 300_000, 8_000, 15_000);

    val summary: String
        get() = "${maxBufferMs / 1000} с буфер, старт ${bufferForPlaybackMs / 1000.0} с"
}

object PlaybackTuning {
    private const val PREFS = "enginex"
    private const val KEY_BUFFER = "buffer_profile"
    private const val KEY_AUTO_PAUSE_MUTE = "auto_pause_mute"

    /** По умолчанию — как было до появления профилей (15 с / 120 с). */
    private const val DEFAULT_PROFILE = "HIGH"

    fun profile(context: Context): BufferProfile {
        val name = prefs(context).getString(KEY_BUFFER, DEFAULT_PROFILE)
        return runCatching { BufferProfile.valueOf(name ?: DEFAULT_PROFILE) }
            .getOrDefault(BufferProfile.HIGH)
    }

    fun setProfile(context: Context, profile: BufferProfile) {
        prefs(context).edit().putString(KEY_BUFFER, profile.name).apply()
    }

    fun cycle(context: Context): BufferProfile {
        val all = BufferProfile.entries
        val next = all[(profile(context).ordinal + 1) % all.size]
        setProfile(context, next)
        return next
    }

    fun newLoadControl(context: Context): LoadControl {
        val p = profile(context)
        return DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                p.minBufferMs,
                p.maxBufferMs,
                p.bufferForPlaybackMs,
                p.bufferForPlaybackAfterRebufferMs,
            )
            .build()
    }

    /** Автопауза при mute медиа-потока (по умолчанию включена). */
    fun autoPauseOnMute(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_PAUSE_MUTE, true)

    fun setAutoPauseOnMute(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_PAUSE_MUTE, enabled).apply()
    }

    fun toggleAutoPauseOnMute(context: Context): Boolean {
        val next = !autoPauseOnMute(context)
        setAutoPauseOnMute(context, next)
        return next
    }

    fun isMediaMuted(context: Context): Boolean = try {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        am.getStreamVolume(AudioManager.STREAM_MUSIC) <= 0
    } catch (_: Exception) {
        false
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
