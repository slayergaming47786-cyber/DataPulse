package com.datapulse.monitor

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.Calendar

object CutoffScheduler {

    private const val REQUEST_CODE_ALARM = 4001

    fun canScheduleExact(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return am.canScheduleExactAlarms()
    }

    fun computeNextTriggerMs(
        hour: Int,
        minute: Int,
        nowMs: Long = System.currentTimeMillis(),
        minDelayMs: Long = 0L
    ): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= nowMs + minDelayMs) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    fun scheduleAt(
        context: Context,
        hour: Int,
        minute: Int,
        blockMode: CutoffBlockMode,
        repeatDaily: Boolean,
        minDelayMs: Long = 0L
    ): Long {
        val appContext = context.applicationContext
        val triggerMs = computeNextTriggerMs(hour, minute, minDelayMs = minDelayMs)
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val alarmIntent = createAlarmPendingIntent(appContext)

        if (canScheduleExact(appContext)) {
            val showIntent = PendingIntent.getActivity(
                appContext,
                0,
                Intent(appContext, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarmManager.setAlarmClock(
                AlarmManager.AlarmClockInfo(triggerMs, showIntent),
                alarmIntent
            )
        } else {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerMs,
                alarmIntent
            )
        }

        CutoffPreferences(appContext).saveSchedule(
            enabled = true,
            hour = hour,
            minute = minute,
            blockMode = blockMode,
            repeatDaily = repeatDaily,
            nextTriggerMs = triggerMs
        )
        return triggerMs
    }

    fun cancelSchedule(context: Context) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.cancel(createAlarmPendingIntent(appContext))
        CutoffPreferences(appContext).setScheduleEnabled(false, 0L)
    }

    private fun createAlarmPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, DataCutoffAlarmReceiver::class.java).apply {
            action = DataCutoffAlarmReceiver.ACTION_TRIGGER_CUTOFF
        }
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_ALARM,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
