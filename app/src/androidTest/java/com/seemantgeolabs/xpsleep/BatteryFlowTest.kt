package com.seemantgeolabs.xpsleep

import android.content.Intent
import android.os.BatteryManager
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.battery
import com.seemantgeolabs.xpsleep.platform.timebase
import com.seemantgeolabs.xpsleep.tracking.Tracker
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BatteryFlowTest : TrackingFixture() {
    @Test fun broadcastsRequireARealBatteryAndChargingStatus() {
        val intent = Intent(Intent.ACTION_BATTERY_CHANGED)
        assertNull(intent.battery())
        intent.putExtra(BatteryManager.EXTRA_LEVEL, 1).putExtra(BatteryManager.EXTRA_SCALE, 4)
        assertEquals(Battery(25, false), intent.battery())
        intent.putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_CHARGING)
        assertEquals(Battery(25, false), intent.battery())
        intent.putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_AC)
        assertEquals(Battery(25, true), intent.battery())
        intent.putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_FULL)
        assertEquals(Battery(25, true), intent.battery())
        intent.putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_NOT_CHARGING)
        assertEquals(Battery(25, false), intent.battery())
        intent.putExtra(BatteryManager.EXTRA_PRESENT, false)
        assertNull(intent.battery())
    }

    @Test fun ownerCanSetAndDisableTheReserveAndKeepItWhenChangingMode() {
        tap("Tracking setup")
        tap("Battery reserve")
        tap("20%")
        waitFor("At 20% when unplugged")
        assertEquals(20, store.open().prefs.batteryReserve)
        tap("Timer only")
        ui.waitUntil(5000) { store.open().prefs.timerOnly }
        ui.activityRule.scenario.recreate()
        waitFor("At 20% when unplugged")
        if (ui.onAllNodesWithText("5%").fetchSemanticsNodes().isEmpty()) tap("Battery reserve")
        tap("Off")
        ui.waitUntil(5000) { store.open().prefs.batteryReserve == 0 }
        assertTrue(store.open().prefs.timerOnly)
    }

    @Test fun sensorSuspensionSurvivesCheckpointsAndAChargeDoesNotOverrideManualPause() = runBlocking {
        val start = now() - 5 * MINUTE
        val nap = NapSettings(20).toAlarm(start, Preferences())
        clock.schedule(nap)
        val run = Running(start, Preferences(), clock = context.timebase(), napMin = 20, napAlarmId = nap.id)
        val battery = Battery(8, false)
        store.begin(run)
        store.append(run, Sample(start, 60, Phase.QUIET, movement = 2), listOf(Event(start, EventType.START)))
        Tracker(context, this, requireNotNull(store.checkpoint()), false).use { tracker ->
            tracker.start(true, battery)
            assertTrue(tracker.run.savingPower)
            tracker.pause(tracker.time())
            assertTrue(requireNotNull(store.checkpoint()).run.savingPower)
        }
        Tracker(context, this, requireNotNull(store.checkpoint()), false).use { tracker ->
            tracker.start(true, battery)
            tracker.updateBattery(Battery(11, false))
            assertTrue(tracker.run.savingPower)
            tracker.updateBattery(Battery(11, true))
            assertFalse(tracker.run.savingPower)
            assertEquals("", tracker.tick(tracker.time()).signals.motionStatus)
            assertTrue(tracker.run.paused)
            tracker.pause(tracker.time())
            assertTrue(tracker.tick(tracker.time()).signals.motionStatus.isNotBlank())
            assertFalse(tracker.run.paused)
            assertEquals(nap.id, clock.book.planned?.alarm?.id)
            val saved = requireNotNull(tracker.finish(false, tracker.time()))
            assertEquals(60, saved.night.sleepSec)
            assertTrue(saved.night.unknownSec >= 239)
            assertEquals(listOf(battery, Battery(11, true)), saved.events.filter { it.type == EventType.POWER }.map { it.battery })
            assertEquals(Battery(11, true), saved.events.last().battery)
            assertEquals(saved, store.session(run.id))
            assertNull(clock.book.planned)
        }
    }

    @Test fun longManualPauseIncludesSleepOfTheDeviceAndSurvivesRecovery() = runBlocking {
        val start = now() - 26 * HOUR
        val run = Running(start, Preferences(), paused = true, clock = context.timebase())
        store.begin(run)
        store.append(run, Sample(start, 60, Phase.QUIET), listOf(
            Event(start, EventType.START), Event(start + MINUTE, EventType.PAUSE), Event(start + 6 * HOUR, EventType.NOTE)))
        Tracker(context, this, requireNotNull(store.checkpoint()), false).use { tracker ->
            tracker.start(true, Battery(87, true))
            assertFalse(tracker.run.needsSensors)
            val now = tracker.time()
            tracker.pause(now)
            assertTrue(tracker.run.needsSensors)
            val session = requireNotNull(tracker.finish(false, now))
            assertEquals(0, session.night.unknownSec)
            assertEquals(60, session.night.sleepSec)
            assertEquals(listOf(Phase.QUIET, Phase.PAUSED, Phase.PAUSED), session.samples.map { it.phase })
            assertEquals(86_400, session.samples[1].seconds)
            assertEquals(session.night.totalSec - 60, session.pausedSeconds())
            assertEquals(session, store.session(run.id))
        }
    }
}
