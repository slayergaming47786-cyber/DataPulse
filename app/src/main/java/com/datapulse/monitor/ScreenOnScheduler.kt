package com.datapulse.monitor

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.util.Calendar

object ScreenOnScheduler {

    private const val REQUEST_CODE_STOP_SCREEN_ON = 5001

    fun scheduleStopAt(context: Context, untilMs: Long) {
        val appContext = context.applicationContext
        val cal = Calendar.getInstance().apply { timeInMillis = untilMs }
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val stopIntent = createStopPendingIntent(appContext)

        if (CutoffScheduler.canScheduleExact(appContext)) {
            val showIntent = PendingIntent.getActivity(
                appContext,
                0,
                Intent(appContext, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarmManager.setAlarmClock(
                AlarmManager.AlarmClockInfo(untilMs, showIntent),
                stopIntent
            )
        } else {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                untilMs,
                stopIntent
            )
        }

        ScreenOnPreferences(appContext).saveActive(
            active = true,
            year = cal.get(Calendar.YEAR),
            month = cal.get(Calendar.MONTH),
            dayOfMonth = cal.get(Calendar.DAY_OF_MONTH),
            hour = cal.get(Calendar.HOUR_OF_DAY),
            minute = cal.get(Calendar.MINUTE),
            untilMs = untilMs
        )
    }

    fun cancelStopAlarm(context: Context) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.cancel(createStopPendingIntent(appContext))
        ScreenOnPreferences(appContext).setActive(false, 0L)
    }

    private fun createStopPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, ScreenOnAlarmReceiver::class.java).apply {
            action = ScreenOnAlarmReceiver.ACTION_STOP_SCREEN_ON
        }
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_STOP_SCREEN_ON,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
