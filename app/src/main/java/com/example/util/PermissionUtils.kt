package com.example.util

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.AlarmManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import com.example.service.ConnectivityGuardService

data class PermissionStatus(
    val accessibilityEnabled: Boolean = false,
    val batteryUnrestricted: Boolean = false,
    val writeSettingsGranted: Boolean = false,
    val exactAlarmsGranted: Boolean = true
) {
    val allGranted: Boolean
        get() = accessibilityEnabled && batteryUnrestricted && writeSettingsGranted && exactAlarmsGranted
}

object PermissionUtils {

    fun getPermissionStatus(context: Context): PermissionStatus = PermissionStatus(
        accessibilityEnabled = isAccessibilityServiceEnabled(context),
        batteryUnrestricted = isBatteryOptimizationIgnored(context),
        writeSettingsGranted = canWriteSystemSettings(context),
        exactAlarmsGranted = canScheduleExactAlarms(context)
    )

    fun allPermissionsGranted(context: Context): Boolean =
        getPermissionStatus(context).allGranted

    fun isAccessibilityServiceEnabled(context: Context): Boolean {
        val expectedComponent = ComponentName(context, ConnectivityGuardService::class.java)
        val expectedFlat = expectedComponent.flattenToString()
        val expectedShort = expectedComponent.flattenToShortString()

        val am = context.getSystemService(AccessibilityManager::class.java)
        if (am != null) {
            val enabledServices =
                am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            for (service in enabledServices) {
                val info = service.resolveInfo?.serviceInfo
                if (info != null &&
                    info.packageName == context.packageName &&
                    info.name == ConnectivityGuardService::class.java.name
                ) {
                    return true
                }
                val id = service.id
                if (id == expectedFlat || id == expectedShort) {
                    return true
                }
            }
        }

        val enabledSetting = try {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
        } catch (_: Exception) {
            null
        } ?: return false

        return enabledSetting
            .split(':')
            .any { entry ->
                val trimmed = entry.trim()
                trimmed.equals(expectedFlat, ignoreCase = true) ||
                    trimmed.equals(expectedShort, ignoreCase = true)
            }
    }

    fun isBatteryOptimizationIgnored(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java) ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun canWriteSystemSettings(context: Context): Boolean =
        Settings.System.canWrite(context)

    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = context.getSystemService(AlarmManager::class.java) ?: return true
        return am.canScheduleExactAlarms()
    }

    fun accessibilitySettingsIntent(): Intent =
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)

    fun batteryOptimizationIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}")
        )

    fun batteryOptimizationFallbackIntent(): Intent =
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)

    fun writeSettingsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_WRITE_SETTINGS,
            Uri.parse("package:${context.packageName}")
        )

    fun exactAlarmSettingsIntent(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(
                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        }
}
