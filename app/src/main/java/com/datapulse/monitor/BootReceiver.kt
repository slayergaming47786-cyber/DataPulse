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
        val now = System.currentTimeMillis()
        val config = CutoffPreferences(appContext).load()

        if (config.scheduleEnabled) {
            val targetMs = if (config.nextTriggerMs > now) {
                config.nextTriggerMs
            } else if (config.repeatDaily) {
                CutoffScheduler.computeNextDailyTriggerMs(config.hour, config.minute, now)
            } else {
                0L
            }

            if (targetMs > now) {
                CutoffScheduler.scheduleAtExactDateTime(
                    appContext,
                    targetMs,
                    config.blockMode,
                    config.repeatDaily
                )
            } else {
                CutoffPreferences(appContext).setScheduleEnabled(false, 0L)
                if (VpnService.prepare(appContext) == null) {
                    CutoffPreferences(appContext).setCutoffActive(true)
                }
            }
        }

        if (CutoffPreferences(appContext).load().cutoffActive &&
            VpnService.prepare(appContext) == null
        ) {
            val serviceIntent = Intent(appContext, DataCutoffVpnService::class.java).apply {
                action = DataCutoffVpnService.ACTION_START_CUTOFF
            }
            ContextCompat.startForegroundService(appContext, serviceIntent)
        }

        val screenOnConfig = ScreenOnPreferences(appContext).load()
        if (screenOnConfig.active && screenOnConfig.untilMs > now) {
            KeepScreenOnService.startUntil(appContext, screenOnConfig.untilMs)
        } else if (screenOnConfig.active) {
            ScreenOnPreferences(appContext).setActive(false, 0L)
        }
    }
}
