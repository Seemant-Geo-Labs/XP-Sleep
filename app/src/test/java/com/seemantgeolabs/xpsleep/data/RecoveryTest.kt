package com.seemantgeolabs.xpsleep.data

import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test

class RecoveryTest {
    private val start = 1_780_000_000_000L
    private val run = Running(start, Preferences(endRule = EndRule(60)))
    private val limit = run.finishLimit
    private val first = Event(start, EventType.START)
    private val stop = Event(limit, EventType.STOP)
    private val gap = Event(limit, EventType.GAP)
    private val reading = Sample(start, 120, Phase.QUIET, movement = 1)
    private val saved = Checkpoint(run, listOf(reading), listOf(first))
    private fun Checkpoint.atLimit(at: Long = limit) = requireNotNull(recover(at, Recovery.LIMIT))

    @Test fun onlyAnExpiredSessionWithAConfiguredLimitCanUseThatLimit() {
        assertThrows(IllegalArgumentException::class.java) { saved.atLimit(limit - 1) }
        assertThrows(IllegalArgumentException::class.java) { saved.copy(run = run.copy(napMin = 20)).atLimit() }
        val unbounded = saved.copy(run = run.copy(prefs = Preferences()))
        assertThrows(IllegalArgumentException::class.java) { unbounded.atLimit(start + MAX_NIGHT) }
        val entry = saved.atLimit()
        assertEquals(limit, entry.night.end)
        assertEquals(120, entry.night.sleepSec)
        assertEquals(3480, entry.night.unknownSec)
        assertEquals(listOf(first, gap, stop), entry.events)
        assertEquals(entry, saved.atLimit(limit + 3 * DAY))
        assertEquals(entry, saved.copy(events = entry.events).atLimit())
        assertNull(saved.recover(limit, Recovery.DISCARD))
    }

    @Test fun theCheckpointChoiceKeepsEarlierReadingsAndAnyLaterMarker() {
        val note = Event(start + 5 * MINUTE, EventType.NOTE, "Reading")
        val markers = listOf(first, note)
        val interrupted = saved.copy(events = markers)
        val entry = requireNotNull(interrupted.recover(limit + HOUR, Recovery.CHECKPOINT))
        assertEquals(note.at, entry.night.end)
        assertEquals(markers, entry.events)
        assertEquals(120, entry.night.sleepSec)
        assertEquals(180, entry.night.unknownSec)
        assertEquals(markers + gap + stop, interrupted.atLimit().events)
    }

    @Test fun reachingTheLimitNeverCreatesReadingsOrRestWithoutEvidence() {
        val empty = Checkpoint(run, emptyList(), emptyList())
        val entry = empty.atLimit()
        assertEquals(start, empty.lastTime)
        assertTrue(entry.samples.isEmpty())
        assertFalse(entry.night.hasSleepEstimate)
        assertEquals(3600, entry.night.unknownSec)
        assertEquals(listOf(gap, stop), entry.events)
        val timer = empty.copy(run = run.copy(prefs = run.prefs.copy(timerOnly = true))).atLimit()
        assertTrue(timer.night.pendingTimer)
        assertEquals(listOf(stop), timer.events)
        val timed = requireNotNull(run.changePause(limit - MINUTE, 5, 0))
        val pause = Event(limit - MINUTE, EventType.PAUSE)
        val paused = empty.copy(run = timed, events = listOf(pause)).atLimit()
        assertFalse(paused.night.hasSleepEstimate)
        assertEquals(listOf(pause, stop), paused.events)
        assertEquals(listOf(Sample(pause.at, 60, Phase.PAUSED)), paused.samples)
    }

    @Test fun gapMarkersRequireMoreThanFiveSecondsAndStopFitsInTheLastFreeSlot() {
        val near = saved.copy(samples = listOf(reading.copy(seconds = 3595)))
        assertEquals(listOf(first, stop), near.atLimit().events)
        assertEquals(5, near.atLimit().night.unknownSec)
        val earlier = near.copy(samples = listOf(reading.copy(at = start + 999, seconds = 3594)))
        assertEquals(listOf(first, gap, stop), earlier.atLimit().events)
        val notes = List(MAX_EVENTS) { Event(start + it, EventType.NOTE, "Test") }
        assertEquals(notes, saved.copy(events = notes).atLimit().events)
        for (count in 1..2) {
            val result = saved.copy(events = notes.dropLast(count)).atLimit()
            assertEquals(MAX_EVENTS, result.events.size)
            assertEquals(stop, result.events.last())
            assertEquals(count == 2, gap in result.events)
        }
    }

