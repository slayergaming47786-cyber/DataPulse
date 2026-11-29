package com.datapulse.monitor

import android.content.Context
import java.util.Calendar

data class ScreenOnConfig(
    val active: Boolean,
    val year: Int,
    val month: Int,
    val dayOfMonth: Int,
    val hour: Int,
    val minute: Int,
    val untilMs: Long
)

class ScreenOnPreferences(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("datapulse_screen_on_prefs", Context.MODE_PRIVATE)

    fun load(): ScreenOnConfig {
        val defaultCal = Calendar.getInstance().apply {
            add(Calendar.HOUR_OF_DAY, 1)
        }
        return ScreenOnConfig(
            active = prefs.getBoolean(KEY_ACTIVE, false),
            year = prefs.getInt(KEY_YEAR, defaultCal.get(Calendar.YEAR)),
            month = prefs.getInt(KEY_MONTH, defaultCal.get(Calendar.MONTH)),
            dayOfMonth = prefs.getInt(KEY_DAY, defaultCal.get(Calendar.DAY_OF_MONTH)),
            hour = prefs.getInt(KEY_HOUR, defaultCal.get(Calendar.HOUR_OF_DAY)),
            minute = prefs.getInt(KEY_MINUTE, defaultCal.get(Calendar.MINUTE)),
            untilMs = prefs.getLong(KEY_UNTIL_MS, 0L)
        )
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

    fun saveActive(
        active: Boolean,
        year: Int,
        month: Int,
        dayOfMonth: Int,
        hour: Int,
        minute: Int,
        untilMs: Long
    ) {
        prefs.edit()
            .putBoolean(KEY_ACTIVE, active)
            .putInt(KEY_YEAR, year)
            .putInt(KEY_MONTH, month)
            .putInt(KEY_DAY, dayOfMonth)
            .putInt(KEY_HOUR, hour)
            .putInt(KEY_MINUTE, minute)
            .putLong(KEY_UNTIL_MS, untilMs)
            .apply()
    }

    fun setActive(active: Boolean, untilMs: Long = 0L) {
        prefs.edit()
            .putBoolean(KEY_ACTIVE, active)
            .putLong(KEY_UNTIL_MS, untilMs)
            .apply()
    }

    companion object {
        private const val KEY_ACTIVE = "screen_on_active"
        private const val KEY_YEAR = "screen_on_year"
        private const val KEY_MONTH = "screen_on_month"
        private const val KEY_DAY = "screen_on_day"
        private const val KEY_HOUR = "screen_on_hour"
        private const val KEY_MINUTE = "screen_on_minute"
        private const val KEY_UNTIL_MS = "screen_on_until_ms"
    }
}
