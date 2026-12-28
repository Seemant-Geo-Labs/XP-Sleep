package com.seemantgeolabs.xpsleep

import android.app.AlarmManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.timebase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackerCountdownTest : TrackerFixture() {
    private val options = Preferences(alarmDefaults = Alarm(id = "defaults", tone = Tone.SILENT))
    private val nap = NapSettings(5, smartMin = 10, useDefaults = true)

    @Test fun aNapCanRingEarlyAfterMovementDuringItsOwnWindow() = runBlocking {
        val at = now()
        val start = at - 6 * MINUTE
        val alarm = nap.toAlarm(start, options)
        val run = Running(start, options, napMin = nap.duration, napAlarmId = alarm.id, clock = context.timebase())
        tracker(run, alarm = alarm, rest = 5).use { engine ->
            val due = requireNotNull(clock.book.armed)
            assertTrue(alarm.hasSmartWindow(options, run))
            input.movement(true)
            assertTrue(Analysis.smartWake(due, at, engine.tick(at).recent))
            val ring = withTimeout(10_000) { requireNotNull(AlarmService.active.first { it != null }) }
            assertEquals(due, ring.due)
            assertTrue(ring.smart)
            AlarmService.respond(context, ring, false)
            withTimeout(10_000) { AlarmService.active.first { it == null } }
            assertNull(clock.book.planned)
            assertEquals(300, requireNotNull(engine.finish(false, at)).night.sleepSec)
        }
    }

    @Test fun aNapLeftInTheAlarmScheduleCannotUseActivityFromAnotherSession() = runBlocking {
        val at = now()
        val stale = nap.toAlarm(at - 6 * MINUTE, options)
        // A process can stop after the journal commits and before the alarm store is updated.
        clock.schedule(stale)
        val due = requireNotNull(clock.book.armed)
        val run = Running(at - 3 * MINUTE, options, clock = context.timebase())
        tracker(run, rest = 2).use { engine ->
            assertFalse(stale.hasSmartWindow(options, run))
            input.movement(true)
            assertTrue(Analysis.smartWake(due, at, engine.tick(at).recent))
            instrument.waitForIdleSync()
            assertNull(withTimeoutOrNull(1500) { AlarmService.active.first { it != null } })
            assertTrue(clock.book.ringing.isEmpty())
            assertEquals(due, clock.book.armed)
            assertEquals(due.at, context.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime)
            assertEquals(120, requireNotNull(engine.finish(false, at)).night.sleepSec)
        }
    }
}
