package com.example.receiver

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.VisibleForTesting
import com.example.data.PrefsManager
import com.example.data.ScheduleConfig
import com.example.data.ScheduleOverrideMode
import com.example.util.PermissionUtils
import java.util.Calendar
import java.util.Locale

object ScheduleManager {

    const val ACTION_SCHEDULE_OFF = "com.example.action.SCHEDULE_OFF"
    const val ACTION_SCHEDULE_ON = "com.example.action.SCHEDULE_ON"

    private const val REQ_SCHEDULE_OFF = 2001
    private const val REQ_SCHEDULE_ON = 2002

    fun updateSchedule(
        context: Context,
        config: ScheduleConfig,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        val normalized = config.copy(overrideMode = ScheduleOverrideMode.NONE)
        prefs.saveScheduleConfig(normalized)

        if (!normalized.enabled) {
            cancelScheduleAlarms(appContext)
            return
        }

        rescheduleAlarms(appContext, nowMillis)

        val insideOff = isInsideOffWindow(
            nowMinutesOfDay = currentMinutesOfDay(nowMillis),
            offMinutes = normalized.offMinutesOfDay,
            onMinutes = normalized.onMinutesOfDay
        )

        if (insideOff) {
            prefs.setMasterEnabled(false)
            AutomationScheduler.onMasterToggleChanged(appContext, false)
        } else if (canActivateGuard(appContext)) {
            prefs.setMasterEnabled(true)
            AutomationScheduler.onMasterToggleChanged(appContext, true)
        }
    }

    fun forceTurnOffNow(context: Context) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        prefs.setScheduleOverrideMode(ScheduleOverrideMode.FORCE_OFF)
        prefs.setMasterEnabled(false)
        AutomationScheduler.onMasterToggleChanged(appContext, false)
        if (prefs.getScheduleConfig().enabled) {
            rescheduleAlarms(appContext)
        }
    }

    fun forceTurnOnNow(context: Context): Boolean {
        val appContext = context.applicationContext
        if (!canActivateGuard(appContext)) {
            return false
        }
        val prefs = PrefsManager(appContext)
        prefs.setScheduleOverrideMode(ScheduleOverrideMode.FORCE_ON)
        prefs.setMasterEnabled(true)
        AutomationScheduler.onMasterToggleChanged(appContext, true)
        if (prefs.getScheduleConfig().enabled) {
            rescheduleAlarms(appContext)
        }
        return true
    }

    fun onScheduleOffFired(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        val config = prefs.getScheduleConfig()
        if (!config.enabled) return

        prefs.setScheduleOverrideMode(ScheduleOverrideMode.NONE)
        prefs.setMasterEnabled(false)
        AutomationScheduler.onMasterToggleChanged(appContext, false)
        rescheduleAlarms(appContext, nowMillis + 1_000L)
    }

    fun onScheduleOnFired(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        val config = prefs.getScheduleConfig()
        if (!config.enabled) return

        prefs.setScheduleOverrideMode(ScheduleOverrideMode.NONE)
        if (canActivateGuard(appContext)) {
            prefs.setMasterEnabled(true)
            AutomationScheduler.onMasterToggleChanged(appContext, true)
        }
        rescheduleAlarms(appContext, nowMillis + 1_000L)
    }

    fun rescheduleAlarms(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        val config = prefs.getScheduleConfig()
        if (!config.enabled) {
            cancelScheduleAlarms(appContext)
            return
        }

        val offTriggerAt = computeNextOccurrenceMillis(nowMillis, config.offMinutesOfDay)
        val onTriggerAt = computeNextOccurrenceMillis(nowMillis, config.onMinutesOfDay)

        scheduleExactRtcAlarm(appContext, ACTION_SCHEDULE_OFF, REQ_SCHEDULE_OFF, offTriggerAt)
        scheduleExactRtcAlarm(appContext, ACTION_SCHEDULE_ON, REQ_SCHEDULE_ON, onTriggerAt)
    }

    fun cancelScheduleAlarms(context: Context) {
        cancelExactRtcAlarm(context, ACTION_SCHEDULE_OFF, REQ_SCHEDULE_OFF)
        cancelExactRtcAlarm(context, ACTION_SCHEDULE_ON, REQ_SCHEDULE_ON)
    }

    fun isInsideOffWindow(
        nowMinutesOfDay: Int,
        offMinutes: Int,
        onMinutes: Int
    ): Boolean {
        if (offMinutes == onMinutes) return false
        return if (offMinutes < onMinutes) {
            nowMinutesOfDay in offMinutes until onMinutes
        } else {
            nowMinutesOfDay >= offMinutes || nowMinutesOfDay < onMinutes
        }
    }

    fun computeNextOccurrenceMillis(nowMillis: Long, minutesOfDay: Int): Long {
        val clamped = minutesOfDay.coerceIn(0, 1439)
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, clamped / 60)
            set(Calendar.MINUTE, clamped % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= nowMillis) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    fun currentMinutesOfDay(nowMillis: Long = System.currentTimeMillis()): Int {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
        return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
    }

    fun formatTimeOfDay(minutesOfDay: Int): String {
        val clamped = minutesOfDay.coerceIn(0, 1439)
        val hour24 = clamped / 60
        val minute = clamped % 60
        val amPm = if (hour24 < 12) "AM" else "PM"
        val hour12 = when {
            hour24 == 0 -> 12
            hour24 > 12 -> hour24 - 12
            else -> hour24
        }
        return String.format(Locale.US, "%02d:%02d %s", hour12, minute, amPm)
    }

    private fun canActivateGuard(context: Context): Boolean {
        val override = AutomationScheduler.permissionCheckOverride
        return override?.invoke(context) ?: PermissionUtils.allPermissionsGranted(context)
    }

    private fun scheduleExactRtcAlarm(
        context: Context,
        action: String,
        requestCode: Int,
        triggerAtMillis: Long
    ) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(context, StateMonitorReceiver::class.java).apply {
            this.action = action
        }
        val pi = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        try {
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            if (canExact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
            }
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
        }
    }

    private fun cancelExactRtcAlarm(context: Context, action: String, requestCode: Int) {
        val am = context.getSystemService(AlarmManager::class.java)
        val intent = Intent(context, StateMonitorReceiver::class.java).apply {
            this.action = action
        }
        val pi = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pi != null) {
            am?.cancel(pi)
            pi.cancel()
        }
    }

    @VisibleForTesting
    internal fun hasScheduleOffAlarm(context: Context): Boolean =
        PendingIntent.getBroadcast(
            context,
            REQ_SCHEDULE_OFF,
            Intent(context, StateMonitorReceiver::class.java).apply { action = ACTION_SCHEDULE_OFF },
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        ) != null

    @VisibleForTesting
    internal fun hasScheduleOnAlarm(context: Context): Boolean =
        PendingIntent.getBroadcast(
            context,
            REQ_SCHEDULE_ON,
            Intent(context, StateMonitorReceiver::class.java).apply { action = ACTION_SCHEDULE_ON },
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        ) != null
}
