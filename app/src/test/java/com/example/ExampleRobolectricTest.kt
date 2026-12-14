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
import com.example.ui.GuardDashboardScreen
import com.example.ui.GuardUiState
import com.example.ui.theme.LinkGuardTheme
import com.example.util.PermissionStatus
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
}
