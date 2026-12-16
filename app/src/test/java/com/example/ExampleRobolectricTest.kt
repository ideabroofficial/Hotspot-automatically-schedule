package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.ai.AgentActionType
import com.example.ai.GeminiVisionClient
import com.example.ai.TileCoordinate
import com.example.ai.TileMappingResult
import com.example.data.PrefsManager
import com.example.data.TileTarget
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.example.data.ScheduleOverrideMode
import com.example.p2p.P2PBridgeManager
import com.example.p2p.PeerDeviceState
import com.example.p2p.PeerTransport
import com.example.receiver.AutomationScheduler
import com.example.ui.AdminPanelScreen
import com.example.ui.AdminUiState
import com.example.ui.GuardDashboardScreen
import com.example.ui.GuardUiState
import com.example.ui.theme.LinkGuardTheme
import com.example.util.PermissionStatus
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class ExampleRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `app name matches LinkGuard`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("LinkGuard", context.getString(R.string.app_name))
    }

    @Test
    fun `prefs manager persists delays, guards, recalibration flag, and tile coordinates`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PrefsManager(context)

        assertFalse(prefs.isMasterEnabled())
        assertTrue(prefs.isHotspotGuardEnabled())
        assertTrue(prefs.isMobileDataGuardEnabled())
        assertTrue(prefs.isAirplaneGuardEnabled())
        assertFalse(prefs.needsAiRecalibration())
        assertFalse(prefs.isCalibrated())
        assertEquals(1.0f, prefs.getHotspotDelayMinutes(), 0.001f)
        assertEquals(1.0f, prefs.getMobileDataDelayMinutes(), 0.001f)
        assertEquals(3.0f, prefs.getAirplaneDelayMinutes(), 0.001f)

        prefs.setMasterEnabled(true)
        prefs.setHotspotGuardEnabled(false)
        prefs.setMobileDataGuardEnabled(true)
        prefs.setAirplaneGuardEnabled(false)
        prefs.setNeedsAiRecalibration(true)
        prefs.setHotspotDelayMinutes(0.5f)
        prefs.saveTileMapping(
            TileMappingResult(
                hotspot = TileCoordinate(540, 820, 0),
                mobileData = TileCoordinate(270, 600, 0),
                airplaneMode = TileCoordinate(810, 820, 1)
            )
        )

        val reloaded = PrefsManager(context)
        assertTrue(reloaded.isMasterEnabled())
        assertFalse(reloaded.isHotspotGuardEnabled())
        assertTrue(reloaded.isMobileDataGuardEnabled())
        assertFalse(reloaded.isAirplaneGuardEnabled())
        assertTrue(reloaded.needsAiRecalibration())
        assertTrue(reloaded.isCalibrated())
        assertEquals(0.5f, reloaded.getHotspotDelayMinutes(), 0.001f)
        assertEquals(TileCoordinate(540, 820, 0), reloaded.getTileCoordinate(TileTarget.HOTSPOT))
        assertEquals(TileCoordinate(270, 600, 0), reloaded.getTileCoordinate(TileTarget.MOBILE_DATA))
        assertEquals(TileCoordinate(810, 820, 1), reloaded.getTileCoordinate(TileTarget.AIRPLANE_MODE))
    }

    @Test
    fun `gemini vision client parses mapping json and scales coordinates`() {
        val raw = """
            ```json
            {
              "hotspot": {"x": 270, "y": 400, "page": 0},
              "mobile_data": {"x": 540, "y": 400, "page": 0},
              "airplane_mode": null
            }
            ```
        """.trimIndent()

        val result = GeminiVisionClient.parseMappingJson(
            jsonText = raw,
            scaleX = 2.0f,
            scaleY = 2.0f,
            screenWidth = 1440,
            screenHeight = 3120,
            defaultPage = 0
        )

        assertNotNull(result)
        assertEquals(TileCoordinate(540, 800, 0), result?.hotspot)
        assertEquals(TileCoordinate(1080, 800, 0), result?.mobileData)
        assertNull(result?.airplaneMode)
    }

    @Test
    fun `gemini vision client parses agent action json with scaling`() {
        val dragRaw = """
            {"action": "DRAG", "x1": 200, "y1": 1200, "x2": 300, "y2": 450, "reason": "move_hotspot_tile"}
        """.trimIndent()
        val dragAction = GeminiVisionClient.parseAgentActionJson(
            jsonText = dragRaw,
            scaleX = 1.5f,
            scaleY = 1.5f,
            screenWidth = 1080,
            screenHeight = 2400
        )
        assertNotNull(dragAction)
        assertEquals(AgentActionType.DRAG, dragAction?.action)
        assertEquals(300, dragAction?.x1)
        assertEquals(1800, dragAction?.y1)
        assertEquals(450, dragAction?.x2)
        assertEquals(675, dragAction?.y2)
        assertEquals("move_hotspot_tile", dragAction?.reason)

        val unlockAction = GeminiVisionClient.parseAgentActionJson(
            jsonText = """{"action": "WAIT_FOR_UNLOCK", "x1": 0, "y1": 0, "x2": 0, "y2": 0, "reason": "pin_screen"}""",
            screenWidth = 1080,
            screenHeight = 2400
        )
        assertEquals(AgentActionType.WAIT_FOR_UNLOCK, unlockAction?.action)
    }

    @Test
    fun `dashboard shows disconnected and calibrate button when permissions missing`() {
        composeRule.setContent {
            LinkGuardTheme {
                GuardDashboardScreen(
                    uiState = GuardUiState(
                        permissions = PermissionStatus(
                            accessibilityEnabled = false,
                            batteryUnrestricted = true,
                            writeSettingsGranted = true,
                            exactAlarmsGranted = true
                        ),
                        isMasterEnabled = false,
                        isCalibrated = false
                    ),
                    onOpenAccessibilitySettings = {},
                    onRequestBatteryUnrestricted = {},
                    onOpenWriteSettings = {},
                    onOpenExactAlarmSettings = {},
                    onStepHotspot = {},
                    onSetHotspot = {},
                    onHotspotGuardToggleChanged = {},
                    onStepMobileData = {},
                    onSetMobileData = {},
                    onMobileDataGuardToggleChanged = {},
                    onStepAirplane = {},
                    onSetAirplane = {},
                    onAirplaneGuardToggleChanged = {},
                    onCalibrateTiles = {},
                    onMasterToggleChanged = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Disconnected").assertIsDisplayed()
        composeRule.onNodeWithTag("calibrate_tiles_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Calibrate Tiles").assertIsDisplayed()
        composeRule.onNodeWithTag("master_toggle_switch").assertIsOff()
    }

    @Test
    fun `dashboard shows connected, calibrated status, and per-feature guard switches when active`() {
        var toggled = false
        var calibrateClicked = false
        var hotspotToggledTo: Boolean? = null
        var dataToggledTo: Boolean? = null
        var airplaneToggledTo: Boolean? = null

        composeRule.setContent {
            LinkGuardTheme {
                GuardDashboardScreen(
                    uiState = GuardUiState(
                        permissions = PermissionStatus(
                            accessibilityEnabled = true,
                            batteryUnrestricted = true,
                            writeSettingsGranted = true,
                            exactAlarmsGranted = true
                        ),
                        isMasterEnabled = true,
                        hotspotGuardEnabled = true,
                        mobileDataGuardEnabled = false,
                        airplaneGuardEnabled = true,
                        isCalibrated = true
                    ),
                    onOpenAccessibilitySettings = {},
                    onRequestBatteryUnrestricted = {},
                    onOpenWriteSettings = {},
                    onOpenExactAlarmSettings = {},
                    onStepHotspot = {},
                    onSetHotspot = {},
                    onHotspotGuardToggleChanged = { hotspotToggledTo = it },
                    onStepMobileData = {},
                    onSetMobileData = {},
                    onMobileDataGuardToggleChanged = { dataToggledTo = it },
                    onStepAirplane = {},
                    onSetAirplane = {},
                    onAirplaneGuardToggleChanged = { airplaneToggledTo = it },
                    onCalibrateTiles = { calibrateClicked = true },
                    onMasterToggleChanged = { toggled = true }
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Connected").assertIsDisplayed()
        composeRule.onNodeWithTag("hotspot_guard_switch").performScrollTo().assertIsOn().performClick()
        composeRule.onNodeWithTag("mobile_data_guard_switch").performScrollTo().assertIsOff().performClick()
        composeRule.onNodeWithTag("airplane_guard_switch").performScrollTo().assertIsOn().performClick()
        composeRule.onNodeWithTag("calibrate_tiles_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Calibrated ✓").assertIsDisplayed()
        composeRule.onNodeWithTag("calibrate_tiles_button").performClick()
        composeRule.onNodeWithTag("master_toggle_switch").performClick()

        assertEquals(false, hotspotToggledTo)
        assertEquals(true, dataToggledTo)
        assertEquals(false, airplaneToggledTo)
        assertTrue(calibrateClicked)
        assertTrue(toggled)
    }

    @Test
    fun `gemini extractCandidateText skips thinking parts and returns json output`() {
        val response = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      {"thought": true, "text": "Let me analyze the screenshot..."},
                      {"text": "{\"hotspot\":{\"x\":250,\"y\":310,\"page\":0},\"mobile_data\":null,\"airplane_mode\":null}"}
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val extracted = GeminiVisionClient.extractCandidateText(response)
        assertNotNull(extracted)
        val parsed = GeminiVisionClient.parseMappingJson(
            jsonText = extracted!!,
            scaleX = 1.08f,
            scaleY = 2.4f,
            screenWidth = 1080,
            screenHeight = 2400
        )
        assertNotNull(parsed?.hotspot)
        assertEquals(270, parsed?.hotspot?.x)
        assertEquals(744, parsed?.hotspot?.y)
    }

    @Test
    fun `prefs manager verifies default admin pin 1234 and updates pin`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PrefsManager(context)
        assertTrue(prefs.verifyAdminPin("1234"))
        assertFalse(prefs.verifyAdminPin("9999"))

        prefs.setAdminPin("5678")
        assertFalse(prefs.verifyAdminPin("1234"))
        assertTrue(prefs.verifyAdminPin("5678"))
    }

    @Test
    fun `p2p bridge applies remote json commands locally and exports state`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AutomationScheduler.permissionCheckOverride = { true }
        try {
            val timerUpdated = P2PBridgeManager.applyCommandLocally(
                context = context,
                command = "SET_TIMERS",
                payload = JSONObject().put("hotspotMin", 2.5).put("mobileDataMin", 1.5)
            )
            assertEquals(2.5f, timerUpdated.hotspotDelayMinutes, 0.001f)
            assertEquals(1.5f, timerUpdated.mobileDataDelayMinutes, 0.001f)

            val guardUpdated = P2PBridgeManager.applyCommandLocally(
                context = context,
                command = "SET_FEATURE_GUARDS",
                payload = JSONObject().put("hotspot", false)
            )
            assertFalse(guardUpdated.hotspotGuardEnabled)

            val scheduleUpdated = P2PBridgeManager.applyCommandLocally(
                context = context,
                command = "SET_SCHEDULE",
                payload = JSONObject().put("enabled", true).put("offMinutes", 60).put("onMinutes", 360)
            )
            assertTrue(scheduleUpdated.scheduleEnabled)
            assertEquals(60, scheduleUpdated.scheduleOffMinutes)
            assertEquals(360, scheduleUpdated.scheduleOnMinutes)

            val forcedOff = P2PBridgeManager.applyCommandLocally(context, "FORCE_OFF", JSONObject())
            assertFalse(forcedOff.masterEnabled)
            assertEquals(ScheduleOverrideMode.FORCE_OFF, forcedOff.scheduleOverride)

            val forcedOn = P2PBridgeManager.applyCommandLocally(context, "FORCE_ON", JSONObject())
            assertTrue(forcedOn.masterEnabled)
            assertEquals(ScheduleOverrideMode.FORCE_ON, forcedOn.scheduleOverride)
        } finally {
            AutomationScheduler.resetForTest(context)
        }
    }

    @Test
    fun `admin panel pin gate unlocks with 1234 and allows device selection and actions`() {
        val local = PeerDeviceState(
            deviceId = "local-1",
            deviceName = "Pixel 9",
            transport = PeerTransport.LOCAL,
            lastAiStatus = "AI OK ✓ (Hotspot, Data)"
        )
        val remote = PeerDeviceState(
            deviceId = "peer-2",
            deviceName = "Galaxy S24",
            transport = PeerTransport.LAN,
            ipAddress = "192.168.43.1",
            port = 47832,
            hotspotDelayMinutes = 2.0f
        )

        var selectedId = local.deviceId
        var forceOnCalled = false
        var forceOffCalled = false
        var scheduleToggledTo: Boolean? = null

        composeRule.setContent {
            LinkGuardTheme {
                var state by remember {
                    mutableStateOf(
                        AdminUiState(
                            isUnlocked = false,
                            selectedDeviceId = local.deviceId,
                            devices = listOf(local, remote),
                            selectedDevice = local
                        )
                    )
                }

                AdminPanelScreen(
                    adminState = state,
                    isCalibrating = false,
                    onUnlock = { pin ->
                        if (pin == "1234") {
                            state = state.copy(isUnlocked = true, pinError = false)
                        } else {
                            state = state.copy(isUnlocked = false, pinError = true)
                        }
                    },
                    onLock = { state = state.copy(isUnlocked = false) },
                    onSelectDevice = { id ->
                        selectedId = id
                        state = state.copy(
                            selectedDeviceId = id,
                            selectedDevice = state.devices.find { it.deviceId == id }
                        )
                    },
                    onRefreshPeers = {},
                    onUpdateBridgeSettings = { _, _ -> },
                    onAddManualPeer = {},
                    onForceOnNow = { forceOnCalled = true },
                    onForceOffNow = { forceOffCalled = true },
                    onSetFeatureGuard = { _, _ -> },
                    onStepDelay = { _, _ -> },
                    onUpdateSchedule = { enabled, _, _ -> scheduleToggledTo = enabled },
                    onCalibrateSelected = {},
                    onUpdatePin = {}
                )
            }
        }

        // Wrong PIN rejected
        composeRule.onNodeWithTag("admin_pin_input").performTextInput("9999")
        composeRule.onNodeWithTag("admin_unlock_button").performClick()
        composeRule.onNodeWithText("Incorrect PIN").assertIsDisplayed()

        // Unlock with 1234
        composeRule.onNodeWithTag("admin_pin_input").performTextReplacement("1234")
        composeRule.onNodeWithTag("admin_unlock_button").performClick()
        composeRule.waitForIdle()

        // Device dropdown lists local & remote peer and switches selection
        composeRule.onNodeWithTag("device_dropdown").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("device_option_peer-2").performClick()
        assertEquals("peer-2", selectedId)

        // Force On / Force Off + AI status + Schedule switch work
        composeRule.onNodeWithTag("admin_force_on_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("admin_force_off_button").performScrollTo().performClick()
        assertTrue(forceOnCalled)
        assertTrue(forceOffCalled)

        composeRule.onNodeWithTag("admin_ai_status_text").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("admin_lazy_column").performScrollToNode(hasTestTag("schedule_enabled_switch"))
        composeRule.onNodeWithTag("schedule_enabled_switch").performScrollTo().performClick()
        assertEquals(true, scheduleToggledTo)
    }
}

