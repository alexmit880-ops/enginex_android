package com.subq.enginex

import android.content.Context
import java.util.Locale

/**
 * Таймер сна для аудио и видео: 15/30/45/60 минут или пауза после текущего трека.
 * Состояние общее для PlaybackService (AA/медиа-сессия) и CarApp-плеера,
 * поэтому таймер, поставленный в машине, виден на телефоне и наоборот.
 */
object SleepTimer {
    enum class Mode(val label: String, val minutes: Int, val trackCount: Int = 0) {
        OFF("Выкл", 0),
        MIN15("15 мин", 15),
        MIN30("30 мин", 30),
        MIN45("45 мин", 45),
        MIN60("60 мин", 60),
        END_OF_TRACK("Конец трека", -1),
        TRACKS_1("1 трек", 0, 1),
        TRACKS_2("2 трека", 0, 2),
        TRACKS_3("3 трека", 0, 3),
        TRACKS_5("5 треков", 0, 5),
        TRACKS_10("10 треков", 0, 10),
    }

    private const val PREFS = "enginex_sleep"
    private const val KEY_MODE = "mode"
    private const val KEY_UNTIL = "until_ms"
    private const val KEY_TRACKS_LEFT = "tracks_left"

    fun mode(context: Context): Mode {
        val name = prefs(context).getString(KEY_MODE, Mode.OFF.name)
        return runCatching { Mode.valueOf(name ?: Mode.OFF.name) }.getOrDefault(Mode.OFF)
    }

    fun deadline(context: Context): Long = prefs(context).getLong(KEY_UNTIL, 0L)

    fun isEndOfTrack(context: Context): Boolean = mode(context) == Mode.END_OF_TRACK

    fun set(context: Context, mode: Mode) {
        val until = when {
            mode.trackCount > 0 || mode == Mode.OFF || mode == Mode.END_OF_TRACK -> 0L
            else -> System.currentTimeMillis() + mode.minutes * 60_000L
        }
        prefs(context).edit()
            .putString(KEY_MODE, mode.name)
            .putLong(KEY_UNTIL, until)
            .putInt(KEY_TRACKS_LEFT, mode.trackCount)
            .apply()
    }

    fun tracksLeft(context: Context): Int =
        if (mode(context).trackCount > 0) prefs(context).getInt(KEY_TRACKS_LEFT, mode(context).trackCount) else 0

    /**
     * Автопереход на следующий трек: считает треки таймера сна (как на десктопе —
     * ручной пропуск не засчитывается). true ровно один раз, когда счётчик дошёл до нуля.
     */
    @Synchronized
    fun consumeTrackTransition(context: Context, auto: Boolean): Boolean {
        if (!auto) return false
        val m = mode(context)
        if (m.trackCount == 0) return false
        val left = prefs(context).getInt(KEY_TRACKS_LEFT, m.trackCount) - 1
        if (left <= 0) {
            cancel(context)
            return true
        }
        prefs(context).edit().putInt(KEY_TRACKS_LEFT, left).apply()
        return false
    }

    fun cancel(context: Context) = set(context, Mode.OFF)

    fun cycle(context: Context): Mode {
        val all = Mode.entries
        val next = all[(mode(context).ordinal + 1) % all.size]
        set(context, next)
        return next
    }

    /** Остаток таймера в мс; для «конца трека», треков и «выкл» — 0. */
    fun remainingMs(context: Context, now: Long = System.currentTimeMillis()): Long {
        val m = mode(context)
        if (m == Mode.OFF || m == Mode.END_OF_TRACK || m.trackCount > 0) return 0L
        return (deadline(context) - now).coerceAtLeast(0L)
    }

    /** Если время вышло — сбрасывает таймер и возвращает true (вызвать один раз). */
    @Synchronized
    fun consumeIfExpired(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val m = mode(context)
        if (m == Mode.OFF || m == Mode.END_OF_TRACK || m.trackCount > 0) return false
        val until = deadline(context)
        if (until <= 0L) {
            cancel(context)
            return true
        }
        if (now < until) return false
        cancel(context)
        return true
    }

    /** Для «конца трека»: true ровно один раз, затем таймер выключается. */
    @Synchronized
    fun consumeEndOfTrack(context: Context): Boolean {
        if (mode(context) != Mode.END_OF_TRACK) return false
        cancel(context)
        return true
    }

    /** Подпись кнопки с обратным отсчётом: «⏲ 14:32», «⏲ Трек», «⏲ Сон». */
    fun buttonLabel(context: Context, now: Long = System.currentTimeMillis()): String {
        val m = mode(context)
        if (m == Mode.OFF) return "⏲ Сон"
        if (m == Mode.END_OF_TRACK) return "⏲ Трек"
        if (m.trackCount > 0) return "⏲ ${tracksLeft(context)} тр."
        val left = remainingMs(context, now)
        val totalSec = (left + 999L) / 1000L
        val mm = totalSec / 60L
        val ss = totalSec % 60L
        return String.format(Locale.US, "⏲ %02d:%02d", mm, ss)
    }

    fun status(context: Context, now: Long = System.currentTimeMillis()): String {
        val m = mode(context)
        return when (m) {
            Mode.OFF -> "Таймер сна: выкл"
            Mode.END_OF_TRACK -> "Таймер сна: после текущего трека"
            else -> if (m.trackCount > 0) {
                "Таймер сна: после ${tracksLeft(context)} из ${m.trackCount} треков"
            } else {
                val left = remainingMs(context, now)
                val totalSec = (left + 999L) / 1000L
                String.format(Locale.US, "Таймер сна: %d мин, осталось %d:%02d", m.minutes, totalSec / 60, totalSec % 60)
            }
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