    @Test fun obsoleteMarkersDoNotConsumeTheStopSlotOrChangeTheRecordedSpan() {
        val markers = listOf(first.copy(at = start - 1), first, stop.copy(at = limit + 1))
        val restored = saved.copy(events = markers).atLimit()
        assertEquals(listOf(first, gap, stop), restored.events)
        assertEquals(limit, restored.night.end)
        assertEquals(listOf(reading), restored.samples)
        val lastNote = Event(limit - 1, EventType.NOTE, "Last note")
        val stale = saved.copy(samples = listOf(reading, reading.copy(at = limit)), events = markers + lastNote)
        assertEquals(listOf(first, lastNote, gap, stop), stale.atLimit().events)
        assertEquals(restored, saved.copy(events = listOf(first, gap)).atLimit())
    }

    @Test fun aTimedBreakThatEndedBeforeTheLimitCannotHideTheFollowingGap() {
        val begin = start + 2 * MINUTE
        val end = begin + 5 * MINUTE
        val paused = requireNotNull(run.changePause(begin, 5, 0))
        val events = listOf(first, Event(begin, EventType.PAUSE), Event(end + MINUTE, EventType.NOTE, "Reading"))
        val checkpoint = Checkpoint(paused, listOf(reading), events)
        val result = checkpoint.atLimit()
        assertEquals(300, result.pausedSeconds())
        assertEquals(3180, result.night.unknownSec)
        assertEquals(120, result.night.sleepSec)
        assertEquals(listOf(EventType.START, EventType.PAUSE, EventType.RESUME, EventType.NOTE, EventType.GAP,
            EventType.STOP), result.events.map { it.type })
        assertEquals(end, result.events.single { it.type == EventType.RESUME }.at)
        assertEquals(result, checkpoint.copy(events = result.events, samples = result.samples).atLimit())
        assertEquals(listOf(reading, Sample(begin, 300, Phase.PAUSED)), result.samples)
    }

    @Test fun earlierMarkersCannotReplaceTheFinalResumeGapOrStop() {
        val pause = Event(limit - 6 * MINUTE, EventType.PAUSE)
        val paused = requireNotNull(run.changePause(pause.at, 5, 0))
        val earlier = listOf(first, Event(start + MINUTE, EventType.PAUSE), Event(start + 2 * MINUTE, EventType.RESUME),
            Event(start + 3 * MINUTE, EventType.GAP), pause)
        val result = Checkpoint(paused, listOf(reading.copy(seconds = 60)), earlier).atLimit()
        val resume = Event(limit - MINUTE, EventType.RESUME, "Timed pause ended")
        assertEquals(earlier + resume + gap + stop, result.events)
        assertEquals(360, result.pausedSeconds())
        assertEquals(listOf(stop), paused.closingEvents(limit, result.events.dropLast(1)))
        assertEquals(listOf(gap, stop), paused.closingEvents(limit, earlier + stop.copy(at = limit - 1)))
        assertEquals(emptyList<Event>(), paused.closingEvents(limit, result.events))
    }

    @Test fun lateAutomaticResumeOnlyMarksAGapWhenSensorsWereExpected() {
        val begin = limit - 5 * MINUTE - 5_001
        val pause = Event(begin, EventType.PAUSE)
        val paused = requireNotNull(run.changePause(begin, 5, 0))
        val history = listOf(first, pause)
        val resume = Event(limit - 5_001, EventType.RESUME, "Timed pause ended")
        fun finish(recording: Running) = Checkpoint(recording, emptyList(), history).atLimit()
        assertEquals(history + resume + gap + stop, finish(paused).events)
        val atThreshold = requireNotNull(run.changePause(begin + 1, 5, 0))
        val onTime = Checkpoint(atThreshold, emptyList(), listOf(first, pause.copy(at = begin + 1))).atLimit()
        assertEquals(listOf(first, pause.copy(at = begin + 1), resume.copy(at = limit - 5000), stop), onTime.events)
        val saving = finish(paused.copy(savingPower = true))
        val timer = finish(paused.copy(prefs = run.prefs.copy(timerOnly = true)))
        for (entry in listOf(saving, timer)) {
            assertEquals(history + resume + stop, entry.events)
            assertEquals(300, entry.pausedSeconds())
            assertFalse(entry.night.hasSleepEstimate)
        }
        assertEquals(3300, saving.night.unknownSec)
        assertEquals(3600, timer.night.unknownSec)
    }

    @Test fun aTimerUsesTheLastMarkerSlotToCloseThePauseAtItsRecordedTime() {
        val timer = run.copy(prefs = run.prefs.copy(timerOnly = true))
        val begin = start + MINUTE
        val paused = requireNotNull(timer.changePause(begin, 5, 0))
        val notes = List(MAX_EVENTS - 2) { Event(start + it, EventType.NOTE, "Test") }
        val events = notes + Event(begin, EventType.PAUSE)
        val result = Checkpoint(paused, emptyList(), events).atLimit()
        assertEquals(300, result.pausedSeconds())
        assertEquals(events, result.events.dropLast(1))
        assertEquals(Event(begin + 5 * MINUTE, EventType.RESUME, "Timed pause ended"), result.events.last())
    }
}
