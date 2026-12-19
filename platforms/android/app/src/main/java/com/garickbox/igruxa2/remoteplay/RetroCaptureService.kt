package com.garickbox.igruxa2.remoteplay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

class RetroCaptureService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        ensureChannel()
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("IGRUXA · Трансляция на ТВ")
            .setContentText("Передача видео и звука игры по Wi-Fi")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notification)
        }
        val cb = pendingReady
        pendingReady = null
        cb?.let { Handler(Looper.getMainLooper()).post(it) }
        return START_NOT_STICKY
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(CHANNEL_ID, "ТВ-стрим", NotificationManager.IMPORTANCE_LOW).apply {
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(ch)
    }

    override fun onDestroy() {
        pendingReady = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "igruxa_tv_capture"
        private const val NOTIF_ID = 29041
        private const val ACTION_STOP = "com.garickbox.igruxa2.action.STOP_RETRO_CAPTURE"

        @Volatile
        private var pendingReady: (() -> Unit)? = null

        fun startAndAwait(context: Context, onReady: () -> Unit) {
            pendingReady = onReady
            val intent = Intent(context, RetroCaptureService::class.java)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            pendingReady = null
            runCatching {
                context.stopService(Intent(context, RetroCaptureService::class.java))
            }
        }
    }
}
