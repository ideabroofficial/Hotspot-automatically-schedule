package com.example.data

import android.content.Context
import android.content.SharedPreferences
import kotlin.math.roundToLong

class PrefsManager(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isMasterEnabled(): Boolean = prefs.getBoolean(KEY_MASTER_ENABLED, false)

    fun setMasterEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_MASTER_ENABLED, enabled).apply()
    }

    fun getHotspotDelayMinutes(): Float =
        prefs.getFloat(KEY_HOTSPOT_DELAY_MINUTES, DEFAULT_HOTSPOT_DELAY_MIN)
            .coerceIn(MIN_DELAY_MINUTES, MAX_DELAY_MINUTES)

    fun setHotspotDelayMinutes(minutes: Float) {
        prefs.edit()
            .putFloat(KEY_HOTSPOT_DELAY_MINUTES, minutes.coerceIn(MIN_DELAY_MINUTES, MAX_DELAY_MINUTES))
            .apply()
    }

    fun getMobileDataDelayMinutes(): Float =
        prefs.getFloat(KEY_MOBILE_DATA_DELAY_MINUTES, DEFAULT_MOBILE_DATA_DELAY_MIN)
            .coerceIn(MIN_DELAY_MINUTES, MAX_DELAY_MINUTES)

    fun setMobileDataDelayMinutes(minutes: Float) {
        prefs.edit()
            .putFloat(KEY_MOBILE_DATA_DELAY_MINUTES, minutes.coerceIn(MIN_DELAY_MINUTES, MAX_DELAY_MINUTES))
            .apply()
    }

    fun getAirplaneDelayMinutes(): Float =
        prefs.getFloat(KEY_AIRPLANE_DELAY_MINUTES, DEFAULT_AIRPLANE_DELAY_MIN)
            .coerceIn(MIN_DELAY_MINUTES, MAX_DELAY_MINUTES)

    fun setAirplaneDelayMinutes(minutes: Float) {
        prefs.edit()
            .putFloat(KEY_AIRPLANE_DELAY_MINUTES, minutes.coerceIn(MIN_DELAY_MINUTES, MAX_DELAY_MINUTES))
            .apply()
    }

    fun getHotspotDelayMillis(): Long = minutesToMillis(getHotspotDelayMinutes())

    fun getMobileDataDelayMillis(): Long = minutesToMillis(getMobileDataDelayMinutes())

    fun getAirplaneDelayMillis(): Long = minutesToMillis(getAirplaneDelayMinutes())

    fun wasAirplaneModeOn(): Boolean = prefs.getBoolean(KEY_LAST_AIRPLANE_ON, false)

    fun setWasAirplaneModeOn(isOn: Boolean) {
        prefs.edit().putBoolean(KEY_LAST_AIRPLANE_ON, isOn).apply()
    }

    private fun minutesToMillis(minutes: Float): Long =
        (minutes * 60_000f).roundToLong().coerceAtLeast(MIN_DELAY_MILLIS)

    companion object {
        const val PREFS_NAME = "connectivity_guard_prefs"
        const val KEY_MASTER_ENABLED = "master_enabled"
        const val KEY_HOTSPOT_DELAY_MINUTES = "hotspot_delay_minutes"
        const val KEY_MOBILE_DATA_DELAY_MINUTES = "mobile_data_delay_minutes"
        const val KEY_AIRPLANE_DELAY_MINUTES = "airplane_delay_minutes"
        const val KEY_LAST_AIRPLANE_ON = "last_airplane_on"

        const val DEFAULT_HOTSPOT_DELAY_MIN = 1.0f
        const val DEFAULT_MOBILE_DATA_DELAY_MIN = 1.0f
        const val DEFAULT_AIRPLANE_DELAY_MIN = 3.0f

        const val MIN_DELAY_MINUTES = 0.1f
        const val MAX_DELAY_MINUTES = 120.0f
        const val MIN_DELAY_MILLIS = 6_000L
    }
}
