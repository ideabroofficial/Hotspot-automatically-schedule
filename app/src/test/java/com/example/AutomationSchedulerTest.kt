package com.example

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.data.PrefsManager
import com.example.data.TileTarget
import com.example.receiver.AutomationActions
import com.example.receiver.AutomationScheduler
import com.example.receiver.StateMonitorReceiver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutomationSchedulerTest {

    private lateinit var context: Context
    private lateinit var prefs: PrefsManager
    private lateinit var alarmManager: AlarmManager

    private var hotspotRestores = 0
    private var mobileDataRestores = 0
    private var airplaneAutoOffs = 0
    private var unlockCallbacks = 0

    private var fakeAirplaneOn = false
    private var fakeHotspotOn = true
    private var fakeMobileDataOn = true

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        prefs = PrefsManager(context)
        alarmManager = context.getSystemService(AlarmManager::class.java)

        prefs.setMasterEnabled(true)
        prefs.setHotspotGuardEnabled(true)
        prefs.setMobileDataGuardEnabled(true)
        prefs.setAirplaneGuardEnabled(true)
        prefs.setHotspotDelayMinutes(0.5f)
        prefs.setMobileDataDelayMinutes(1.0f)
        prefs.setAirplaneDelayMinutes(3.0f)
        prefs.setWasAirplaneModeOn(false)

        hotspotRestores = 0
        mobileDataRestores = 0
        airplaneAutoOffs = 0
        unlockCallbacks = 0
        fakeAirplaneOn = false
        fakeHotspotOn = true
        fakeMobileDataOn = true

        AutomationScheduler.resetForTest(context)
        AutomationScheduler.permissionCheckOverride = { true }
        AutomationScheduler.airplaneStateOverride = { fakeAirplaneOn }
        AutomationScheduler.hotspotStateOverride = { fakeHotspotOn }
        AutomationScheduler.mobileDataStateOverride = { fakeMobileDataOn }
        AutomationScheduler.actionsOverride = object : AutomationActions {
            override fun restoreHotspot() {
                hotspotRestores++
            }

            override fun restoreMobileData() {
                mobileDataRestores++
            }

            override fun turnOffAirplaneMode() {
                airplaneAutoOffs++
            }

            override fun onUserUnlocked() {
                unlockCallbacks++
            }
        }
    }

    @After
    fun tearDown() {
        AutomationScheduler.resetForTest(context)
    }

    @Test
    fun `hotspot off schedules exact alarm and cancels when restored early`() {
        fakeHotspotOn = false
        AutomationScheduler.onHotspotStateChanged(context, isEnabled = false)
        assertTrue(AutomationScheduler.hasPendingHotspotTimer(context))
        assertEquals(1, shadowOf(alarmManager).scheduledAlarms.size)

        // Duplicate OFF event does not stack alarms
        AutomationScheduler.onHotspotStateChanged(context, isEnabled = false)
        assertEquals(1, shadowOf(alarmManager).scheduledAlarms.size)

        // User turns hotspot back ON before timer expires
        fakeHotspotOn = true
        AutomationScheduler.onHotspotStateChanged(context, isEnabled = true)
        assertFalse(AutomationScheduler.hasPendingHotspotTimer(context))
        assertEquals(0, shadowOf(alarmManager).scheduledAlarms.size)
        assertEquals(0, hotspotRestores)
    }

    @Test
    fun `hotspot alarm firing executes restore only when still off`() {
        fakeHotspotOn = false
        AutomationScheduler.onHotspotStateChanged(context, isEnabled = false)
        assertTrue(AutomationScheduler.hasPendingHotspotTimer(context))

        AutomationScheduler.onHotspotAlarmFired(context)
        assertEquals(1, hotspotRestores)
        assertFalse(AutomationScheduler.hasPendingHotspotTimer(context))
    }

    @Test
    fun `mobile data alarm firing executes restore when still off`() {
        fakeMobileDataOn = false
        AutomationScheduler.onMobileDataStateChanged(context, isEnabled = false)
        assertTrue(AutomationScheduler.hasPendingMobileDataTimer(context))

        AutomationScheduler.onMobileDataAlarmFired(context)
        assertEquals(1, mobileDataRestores)
        assertFalse(AutomationScheduler.hasPendingMobileDataTimer(context))
    }

    @Test
    fun `airplane mode only schedules on OFF to ON transition and cancels on manual OFF`() {
        // OFF -> OFF should never schedule
        fakeAirplaneOn = false
        AutomationScheduler.onAirplaneModeChanged(context, isNowOn = false)
        assertFalse(AutomationScheduler.hasPendingAirplaneTimer(context))
        assertEquals(0, shadowOf(alarmManager).scheduledAlarms.size)

        // OFF -> ON schedules exact alarm
        fakeAirplaneOn = true
        AutomationScheduler.onAirplaneModeChanged(context, isNowOn = true)
        assertTrue(AutomationScheduler.hasPendingAirplaneTimer(context))
        assertEquals(1, shadowOf(alarmManager).scheduledAlarms.size)

        // Duplicate ON -> ON does not restack
        AutomationScheduler.onAirplaneModeChanged(context, isNowOn = true)
        assertEquals(1, shadowOf(alarmManager).scheduledAlarms.size)

        // Manual OFF cancels exact alarm immediately
        fakeAirplaneOn = false
        AutomationScheduler.onAirplaneModeChanged(context, isNowOn = false)
        assertFalse(AutomationScheduler.hasPendingAirplaneTimer(context))
        assertEquals(0, shadowOf(alarmManager).scheduledAlarms.size)
        assertEquals(0, airplaneAutoOffs)
    }

    @Test
    fun `airplane mode alarm firing triggers auto off only when still ON`() {
        fakeAirplaneOn = true
        AutomationScheduler.onAirplaneModeChanged(context, isNowOn = true)
        assertTrue(AutomationScheduler.hasPendingAirplaneTimer(context))

        AutomationScheduler.onAirplaneAlarmFired(context)
        assertEquals(1, airplaneAutoOffs)
        assertFalse(AutomationScheduler.hasPendingAirplaneTimer(context))
    }

    @Test
    fun `disabling per-feature guard skips scheduling and cancels pending alarm while keeping other guards active`() {
        // Turn off Hotspot guard, keep Mobile Data guard ON
        prefs.setHotspotGuardEnabled(false)
        AutomationScheduler.onFeatureGuardToggled(context, TileTarget.HOTSPOT, false)

        fakeHotspotOn = false
        fakeMobileDataOn = false
        AutomationScheduler.onHotspotStateChanged(context, isEnabled = false)
        AutomationScheduler.onMobileDataStateChanged(context, isEnabled = false)

        assertFalse(AutomationScheduler.hasPendingHotspotTimer(context))
        assertTrue(AutomationScheduler.hasPendingMobileDataTimer(context))

        AutomationScheduler.onHotspotAlarmFired(context)
        AutomationScheduler.onMobileDataAlarmFired(context)
        assertEquals(0, hotspotRestores)
        assertEquals(1, mobileDataRestores)

        // Turning off Airplane guard cancels any pending Airplane timer and ignores OFF->ON
        fakeAirplaneOn = true
        AutomationScheduler.onAirplaneModeChanged(context, isNowOn = true)
        assertTrue(AutomationScheduler.hasPendingAirplaneTimer(context))

        prefs.setAirplaneGuardEnabled(false)
        AutomationScheduler.onFeatureGuardToggled(context, TileTarget.AIRPLANE_MODE, false)
        assertFalse(AutomationScheduler.hasPendingAirplaneTimer(context))

        AutomationScheduler.onAirplaneAlarmFired(context)
        assertEquals(0, airplaneAutoOffs)
    }

    @Test
    fun `user present broadcast notifies active service unlock handler`() {
        StateMonitorReceiver().onReceive(context, Intent(Intent.ACTION_USER_PRESENT))
        assertEquals(1, unlockCallbacks)
    }
}
