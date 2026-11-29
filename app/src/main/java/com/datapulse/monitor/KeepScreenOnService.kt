package com.datapulse.monitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class KeepScreenOnService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            releaseAndStop()
            return START_NOT_STICKY
        }

        val config = ScreenOnPreferences(this).load()
        val now = System.currentTimeMillis()
        if (!config.active || config.untilMs <= now) {
            releaseAndStop()
            return START_NOT_STICKY
        }

        ensureNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        acquireWakeLock(config.untilMs - now)
        notifyUiStateChanged()
        return START_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun acquireWakeLock(durationMs: Long) {
        releaseWakeLock()
        if (durationMs <= 0L) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val wl = pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE,
            "DataPulse:KeepScreenOn"
        )
        wl.setReferenceCounted(false)
        wl.acquire(durationMs + 5_000L)
        wakeLock = wl
    }

    private fun releaseWakeLock() {
        val wl = wakeLock
        wakeLock = null
        if (wl != null && wl.isHeld) {
            runCatching { wl.release() }
        }
    }

    private fun releaseAndStop() {
        ScreenOnScheduler.cancelStopAlarm(this)
        releaseWakeLock()
        notifyUiStateChanged()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.screen_notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.screen_notif_channel_desc)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, KeepScreenOnService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shield_cutoff)
            .setContentTitle(getString(R.string.screen_notif_title))
            .setContentText(getString(R.string.screen_notif_body))
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.screen_stop_btn), stopIntent)
            .build()
    }

    private fun notifyUiStateChanged() {
        sendBroadcast(Intent(ACTION_SCREEN_ON_STATE_CHANGED).setPackage(packageName))
    }

    companion object {
        const val ACTION_START = "com.datapulse.monitor.ACTION_SCREEN_ON_START"
        const val ACTION_STOP = "com.datapulse.monitor.ACTION_SCREEN_ON_STOP"
        const val ACTION_SCREEN_ON_STATE_CHANGED =
            "com.datapulse.monitor.ACTION_SCREEN_ON_STATE_CHANGED"

        private const val CHANNEL_ID = "datapulse_screen_on_channel"
        private const val NOTIFICATION_ID = 7002

        fun startUntil(context: Context, untilMs: Long) {
            val appContext = context.applicationContext
            ScreenOnScheduler.scheduleStopAt(appContext, untilMs)
            val intent = Intent(appContext, KeepScreenOnService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(appContext, intent)
        }

        fun stopNow(context: Context) {
            val appContext = context.applicationContext
            ScreenOnScheduler.cancelStopAlarm(appContext)
            val intent = Intent(appContext, KeepScreenOnService::class.java).apply {
                action = ACTION_STOP
            }
            appContext.startService(intent)
            appContext.sendBroadcast(
                Intent(ACTION_SCREEN_ON_STATE_CHANGED).setPackage(appContext.packageName)
            )
        }
    }
}
