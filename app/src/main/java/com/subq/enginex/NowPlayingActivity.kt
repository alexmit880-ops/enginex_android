package com.subq.enginex

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import coil.load
import com.google.common.util.concurrent.MoreExecutors

/** Полноэкранный now-playing в стиле Apple Music (аудио — через сервис). */
class NowPlayingActivity : Activity() {

    private var controller: MediaController? = null
    private lateinit var ivArt: ImageView
    private lateinit var tvTitle: TextView
    private lateinit var tvArtist: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var tvCur: TextView
    private lateinit var tvDur: TextView
    private lateinit var btnPlay: Button

    private val handler = Handler(Looper.getMainLooper())
    private var seekDragging = false
    private val ticker = object : Runnable {
        override fun run() {
            val c = controller
            if (c != null && !seekDragging) {
                val dur = c.duration
                if (dur > 0 && dur != C.TIME_UNSET) {
                    seekBar.max = dur.toInt()
                    seekBar.progress = c.currentPosition.toInt()
                    tvCur.text = formatTime(c.currentPosition)
                    tvDur.text = formatTime(dur)
                }
            }
            handler.postDelayed(this, 500)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            refreshMeta()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            btnPlay.text = if (isPlaying) "❚❚" else "▶"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_now_playing)

        ivArt = findViewById(R.id.iv_np_art)
        tvTitle = findViewById(R.id.tv_np_title)
        tvArtist = findViewById(R.id.tv_np_artist)
        seekBar = findViewById(R.id.seek_np)
        tvCur = findViewById(R.id.tv_np_cur)
        tvDur = findViewById(R.id.tv_np_dur)
        btnPlay = findViewById(R.id.btn_np_play)

        findViewById<Button>(R.id.btn_np_close).setOnClickListener { finish() }
        findViewById<Button>(R.id.btn_np_prev).setOnClickListener {
            controller?.seekToPreviousMediaItem()
        }
        findViewById<Button>(R.id.btn_np_next).setOnClickListener {
            controller?.seekToNextMediaItem()
        }
        btnPlay.setOnClickListener {
            val c = controller ?: return@setOnClickListener
            if (c.isPlaying) c.pause() else c.play()
        }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) = Unit
            override fun onStartTrackingTouch(bar: SeekBar?) {
                seekDragging = true
            }
            override fun onStopTrackingTouch(bar: SeekBar?) {
                seekDragging = false
                controller?.seekTo(bar?.progress?.toLong() ?: 0L)
            }
        })

        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val volumeBar = findViewById<SeekBar>(R.id.seek_np_volume)
        volumeBar.max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        volumeBar.progress = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        volumeBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, progress, 0)
                }
            }
            override fun onStartTrackingTouch(bar: SeekBar?) = Unit
            override fun onStopTrackingTouch(bar: SeekBar?) = Unit
        })

        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        future.addListener(
            {
                val c = future.get()
                controller = c
                c.addListener(playerListener)
                refreshMeta()
                btnPlay.text = if (c.isPlaying) "❚❚" else "▶"
                handler.post(ticker)
            },
            MoreExecutors.directExecutor(),
        )
    }

    private fun refreshMeta() {
        val c = controller ?: return
        val meta = c.mediaMetadata
        tvTitle.text = meta.title?.toString()?.ifBlank { null } ?: "—"
        tvArtist.text = meta.artist?.toString().orEmpty()
        val art = meta.artworkUri
        if (art != null) {
            ivArt.load(art) { crossfade(true) }
        } else {
            ivArt.setImageDrawable(null)
            ivArt.setBackgroundColor(android.graphics.Color.parseColor("#212121"))
        }
        btnPlay.text = if (c.isPlaying) "❚❚" else "▶"
    }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000).toInt()
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        controller?.removeListener(playerListener)
        controller?.release()
        controller = null
        super.onDestroy()
    }
}
