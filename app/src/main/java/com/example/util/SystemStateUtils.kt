package com.example.util

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.provider.Settings

object SystemStateUtils {

    const val ACTION_WIFI_AP_STATE_CHANGED = "android.net.wifi.WIFI_AP_STATE_CHANGED"
    const val EXTRA_WIFI_AP_STATE = "wifi_state"
    const val WIFI_AP_STATE_DISABLING = 10
    const val WIFI_AP_STATE_DISABLED = 11
    const val WIFI_AP_STATE_ENABLING = 12
    const val WIFI_AP_STATE_ENABLED = 13

    fun hasActiveInternet(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } catch (_: Exception) {
            false
        }
    }

    fun isWifiEnabled(context: Context): Boolean {
        return try {
            val wifiManager =
                context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wifiManager?.isWifiEnabled == true
        } catch (_: Exception) {
            false
        }
    }

    fun isAirplaneModeOn(context: Context): Boolean {
        return try {
            Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.AIRPLANE_MODE_ON,
                0
            ) != 0
        } catch (_: Exception) {
            false
        }
    }

    fun isMobileDataEnabled(context: Context): Boolean {
        val cr = context.contentResolver
        try {
            val primary = Settings.Global.getInt(cr, "mobile_data", -1)
            if (primary != -1) {
                return primary != 0
            }
            val sim0 = Settings.Global.getInt(cr, "mobile_data0", -1)
            if (sim0 != -1) {
                return sim0 != 0
            }
            val sim1 = Settings.Global.getInt(cr, "mobile_data1", -1)
            if (sim1 != -1) {
                return sim1 != 0
            }
        } catch (_: Exception) {
        }
        return true
    }

    fun isHotspotEnabled(context: Context): Boolean {
        val wifiManager =
            context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wifiManager != null) {
            try {
                val stateMethod = wifiManager.javaClass.getDeclaredMethod("getWifiApState")
                stateMethod.isAccessible = true
                val state = stateMethod.invoke(wifiManager) as? Int
                if (state != null) {
                    return state == WIFI_AP_STATE_ENABLED || state == WIFI_AP_STATE_ENABLING
                }
            } catch (_: Exception) {
            }
            try {
                val enabledMethod = wifiManager.javaClass.getDeclaredMethod("isWifiApEnabled")
                enabledMethod.isAccessible = true
                val enabled = enabledMethod.invoke(wifiManager) as? Boolean
                if (enabled != null) {
                    return enabled
                }
            } catch (_: Exception) {
            }
        }

        return try {
            val sticky = context.applicationContext.registerReceiver(
                null,
                IntentFilter(ACTION_WIFI_AP_STATE_CHANGED)
            )
            val apState = sticky?.getIntExtra(EXTRA_WIFI_AP_STATE, -1) ?: -1
            apState == WIFI_AP_STATE_ENABLED || apState == WIFI_AP_STATE_ENABLING
        } catch (_: Exception) {
            false
        }
    }
}
