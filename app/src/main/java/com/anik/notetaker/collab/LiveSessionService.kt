package com.anik.notetaker.collab

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import com.anik.notetaker.MainActivity
import com.anik.notetaker.R

/**
 * Keeps the network alive while a shared notebook is open. Without a foreground service Android
 * blocks the app's network a few seconds after switching to another app, which drops the session.
 */
class LiveSessionService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            PendingIntent.FLAG_IMMUTABLE,
        )
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Live session", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentTitle("Live session is on")
            .setContentText("Your shared notebook stays connected")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        runCatching { startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) }
            .onFailure { Log.w("NoteTaker", "live session service", it); stopSelf() }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) = stopSelf()

    companion object {
        private const val CHANNEL = "live_session"
        private const val ID = 41

        /** Call while the app is on screen (a plain start is only allowed from the foreground). */
        fun start(context: Context) {
            runCatching { context.startService(Intent(context, LiveSessionService::class.java)) }
                .onFailure { Log.w("NoteTaker", "live session service start", it) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, LiveSessionService::class.java)) }
        }
    }
}
