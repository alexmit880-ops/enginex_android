package com.subq.enginex

import android.app.Activity
import android.content.ComponentName
import android.content.res.Configuration
import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.BaseAdapter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import android.app.AlertDialog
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
    private lateinit var lvQueue: ListView
    private lateinit var btnShuffle: Button
    private lateinit var btnRepeat: Button
    private lateinit var btnFav: Button
    private lateinit var btnQueue: Button
    private lateinit var queueSection: View
    private lateinit var rowTimes: View
    private lateinit var btnClose: Button
    private lateinit var npRoot: LinearLayout
    private lateinit var rowTransport: View
    private lateinit var rowVolume: View
    private lateinit var rowQueueBtn: View
    private var queueOpen = false
    private var queueItems: List<androidx.media3.common.MediaItem> = emptyList()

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
                    if (!queueOpen) {
                        seekBar.visibility = View.VISIBLE
                        rowTimes.visibility = View.VISIBLE
                    }
                } else if (!queueOpen) {
                    // прямой эфир: длительности нет - сикбар не нужен
                    seekBar.visibility = View.GONE
                    rowTimes.visibility = View.GONE
                }
            }
            handler.postDelayed(this, 500)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            // mediaMetadata сессии отстаёт на один трек - берём метаданные из события перехода
            refreshMeta(mediaItem?.mediaMetadata)
            if (queueOpen) {
                refreshQueue()
                updateQueueButtons()
            }
        }

        override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) {
            // радио: ICY-метаданные потока обновляют название текущего трека на лету
            android.util.Log.d(
                "EngineXNP",
                "metadata: title=${mediaMetadata.title} artist=${mediaMetadata.artist} album=${mediaMetadata.albumTitle}"
            )
            refreshMeta(mediaMetadata)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            btnPlay.text = if (isPlaying) "❚❚" else "▶"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_now_playing)

        ivArt = findViewById(R.id.iv_np_art)
        val artRadius = 24 * resources.displayMetrics.density
        ivArt.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: android.view.View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, artRadius)
            }
        }
        ivArt.clipToOutline = true
        tvTitle = findViewById(R.id.tv_np_title)
        tvArtist = findViewById(R.id.tv_np_artist)
        seekBar = findViewById(R.id.seek_np)
        tvCur = findViewById(R.id.tv_np_cur)
        tvDur = findViewById(R.id.tv_np_dur)
        btnPlay = findViewById(R.id.btn_np_play)
        lvQueue = findViewById(R.id.lv_queue)
        btnShuffle = findViewById(R.id.btn_shuffle)
        btnRepeat = findViewById(R.id.btn_repeat)
        btnFav = findViewById(R.id.btn_fav)
        btnQueue = findViewById(R.id.btn_np_queue)
        queueSection = findViewById(R.id.queue_section)
        rowTimes = findViewById(R.id.row_np_times)
        btnClose = findViewById(R.id.btn_np_close)
        npRoot = findViewById(R.id.np_root)
        rowTransport = findViewById(R.id.row_np_transport)
        rowVolume = findViewById(R.id.row_np_volume)
        rowQueueBtn = findViewById(R.id.row_np_queuebtn)
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            applyLandscapeNp()
        }
        lvQueue.adapter = QueueAdapter()
        lvQueue.setOnItemClickListener { _, _, position, _ ->
            val c = controller ?: return@setOnItemClickListener
            if (position in 0 until c.mediaItemCount) {
                c.seekTo(position, 0L)
                c.play()
            }
        }
        btnQueue.setOnClickListener { toggleQueue() }
        btnShuffle.setOnClickListener {
            val c = controller ?: return@setOnClickListener
            c.setShuffleModeEnabled(!c.shuffleModeEnabled)
            updateQueueButtons()
            refreshQueue()
        }
        btnRepeat.setOnClickListener {
            val c = controller ?: return@setOnClickListener
            c.setRepeatMode(
                when (c.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
            )
            updateQueueButtons()
        }
        btnFav.setOnClickListener { toggleCurrentFavorite() }
        findViewById<Button>(R.id.btn_lyrics).setOnClickListener { showLyrics() }
        findViewById<Button>(R.id.btn_np_stop).setOnClickListener {
            controller?.stop()
            finish()
        }

        btnClose.setOnClickListener { finish() }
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

    private inner class QueueAdapter : BaseAdapter() {
        override fun getCount(): Int = queueItems.size
        override fun getItem(position: Int): androidx.media3.common.MediaItem = queueItems[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@NowPlayingActivity).apply {
                orientation = LinearLayout.VERTICAL
                val d = resources.displayMetrics.density
                setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
            }
            row.removeAllViews()
            val item = queueItems[position]
            val meta = item.mediaMetadata
            val current = position == controller?.currentMediaItemIndex
            row.addView(TextView(this@NowPlayingActivity).apply {
                text = (if (current) "▶ " else "") +
                    meta.title?.toString().orEmpty().ifBlank { "Без названия" }
                setTextColor(if (current) 0xFFFB7185.toInt() else 0xFFFFFFFF.toInt())
                textSize = 15f
                maxLines = 1
                setSingleLine(true)
            })
            val artist = meta.artist?.toString().orEmpty()
            if (artist.isNotBlank()) {
                row.addView(TextView(this@NowPlayingActivity).apply {
                    text = artist
                    setTextColor(0xFF9AA0A6.toInt())
                    textSize = 12f
                    maxLines = 1
                    setSingleLine(true)
                })
            }
            return row
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun coverNormalDp(): Int {
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return if (land) minOf(300, maxOf(150, resources.configuration.screenHeightDp - 96)) else 300
    }

    /** Альбомная ориентация NP: обложка слева, управление справа - всё на экране. */
    private fun applyLandscapeNp() {
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, 0, dp(16), 0)
        }
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }

        fun move(v: View) {
            (v.parent as? ViewGroup)?.removeView(v)
        }
        val rightViews = listOf<View>(
            tvTitle, tvArtist, queueSection, seekBar, rowTimes,
            rowTransport, rowVolume, rowQueueBtn,
        )
        move(btnClose)
        move(ivArt)
        rightViews.forEach(::move)
        val cw = coverNormalDp()
        ivArt.layoutParams = LinearLayout.LayoutParams(dp(cw), dp(cw)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(14)
        }
        left.addView(btnClose)
        left.addView(ivArt)
        rightViews.forEach { right.addView(it) }
        npRoot.orientation = LinearLayout.HORIZONTAL
        npRoot.setPadding(dp(18), dp(10), dp(18), dp(10))
        npRoot.addView(left, 0)
        npRoot.addView(right, 1)
    }

    private fun toggleQueue() {
        queueOpen = !queueOpen
        queueSection.visibility = if (queueOpen) View.VISIBLE else View.GONE
        btnQueue.text = if (queueOpen) "⌄ Свернуть" else "☰ Очередь"
        val lp = ivArt.layoutParams as LinearLayout.LayoutParams
        if (queueOpen) {
            lp.width = dp(72); lp.height = dp(72)
            lp.gravity = Gravity.START
            lp.topMargin = dp(16)
            tvTitle.gravity = Gravity.START
            tvArtist.gravity = Gravity.START
            seekBar.visibility = View.GONE
            rowTimes.visibility = View.GONE
            refreshQueue()
            updateQueueButtons()
        } else {
            val cw = coverNormalDp(); lp.width = dp(cw); lp.height = dp(cw)
            lp.gravity = Gravity.CENTER_HORIZONTAL
            lp.topMargin = dp(28)
            tvTitle.gravity = Gravity.CENTER
            tvArtist.gravity = Gravity.CENTER
            val live = (controller?.duration ?: 0L) <= 0
            seekBar.visibility = if (live) View.GONE else View.VISIBLE
            rowTimes.visibility = if (live) View.GONE else View.VISIBLE
        }
        ivArt.layoutParams = lp
        ivArt.requestLayout()
    }

    private fun refreshQueue() {
        val c = controller ?: return
        queueItems = (0 until c.mediaItemCount).mapNotNull {
            runCatching { c.getMediaItemAt(it) }.getOrNull()
        }
        (lvQueue.adapter as? QueueAdapter)?.notifyDataSetChanged()
        lvQueue.setSelection(c.currentMediaItemIndex.coerceAtLeast(0))
    }

    private fun updateQueueButtons() {
        val c = controller ?: return
        val accent = 0xFFFB7185.toInt()
        val grey = 0xFF9AA0A6.toInt()
        btnShuffle.setTextColor(if (c.shuffleModeEnabled) accent else grey)
        btnRepeat.text = when (c.repeatMode) {
            Player.REPEAT_MODE_ONE -> "🔁 1"
            Player.REPEAT_MODE_ALL -> "🔁 Все"
            else -> "🔁 Повтор"
        }
        btnRepeat.setTextColor(if (c.repeatMode != Player.REPEAT_MODE_OFF) accent else grey)
        val fav = c.currentMediaItem?.mediaId?.let { Catalog.isFavorite(it) } == true
        btnFav.text = if (fav) "❤️ Нравится" else "🤍 Нравится"
        btnFav.setTextColor(if (fav) accent else grey)
    }

    private fun toggleCurrentFavorite() {
        val c = controller ?: return
        val item = c.currentMediaItem ?: return
        val meta = item.mediaMetadata
        val url = item.localConfiguration?.uri?.toString().orEmpty()
        if (url.isEmpty()) {
            Toast.makeText(this, "Недоступно для этого источника", Toast.LENGTH_SHORT).show()
            return
        }
        val st = Station(
            item.mediaId,
            meta.title?.toString().orEmpty(),
            meta.artist?.toString().orEmpty(),
            url,
            meta.artworkUri?.toString(),
        )
        Catalog.toggleFavorite(st)
        updateQueueButtons()
    }

    private fun showLyrics() {
        val c = controller ?: return
        val meta = c.currentMediaItem?.mediaMetadata ?: return
        val title = meta.title?.toString().orEmpty()
        val artist = meta.artist?.toString().orEmpty()
        val durSec = if (c.duration > 0) c.duration / 1000 else 0
        Thread {
            var text = ""
            try {
                val q = java.net.URLEncoder.encode(title, "UTF-8")
                val a = java.net.URLEncoder.encode(artist, "UTF-8")
                val urlStr = "https://lrclib.net/api/get?track_name=$q&artist_name=$a" +
                    if (durSec > 0) "&duration=$durSec" else ""
                val conn = (java.net.URL(urlStr).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 10000; readTimeout = 15000
                    setRequestProperty("User-Agent", "EngineXPlayer/1.0")
                }
                val body = conn.inputStream.bufferedReader().readText()
                val obj = org.json.JSONObject(body)
                var synced = obj.optString("syncedLyrics")
                synced = synced.replace(Regex("\\[\\d+:\\d+(\\.\\d+)?]"), "")
                    .replace(Regex("(?m)^\\[offset:.*]$"), "").trim()
                text = synced.ifBlank { obj.optString("plainLyrics").trim() }
            } catch (e: Exception) {
                text = ""
            }
            val shown = text.ifBlank { "Текст не найден" }
            runOnUiThread {
                AlertDialog.Builder(this)
                    .setTitle(title.ifBlank { "Текст песни" })
                    .setMessage(shown)
                    .setPositiveButton("Закрыть", null)
                    .show()
            }
        }.start()
    }

    private fun placeholderFor(title: String): android.graphics.drawable.GradientDrawable {
        val palette = intArrayOf(
            0xFF7C4DFF.toInt(), 0xFFFF2D55.toInt(), 0xFF00BFA5.toInt(), 0xFF0091EA.toInt(),
            0xFFFF6D00.toInt(), 0xFF00C853.toInt(), 0xFFD500F9.toInt(), 0xFFFF5722.toInt(),
        )
        val base = palette[Math.floorMod(title.hashCode(), palette.size)]
        fun blend(to: Int, r: Float): Int = android.graphics.Color.argb(
            255,
            (android.graphics.Color.red(base) * (1 - r) + android.graphics.Color.red(to) * r).toInt(),
            (android.graphics.Color.green(base) * (1 - r) + android.graphics.Color.green(to) * r).toInt(),
            (android.graphics.Color.blue(base) * (1 - r) + android.graphics.Color.blue(to) * r).toInt(),
        )
        val top = blend(android.graphics.Color.WHITE, 0.48f)
        val bottom = blend(android.graphics.Color.BLACK, 0.12f)
        return android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(top, bottom),
        ).apply {
            cornerRadius = 24 * resources.displayMetrics.density
            setStroke((1 * resources.displayMetrics.density).toInt(), 0x59FFFFFF.toInt())
        }
    }

    private fun refreshMeta(meta: androidx.media3.common.MediaMetadata? = null) {
        val c = controller ?: return
        val itemMeta = c.currentMediaItem?.mediaMetadata
        val meta = meta ?: itemMeta ?: c.mediaMetadata
        val titleStr = meta.title?.toString()?.ifBlank { null }
            ?: itemMeta?.title?.toString()?.ifBlank { null } ?: "—"
        tvTitle.text = titleStr
        tvArtist.text = meta.artist?.toString()?.ifBlank { null }
            ?: itemMeta?.artist?.toString().orEmpty()
        val art = meta.artworkUri ?: itemMeta?.artworkUri
        if (art != null) {
            ivArt.background = placeholderFor(titleStr)
            ivArt.load(art) {
                crossfade(true)
                error(placeholderFor(titleStr))
            }
        } else {
            ivArt.setImageDrawable(null)
            ivArt.background = placeholderFor(titleStr)
        }
        btnPlay.text = if (c.isPlaying) "❚❚" else "▶"
        if (queueOpen) {
            refreshQueue()
            updateQueueButtons()
        }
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
