package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.PrefsManager
import com.example.data.ScheduleConfig
import com.example.data.ScheduleOverrideMode
import com.example.receiver.AutomationScheduler
import com.example.receiver.ScheduleManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ScheduleManagerTest {

    private lateinit var context: Context
    private lateinit var prefs: PrefsManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        prefs = PrefsManager(context)
        AutomationScheduler.resetForTest(context)
        AutomationScheduler.permissionCheckOverride = { true }
    }

    @After
    fun tearDown() {
        ScheduleManager.cancelScheduleAlarms(context)
        AutomationScheduler.resetForTest(context)
    }

    @Test
    fun `isInsideOffWindow handles overnight and same-day windows accurately`() {
        // Overnight: 00:00 (0) -> 06:00 (360)
        assertTrue(ScheduleManager.isInsideOffWindow(0, offMinutes = 0, onMinutes = 360))
        assertTrue(ScheduleManager.isInsideOffWindow(180, offMinutes = 0, onMinutes = 360))
        assertFalse(ScheduleManager.isInsideOffWindow(360, offMinutes = 0, onMinutes = 360))
        assertFalse(ScheduleManager.isInsideOffWindow(1400, offMinutes = 0, onMinutes = 360))

        // Cross-midnight: 23:00 (1380) -> 06:00 (360)
        assertTrue(ScheduleManager.isInsideOffWindow(1410, offMinutes = 1380, onMinutes = 360))
        assertTrue(ScheduleManager.isInsideOffWindow(120, offMinutes = 1380, onMinutes = 360))
        assertFalse(ScheduleManager.isInsideOffWindow(720, offMinutes = 1380, onMinutes = 360))

        // Same-day: 14:00 (840) -> 16:00 (960)
        assertTrue(ScheduleManager.isInsideOffWindow(840, offMinutes = 840, onMinutes = 960))
        assertTrue(ScheduleManager.isInsideOffWindow(900, offMinutes = 840, onMinutes = 960))
        assertFalse(ScheduleManager.isInsideOffWindow(960, offMinutes = 840, onMinutes = 960))
    }

    @Test
    fun `updateSchedule activates alarms and respects current window`() {
        val insideCal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 2)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        ScheduleManager.updateSchedule(
            context = context,
            config = ScheduleConfig(enabled = true, offMinutesOfDay = 0, onMinutesOfDay = 360),
            nowMillis = insideCal.timeInMillis
        )
        assertFalse(prefs.isMasterEnabled())
        assertTrue(ScheduleManager.hasScheduleOffAlarm(context))
        assertTrue(ScheduleManager.hasScheduleOnAlarm(context))

        val outsideCal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 10)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        ScheduleManager.updateSchedule(
            context = context,
            config = ScheduleConfig(enabled = true, offMinutesOfDay = 0, onMinutesOfDay = 360),
            nowMillis = outsideCal.timeInMillis
        )
        assertTrue(prefs.isMasterEnabled())
    }

    @Test
    fun `early manual off stays off and auto-turns on at scheduled on time`() {
        val evening = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 22)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        ScheduleManager.updateSchedule(
            context = context,
            config = ScheduleConfig(enabled = true, offMinutesOfDay = 0, onMinutesOfDay = 360),
            nowMillis = evening.timeInMillis
        )
        assertTrue(prefs.isMasterEnabled())

        // Admin manually turns OFF early before midnight
        ScheduleManager.forceTurnOffNow(context)
        assertFalse(prefs.isMasterEnabled())
        assertEquals(ScheduleOverrideMode.FORCE_OFF, prefs.getScheduleConfig().overrideMode)
        assertTrue(ScheduleManager.hasScheduleOnAlarm(context))

        // At 06:00 AM scheduled ON alarm fires and automatically turns guard ON
        val morning = Calendar.getInstance().apply {
            timeInMillis = evening.timeInMillis
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, 6)
            set(Calendar.MINUTE, 0)
        }
        ScheduleManager.onScheduleOnFired(context, nowMillis = morning.timeInMillis)
        assertTrue(prefs.isMasterEnabled())
        assertEquals(ScheduleOverrideMode.NONE, prefs.getScheduleConfig().overrideMode)
    }

    @Test
    fun `early manual on inside off window stays on until next scheduled off`() {
        val night = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 3)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        ScheduleManager.updateSchedule(
            context = context,
            config = ScheduleConfig(enabled = true, offMinutesOfDay = 0, onMinutesOfDay = 360),
            nowMillis = night.timeInMillis
        )
        assertFalse(prefs.isMasterEnabled())

        // Admin forces ON early inside off window
        assertTrue(ScheduleManager.forceTurnOnNow(context))
        assertTrue(prefs.isMasterEnabled())
        assertEquals(ScheduleOverrideMode.FORCE_ON, prefs.getScheduleConfig().overrideMode)

        // Next midnight OFF alarm fires and disables guard again
        ScheduleManager.onScheduleOffFired(context, nowMillis = night.timeInMillis + 21 * 3600_000L)
        assertFalse(prefs.isMasterEnabled())
        assertEquals(ScheduleOverrideMode.NONE, prefs.getScheduleConfig().overrideMode)
    }
}
