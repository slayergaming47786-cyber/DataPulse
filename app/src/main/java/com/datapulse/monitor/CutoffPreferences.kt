package com.datapulse.monitor

import android.content.Context
import java.util.Calendar

enum class CutoffBlockMode {
    MOBILE_ONLY,
    ALL_INTERNET
}

data class CutoffConfig(
    val scheduleEnabled: Boolean,
    val year: Int,
    val month: Int,
    val dayOfMonth: Int,
    val hour: Int,
    val minute: Int,
    val blockMode: CutoffBlockMode,
    val repeatDaily: Boolean,
    val cutoffActive: Boolean,
    val nextTriggerMs: Long
)

class CutoffPreferences(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("datapulse_cutoff_prefs", Context.MODE_PRIVATE)

    fun load(): CutoffConfig {
        val nowCal = Calendar.getInstance()
        val modeName = prefs.getString(KEY_BLOCK_MODE, CutoffBlockMode.ALL_INTERNET.name)
        val mode = runCatching { CutoffBlockMode.valueOf(modeName ?: "") }
            .getOrDefault(CutoffBlockMode.ALL_INTERNET)
        return CutoffConfig(
            scheduleEnabled = prefs.getBoolean(KEY_SCHEDULE_ENABLED, false),
            year = prefs.getInt(KEY_YEAR, nowCal.get(Calendar.YEAR)),
            month = prefs.getInt(KEY_MONTH, nowCal.get(Calendar.MONTH)),
            dayOfMonth = prefs.getInt(KEY_DAY, nowCal.get(Calendar.DAY_OF_MONTH)),
            hour = prefs.getInt(KEY_HOUR, 23),
            minute = prefs.getInt(KEY_MINUTE, 45),
            blockMode = mode,
            repeatDaily = prefs.getBoolean(KEY_REPEAT_DAILY, false),
            cutoffActive = prefs.getBoolean(KEY_CUTOFF_ACTIVE, false),
            nextTriggerMs = prefs.getLong(KEY_NEXT_TRIGGER_MS, 0L)
        )
    }

    fun saveSchedule(
        enabled: Boolean,
        year: Int,
        month: Int,
        dayOfMonth: Int,
        hour: Int,
        minute: Int,
        blockMode: CutoffBlockMode,
        repeatDaily: Boolean,
        nextTriggerMs: Long
    ) {
        prefs.edit()
            .putBoolean(KEY_SCHEDULE_ENABLED, enabled)
            .putInt(KEY_YEAR, year)
            .putInt(KEY_MONTH, month)
            .putInt(KEY_DAY, dayOfMonth)
            .putInt(KEY_HOUR, hour)
            .putInt(KEY_MINUTE, minute)
            .putString(KEY_BLOCK_MODE, blockMode.name)
            .putBoolean(KEY_REPEAT_DAILY, repeatDaily)
            .putLong(KEY_NEXT_TRIGGER_MS, nextTriggerMs)
            .apply()
    }

    fun setDate(year: Int, month: Int, dayOfMonth: Int) {
        prefs.edit()
            .putInt(KEY_YEAR, year)
            .putInt(KEY_MONTH, month)
            .putInt(KEY_DAY, dayOfMonth)
            .apply()
    }

    fun setTime(hour: Int, minute: Int) {
        prefs.edit()
            .putInt(KEY_HOUR, hour)
            .putInt(KEY_MINUTE, minute)
            .apply()
    }

    fun setBlockMode(blockMode: CutoffBlockMode) {
        prefs.edit().putString(KEY_BLOCK_MODE, blockMode.name).apply()
    }

    fun setRepeatDaily(repeatDaily: Boolean) {
        prefs.edit().putBoolean(KEY_REPEAT_DAILY, repeatDaily).apply()
    }

    fun setCutoffActive(active: Boolean) {
        prefs.edit().putBoolean(KEY_CUTOFF_ACTIVE, active).apply()
    }

    fun setScheduleEnabled(enabled: Boolean, nextTriggerMs: Long = 0L) {
        prefs.edit()
            .putBoolean(KEY_SCHEDULE_ENABLED, enabled)
            .putLong(KEY_NEXT_TRIGGER_MS, nextTriggerMs)
            .apply()
    }

    companion object {
        private const val KEY_SCHEDULE_ENABLED = "schedule_enabled"
        private const val KEY_YEAR = "cutoff_year"
        private const val KEY_MONTH = "cutoff_month"
        private const val KEY_DAY = "cutoff_day"
        private const val KEY_HOUR = "cutoff_hour"
        private const val KEY_MINUTE = "cutoff_minute"
        private const val KEY_BLOCK_MODE = "block_mode"
        private const val KEY_REPEAT_DAILY = "repeat_daily"
        private const val KEY_CUTOFF_ACTIVE = "cutoff_active"
        private const val KEY_NEXT_TRIGGER_MS = "next_trigger_ms"
    }
}
