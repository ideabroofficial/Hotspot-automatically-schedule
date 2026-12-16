package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.p2p.P2PBridgeManager
import com.example.ui.AdminPanelScreen
import com.example.ui.AppTab
import com.example.ui.GuardDashboardScreen
import com.example.ui.GuardViewModel
import com.example.ui.theme.GuardBackground
import com.example.ui.theme.GuardBorder
import com.example.ui.theme.GuardEmerald
import com.example.ui.theme.GuardEmeraldMuted
import com.example.ui.theme.GuardMuted
import com.example.ui.theme.GuardSurface
import com.example.ui.theme.GuardTextPrimary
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
                val adminState by viewModel.adminState.collectAsStateWithLifecycle()
                var currentTab by rememberSaveable { mutableStateOf(AppTab.GUARD) }

                BackHandler(enabled = currentTab == AppTab.ADMIN) {
                    currentTab = AppTab.GUARD
                }

                Scaffold(
                    containerColor = GuardBackground,
                    contentWindowInsets = WindowInsets.safeDrawing,
                    bottomBar = {
                        androidx.compose.foundation.layout.Column {
                            HorizontalDivider(color = GuardBorder, thickness = 1.dp)
                            NavigationBar(
                                containerColor = GuardSurface,
                                contentColor = GuardTextPrimary,
                                windowInsets = WindowInsets.navigationBars
                            ) {
                                NavigationBarItem(
                                    selected = currentTab == AppTab.GUARD,
                                    onClick = { currentTab = AppTab.GUARD },
                                    icon = {
                                        Icon(
                                            imageVector = Icons.Rounded.Shield,
                                            contentDescription = stringResource(R.string.nav_guard)
                                        )
                                    },
                                    label = { Text(stringResource(R.string.nav_guard)) },
                                    modifier = Modifier.testTag("nav_guard"),
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = GuardEmerald,
                                        selectedTextColor = GuardEmerald,
                                        indicatorColor = GuardEmeraldMuted,
                                        unselectedIconColor = GuardMuted,
                                        unselectedTextColor = GuardMuted
                                    )
                                )
                                NavigationBarItem(
                                    selected = currentTab == AppTab.ADMIN,
                                    onClick = { currentTab = AppTab.ADMIN },
                                    icon = {
                                        Icon(
                                            imageVector = Icons.Rounded.AdminPanelSettings,
                                            contentDescription = stringResource(R.string.nav_admin)
                                        )
                                    },
                                    label = { Text(stringResource(R.string.nav_admin)) },
                                    modifier = Modifier.testTag("nav_admin"),
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = GuardEmerald,
                                        selectedTextColor = GuardEmerald,
                                        indicatorColor = GuardEmeraldMuted,
                                        unselectedIconColor = GuardMuted,
                                        unselectedTextColor = GuardMuted
                                    )
                                )
                            }
                        }
                    }
                ) { innerPadding ->
                    when (currentTab) {
                        AppTab.GUARD -> GuardDashboardScreen(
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
                            onMasterToggleChanged = viewModel::onMasterToggleChanged,
                            modifier = Modifier.padding(innerPadding)
                        )

                        AppTab.ADMIN -> AdminPanelScreen(
                            adminState = adminState,
                            isCalibrating = uiState.isCalibrating,
                            onUnlock = viewModel::unlockAdmin,
                            onLock = viewModel::lockAdmin,
                            onSelectDevice = viewModel::selectAdminDevice,
                            onRefreshPeers = viewModel::refreshAdminPeers,
                            onUpdateBridgeSettings = viewModel::updateBridgeSettings,
                            onAddManualPeer = viewModel::addManualPeer,
                            onForceOnNow = viewModel::adminForceOnNow,
                            onForceOffNow = viewModel::adminForceOffNow,
                            onSetFeatureGuard = viewModel::adminSetFeatureGuard,
                            onStepDelay = viewModel::adminStepDelay,
                            onUpdateSchedule = viewModel::adminUpdateSchedule,
                            onCalibrateSelected = viewModel::adminCalibrateSelectedDevice,
                            onUpdatePin = viewModel::adminUpdatePin,
                            modifier = Modifier.padding(innerPadding)
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        P2PBridgeManager.start(applicationContext)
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
