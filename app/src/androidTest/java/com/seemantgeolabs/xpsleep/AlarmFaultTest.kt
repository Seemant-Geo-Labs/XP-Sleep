package com.seemantgeolabs.xpsleep

import android.app.AlarmManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.alarms.ScheduleProblem
import com.seemantgeolabs.xpsleep.alarms.ScheduleRejected
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.SCHEDULE_ID
import com.seemantgeolabs.xpsleep.platform.channels
import com.seemantgeolabs.xpsleep.platform.notifications
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlarmFaultTest {
    private val instrument get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrument.targetContext
    private val system get() = context.getSystemService(AlarmManager::class.java)
    private val clock get() = AlarmClock.get(context)
    private val original = Alarm(kind = AlarmKind.NAP, fixed = now() + 15 * MINUTE, tone = Tone.SILENT)
    private val next = original.copy(id = newId(), fixed = now() + 5 * MINUTE)
    private var started = false

    @Before fun start() {
        require(clock.book.alarms.isEmpty() && clock.book.ringing.isEmpty() && clock.exact)
        if (Build.VERSION.SDK_INT >= 33) {
            instrument.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        context.channels()
        started = true
        clock.schedule(original)
    }

    @After fun clean() {
        if (!started) return
        runBlocking {
            clock.book.ringing.forEach { AlarmService.respond(context, it, false) }
            withTimeout(10_000) { AlarmService.active.first { it == null } }
        }
        clock.remove(original.id)
        assertNull(system.nextAlarmClock)
    }

    @Test fun aRefusedRegistrationRestoresThePreviousAlarmAndStoredSchedule() {
        val requested = mutableListOf<Long>()
        val failing = AlarmClock(context) { info, intent ->
            requested += info.triggerTime
            if (info.triggerTime != original.fixed) throw SecurityException("access changed")
            system.setAlarmClock(info, intent)
        }
        val rejected = assertThrows(ScheduleRejected::class.java) { failing.schedule(next) }
        assertEquals(ScheduleProblem.DELIVERY.message, rejected.message)
        assertEquals(listOf(next.fixed, original.fixed), requested)
        assertEquals(clock.book, failing.book)
        assertEquals(original.fixed, failing.book.armed?.at)
        assertEquals(original.fixed, system.nextAlarmClock?.triggerTime)
        assertEquals(clock.book, AlarmClock(context).book)
        assertThrows(ScheduleRejected::class.java) {
            failing.restore(listOf(Alarm(days = 127)), Preferences(autoTrack = true)) { fail("Unexpected commit") }
        }
        assertEquals(clock.book, AlarmClock(context).book)
        assertEquals(original.fixed, system.nextAlarmClock?.triggerTime)
    }

    @Test fun failedJournalCommitRestoresTheEarlierScheduleEvenAfterAndroidAcceptedTheCountdown() {
        val goal = next.copy(kind = AlarmKind.GOAL, title = "Sleep goal")
        for (alarm in listOf(goal, next)) {
            val failed = assertThrows(IllegalStateException::class.java) {
                clock.startCountdown(alarm) {
                    assertEquals(listOf(original, alarm), clock.book.alarms)
                    assertEquals(alarm.fixed, system.nextAlarmClock?.triggerTime)
                    error("Journal full")
                }
            }
            assertEquals("Journal full", failed.message)
            assertEquals(original.fixed, system.nextAlarmClock?.triggerTime)
            assertEquals(listOf(original), clock.book.alarms)
            assertEquals(clock.book, AlarmClock(context).book)
        }
        for (alarm in listOf(Alarm(), goal.copy(enabled = false), next.copy(fixed = now() - 1))) {
            assertThrows(IllegalArgumentException::class.java) {
                clock.startCountdown(alarm) { fail("Unexpected journal commit") }
            }
        }
        assertEquals(listOf(original), clock.book.alarms)
        assertEquals(original.fixed, system.nextAlarmClock?.triggerTime)
    }

    @Test fun aCountdownCannotCommitTrackingAfterAndroidRejectsTheNewWakeTime() {
        val failing = AlarmClock(context) { info, operation ->
            if (info.triggerTime != original.fixed) throw SecurityException("access changed")
            system.setAlarmClock(info, operation)
        }
        assertThrows(ScheduleRejected::class.java) {
            failing.startCountdown(next.copy(kind = AlarmKind.GOAL)) { fail("Unexpected journal commit") }
        }
        assertEquals(clock.book, failing.book)
        assertEquals(original.fixed, system.nextAlarmClock?.triggerTime)
        assertEquals(clock.book, AlarmClock(context).book)
    }

    @Test fun retryAfterARejectedRescheduleClearsTheWarningAndArmsTheOriginalDeadline() = runBlocking {
        var blocked = true
        val failing = AlarmClock(context) { info, intent ->
            if (blocked) error("Android refused the request")
            system.setAlarmClock(info, intent)
        }
        failing.reschedule()
        assertEquals(ScheduleProblem.DELIVERY, failing.book.problem)
        assertEquals(original.fixed, failing.book.planned?.at)
        assertNull(failing.book.armed)
        context.awaitNotice(SCHEDULE_ID)
        assertTrue(context.notifications().activeNotifications.any { it.id == SCHEDULE_ID })
        blocked = false
        failing.reschedule()
        assertEquals(original.fixed, failing.book.armed?.at)
        assertNull(failing.book.problem)
        assertEquals(failing.book, AlarmClock(context).book)
        context.awaitRemoval(SCHEDULE_ID)
        assertFalse(context.notifications().activeNotifications.any { it.id == SCHEDULE_ID })
        assertEquals(original.fixed, system.nextAlarmClock?.triggerTime)
    }

    @Test fun theOriginalAlarmKeepsRingingWhenAndroidRefusesTheSnooze() = runBlocking {
        assertTrue(clock.fire(original.id, requireNotNull(original.fixed), smart = true))
        withTimeout(8000) { clock.state.first { it.ringing.isNotEmpty() } }
        val ring = clock.book.ringing.single()
        assertEquals(original, ring.due.alarm)
        assertTrue(ring.smart)
        withTimeout(8000) { AlarmService.active.first { it == ring } }
        val failing = AlarmClock(context) { _, _ -> throw SecurityException("access changed") }
        assertNull(failing.resolve(ring.occurrence, ring.due.at, true))
        assertTrue(failing.book.snoozeFailed)
        assertEquals(clock.book.ringing, failing.book.ringing)
        assertTrue(failing.book.alarms.isEmpty())
        assertNull(system.nextAlarmClock)
        assertEquals(clock.book, AlarmClock(context).book)
        assertEquals(ring, AlarmService.active.value)
    }

    @Test fun movingAPowerNapEarlierCannotReviveACanceledNapOrLoseTheOriginalAlarm() {
        val failing = AlarmClock(context) { info, operation ->
            if (info.triggerTime != original.fixed) throw SecurityException("blocked")
            system.setAlarmClock(info, operation)
        }
        val earlier = requireNotNull(next.fixed)
        assertFalse(failing.advanceNap(original, earlier))
        assertEquals(original.fixed, system.nextAlarmClock?.triggerTime)
        assertEquals(clock.book, failing.book)
        assertFalse(clock.advanceNap(original, requireNotNull(original.fixed)))
        assertFalse(clock.advanceNap(original, now() - MINUTE))
        assertTrue(clock.advanceNap(original, earlier))
        assertEquals(earlier, system.nextAlarmClock?.triggerTime)
        assertFalse(clock.advanceNap(original, earlier - MINUTE))
        clock.remove(original.id)
        assertFalse(clock.advanceNap(original, earlier))
        assertTrue(clock.book.alarms.isEmpty())
        assertNull(system.nextAlarmClock)
    }

    @Test fun editsAndRemovalRequireTheCurrentOccurrence() {
        val changed = original.copy(fixed = next.fixed)
        clock.schedule(changed, original)
        val updated = clock.book
        assertThrows(IllegalArgumentException::class.java) { clock.schedule(original.copy(title = "Stale"), original) }
        assertThrows(IllegalArgumentException::class.java) { clock.schedule(next, changed) }
        assertThrows(IllegalArgumentException::class.java) { clock.remove(original.id, original) }
        assertEquals(updated, clock.book)
        assertEquals(updated, AlarmClock(context).book)
        assertEquals(changed.fixed, system.nextAlarmClock?.triggerTime)
        clock.remove(changed.id, changed)
        assertThrows(IllegalArgumentException::class.java) { clock.schedule(changed.copy(title = "Stale"), changed) }
        assertNull(system.nextAlarmClock)
        assertTrue(clock.book.alarms.isEmpty())
    }
}
