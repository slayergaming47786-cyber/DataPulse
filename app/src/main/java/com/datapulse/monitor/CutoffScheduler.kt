package com.datapulse.monitor

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.Calendar

object CutoffScheduler {

    private const val REQUEST_CODE_ALARM = 4001
    private const val REQUEST_CODE_RESTART = 4002

    fun canScheduleExact(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return am.canScheduleExactAlarms()
    }

    fun computeTriggerMs(
        year: Int,
        month: Int,
        dayOfMonth: Int,
        hour: Int,
        minute: Int
    ): Long {
        return Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month)
            set(Calendar.DAY_OF_MONTH, dayOfMonth)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    fun computeNextDailyTriggerMs(hour: Int, minute: Int, nowMs: Long = System.currentTimeMillis()): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= nowMs + 60_000L) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    fun scheduleAtExactDateTime(
        context: Context,
        triggerMs: Long,
        blockMode: CutoffBlockMode,
        repeatDaily: Boolean
    ): Long {
        val appContext = context.applicationContext
        val cal = Calendar.getInstance().apply { timeInMillis = triggerMs }
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val alarmIntent = createAlarmPendingIntent(
            appContext,
            REQUEST_CODE_ALARM,
            DataCutoffAlarmReceiver.ACTION_TRIGGER_CUTOFF
        )

        scheduleExactInternal(appContext, alarmManager, triggerMs, alarmIntent)

        CutoffPreferences(appContext).saveSchedule(
            enabled = true,
            year = cal.get(Calendar.YEAR),
            month = cal.get(Calendar.MONTH),
            dayOfMonth = cal.get(Calendar.DAY_OF_MONTH),
            hour = cal.get(Calendar.HOUR_OF_DAY),
            minute = cal.get(Calendar.MINUTE),
            blockMode = blockMode,
            repeatDaily = repeatDaily,
            nextTriggerMs = triggerMs
        )
        return triggerMs
    }

    fun scheduleImmediateRestart(context: Context, delayMs: Long = 500L) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val restartIntent = createAlarmPendingIntent(
            appContext,
            REQUEST_CODE_RESTART,
            DataCutoffAlarmReceiver.ACTION_RESTART_VPN
        )
        scheduleExactInternal(
            appContext,
            alarmManager,
            System.currentTimeMillis() + delayMs,
            restartIntent
        )
    }

    fun cancelSchedule(context: Context) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.cancel(
            createAlarmPendingIntent(
                appContext,
                REQUEST_CODE_ALARM,
                DataCutoffAlarmReceiver.ACTION_TRIGGER_CUTOFF
            )
        )
        CutoffPreferences(appContext).setScheduleEnabled(false, 0L)
    }

    private fun scheduleExactInternal(
        context: Context,
        alarmManager: AlarmManager,
        triggerMs: Long,
        pendingIntent: PendingIntent
    ) {
        if (canScheduleExact(context)) {
            val showIntent = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarmManager.setAlarmClock(
                AlarmManager.AlarmClockInfo(triggerMs, showIntent),
                pendingIntent
            )
        } else {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerMs,
                pendingIntent
            )
        }
    }

    private fun createAlarmPendingIntent(
        context: Context,
        requestCode: Int,
        action: String
    ): PendingIntent {
        val intent = Intent(context, DataCutoffAlarmReceiver::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
