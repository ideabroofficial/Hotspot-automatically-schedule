package com.example

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.data.PrefsManager
import com.example.receiver.AutomationActions
import com.example.receiver.AutomationScheduler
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
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutomationSchedulerTest {

    private lateinit var context: Context
    private lateinit var prefs: PrefsManager

    private var hotspotRestores = 0
    private var mobileDataRestores = 0
    private var airplaneAutoOffs = 0

    private var fakeAirplaneOn = false
    private var fakeHotspotOn = true
    private var fakeMobileDataOn = true

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        prefs = PrefsManager(context)
        prefs.setMasterEnabled(true)
        prefs.setHotspotDelayMinutes(1.0f)
        prefs.setMobileDataDelayMinutes(1.0f)
        prefs.setAirplaneDelayMinutes(3.0f)
        prefs.setWasAirplaneModeOn(false)

        hotspotRestores = 0
        mobileDataRestores = 0
        airplaneAutoOffs = 0
        fakeAirplaneOn = false
        fakeHotspotOn = true
        fakeMobileDataOn = true

        AutomationScheduler.resetForTest(Handler(Looper.getMainLooper()))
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
        }
    }

    @After
    fun tearDown() {
        AutomationScheduler.resetForTest()
    }

    @Test
    fun `hotspot off schedules restore and cancels if restored early`() {
        fakeHotspotOn = false
        AutomationScheduler.onHotspotStateChanged(context, isEnabled = false)
        assertTrue(AutomationScheduler.hasPendingHotspotTimer())

        // User turns hotspot back ON before 1 minute elapses
        shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.SECONDS)
        fakeHotspotOn = true
        AutomationScheduler.onHotspotStateChanged(context, isEnabled = true)
        assertFalse(AutomationScheduler.hasPendingHotspotTimer())

        shadowOf(Looper.getMainLooper()).idleFor(60, TimeUnit.SECONDS)
        assertEquals(0, hotspotRestores)
    }

    @Test
    fun `hotspot off executes restore once after delay without stacking`() {
        fakeHotspotOn = false
        AutomationScheduler.onHotspotStateChanged(context, isEnabled = false)
        AutomationScheduler.onHotspotStateChanged(context, isEnabled = false)
        assertTrue(AutomationScheduler.hasPendingHotspotTimer())

        shadowOf(Looper.getMainLooper()).idleFor(61, TimeUnit.SECONDS)
        assertEquals(1, hotspotRestores)
        assertFalse(AutomationScheduler.hasPendingHotspotTimer())
    }

    @Test
    fun `mobile data off executes restore after configured delay`() {
        fakeMobileDataOn = false
        AutomationScheduler.onMobileDataStateChanged(context, isEnabled = false)
        assertTrue(AutomationScheduler.hasPendingMobileDataTimer())

        shadowOf(Looper.getMainLooper()).idleFor(59, TimeUnit.SECONDS)
        assertEquals(0, mobileDataRestores)

        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        assertEquals(1, mobileDataRestores)
    }

    @Test
    fun `airplane mode only triggers on OFF to ON transition and cancels on manual OFF`() {
        // Already OFF -> OFF should never schedule
        fakeAirplaneOn = false
        AutomationScheduler.onAirplaneModeChanged(context, isNowOn = false)
        assertFalse(AutomationScheduler.hasPendingAirplaneTimer())

        // Transition OFF -> ON schedules 3-minute timer
        fakeAirplaneOn = true
        AutomationScheduler.onAirplaneModeChanged(context, isNowOn = true)
        assertTrue(AutomationScheduler.hasPendingAirplaneTimer())

        // Duplicate ON -> ON does not restack
        AutomationScheduler.onAirplaneModeChanged(context, isNowOn = true)
        assertTrue(AutomationScheduler.hasPendingAirplaneTimer())

        // User manually turns Airplane Mode OFF at 2 minutes -> cancels timer
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.MINUTES)
        fakeAirplaneOn = false
        AutomationScheduler.onAirplaneModeChanged(context, isNowOn = false)
        assertFalse(AutomationScheduler.hasPendingAirplaneTimer())

        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.MINUTES)
        assertEquals(0, airplaneAutoOffs)
    }

    @Test
    fun `airplane mode continuous ON for full delay triggers auto off`() {
        fakeAirplaneOn = true
        AutomationScheduler.onAirplaneModeChanged(context, isNowOn = true)
        assertTrue(AutomationScheduler.hasPendingAirplaneTimer())

        shadowOf(Looper.getMainLooper()).idleFor(179, TimeUnit.SECONDS)
        assertEquals(0, airplaneAutoOffs)

        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        assertEquals(1, airplaneAutoOffs)
        assertFalse(AutomationScheduler.hasPendingAirplaneTimer())
    }
}
