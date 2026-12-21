package com.subq.enginex

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/**
 * DSP для плееров: эквалайзер, bass boost и усиление/нормализация.
 * Пресет запоминается отдельно для каждого типа вывода (динамик / наушники-USB /
 * Bluetooth), и при подключении/отключении гарнитуры или машины автоматически
 * применяется пресет нового вывода (как per-output EQ в SimpMusic).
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

    enum class OutputKind(val label: String) {
        SPEAKER("Динамик"),
        WIRED("Наушники / USB"),
        BLUETOOTH("Bluetooth"),
    }

    private const val PREFS = "enginex_dsp"
    private const val LEGACY_KEY = "preset"
    private const val TAG = "EngineXDsp"

    private class Chain {
        var eq: Equalizer? = null
        var bass: BassBoost? = null
        var loud: LoudnessEnhancer? = null
    }

    private val chains = java.util.concurrent.ConcurrentHashMap<Int, Chain>()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var watchRegistered = false

    @Volatile
    var output: OutputKind = OutputKind.SPEAKER
        private set

    /** Действующий пресет текущего вывода (его читают кнопки EQ в UI). */
    @Volatile
    var preset: Preset = Preset.OFF
        private set

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshOutput()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshOutput()
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun keyFor(kind: OutputKind): String = "preset_${kind.name.lowercase()}"

    private fun presetFor(context: Context, kind: OutputKind): Preset {
        val sp = prefs(context)
        val raw = sp.getString(keyFor(kind), null) ?: sp.getString(LEGACY_KEY, null)
        val stored = runCatching { Preset.valueOf(raw ?: "") }.getOrDefault(Preset.OFF)
        // Эквалайзер — функция Pro: после деактивации лицензии пресет не применяется.
        return if (stored != Preset.OFF && !Pro.isPro(context)) Preset.OFF else stored
    }

    fun load(context: Context) {
        val app = context.applicationContext
        appContext = app
        registerDeviceWatch(app)
        output = detectOutput(app)
        preset = presetFor(app, output)
        Log.i(TAG, "loaded: output=${output.label}, preset=${preset.label}")
    }

    /** Пересчитать активный вывод и при смене маршрута применить его пресет. */
    @Synchronized
    fun refreshOutput() {
        val ctx = appContext ?: return
        val detected = detectOutput(ctx)
        val newPreset = presetFor(ctx, detected)
        if (detected != output || newPreset != preset) {
            val oldOutput = output
            output = detected
            preset = newPreset
            Log.i(
                TAG,
                "output ${oldOutput.name} -> ${output.name}, preset=${preset.label}",
            )
            chains.values.forEach { applyToChain(it) }
        }
    }

    fun setPreset(context: Context, p: Preset) {
        val app = context.applicationContext
        appContext = app
        if (p != Preset.OFF && !Pro.isPro(app)) {
            Log.i(TAG, "preset ${p.label} blocked: EngineX Pro required")
            return
        }
        output = detectOutput(app)
        preset = p
        prefs(app).edit()
            .putString(keyFor(output), p.name)
            .putString(LEGACY_KEY, p.name)
            .apply()
        Log.i(TAG, "preset[${output.label}]: ${p.label}")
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

    private fun registerDeviceWatch(ctx: Context) {
        if (watchRegistered || Build.VERSION.SDK_INT < 23) return
        synchronized(this) {
            if (watchRegistered) return
            try {
                val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
                am.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
                watchRegistered = true
            } catch (e: Exception) {
                Log.w(TAG, "device watch unavailable: ${e.message}")
            }
        }
    }

    private fun detectOutput(ctx: Context): OutputKind {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return OutputKind.SPEAKER
        if (Build.VERSION.SDK_INT >= 33) {
            val active = runCatching {
                val attrs = android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
                am.getAudioDevicesForAttributes(attrs)
            }.getOrNull()
            if (!active.isNullOrEmpty()) {
                for (d in active) classify(d.type)?.let { return it }
                return OutputKind.SPEAKER
            }
        }
        // До Android 13 активный маршрут для медиа не спросить: смотрим подключённые выводы.
        val types = runCatching {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
        }.getOrDefault(emptyList())
        if (types.any { classify(it) == OutputKind.BLUETOOTH }) return OutputKind.BLUETOOTH
        if (types.any { classify(it) == OutputKind.WIRED }) return OutputKind.WIRED
        return OutputKind.SPEAKER
    }

    private fun classify(type: Int): OutputKind? = when (type) {
        android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        android.media.AudioDeviceInfo.TYPE_BLE_HEADSET,
        android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER,
        android.media.AudioDeviceInfo.TYPE_HEARING_AID,
        -> OutputKind.BLUETOOTH

        android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
        android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        android.media.AudioDeviceInfo.TYPE_USB_HEADSET,
        android.media.AudioDeviceInfo.TYPE_USB_DEVICE,
        android.media.AudioDeviceInfo.TYPE_USB_ACCESSORY,
        android.media.AudioDeviceInfo.TYPE_AUX_LINE,
        android.media.AudioDeviceInfo.TYPE_LINE_ANALOG,
        android.media.AudioDeviceInfo.TYPE_LINE_DIGITAL,
        android.media.AudioDeviceInfo.TYPE_HDMI,
        android.media.AudioDeviceInfo.TYPE_DOCK,
        -> OutputKind.WIRED

        else -> null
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
            val activePreset = preset
            val on = activePreset != Preset.OFF
            c.eq?.enabled = on
            c.bass?.enabled = on
            c.loud?.enabled = on
            if (!on) return
            val (bassStrength, loudGain) = when (activePreset) {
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
                val db = when (activePreset) {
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
