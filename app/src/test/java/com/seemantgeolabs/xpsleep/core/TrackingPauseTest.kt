package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class TrackingPauseTest {
    private val start = 1_798_345_600_000L
    private val prefs = Preferences(flipPause = true)
    private val base = Timebase(5, start - DAY)
    private val run = Running(start, prefs, clock = base)

    @Test fun legacySessionsAndUnboundedPausesHaveNoDeadline() {
        val old = json.decodeFromString<Running>("""{"start":$start,"prefs":{},"paused":true}""")
        assertFalse(old.prefs.flipPause)
        assertNull(old.resumeAt)
        assertNull(old.pauseCheckElapsed)
        assertFalse(old.resumeDue(start + DAY))
        assertEquals(start + HOUR, old.pauseEnd(start + HOUR))
        val paused = requireNotNull(run.changePause(start, 0, 0))
        assertTrue(paused.paused)
        assertEquals(1, paused.pauseRevision)
        assertNull(paused.resumeAt)
        assertFalse(paused.resumeDue(start + DAY))
        assertFalse(paused.needsSensors)
        assertEquals(run.copy(pauseRevision = 2), paused.changePause(start + DAY, 0, 1))
        assertNull(run.pauseCheckElapsed)
        assertFalse(run.resumeDue(start + DAY))
    }

    @Test fun onlyTheCurrentControlCanChangeThePauseAndTheAllowedLengthsAreExplicit() {
        assertEquals(listOf(5, 10, 15, 30, 60), pauseLengths)
        assertEquals(5, FLIP_PAUSE_MIN)
        assertNull(run.changePause(start - 1, 0, 0))
        assertNull(run.changePause(start, 0, 1))
        for (length in listOf(-1, 1, 4, 6, 11, 20, 61, Int.MAX_VALUE)) {
            assertNull(run.changePause(start, length, 0))
        }
        for (length in pauseLengths) {
            val at = start + 5111
            val paused = requireNotNull(run.changePause(at, length, 0))
            val end = at + length * MINUTE
            assertEquals(end, paused.resumeAt)
            assertEquals(1, paused.pauseRevision)
            assertFalse(paused.resumeDue(end - 1))
            assertTrue(paused.resumeDue(end))
            assertTrue(paused.resumeDue(end + HOUR))
            assertEquals(end - 1, paused.pauseEnd(end - 1))
            assertEquals(end, paused.pauseEnd(end))
            assertEquals(end, paused.pauseEnd(end + 1))
            assertNull(paused.changePause(at, length, 0))
            assertNull(paused.changePause(at, 0, 0))
            assertNull(paused.changePause(at, length, 1))
            val resumed = requireNotNull(paused.changePause(at + 1, 0, 1))
            assertEquals(run.copy(pauseRevision = 2), resumed)
            assertNull(resumed.changePause(end, 0, 1))
            assertFalse(resumed.resumeDue(end))
            assertNull(resumed.pauseCheckElapsed)
        }
    }

    @Test fun clockChangesAndProcessRecoveryPreserveTheMonotonicDeadline() {
        val paused = requireNotNull(run.changePause(start + MINUTE, 5, 0))
        val restored = json.decodeFromString<Running>(json.encodeToString(paused))
        assertEquals(paused, restored)
        assertNull(paused.copy(clock = null).pauseCheckElapsed)
        for (offset in listOf(-DAY, 0, 45 * MINUTE, DAY)) {
            val current = Timebase(base.boot, base.origin + offset)
            val resumed = restored.copy(clock = current.resume(restored.clock, DAY + 2 * MINUTE, start + MINUTE), clockShift = offset)
            assertEquals(DAY + 6 * MINUTE, resumed.pauseCheckElapsed)
            assertEquals(start + 6 * MINUTE, requireNotNull(resumed.clock).at(requireNotNull(resumed.pauseCheckElapsed)))
            assertFalse(resumed.resumeDue(start + 6 * MINUTE - 1))
            assertTrue(resumed.resumeDue(start + 6 * MINUTE))
        }
    }

    @Test fun theGestureNeedsExplicitConsentAndAnActiveMotionStream() {
        assertTrue(run.detectFlip)
        assertFalse(run.copy(prefs = Preferences()).detectFlip)
        assertFalse(run.copy(prefs = prefs.copy(motion = false)).detectFlip)
        assertFalse(run.copy(paused = true).detectFlip)
        assertFalse(run.copy(savingPower = true).detectFlip)
        assertFalse(run.copy(prefs = prefs.copy(timerOnly = true)).detectFlip)
        assertTrue(prefs.forSession(true, false, false).flipPause)
        assertTrue(prefs.forSession(false, true, false).flipPause)
        assertFalse(Preferences().forSession(false, true, true).flipPause)
        assertFalse(prefs.copy(motion = false).forSession(false, true, true).flipPause)
        assertFalse(prefs.copy(timerOnly = true).forSession(false, false, false).flipPause)
        val restore = RestoreOptions(preferences = true)
        assertFalse(restore.restoredPreferences(prefs).flipPause)
        assertTrue(restore.copy(automation = true).restoredPreferences(prefs).flipPause)
    }

    @Test fun finishingATimerDuringOrAfterItsPauseCountsOnlyTheRequestedBreak() {
        val timer = run.copy(prefs = prefs.copy(timerOnly = true).forSession(false, false, false))
        val pause = start + MINUTE
        val paused = requireNotNull(timer.changePause(pause, 5, 0))
        val end = pause + 5 * MINUTE
        val markers = listOf(Event(start - 1, EventType.WAKE), Event(start, EventType.START),
            Event(pause, EventType.PAUSE), Event(end + 1, EventType.NOTE), Event(start + DAY, EventType.STOP))
        val early = Analysis.finish(paused, end - 1000, emptyList(), markers)
        assertEquals(299, early.pausedSeconds())
        assertEquals(markers.subList(1, 3), early.events)
        val exact = Analysis.finish(paused, end, emptyList(), markers)
        assertTrue(paused.pendingPause(end, emptyList(), markers).isEmpty())
        assertEquals(300, exact.pausedSeconds())
        assertEquals(Event(end, EventType.RESUME, "Timed pause ended"), exact.events.last())
        val late = Analysis.finish(paused, end + HOUR, emptyList(), markers)
        assertEquals(300, late.pausedSeconds())
        assertEquals(exact.events + markers[3], late.events)
        assertTrue(late.night.pendingTimer)
        assertTrue(late.samples.isEmpty())
        val full = List(MAX_EVENTS) { Event(pause, EventType.NOTE) }
        assertEquals(full, paused.finishedMarkers(end, full))
        assertEquals(MAX_EVENTS, paused.finishedMarkers(end, full.dropLast(1)).size)
    }

    @Test fun anInterruptedSensorSessionReconstructsOnlyTheUnwrittenPartOfTheBreak() {
        val at = start + MINUTE
        val end = at + 5 * MINUTE
        val paused = requireNotNull(run.changePause(at, 5, 0))
        val first = Sample(start, 60, Phase.QUIET, movement = 1)
        val notes = listOf(Event(at, EventType.PAUSE), Event(at + MINUTE, EventType.NOTE))
        val early = Analysis.finish(paused, at + MINUTE, listOf(first), notes)
        assertEquals(listOf(first, Sample(at, 60, Phase.PAUSED)), early.samples)
        assertEquals(0, early.night.unknownSec)
        assertEquals(60, early.pausedSeconds())
        val late = Analysis.finish(paused, end + MINUTE, early.samples, notes)
        assertEquals(early.samples + Sample(at + MINUTE, 240, Phase.PAUSED), late.samples)
        assertEquals(60, late.night.sleepSec)
        assertEquals(60, late.night.unknownSec)
        assertEquals(300, late.pausedSeconds())
        assertEquals(end, late.events.single { it.type == EventType.RESUME }.at)
        assertEquals(late, Analysis.finish(paused, late.night.end, late.samples, notes))
        assertEquals(listOf(first), Analysis.finish(paused, end, listOf(first), emptyList()).samples)
        val closed = notes + Event(at + MINUTE, EventType.RESUME)
        assertEquals(early.samples, Analysis.finish(paused, end - 1, early.samples, closed).samples)
    }

    @Test fun recoveryOfAnOpenManualPauseRespectsTheMaximumIntervalLengthAndSampleBudget() {
        val paused = requireNotNull(run.changePause(start, 0, 0))
        val events = listOf(Event(start, EventType.PAUSE))
        val long = Analysis.finish(paused, start + MAX_NIGHT, emptyList(), events)
        assertEquals(listOf(Sample(start, 86_400, Phase.PAUSED), Sample(start + DAY, 86_400, Phase.PAUSED)), long.samples)
        assertEquals(0, long.night.unknownSec)
        val inputs = List(MAX_SAMPLES) { Sample(start + it * 1000L, 1, Phase.PAUSED) }
        assertEquals(inputs, Analysis.finish(paused, start + MAX_NIGHT, inputs, events).samples)
        val lastSlot = inputs.dropLast(1)
        val finalPause = Sample(start + lastSlot.size * 1000L, 86_400, Phase.PAUSED)
        assertEquals(listOf(finalPause), paused.pendingPause(start + MAX_NIGHT, lastSlot, events))
        assertEquals(listOf(Sample(start, 1, Phase.PAUSED)), paused.pendingPause(start + 1000, emptyList(), events))
        assertTrue(paused.pendingPause(start + 999, emptyList(), events).isEmpty())
        val short = Analysis.finish(paused, start + 1999, emptyList(), events)
        assertEquals(listOf(Sample(start, 1, Phase.PAUSED)), short.samples)
    }

    @Test fun onlyTimersAndExplicitlyTimedBreaksCanExtendPastAnInterruptedCheckpoint() {
        val first = start + MINUTE
        val now = start + HOUR
        val paused = requireNotNull(run.changePause(first, 5, 0))
        val manual = requireNotNull(run.changePause(first, 0, 0))
        assertEquals(first, run.recoveryStop(now, first))
        assertEquals(first, manual.recoveryStop(now, first))
        assertEquals(first, paused.copy(paused = false).recoveryStop(now, first))
        assertEquals(first + MINUTE, paused.recoveryStop(first + MINUTE, first))
        assertEquals(first + 5 * MINUTE, paused.recoveryStop(now, first))
        assertEquals(first + 8 * MINUTE, paused.recoveryStop(now, first + 8 * MINUTE))
        val timer = paused.copy(prefs = Preferences(timerOnly = true))
        assertEquals(now, timer.recoveryStop(now, first))
        assertEquals(start + MAX_NIGHT, timer.recoveryStop(now + 3 * DAY, first))
        val limited = paused.copy(prefs = Preferences(endRule = EndRule(60)), resumeAt = now + MINUTE)
        assertEquals(now, limited.recoveryStop(now + 2 * MINUTE, first))
    }
}
