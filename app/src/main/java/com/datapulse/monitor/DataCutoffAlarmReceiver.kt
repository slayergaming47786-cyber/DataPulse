package com.datapulse.monitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat

class DataCutoffAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appContext = context.applicationContext
        val prefs = CutoffPreferences(appContext)
        val config = prefs.load()

        when (action) {
            ACTION_TRIGGER_CUTOFF -> {
                if (config.repeatDaily) {
                    val nextMs = CutoffScheduler.computeNextDailyTriggerMs(config.hour, config.minute)
                    CutoffScheduler.scheduleAtExactDateTime(
                        appContext,
                        nextMs,
                        config.blockMode,
                        repeatDaily = true
                    )
                } else {
                    prefs.setScheduleEnabled(false, 0L)
                }

                if (VpnService.prepare(appContext) != null) return

                prefs.setCutoffActive(true)
                val serviceIntent = Intent(appContext, DataCutoffVpnService::class.java).apply {
                    this.action = DataCutoffVpnService.ACTION_START_CUTOFF
                }
                ContextCompat.startForegroundService(appContext, serviceIntent)
            }
            ACTION_RESTART_VPN -> {
                if (!config.cutoffActive) return
                if (VpnService.prepare(appContext) != null) return
                val serviceIntent = Intent(appContext, DataCutoffVpnService::class.java).apply {
                    this.action = DataCutoffVpnService.ACTION_START_CUTOFF
                }
                ContextCompat.startForegroundService(appContext, serviceIntent)
            }
        }
    }

    companion object {
        const val ACTION_TRIGGER_CUTOFF = "com.datapulse.monitor.ACTION_TRIGGER_CUTOFF"
        const val ACTION_RESTART_VPN = "com.datapulse.monitor.ACTION_RESTART_VPN"
    }
}
