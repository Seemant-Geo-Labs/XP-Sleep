package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class TimebaseTest {
    private val at = 1_798_345_600_000L
    private val base = Timebase(8, at - DAY)
    private val run = Running(at, Preferences(), clock = base)

    @Test fun journalTimestampsUseEpochMillisecondsFromTheWallClock() {
        val before = System.currentTimeMillis()
        val reading = now()
        val after = System.currentTimeMillis()
        assertTrue(reading in minOf(before, after)..maxOf(before, after))
        assertEquals(reading, reading.local().toInstant().toEpochMilli())
    }

    @Test fun bootZeroIsAValidClockForRecoveryAndRinging() {
        val first = base.copy(boot = 0)
        val changed = first.copy(origin = first.origin + HOUR)
        val ring = Ring(Due(Alarm(kind = AlarmKind.NAP, fixed = at), at), at, clock = first)
        assertEquals(HOUR, changed.changeSince(first))
        assertSame(first, changed.resume(first, DAY, at))
        assertEquals(DAY, ring.startElapsed(changed))
        assertEquals(at + HOUR, ring.deadlineAt(changed).at)
        assertEquals(at + 1, changed.resume(first, DAY, at + 1).at(DAY))
    }

    @Test fun sameBootTracksElapsedTimeAcrossWallClockJumps() {
        assertEquals(at, base.at(DAY))
        val saved = json.decodeFromString<Running>(json.encodeToString(run))
        assertEquals(run, saved)
        for (delta in listOf(-DAY, -HOUR, -5000, 5000, 30 * MINUTE, DAY)) {
            val current = Timebase(8, base.origin + delta)
            assertEquals(delta, current.changeSince(base))
            val resumed = current.resume(saved.clock, DAY + HOUR, at + 50 * MINUTE)
            assertEquals(base, resumed)
            assertEquals(at + HOUR, resumed.at(DAY + HOUR))
            assertEquals(delta, run.clockChange(at + HOUR, at + HOUR + delta))
            val changed = run.copy(clockShift = delta)
            assertNull(changed.clockChange(at + 2 * HOUR, at + 2 * HOUR + delta))
            assertEquals(0L, changed.clockChange(at + 2 * HOUR, at + 2 * HOUR + 2))
        }
    }

    @Test fun rebootOrMissingBootCountFallsBackToWallTimeAndNeverPrecedesLastEvidence() {
        for (boot in listOf(-1, 0, 9)) {
            val after = Timebase(boot, at + HOUR)
            assertEquals(0, after.changeSince(base))
            assertEquals(0, after.changeSince(null))
            assertEquals(after, after.resume(null, 5000, at))
            assertEquals(after, after.resume(base, 5000, at))
            val behind = Timebase(boot, at - DAY)
            val resumed = behind.resume(base, 5000, at + MINUTE)
            assertEquals(boot, resumed.boot)
            assertEquals(at + MINUTE, resumed.at(5000))
            assertEquals(at + MINUTE + 200, resumed.at(5200))
        }
        assertEquals(0, Timebase(-1, at).changeSince(Timebase(-1, at - DAY)))
        assertEquals(base, base.resume(base, DAY, at))
        val adjusted = base.resume(base, DAY, at + 1)
        assertEquals(at + 1, adjusted.at(DAY))
    }

    @Test fun subFiveSecondDriftDoesNotAddClockEventsOrMoveTimers() {
        for (delta in listOf(-4999L, -1L, 0L, 1L, 4999L)) {
            assertNull(run.clockChange(at, at + delta))
            assertEquals(0L, Timebase(8, base.origin + delta).changeSince(base))
        }
        val shifted = run.copy(clockShift = 5000)
        assertNull(shifted.clockChange(at, at + 4999))
        assertNull(shifted.clockChange(at, at + 1000))
        assertEquals(0L, shifted.clockChange(at, at + 999))
        assertEquals(0L, shifted.clockChange(at, at - 4000))
        assertEquals(10_000L, shifted.clockChange(at, at + 10_000))
        val event = Event(at + MINUTE, EventType.CLOCK, "Clock changed")
        val events = EventIndex(listOf(Event(at, EventType.START), event))
        assertEquals(listOf(event), events.forFilter("Clock changes"))
    }

    @Test fun finishPreservesSavedSamplesAndStillEnforcesRecordingLimits() {
        assertEquals(at + 1000, run.stopAt(at, at))
        assertEquals(at + HOUR, run.stopAt(at - HOUR, at + HOUR))
        assertEquals(at + 2 * HOUR, run.stopAt(at + 2 * HOUR, at + HOUR))
        assertEquals(at + MAX_NIGHT, run.stopAt(at + 3 * DAY, at + HOUR))
        val limited = run.copy(prefs = Preferences(endRule = EndRule(90)))
        assertEquals(at + 90 * MINUTE, limited.stopAt(at + 4 * HOUR, at + MINUTE))
        assertEquals(at + 4 * HOUR, limited.copy(napMin = 45).stopAt(at + 4 * HOUR, at + MINUTE))
        val readings = listOf(Sample(at, 3600, Phase.QUIET, movement = 2))
        val event = Event(at + HOUR, EventType.NOTE, "Last marker")
        val saved = Analysis.finish(run, run.stopAt(at, event.at), readings, listOf(event))
        assertEquals(readings, saved.samples)
        assertEquals(listOf(event), saved.events)
        assertEquals(3600, saved.night.sleepSec)
    }

    @Test fun calendarAlarmsKeepWallTimeWhileCountdownsKeepRemainingDuration() {
        val daily = Alarm(days = 127, minute = 435)
        assertSame(daily, daily.shiftTimer(-HOUR))
        val nap = NapSettings(20).toAlarm(at, Preferences())
        val snooze = requireNotNull(daily.followUp(at, true))
        val check = requireNotNull(daily.copy(checkMin = 2).followUp(at, false))
        val backup = requireNotNull(daily.copy(options = WakeOptions(backupAfterMin = 5)).backup(at))
        for (alarm in listOf(nap, snooze, check, backup)) {
            val deadline = requireNotNull(alarm.fixed)
            assertSame(alarm, alarm.shiftTimer(0))
            for (shift in listOf(-2 * HOUR, 30 * MINUTE)) {
                assertEquals(alarm.copy(fixed = deadline + shift), alarm.shiftTimer(shift).checked())
                assertEquals(alarm, alarm.shiftTimer(shift).shiftTimer(-shift))
            }
        }
        assertEquals(1L, nap.shiftTimer(-2 * at).checked().fixed)
        assertEquals(4_102_444_800_000L, nap.shiftTimer(3 * at).checked().fixed)
    }

    @Test fun ringingFadesAndSoundDelayFollowElapsedTimeAcrossClockJumps() {
        val deadline = at + 12 * MINUTE
        val due = Due(Alarm(kind = AlarmKind.NAP, fixed = deadline), deadline)
        val ring = Ring(due, at, true, base)
        val calendar = ring.copy(due = Due(Alarm(), deadline))
        assertEquals(ring, json.decodeFromString<Ring>(json.encodeToString(ring)))
        for (delta in listOf(-DAY, -MINUTE, 0L, HOUR, DAY)) {
            val current = base.copy(origin = base.origin + delta)
            assertEquals(DAY, ring.startElapsed(current))
            assertEquals(deadline + delta, ring.deadlineAt(current).at)
            assertEquals(ring.deadlineAt(current).at, ring.deadlineAt(current).alarm.fixed)
            assertEquals(deadline, ring.due.at)
            assertEquals(DAY, calendar.startElapsed(current))
            assertSame(calendar.due, calendar.deadlineAt(current))
        }
        val reboot = Timebase(9, at + 4000)
        assertEquals(-4000, ring.startElapsed(reboot))
        assertSame(due, ring.deadlineAt(reboot))
        assertEquals(-4000, ring.copy(clock = null).startElapsed(reboot))
        assertEquals(-4000, ring.copy(clock = Timebase(-1, 1)).startElapsed(Timebase(-1, at + 4000)))
        assertEquals(0L, Ring(due, at).startElapsed(Timebase(1, at)))
    }

    @Test fun waitingAlarmsStartTheirOwnRingingPeriodWhenActivated() {
        val deadline = at + 20 * MINUTE
        val first = Ring(Due(Alarm(), at), at, clock = base)
        val next = Ring(Due(Alarm(kind = AlarmKind.NAP, fixed = deadline), deadline), at, true, base)
        val last = Ring(Due(Alarm(), at), at, clock = base)
        val base2 = base.copy(origin = base.origin - 40 * MINUTE)
        val head = at - 35 * MINUTE
        val remaining = listOf(first, next, last).nextRing(head, base2)
        assertEquals(listOf(next.copy(started = head, clock = base2, due = next.deadlineAt(base2)), last), remaining)
        val promoted = remaining.first()
        assertEquals(DAY + 5 * MINUTE, promoted.startElapsed(base2))
        assertEquals(deadline - 40 * MINUTE, promoted.deadlineAt(base2).at)
        assertEquals(deadline, promoted.deadlineAt(base).at)
        assertEquals(listOf(last.copy(started = at + MINUTE)), remaining.nextRing(at + MINUTE, base))
        assertTrue(listOf(first).nextRing(at, base).isEmpty())
        assertTrue(emptyList<Ring>().nextRing(at, base).isEmpty())
    }

    @Test fun snoozeCutoffsForSmartNapsMoveWithTheTimerWhileCalendarCutoffsStayFixed() {
        val options = WakeOptions(snooze = SnoozeRule(pastDeadline = false), backupAfterMin = 2)
        val scheduled = Alarm(options = options, snoozes = 5, checkMin = 5)
        val deadline = at + 10 * MINUTE
        val nap = scheduled.copy(kind = AlarmKind.NAP, fixed = deadline)
        val child = requireNotNull(nap.followUp(at, true, deadline)).checked()
        val calendar = requireNotNull(scheduled.followUp(at, true, deadline)).checked()
        assertTrue(child.countdownDeadline)
        assertFalse(calendar.countdownDeadline)
        val current = base.copy(origin = base.origin + HOUR)
        val due = Ring(Due(child, requireNotNull(child.fixed)), at, clock = base).deadlineAt(current)
        assertEquals(deadline + HOUR, due.alarm.stopSnoozeAt)
        assertEquals(5, due.alarm.snoozeLimit(at + HOUR + 5 * MINUTE, due.at))
        assertEquals(0, calendar.shiftTimer(HOUR).snoozeLimit(at + HOUR, due.at))
        val second = requireNotNull(due.alarm.followUp(due.at, true, due.at)).checked()
        assertTrue(second.countdownDeadline)
        assertEquals(deadline, second.shiftTimer(-HOUR).stopSnoozeAt)
        assertFalse(requireNotNull(child.followUp(at, false)).checked().countdownDeadline)
        assertFalse(requireNotNull(child.backup(at)).checked().countdownDeadline)
        assertFalse(requireNotNull(nap.copy(options = WakeOptions()).followUp(at, true)).countdownDeadline)
        assertThrows(IllegalArgumentException::class.java) { scheduled.copy(countdownDeadline = true).checked() }
        assertThrows(IllegalArgumentException::class.java) { child.copy(stopSnoozeAt = null).checked() }
    }
}
