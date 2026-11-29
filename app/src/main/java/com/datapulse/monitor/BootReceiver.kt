package com.datapulse.monitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val appContext = context.applicationContext
        val config = CutoffPreferences(appContext).load()

        if (config.scheduleEnabled) {
            CutoffScheduler.scheduleAt(
                appContext,
                config.hour,
                config.minute,
                config.blockMode,
                config.repeatDaily
            )
        }

        if (config.cutoffActive && VpnService.prepare(appContext) == null) {
            val serviceIntent = Intent(appContext, DataCutoffVpnService::class.java).apply {
                action = DataCutoffVpnService.ACTION_START_CUTOFF
            }
            ContextCompat.startForegroundService(appContext, serviceIntent)
        }
    }
}
