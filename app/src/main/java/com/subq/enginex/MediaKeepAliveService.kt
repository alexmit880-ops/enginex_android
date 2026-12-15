package com.subq.enginex

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.session.MediaController
import android.media.session.MediaSession
import android.os.IBinder
import android.util.Log

/**
 * Foreground mediaPlayback-сервис: держит процесс и MediaSession живыми,
 * когда CarActivity скрыта (HyperOS иначе убивает плеер), и показывает
 * MediaStyle-уведомление. Управление идёт через MediaController по токену
 * сессии, поэтому кнопки уведомления и виджета AA работают одинаково.
 */
class MediaKeepAliveService : Service() {

    private var controller: MediaController? = null
    private var token: MediaSession.Token? = null
    private var title: String = "EngineX Video"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Воспроизведение", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        (intent?.getParcelableExtra("token") as? MediaSession.Token)?.let {
            token = it
            controller = MediaController(this, it)
        }
        intent?.getStringExtra("title")?.let { title = it }
        when (intent?.getStringExtra("cmd")) {
            "play" -> controller?.transportControls?.play()
            "pause" -> controller?.transportControls?.pause()
            "next" -> controller?.transportControls?.skipToNext()
            "prev" -> controller?.transportControls?.skipToPrevious()
            else -> try {
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    startForeground(
                        NOTIF_ID,
                        buildNotification(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                    )
                } else {
                    startForeground(NOTIF_ID, buildNotification())
                }
            } catch (e: Exception) {
                Log.e(TAG, "startForeground failed: ${e.message}")
            }
        }
        return START_STICKY
    }

    private fun action(code: Int, cmd: String, icon: Int, label: String): Notification.Action {
        val pi = PendingIntent.getService(
            this,
            code,
            Intent(this, MediaKeepAliveService::class.java).putExtra("cmd", cmd),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, icon),
            label,
            pi,
        ).build()
    }

    private fun buildNotification(): Notification {
        val contentIntent = packageManager.getLaunchIntentForPackage(packageName)
            ?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE) }
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText("EngineX Video")
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .addAction(action(1, "prev", android.R.drawable.ic_media_previous, "Назад"))
            .addAction(action(2, "play", android.R.drawable.ic_media_play, "Играть"))
            .addAction(action(3, "pause", android.R.drawable.ic_media_pause, "Пауза"))
            .addAction(action(4, "next", android.R.drawable.ic_media_next, "Вперёд"))
        token?.let {
            builder.style = Notification.MediaStyle()
                .setMediaSession(it)
                .setShowActionsInCompactView(0, 1, 3)
        }
        return builder.build()
    }

    override fun onDestroy() {
        controller = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "EngineXKeepAlive"
        private const val CHANNEL = "enginex_playback"
        private const val NOTIF_ID = 1001
    }
}
