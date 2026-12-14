package com.example.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.annotation.VisibleForTesting
import com.example.data.PrefsManager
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
}

object AutomationScheduler {

    private var handler: Handler = Handler(Looper.getMainLooper())
    private var hotspotRunnable: Runnable? = null
    private var mobileDataRunnable: Runnable? = null
    private var airplaneRunnable: Runnable? = null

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
        prefs.setWasAirplaneModeOn(isAirplaneOn(appContext))
        evaluateAllStates(appContext)
    }

    fun onServiceReady(context: Context) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        prefs.setWasAirplaneModeOn(isAirplaneOn(appContext))
        evaluateAllStates(appContext)
    }

    fun onMasterToggleChanged(context: Context, enabled: Boolean) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        prefs.setWasAirplaneModeOn(isAirplaneOn(appContext))
        if (!enabled) {
            cancelAllTimers()
            return
        }
        evaluateAllStates(appContext)
    }

    fun evaluateAllStates(context: Context) {
        val appContext = context.applicationContext
        if (!isGuardActive(appContext)) {
            cancelAllTimers()
            return
        }

        if (isAirplaneOn(appContext)) {
            cancelHotspotTimer()
            cancelMobileDataTimer()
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
        if (!isGuardActive(appContext) || isAirplaneOn(appContext)) {
            cancelHotspotTimer()
            return
        }

        if (isEnabled) {
            cancelHotspotTimer()
            return
        }

        // Prevent duplicate timers from stacking when Hotspot is already OFF
        if (hotspotRunnable != null) return

        val delayMs = PrefsManager(appContext).getHotspotDelayMillis()
        val runnable = Runnable {
            hotspotRunnable = null
            if (isGuardActive(appContext) &&
                !isAirplaneOn(appContext) &&
                !isHotspotOn(appContext)
            ) {
                actions()?.restoreHotspot()
            }
        }
        hotspotRunnable = runnable
        handler.postDelayed(runnable, delayMs)
    }

    fun onMobileDataStateChanged(context: Context, isEnabled: Boolean) {
        val appContext = context.applicationContext
        if (!isGuardActive(appContext) || isAirplaneOn(appContext)) {
            cancelMobileDataTimer()
            return
        }

        if (isEnabled) {
            cancelMobileDataTimer()
            return
        }

        // Prevent duplicate timers from stacking when Mobile Data is already OFF
        if (mobileDataRunnable != null) return

        val delayMs = PrefsManager(appContext).getMobileDataDelayMillis()
        val runnable = Runnable {
            mobileDataRunnable = null
            if (isGuardActive(appContext) &&
                !isAirplaneOn(appContext) &&
                !isMobileDataOn(appContext)
            ) {
                actions()?.restoreMobileData()
            }
        }
        mobileDataRunnable = runnable
        handler.postDelayed(runnable, delayMs)
    }

    fun onAirplaneModeChanged(context: Context, isNowOn: Boolean) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        val wasOn = prefs.wasAirplaneModeOn()
        prefs.setWasAirplaneModeOn(isNowOn)

        if (!isNowOn) {
            // User turned Airplane Mode OFF manually (or auto-off completed): immediately cancel timer
            cancelAirplaneTimer()
            evaluateAllStates(appContext)
            return
        }

        // Airplane Mode is ON: suppress individual Hotspot/Data restore timers until resolved
        cancelHotspotTimer()
        cancelMobileDataTimer()

        if (!isGuardActive(appContext)) {
            cancelAirplaneTimer()
            return
        }

        // STRICT RULE: Only trigger when Airplane Mode transitions from OFF -> ON
        if (!wasOn && isNowOn && airplaneRunnable == null) {
            val delayMs = prefs.getAirplaneDelayMillis()
            val runnable = Runnable {
                airplaneRunnable = null
                if (isGuardActive(appContext) && isAirplaneOn(appContext)) {
                    actions()?.turnOffAirplaneMode()
                }
            }
            airplaneRunnable = runnable
            handler.postDelayed(runnable, delayMs)
        }
    }

    fun cancelHotspotTimer() {
        hotspotRunnable?.let { handler.removeCallbacks(it) }
        hotspotRunnable = null
    }

    fun cancelMobileDataTimer() {
        mobileDataRunnable?.let { handler.removeCallbacks(it) }
        mobileDataRunnable = null
    }

    fun cancelAirplaneTimer() {
        airplaneRunnable?.let { handler.removeCallbacks(it) }
        airplaneRunnable = null
    }

    fun cancelAllTimers() {
        cancelHotspotTimer()
        cancelMobileDataTimer()
        cancelAirplaneTimer()
    }

    @VisibleForTesting
    internal fun hasPendingHotspotTimer(): Boolean = hotspotRunnable != null

    @VisibleForTesting
    internal fun hasPendingMobileDataTimer(): Boolean = mobileDataRunnable != null

    @VisibleForTesting
    internal fun hasPendingAirplaneTimer(): Boolean = airplaneRunnable != null

    @VisibleForTesting
    internal fun resetForTest(customHandler: Handler = Handler(Looper.getMainLooper())) {
        cancelAllTimers()
        handler = customHandler
        actionsOverride = null
        permissionCheckOverride = null
        airplaneStateOverride = null
        hotspotStateOverride = null
        mobileDataStateOverride = null
    }
}
