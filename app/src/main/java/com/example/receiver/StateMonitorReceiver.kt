package com.example.receiver

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import com.example.data.PrefsManager
import com.example.data.TileTarget
import com.example.service.ConnectivityGuardService
import com.example.util.PermissionUtils
import com.example.util.SystemStateUtils

class StateMonitorReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appContext = context.applicationContext

        when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            ACTION_QUICKBOOT_POWERON,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                AutomationScheduler.onBootOrUpdate(appContext)
            }

            Intent.ACTION_AIRPLANE_MODE_CHANGED -> {
                val isNowOn = if (intent.hasExtra("state")) {
                    intent.getBooleanExtra("state", false)
                } else {
                    SystemStateUtils.isAirplaneModeOn(appContext)
                }
                AutomationScheduler.onAirplaneModeChanged(appContext, isNowOn)
            }

            SystemStateUtils.ACTION_WIFI_AP_STATE_CHANGED -> {
                val apState = intent.getIntExtra(SystemStateUtils.EXTRA_WIFI_AP_STATE, -1)
                when (apState) {
                    SystemStateUtils.WIFI_AP_STATE_ENABLED ->
                        AutomationScheduler.onHotspotStateChanged(appContext, isEnabled = true)
                    SystemStateUtils.WIFI_AP_STATE_DISABLED ->
                        AutomationScheduler.onHotspotStateChanged(appContext, isEnabled = false)
                    else ->
                        AutomationScheduler.evaluateHotspotState(appContext)
                }
            }

            @Suppress("DEPRECATION")
            android.net.ConnectivityManager.CONNECTIVITY_ACTION -> {
                AutomationScheduler.evaluateMobileDataState(appContext)
            }

            AutomationScheduler.ACTION_ALARM_HOTSPOT -> {
                acquireBriefWakeLock(appContext)
                AutomationScheduler.onHotspotAlarmFired(appContext)
            }

            AutomationScheduler.ACTION_ALARM_MOBILE_DATA -> {
                acquireBriefWakeLock(appContext)
                AutomationScheduler.onMobileDataAlarmFired(appContext)
            }

            AutomationScheduler.ACTION_ALARM_AIRPLANE -> {
                acquireBriefWakeLock(appContext)
                AutomationScheduler.onAirplaneAlarmFired(appContext)
            }

            Intent.ACTION_USER_PRESENT -> {
                AutomationScheduler.onUserPresent(appContext)
            }

            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> {
                ScheduleManager.rescheduleAlarms(appContext)
            }

            ScheduleManager.ACTION_SCHEDULE_OFF -> {
                acquireBriefWakeLock(appContext)
                ScheduleManager.onScheduleOffFired(appContext)
            }

            ScheduleManager.ACTION_SCHEDULE_ON -> {
                acquireBriefWakeLock(appContext)
                ScheduleManager.onScheduleOnFired(appContext)
            }
        }
    }

    private fun acquireBriefWakeLock(context: Context) {
        try {
            val pm = context.getSystemService(PowerManager::class.java) ?: return
            val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LinkGuard:AlarmHandoff")
            wl.acquire(10_000L)
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
    }
}

interface AutomationActions {
    fun restoreHotspot()
    fun restoreMobileData()
    fun turnOffAirplaneMode()
    fun onUserUnlocked()
}

object AutomationScheduler {

    const val ACTION_ALARM_HOTSPOT = "com.example.action.ALARM_HOTSPOT"
    const val ACTION_ALARM_MOBILE_DATA = "com.example.action.ALARM_MOBILE_DATA"
    const val ACTION_ALARM_AIRPLANE = "com.example.action.ALARM_AIRPLANE"

    private const val REQ_HOTSPOT = 1001
    private const val REQ_MOBILE_DATA = 1002
    private const val REQ_AIRPLANE = 1003

    @VisibleForTesting
    internal var actionsOverride: AutomationActions? = null

    @VisibleForTesting
    internal var permissionCheckOverride: ((Context) -> Boolean)? = null

    @VisibleForTesting
    internal var airplaneStateOverride: ((Context) -> Boolean)? = null

    @VisibleForTesting
    internal var hotspotStateOverride: ((Context) -> Boolean)? = null

    @VisibleForTesting
    internal var mobileDataStateOverride: ((Context) -> Boolean)? = null

    private fun isGuardActive(context: Context): Boolean {
        val prefs = PrefsManager(context)
        if (!prefs.isMasterEnabled()) return false
        val permCheck = permissionCheckOverride ?: { PermissionUtils.allPermissionsGranted(it) }
        return permCheck(context)
    }

    private fun isAirplaneOn(context: Context): Boolean =
        airplaneStateOverride?.invoke(context) ?: SystemStateUtils.isAirplaneModeOn(context)

    private fun isHotspotOn(context: Context): Boolean =
        hotspotStateOverride?.invoke(context) ?: SystemStateUtils.isHotspotEnabled(context)

    private fun isMobileDataOn(context: Context): Boolean =
        mobileDataStateOverride?.invoke(context) ?: SystemStateUtils.isMobileDataEnabled(context)

