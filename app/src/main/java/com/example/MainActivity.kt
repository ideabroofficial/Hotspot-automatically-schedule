package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.GuardDashboardScreen
import com.example.ui.GuardViewModel
import com.example.ui.theme.LinkGuardTheme
import com.example.util.PermissionUtils

class MainActivity : ComponentActivity() {

    private val viewModel: GuardViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )

        setContent {
            LinkGuardTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                GuardDashboardScreen(
                    uiState = uiState,
                    onOpenAccessibilitySettings = {
                        launchSettingsIntent(PermissionUtils.accessibilitySettingsIntent())
                    },
                    onRequestBatteryUnrestricted = {
                        val primary = PermissionUtils.batteryOptimizationIntent(this)
                        if (!launchSettingsIntent(primary)) {
                            launchSettingsIntent(PermissionUtils.batteryOptimizationFallbackIntent())
                        }
                    },
                    onOpenWriteSettings = {
                        launchSettingsIntent(PermissionUtils.writeSettingsIntent(this))
                    },
                    onOpenExactAlarmSettings = {
                        launchSettingsIntent(PermissionUtils.exactAlarmSettingsIntent(this))
                    },
                    onStepHotspot = viewModel::stepHotspotDelay,
                    onSetHotspot = viewModel::setHotspotDelay,
                    onHotspotGuardToggleChanged = viewModel::onHotspotGuardToggleChanged,
                    onStepMobileData = viewModel::stepMobileDataDelay,
                    onSetMobileData = viewModel::setMobileDataDelay,
                    onMobileDataGuardToggleChanged = viewModel::onMobileDataGuardToggleChanged,
                    onStepAirplane = viewModel::stepAirplaneDelay,
                    onSetAirplane = viewModel::setAirplaneDelay,
                    onAirplaneGuardToggleChanged = viewModel::onAirplaneGuardToggleChanged,
                    onCalibrateTiles = viewModel::onCalibrateTilesClicked,
                    onMasterToggleChanged = viewModel::onMasterToggleChanged
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshPermissions()
    }

    private fun launchSettingsIntent(intent: Intent): Boolean {
        return try {
            startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }
}
