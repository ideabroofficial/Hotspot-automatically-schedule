package com.example.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.example.ai.TileCoordinate
import com.example.ai.TileMappingResult
import org.json.JSONObject
import java.util.UUID
import kotlin.math.roundToLong

enum class TileTarget {
    HOTSPOT,
    MOBILE_DATA,
    AIRPLANE_MODE
}

enum class ScheduleOverrideMode {
    NONE,
    FORCE_ON,
    FORCE_OFF;

    companion object {
        fun fromString(raw: String?): ScheduleOverrideMode = when (raw) {
            FORCE_ON.name -> FORCE_ON
            FORCE_OFF.name -> FORCE_OFF
            else -> NONE
        }
    }
}

data class ScheduleConfig(
    val enabled: Boolean = false,
    val offMinutesOfDay: Int = 0, // 00:00 (12:00 AM)
    val onMinutesOfDay: Int = 360, // 06:00 (6:00 AM)
    val overrideMode: ScheduleOverrideMode = ScheduleOverrideMode.NONE
) {
    val offHour: Int get() = (offMinutesOfDay / 60).coerceIn(0, 23)
    val offMinute: Int get() = (offMinutesOfDay % 60).coerceIn(0, 59)
    val onHour: Int get() = (onMinutesOfDay / 60).coerceIn(0, 23)
    val onMinute: Int get() = (onMinutesOfDay % 60).coerceIn(0, 59)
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

    // -------------------------------------------------------------------------
    // Admin PIN, Schedule, Diagnostics & P2P Identity
    // -------------------------------------------------------------------------

    fun getAdminPin(): String =
        prefs.getString(KEY_ADMIN_PIN, DEFAULT_ADMIN_PIN)?.ifBlank { DEFAULT_ADMIN_PIN }
            ?: DEFAULT_ADMIN_PIN

    fun setAdminPin(pin: String) {
        val clean = pin.trim().ifBlank { DEFAULT_ADMIN_PIN }
        prefs.edit().putString(KEY_ADMIN_PIN, clean).apply()
    }

    fun verifyAdminPin(candidate: String): Boolean = candidate.trim() == getAdminPin()

    fun getScheduleConfig(): ScheduleConfig = ScheduleConfig(
        enabled = prefs.getBoolean(KEY_SCHEDULE_ENABLED, false),
        offMinutesOfDay = prefs.getInt(KEY_SCHEDULE_OFF_MIN, 0).coerceIn(0, 1439),
        onMinutesOfDay = prefs.getInt(KEY_SCHEDULE_ON_MIN, 360).coerceIn(0, 1439),
        overrideMode = ScheduleOverrideMode.fromString(
            prefs.getString(KEY_SCHEDULE_OVERRIDE, ScheduleOverrideMode.NONE.name)
        )
    )

    fun saveScheduleConfig(config: ScheduleConfig) {
        prefs.edit()
            .putBoolean(KEY_SCHEDULE_ENABLED, config.enabled)
            .putInt(KEY_SCHEDULE_OFF_MIN, config.offMinutesOfDay.coerceIn(0, 1439))
            .putInt(KEY_SCHEDULE_ON_MIN, config.onMinutesOfDay.coerceIn(0, 1439))
            .putString(KEY_SCHEDULE_OVERRIDE, config.overrideMode.name)
            .apply()
    }

    fun setScheduleOverrideMode(mode: ScheduleOverrideMode) {
        prefs.edit().putString(KEY_SCHEDULE_OVERRIDE, mode.name).apply()
    }

    fun getLastAiStatus(): String =
        prefs.getString(KEY_LAST_AI_STATUS, "Ready (Gemini 2.5 Flash)") ?: "Ready (Gemini 2.5 Flash)"

    fun setLastAiStatus(status: String) {
        prefs.edit().putString(KEY_LAST_AI_STATUS, status).apply()
    }

    fun getDeviceId(): String {
        val existing = prefs.getString(KEY_DEVICE_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val generated = "lg-${UUID.randomUUID().toString().take(8)}"
        prefs.edit().putString(KEY_DEVICE_ID, generated).apply()
        return generated
    }

    fun getDeviceName(): String {
        val saved = prefs.getString(KEY_DEVICE_NAME, null)
        if (!saved.isNullOrBlank()) return saved
        val model = Build.MODEL?.trim().orEmpty().ifBlank { "Android" }
        val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
        val label = if (manufacturer.isNotEmpty() && !model.lowercase().startsWith(manufacturer.lowercase())) {
            "${manufacturer.replaceFirstChar { it.uppercase() }} $model"
        } else {
            model
        }
        prefs.edit().putString(KEY_DEVICE_NAME, label).apply()
        return label
    }

    fun setDeviceName(name: String) {
        val clean = name.trim()
        if (clean.isNotEmpty()) {
            prefs.edit().putString(KEY_DEVICE_NAME, clean).apply()
        }
    }

    fun getP2pRoomCode(): String =
        prefs.getString(KEY_P2P_ROOM_CODE, DEFAULT_P2P_ROOM_CODE)?.ifBlank { DEFAULT_P2P_ROOM_CODE }
            ?: DEFAULT_P2P_ROOM_CODE

    fun setP2pRoomCode(code: String) {
        val clean = code.trim().ifBlank { DEFAULT_P2P_ROOM_CODE }
        prefs.edit().putString(KEY_P2P_ROOM_CODE, clean).apply()
    }

    fun getManualPeerAddresses(): List<String> {
        val raw = prefs.getString(KEY_MANUAL_PEERS, "") ?: ""
        return raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    fun addManualPeerAddress(address: String) {
        val clean = address.trim()
        if (clean.isEmpty()) return
        val updated = (getManualPeerAddresses() + clean).distinct().joinToString(",")
        prefs.edit().putString(KEY_MANUAL_PEERS, updated).apply()
    }

    // -------------------------------------------------------------------------
    // Tile Coordinate Mapping & Alarms
    // -------------------------------------------------------------------------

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

    fun exportSyncPayload(): JSONObject {
        val schedule = getScheduleConfig()
        return JSONObject()
            .put("deviceId", getDeviceId())
            .put("deviceName", getDeviceName())
            .put("masterEnabled", isMasterEnabled())
            .put("hotspotGuardEnabled", isHotspotGuardEnabled())
            .put("mobileDataGuardEnabled", isMobileDataGuardEnabled())
            .put("airplaneGuardEnabled", isAirplaneGuardEnabled())
            .put("hotspotDelayMinutes", getHotspotDelayMinutes().toDouble())
            .put("mobileDataDelayMinutes", getMobileDataDelayMinutes().toDouble())
            .put("airplaneDelayMinutes", getAirplaneDelayMinutes().toDouble())
            .put("scheduleEnabled", schedule.enabled)
            .put("scheduleOffMinutes", schedule.offMinutesOfDay)
            .put("scheduleOnMinutes", schedule.onMinutesOfDay)
            .put("scheduleOverride", schedule.overrideMode.name)
            .put("isCalibrated", isCalibrated())
            .put("lastAiStatus", getLastAiStatus())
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

        const val KEY_ADMIN_PIN = "admin_pin"
        const val KEY_SCHEDULE_ENABLED = "schedule_enabled"
        const val KEY_SCHEDULE_OFF_MIN = "schedule_off_min_of_day"
        const val KEY_SCHEDULE_ON_MIN = "schedule_on_min_of_day"
        const val KEY_SCHEDULE_OVERRIDE = "schedule_override_mode"
        const val KEY_LAST_AI_STATUS = "last_ai_status"
        const val KEY_DEVICE_ID = "p2p_device_id"
        const val KEY_DEVICE_NAME = "p2p_device_name"
        const val KEY_P2P_ROOM_CODE = "p2p_room_code"
        const val KEY_MANUAL_PEERS = "p2p_manual_peers"

        const val DEFAULT_ADMIN_PIN = "1234"
        const val DEFAULT_P2P_ROOM_CODE = "linkguard"

        const val DEFAULT_HOTSPOT_DELAY_MIN = 1.0f
        const val DEFAULT_MOBILE_DATA_DELAY_MIN = 1.0f
        const val DEFAULT_AIRPLANE_DELAY_MIN = 3.0f

        const val MIN_DELAY_MINUTES = 0.1f
        const val MAX_DELAY_MINUTES = 120.0f
        const val MIN_DELAY_MILLIS = 6_000L
    }
}
