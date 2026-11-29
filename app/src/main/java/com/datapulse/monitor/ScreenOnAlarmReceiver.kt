package com.datapulse.monitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class ScreenOnAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_STOP_SCREEN_ON) return
        KeepScreenOnService.stopNow(context)
    }

    companion object {
        const val ACTION_STOP_SCREEN_ON = "com.datapulse.monitor.ACTION_STOP_SCREEN_ON"
    }
}
