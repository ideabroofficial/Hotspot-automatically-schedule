package com.example.data

import android.content.Context
import android.content.SharedPreferences
import com.example.ai.TileCoordinate
import com.example.ai.TileMappingResult
import kotlin.math.roundToLong

enum class TileTarget {
    HOTSPOT,
    MOBILE_DATA,
    AIRPLANE_MODE
}

class PrefsManager(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isMasterEnabled(): Boolean = prefs.getBoolean(KEY_MASTER_ENABLED, false)

    fun setMasterEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_MASTER_ENABLED, enabled).apply()
    }

    fun isHotspotGuardEnabled(): Boolean = prefs.getBoolean(KEY_HOTSPOT_GUARD_ENABLED, true)

    fun setHotspotGuardEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HOTSPOT_GUARD_ENABLED, enabled).apply()
    }

    fun isMobileDataGuardEnabled(): Boolean = prefs.getBoolean(KEY_MOBILE_DATA_GUARD_ENABLED, true)

    fun setMobileDataGuardEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_MOBILE_DATA_GUARD_ENABLED, enabled).apply()
    }

    fun isAirplaneGuardEnabled(): Boolean = prefs.getBoolean(KEY_AIRPLANE_GUARD_ENABLED, true)

    fun setAirplaneGuardEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AIRPLANE_GUARD_ENABLED, enabled).apply()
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

    fun needsAiRecalibration(): Boolean = prefs.getBoolean(KEY_NEEDS_AI_RECALIBRATION, false)

    fun setNeedsAiRecalibration(needs: Boolean) {
        prefs.edit().putBoolean(KEY_NEEDS_AI_RECALIBRATION, needs).apply()
    }

    fun saveTileMapping(result: TileMappingResult) {
        val editor = prefs.edit()
        result.hotspot?.let { writeCoord(editor, TileTarget.HOTSPOT, it) }
        result.mobileData?.let { writeCoord(editor, TileTarget.MOBILE_DATA, it) }
        result.airplaneMode?.let { writeCoord(editor, TileTarget.AIRPLANE_MODE, it) }
        if (result.hasAny) {
            editor.putLong(KEY_CALIBRATED_AT, System.currentTimeMillis())
        }
        editor.apply()
    }

    fun saveTileCoordinate(target: TileTarget, coordinate: TileCoordinate) {
        val editor = prefs.edit()
        writeCoord(editor, target, coordinate)
        editor.putLong(KEY_CALIBRATED_AT, System.currentTimeMillis())
        editor.apply()
    }

    fun getTileCoordinate(target: TileTarget): TileCoordinate? {
        val prefix = targetKeyPrefix(target)
        val x = prefs.getInt("${prefix}_x", -1)
        val y = prefs.getInt("${prefix}_y", -1)
        if (x <= 0 || y <= 0) return null
        val page = prefs.getInt("${prefix}_page", 0)
        return TileCoordinate(x = x, y = y, page = page)
    }

    fun isCalibrated(): Boolean {
        if (prefs.getLong(KEY_CALIBRATED_AT, 0L) <= 0L) return false
        return getTileCoordinate(TileTarget.HOTSPOT) != null ||
            getTileCoordinate(TileTarget.MOBILE_DATA) != null ||
            getTileCoordinate(TileTarget.AIRPLANE_MODE) != null
    }

    fun getPendingAlarmTriggerAt(target: TileTarget): Long =
        prefs.getLong(pendingAlarmKey(target), 0L)

    fun setPendingAlarmTriggerAt(target: TileTarget, triggerAtElapsed: Long) {
        prefs.edit().putLong(pendingAlarmKey(target), triggerAtElapsed).apply()
    }

    fun clearAllPendingAlarms() {
        prefs.edit()
            .putLong(pendingAlarmKey(TileTarget.HOTSPOT), 0L)
            .putLong(pendingAlarmKey(TileTarget.MOBILE_DATA), 0L)
            .putLong(pendingAlarmKey(TileTarget.AIRPLANE_MODE), 0L)
            .apply()
    }

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    private fun writeCoord(
        editor: SharedPreferences.Editor,
        target: TileTarget,
        coordinate: TileCoordinate
    ) {
        val prefix = targetKeyPrefix(target)
        editor.putInt("${prefix}_x", coordinate.x)
        editor.putInt("${prefix}_y", coordinate.y)
        editor.putInt("${prefix}_page", coordinate.page)
    }

    private fun targetKeyPrefix(target: TileTarget): String = when (target) {
        TileTarget.HOTSPOT -> "tile_hotspot"
        TileTarget.MOBILE_DATA -> "tile_mobile_data"
        TileTarget.AIRPLANE_MODE -> "tile_airplane"
    }

    private fun pendingAlarmKey(target: TileTarget): String = when (target) {
        TileTarget.HOTSPOT -> "pending_alarm_hotspot"
        TileTarget.MOBILE_DATA -> "pending_alarm_mobile_data"
        TileTarget.AIRPLANE_MODE -> "pending_alarm_airplane"
    }

    private fun minutesToMillis(minutes: Float): Long =
        (minutes * 60_000f).roundToLong().coerceAtLeast(MIN_DELAY_MILLIS)

    companion object {
        const val PREFS_NAME = "connectivity_guard_prefs"
        const val KEY_MASTER_ENABLED = "master_enabled"
        const val KEY_HOTSPOT_GUARD_ENABLED = "hotspot_guard_enabled"
        const val KEY_MOBILE_DATA_GUARD_ENABLED = "mobile_data_guard_enabled"
        const val KEY_AIRPLANE_GUARD_ENABLED = "airplane_guard_enabled"
        const val KEY_HOTSPOT_DELAY_MINUTES = "hotspot_delay_minutes"
        const val KEY_MOBILE_DATA_DELAY_MINUTES = "mobile_data_delay_minutes"
        const val KEY_AIRPLANE_DELAY_MINUTES = "airplane_delay_minutes"
        const val KEY_LAST_AIRPLANE_ON = "last_airplane_on"
        const val KEY_NEEDS_AI_RECALIBRATION = "needs_ai_recalibration"
        const val KEY_CALIBRATED_AT = "calibrated_at"

        const val DEFAULT_HOTSPOT_DELAY_MIN = 1.0f
        const val DEFAULT_MOBILE_DATA_DELAY_MIN = 1.0f
        const val DEFAULT_AIRPLANE_DELAY_MIN = 3.0f

        const val MIN_DELAY_MINUTES = 0.1f
        const val MAX_DELAY_MINUTES = 120.0f
        const val MIN_DELAY_MILLIS = 6_000L
    }
}
