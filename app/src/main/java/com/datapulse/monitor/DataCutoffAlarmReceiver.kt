package com.datapulse.monitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat

class DataCutoffAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_TRIGGER_CUTOFF) return
        val appContext = context.applicationContext
        val prefs = CutoffPreferences(appContext)
        val config = prefs.load()

        if (config.repeatDaily) {
            CutoffScheduler.scheduleAt(
                appContext,
                config.hour,
                config.minute,
                config.blockMode,
                repeatDaily = true,
                minDelayMs = 60_000L
            )
        } else {
            prefs.setScheduleEnabled(false, 0L)
        }

        // Only start VPN if the user already granted VPN consent when arming the schedule.
        if (VpnService.prepare(appContext) != null) return

        prefs.setCutoffActive(true)
        val serviceIntent = Intent(appContext, DataCutoffVpnService::class.java).apply {
            action = DataCutoffVpnService.ACTION_START_CUTOFF
        }
        ContextCompat.startForegroundService(appContext, serviceIntent)
    }

    companion object {
        const val ACTION_TRIGGER_CUTOFF = "com.datapulse.monitor.ACTION_TRIGGER_CUTOFF"
    }
}
