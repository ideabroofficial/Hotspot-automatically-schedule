package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.data.PrefsManager
import com.example.ui.GuardDashboardScreen
import com.example.ui.GuardUiState
import com.example.ui.theme.LinkGuardTheme
import com.example.util.PermissionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `app name matches LinkGuard`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("LinkGuard", context.getString(R.string.app_name))
    }

    @Test
    fun `prefs manager defaults and updates persist`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PrefsManager(context)

        assertFalse(prefs.isMasterEnabled())
        assertEquals(1.0f, prefs.getHotspotDelayMinutes(), 0.001f)
        assertEquals(1.0f, prefs.getMobileDataDelayMinutes(), 0.001f)
        assertEquals(3.0f, prefs.getAirplaneDelayMinutes(), 0.001f)

        prefs.setMasterEnabled(true)
        prefs.setHotspotDelayMinutes(2.5f)
        prefs.setMobileDataDelayMinutes(0.5f)
        prefs.setAirplaneDelayMinutes(5.0f)

        val reloaded = PrefsManager(context)
        assertTrue(reloaded.isMasterEnabled())
        assertEquals(2.5f, reloaded.getHotspotDelayMinutes(), 0.001f)
        assertEquals(0.5f, reloaded.getMobileDataDelayMinutes(), 0.001f)
        assertEquals(5.0f, reloaded.getAirplaneDelayMinutes(), 0.001f)
    }

    @Test
    fun `dashboard shows disconnected when permissions missing`() {
        composeRule.setContent {
            LinkGuardTheme {
                GuardDashboardScreen(
                    uiState = GuardUiState(
                        permissions = PermissionStatus(
                            accessibilityEnabled = false,
                            batteryUnrestricted = true,
                            writeSettingsGranted = true
                        ),
                        isMasterEnabled = false
                    ),
                    onOpenAccessibilitySettings = {},
                    onRequestBatteryUnrestricted = {},
                    onOpenWriteSettings = {},
                    onStepHotspot = {},
                    onSetHotspot = {},
                    onStepMobileData = {},
                    onSetMobileData = {},
                    onStepAirplane = {},
                    onSetAirplane = {},
                    onMasterToggleChanged = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Disconnected").assertIsDisplayed()
        composeRule.onNodeWithTag("master_toggle_switch").assertIsOff()
    }

    @Test
    fun `dashboard shows connected only when all permissions and master active`() {
        var toggled = false
        composeRule.setContent {
            LinkGuardTheme {
                GuardDashboardScreen(
                    uiState = GuardUiState(
                        permissions = PermissionStatus(
                            accessibilityEnabled = true,
                            batteryUnrestricted = true,
                            writeSettingsGranted = true
                        ),
                        isMasterEnabled = true
                    ),
                    onOpenAccessibilitySettings = {},
                    onRequestBatteryUnrestricted = {},
                    onOpenWriteSettings = {},
                    onStepHotspot = {},
                    onSetHotspot = {},
                    onStepMobileData = {},
                    onSetMobileData = {},
                    onStepAirplane = {},
                    onSetAirplane = {},
                    onMasterToggleChanged = { toggled = true }
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Connected").assertIsDisplayed()
        composeRule.onNodeWithTag("master_toggle_switch").performClick()
        assertTrue(toggled)
    }
}
