package com.subq.enginex

import android.app.Activity
import android.content.ComponentName
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors

class MainActivity : Activity() {

    private var controller: MediaController? = null
    private var stations: List<Station> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val listView = findViewById<ListView>(R.id.list_stations)
        val status = findViewById<TextView>(R.id.status)
        val adapter = ArrayAdapter<Station>(
            this,
            android.R.layout.simple_list_item_1,
            mutableListOf(),
        )
        listView.adapter = adapter

        Thread {
            Catalog.ensureLoaded()
            stations = Catalog.somaFm + Catalog.radioTop
            runOnUiThread {
                adapter.clear()
                adapter.addAll(stations)
                adapter.notifyDataSetChanged()
                status.text = "Станций: ${stations.size} — тап = играть"
            }
        }.start()

        listView.setOnItemClickListener { _, _, position, _ ->
            val c = controller ?: return@setOnItemClickListener
            c.setMediaItems(stations.map { it.toMediaItem() }, position, 0)
            c.prepare()
            c.play()
            status.text = "Играет: ${stations[position].title}"
        }

        findViewById<Button>(R.id.btn_playpause).setOnClickListener {
            val c = controller ?: return@setOnClickListener
            if (c.isPlaying) c.pause() else c.play()
        }
        findViewById<Button>(R.id.btn_prev).setOnClickListener {
            controller?.seekToPreviousMediaItem()
        }
        findViewById<Button>(R.id.btn_next).setOnClickListener {
            controller?.seekToNextMediaItem()
        }
        findViewById<Button>(R.id.btn_stop).setOnClickListener {
            controller?.stop()
            status.text = "Остановлено"
        }

        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        future.addListener(
            {
                controller = future.get()
                status.text = "Подключено к плееру. Станций: ${stations.size}"
            },
            MoreExecutors.directExecutor(),
        )
    }

    override fun onDestroy() {
        controller?.release()
        controller = null
        super.onDestroy()
    }
}