    private fun actions(): AutomationActions? =
        actionsOverride ?: ConnectivityGuardService.instance

    fun onBootOrUpdate(context: Context) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        prefs.clearAllPendingAlarms()
        prefs.setWasAirplaneModeOn(isAirplaneOn(appContext))
        ScheduleManager.rescheduleAlarms(appContext)
        evaluateAllStates(appContext)
    }

    fun onServiceReady(context: Context) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        prefs.setWasAirplaneModeOn(isAirplaneOn(appContext))
        ScheduleManager.rescheduleAlarms(appContext)
        evaluateAllStates(appContext)
    }

    fun onMasterToggleChanged(context: Context, enabled: Boolean) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        prefs.setWasAirplaneModeOn(isAirplaneOn(appContext))
        if (!enabled) {
            cancelAllTimers(appContext)
            return
        }
        evaluateAllStates(appContext)
    }

    fun onFeatureGuardToggled(context: Context, target: TileTarget, enabled: Boolean) {
        val appContext = context.applicationContext
        when (target) {
            TileTarget.HOTSPOT -> {
                if (!enabled || !isGuardActive(appContext) || isAirplaneOn(appContext)) {
                    cancelHotspotTimer(appContext)
                } else {
                    evaluateHotspotState(appContext)
                }
            }
            TileTarget.MOBILE_DATA -> {
                if (!enabled || !isGuardActive(appContext) || isAirplaneOn(appContext)) {
                    cancelMobileDataTimer(appContext)
                } else {
                    evaluateMobileDataState(appContext)
                }
            }
            TileTarget.AIRPLANE_MODE -> {
                PrefsManager(appContext).setWasAirplaneModeOn(isAirplaneOn(appContext))
                if (!enabled || !isGuardActive(appContext)) {
                    cancelAirplaneTimer(appContext)
                }
            }
        }
    }

    fun onUserPresent(context: Context) {
        val appContext = context.applicationContext
        if (isGuardActive(appContext)) {
            actions()?.onUserUnlocked()
        }
    }

    fun evaluateAllStates(context: Context) {
        val appContext = context.applicationContext
        if (!isGuardActive(appContext)) {
            cancelAllTimers(appContext)
            return
        }

        if (isAirplaneOn(appContext)) {
            cancelHotspotTimer(appContext)
            cancelMobileDataTimer(appContext)
            return
        }

        evaluateHotspotState(appContext)
        evaluateMobileDataState(appContext)
    }

    fun evaluateHotspotState(context: Context) {
        val appContext = context.applicationContext
        onHotspotStateChanged(appContext, isHotspotOn(appContext))
    }

    fun evaluateMobileDataState(context: Context) {
        val appContext = context.applicationContext
        onMobileDataStateChanged(appContext, isMobileDataOn(appContext))
    }

    fun onHotspotStateChanged(context: Context, isEnabled: Boolean) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        if (!isGuardActive(appContext) || !prefs.isHotspotGuardEnabled() || isAirplaneOn(appContext)) {
            cancelHotspotTimer(appContext)
            return
        }

        if (isEnabled) {
            cancelHotspotTimer(appContext)
            return
        }

        if (hasPendingAlarm(appContext, ACTION_ALARM_HOTSPOT, REQ_HOTSPOT, TileTarget.HOTSPOT)) {
            return
        }

        val delayMs = prefs.getHotspotDelayMillis()
        scheduleExactAlarm(
            context = appContext,
            action = ACTION_ALARM_HOTSPOT,
            requestCode = REQ_HOTSPOT,
            target = TileTarget.HOTSPOT,
            delayMs = delayMs
        )
    }

    fun onMobileDataStateChanged(context: Context, isEnabled: Boolean) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        if (!isGuardActive(appContext) || !prefs.isMobileDataGuardEnabled() || isAirplaneOn(appContext)) {
            cancelMobileDataTimer(appContext)
            return
        }

        if (isEnabled) {
            cancelMobileDataTimer(appContext)
            return
        }

        if (hasPendingAlarm(appContext, ACTION_ALARM_MOBILE_DATA, REQ_MOBILE_DATA, TileTarget.MOBILE_DATA)) {
            return
        }

        val delayMs = prefs.getMobileDataDelayMillis()
        scheduleExactAlarm(
            context = appContext,
            action = ACTION_ALARM_MOBILE_DATA,
            requestCode = REQ_MOBILE_DATA,
            target = TileTarget.MOBILE_DATA,
            delayMs = delayMs
        )
    }

    fun onAirplaneModeChanged(context: Context, isNowOn: Boolean) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        val wasOn = prefs.wasAirplaneModeOn()
        prefs.setWasAirplaneModeOn(isNowOn)

        if (!isNowOn) {
            cancelAirplaneTimer(appContext)
            evaluateAllStates(appContext)
            return
        }

        cancelHotspotTimer(appContext)
        cancelMobileDataTimer(appContext)

        if (!isGuardActive(appContext) || !prefs.isAirplaneGuardEnabled()) {
            cancelAirplaneTimer(appContext)
            return
        }

        // STRICT RULE: Only trigger when Airplane Mode transitions from OFF -> ON
        if (!wasOn &&
            isNowOn &&
            !hasPendingAlarm(appContext, ACTION_ALARM_AIRPLANE, REQ_AIRPLANE, TileTarget.AIRPLANE_MODE)
        ) {
            val delayMs = prefs.getAirplaneDelayMillis()
            scheduleExactAlarm(
                context = appContext,
                action = ACTION_ALARM_AIRPLANE,
                requestCode = REQ_AIRPLANE,
                target = TileTarget.AIRPLANE_MODE,
                delayMs = delayMs
            )
        }
    }

    fun onHotspotAlarmFired(context: Context) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        prefs.setPendingAlarmTriggerAt(TileTarget.HOTSPOT, 0L)
        if (isGuardActive(appContext) &&
            prefs.isHotspotGuardEnabled() &&
            !isAirplaneOn(appContext) &&
            !isHotspotOn(appContext)
        ) {
            actions()?.restoreHotspot()
        }
    }

    fun onMobileDataAlarmFired(context: Context) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        prefs.setPendingAlarmTriggerAt(TileTarget.MOBILE_DATA, 0L)
        if (isGuardActive(appContext) &&
            prefs.isMobileDataGuardEnabled() &&
            !isAirplaneOn(appContext) &&
            !isMobileDataOn(appContext)
        ) {
            actions()?.restoreMobileData()
        }
    }

    fun onAirplaneAlarmFired(context: Context) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        prefs.setPendingAlarmTriggerAt(TileTarget.AIRPLANE_MODE, 0L)
        if (isGuardActive(appContext) &&
            prefs.isAirplaneGuardEnabled() &&
            isAirplaneOn(appContext)
        ) {
            actions()?.turnOffAirplaneMode()
        }
    }

    fun cancelHotspotTimer(context: Context) {
        cancelExactAlarm(context, ACTION_ALARM_HOTSPOT, REQ_HOTSPOT, TileTarget.HOTSPOT)
    }

    fun cancelMobileDataTimer(context: Context) {
        cancelExactAlarm(context, ACTION_ALARM_MOBILE_DATA, REQ_MOBILE_DATA, TileTarget.MOBILE_DATA)
    }

    fun cancelAirplaneTimer(context: Context) {
        cancelExactAlarm(context, ACTION_ALARM_AIRPLANE, REQ_AIRPLANE, TileTarget.AIRPLANE_MODE)
    }

    fun cancelAllTimers(context: Context) {
        cancelHotspotTimer(context)
        cancelMobileDataTimer(context)
        cancelAirplaneTimer(context)
    }

    private fun scheduleExactAlarm(
        context: Context,
        action: String,
        requestCode: Int,
        target: TileTarget,
        delayMs: Long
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

        val triggerAt = SystemClock.elapsedRealtime() + delayMs
        PrefsManager(context).setPendingAlarmTriggerAt(target, triggerAt)

        try {
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            if (canExact) {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
        }
    }

    private fun cancelExactAlarm(
        context: Context,
        action: String,
        requestCode: Int,
        target: TileTarget
    ) {
        PrefsManager(context).setPendingAlarmTriggerAt(target, 0L)
        val am = context.getSystemService(AlarmManager::class.java)
        val intent = Intent(context, StateMonitorReceiver::class.java).apply {
            this.action = action
        }
        val existingPi = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (existingPi != null) {
            am?.cancel(existingPi)
            existingPi.cancel()
        }
    }

    private fun hasPendingAlarm(
        context: Context,
        action: String,
        requestCode: Int,
        target: TileTarget
    ): Boolean {
        val triggerAt = PrefsManager(context).getPendingAlarmTriggerAt(target)
        if (triggerAt <= SystemClock.elapsedRealtime()) {
            return false
        }
        val intent = Intent(context, StateMonitorReceiver::class.java).apply {
            this.action = action
        }
        val existingPi = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        return existingPi != null
    }

    @VisibleForTesting
    internal fun hasPendingHotspotTimer(context: Context): Boolean =
        hasPendingAlarm(context, ACTION_ALARM_HOTSPOT, REQ_HOTSPOT, TileTarget.HOTSPOT)

    @VisibleForTesting
    internal fun hasPendingMobileDataTimer(context: Context): Boolean =
        hasPendingAlarm(context, ACTION_ALARM_MOBILE_DATA, REQ_MOBILE_DATA, TileTarget.MOBILE_DATA)

    @VisibleForTesting
    internal fun hasPendingAirplaneTimer(context: Context): Boolean =
        hasPendingAlarm(context, ACTION_ALARM_AIRPLANE, REQ_AIRPLANE, TileTarget.AIRPLANE_MODE)

    @VisibleForTesting
    internal fun resetForTest(context: Context) {
        cancelAllTimers(context)
        actionsOverride = null
        permissionCheckOverride = null
        airplaneStateOverride = null
        hotspotStateOverride = null
        mobileDataStateOverride = null
    }
}
