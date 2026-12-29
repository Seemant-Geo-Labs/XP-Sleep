package com.seemantgeolabs.xpsleep.data

import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test

class CheckpointBoundaryTest {
    private val start = 1_780_000_000_000L
    private val limit = start + HOUR
    private val run = Running(start, Preferences(endRule = EndRule(60)))
    private val opened = Event(start, EventType.START)
    private val closed = Event(limit, EventType.STOP)
    private val reading = Sample(start + 1750, 30, Phase.QUIET, movement = 2)

    @Test fun recoveryIncludesTheLastWholeReadingEvenWhenAMarkerArrivesMidwayThroughIt() {
        val note = Event(start + 22_000, EventType.NOTE, "Lights off")
        val checkpoint = Checkpoint(run, listOf(reading), listOf(opened, note))
        val end = start + 31_750
        assertEquals(end, checkpoint.lastTime)
        val recovered = requireNotNull(checkpoint.recover(limit + DAY, Recovery.CHECKPOINT))
        assertEquals(end, recovered.night.end)
        assertEquals(30, recovered.night.sleepSec)
        assertEquals(1, recovered.night.unknownSec)
        assertEquals(checkpoint.events, recovered.events)
        assertEquals(checkpoint.samples, recovered.samples)
        assertEquals(recovered, checkpoint.recover(start + 3000, Recovery.CHECKPOINT))
    }

    @Test fun aLaterMarkerCanBeStoredBeforeAnEarlierOne() {
        val last = Event(start + MINUTE, EventType.NOTE, "Read")
        val early = Event(start + 5000, EventType.NOTE, "Water")
        val saved = Checkpoint(run, listOf(reading), listOf(opened, last, early))
        assertEquals(last.at, saved.lastTime)
        val recovered = requireNotNull(saved.recover(limit, Recovery.CHECKPOINT))
        assertEquals(last.at, recovered.night.end)
        assertEquals(listOf(opened, early, last), recovered.events)
        assertEquals(30, recovered.night.unknownSec)
        assertEquals(30, recovered.night.sleepSec)
    }

    @Test fun theFinalFractionalSecondFitsButAnotherFullSecondDoesNot() {
        val final = reading.copy(at = limit - 29_001)
        val journal = Night(start, limit, source = Source.TRACKED, sleepSec = 30, unknownSec = 3570)
        val over = final.copy(at = final.at + 1)
        Session(journal, listOf(final)).checked()
        assertThrows(IllegalArgumentException::class.java) { Session(journal, listOf(over)).checked() }
        val saved = Checkpoint(run, listOf(final), listOf(opened))
        val rounded = requireNotNull(saved.recover(limit, Recovery.LIMIT))
        assertEquals(listOf(final), rounded.samples)
        assertEquals(listOf(opened, closed), rounded.events)
        val late = requireNotNull(saved.copy(samples = listOf(over)).recover(limit + DAY, Recovery.LIMIT))
        assertTrue(late.samples.isEmpty())
        assertFalse(late.night.hasSleepEstimate)
        assertEquals(listOf(opened, Event(limit, EventType.GAP), closed), late.events)
    }

    @Test fun theCutoffKeepsNotesAtBothEndpointsAndIgnoresTheNextMillisecond() {
        val first = Event(start, EventType.NOTE, "Arrived")
        val last = Event(limit, EventType.NOTE, "Finished")
        val after = last.copy(at = limit + 1, note = "Next")
        val before = first.copy(at = start - 1, note = "Earlier")
        val saved = Checkpoint(run, emptyList(), listOf(before, first, last, after))
        val session = requireNotNull(saved.recover(limit + 1, Recovery.LIMIT))
        assertEquals(listOf(first, last, Event(limit, EventType.GAP), closed), session.events)
        assertEquals(limit, session.night.end)
        assertFalse(session.night.hasSleepEstimate)
        assertEquals(session, saved.copy(events = session.events).recover(limit, Recovery.LIMIT))
    }
}
