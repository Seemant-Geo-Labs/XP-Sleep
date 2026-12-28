package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class TimelineTest {
    private val start = 1_750_000_000_000L
    private val run = Running(start, Preferences(), zone = "UTC")
    private val samples = listOf(Phase.MOVING, Phase.QUIET, Phase.STILL, Phase.AWAKE, Phase.PAUSED,
        Phase.UNKNOWN, Phase.QUIET, Phase.AWAKE).mapIndexed { i, phase ->
        Sample(start + i * MINUTE, 60, phase, movement = 12, db = -50, snoreSec = i, lux = 4,
            bpm = 61, oxygen = 94, rmssd = 40, breaths = 16)
    }
    private val events = listOf(
        Event(start, EventType.START), Event(start + MINUTE, EventType.TALK, clip = "clip1"),
        Event(start + 4 * MINUTE, EventType.NOISE, clip = "clip2"), Event(start + 8 * MINUTE, EventType.STOP),
    )
    private val session = Analysis.finish(run, start + 8 * MINUTE, samples, events)

    private fun illegal(block: () -> Unit) = assertThrows(IllegalArgumentException::class.java, block)

    @Test fun realObservationsAndMissingValuesHaveDifferentMeanings() {
        val n = session.night
        assertEquals(180, n.sleepSec)
        assertEquals(60, n.unknownSec)
        assertEquals(60, n.latencySec)
        assertEquals(4, n.totalSec / 120)
        assertEquals(2, n.awakeCount)
        assertEquals(28, n.snoreSec)
        assertEquals(-50, n.noiseDb)
        assertEquals(61, n.avgBpm)
        assertEquals(94, n.avgOxygen)
        assertEquals(16, n.avgBreaths)
        assertEquals(43, n.efficiency)
        assertEquals(13, n.score())
        assertEquals(2, n.clipCount)
        val gap = Analysis.finish(run, start + 7 * MINUTE, listOf(samples[1], samples[3]), emptyList()).night
        assertEquals(0, gap.awakeCount)
        assertEquals(300, gap.unknownSec)
        assertNull(gap.score())
    }

    @Test fun correctingThenResettingReturnsEveryMeasurementAndEvent() {
        val awake = Timeline.correct(session, 2..6, Correction.AWAKE)
        assertEquals(60, awake.night.sleepSec)
        assertEquals(60, awake.night.unknownSec)
        assertEquals(1, awake.night.awakeCount)
        assertEquals(Phase.STILL, awake.samples[2].estimatedPhase)
        assertEquals(Phase.QUIET, awake.samples[6].estimatedPhase)
        assertEquals(samples[3], awake.samples[3])
        assertEquals(samples[4], awake.samples[4])
        assertEquals(samples[5], awake.samples[5])
        assertEquals(events, awake.events)
        assertEquals(28, awake.night.snoreSec)
        val slept = Timeline.correct(awake, 0..7, Correction.REST)
        assertEquals(360, slept.night.sleepSec)
        assertEquals(0, slept.night.latencySec)
        assertEquals(Phase.STILL, slept.samples[2].estimatedPhase)
        assertEquals(Phase.AWAKE, slept.samples[3].estimatedPhase)
        assertEquals(session, Timeline.correct(slept, 0..7, Correction.RESET))
        for (range in listOf(-1..3, 2..1, 4..8)) illegal { Timeline.correct(session, range, Correction.RESET) }
        val manual = session.copy(night = session.night.copy(source = Source.MANUAL))
        illegal { Timeline.correct(manual, 1..2, Correction.AWAKE) }
        illegal { samples[1].copy(estimatedPhase = Phase.PAUSED).checked() }
        illegal { samples[1].copy(estimatedPhase = Phase.UNKNOWN).checked() }
        illegal { samples[0].copy(estimatedPhase = Phase.QUIET).checked() }
    }

    @Test fun splitPlacesABoundaryMarkerExactlyOnceAndMergeKeepsAnnotations() {
        val original = session.copy(night = session.night.copy(note = "first", rating = 4.5, dream = "lake", tags = listOf("Tea")))
        val (a, b) = Timeline.split(original, 4)
        assertEquals(original.night.id, a.night.id)
        assertNotEquals(a.night.id, b.night.id)
        assertEquals(a.night.end, b.night.start)
        assertEquals(events.take(2), a.events)
        assertEquals(events.drop(2), b.events)
        assertEquals("first", a.night.note)
        assertEquals("", b.night.note)
        assertEquals("", b.night.dream)
        assertEquals(0.0, b.night.rating, 0.0)
        assertEquals(a.night.tags, b.night.tags)
        assertEquals(1, a.night.clipCount)
        assertEquals(1, b.night.clipCount)
        assertEquals(original, Timeline.merge(a, b))
        val second = b.copy(night = b.night.copy(note = "second", dream = "moon", rating = 3.0, tags = listOf("tea", "walk")))
        val merged = Timeline.merge(a, second).night
        assertEquals(listOf("Tea", "walk"), merged.tags)
        assertEquals("first\n\nsecond", merged.note)
        assertEquals("lake\n\nmoon", merged.dream)
        assertEquals(4.5, merged.rating, 0.0)
        val nap = a.copy(night = a.night.copy(nap = true, goalMin = 20, rating = 0.0))
        val combined = Timeline.merge(nap, second).night
        assertEquals(3.0, combined.rating, 0.0)
        assertFalse(combined.nap)
        assertEquals(480, combined.goalMin)
        val naps = Timeline.merge(nap, b.copy(night = b.night.copy(nap = true))).night
        assertTrue(naps.nap)
        assertEquals(20, naps.goalMin)
        assertNull(naps.score())
    }

    @Test fun invalidJoinsCannotDiscardData() {
        val (first, last) = Timeline.split(session, 4)
        val n = last.night
        assertFalse(Timeline.compatible(n, n))
        assertFalse(Timeline.compatible(n, first.night))
        for (other in listOf(n.copy(zone = "Europe/Paris"), n.copy(source = Source.MANUAL), n.copy(clipCount = MAX_CLIPS),
            n.copy(end = start + MAX_NIGHT + 1), n.copy(start = n.start - 1))) {
            assertFalse(Timeline.compatible(first.night, other))
            illegal { Timeline.merge(first, last.copy(night = other)) }
        }
        assertTrue(Timeline.compatible(first.night, n.copy(clipCount = MAX_CLIPS - 1, end = start + MAX_NIGHT)))
        illegal { Timeline.merge(first.copy(samples = emptyList()), last) }
        illegal { Timeline.merge(first, last.copy(samples = emptyList())) }
        illegal { Timeline.merge(first.copy(night = first.night.copy(note = "n".repeat(16_000))), last.copy(night = n.copy(note = "a"))) }
        illegal { Timeline.merge(first.copy(night = first.night.copy(tags = (1..32).map { "$it" })), last.copy(night = n.copy(tags = listOf("x")))) }
        illegal { Timeline.merge(first, last.copy(events = List(MAX_EVENTS) { last.events.first() })) }
        illegal { Timeline.merge(first, last.copy(samples = List(MAX_SAMPLES) { last.samples.first() })) }
        illegal { Timeline.split(first, 0) }
        illegal { Timeline.split(first, 4) }
        illegal { Timeline.split(first.copy(night = first.night.copy(source = Source.MANUAL)), 2) }
    }

    @Test fun aSplitNeedsOneWholeSecondOnBothSidesAndJoinsKeepEitherExclusion() {
        val tiny = listOf(Sample(start, 1, Phase.QUIET), Sample(start + 1000, 1, Phase.AWAKE))
        val saved = Analysis.finish(run, start + 2000, tiny, emptyList())
        val (a, b) = Timeline.split(saved, 1)
        assertEquals(1, a.night.totalSec)
        assertEquals(1, b.night.totalSec)
        val short = Analysis.finish(run, start + 1999, tiny, emptyList())
        illegal { Timeline.split(short, 1) }
        val early = tiny.first().copy(at = start + 999)
        illegal { Timeline.split(saved.copy(samples = listOf(tiny.first(), early)), 1) }
        assertTrue(Timeline.merge(a.copy(night = a.night.copy(excluded = true)), b).night.excluded)
        assertTrue(Timeline.merge(a, b.copy(night = b.night.copy(excluded = true))).night.excluded)
        assertFalse(Timeline.compatible(a.night.copy(source = Source.MANUAL), b.night))
        val before = Sample(start - 1000, 1, Phase.QUIET)
        assertEquals(saved, Analysis.finish(run, start + 2000, listOf(before) + tiny, emptyList()))
    }

    @Test fun aOneSecondTrimRetainsBothBoundaryEventsAndOnlyCompleteReadings() {
        val from = start + MINUTE
        val to = from + 1000
        val markers = listOf(from - 1, from, to, to + 1).map { Event(it, EventType.NOTE) }
        val original = Analysis.finish(run, session.night.end, samples, markers)
        val trimmed = Analysis.trim(original, from, to)
        assertEquals(listOf(samples[1].copy(seconds = 1, snoreSec = 0)), trimmed.samples)
        assertEquals(markers.subList(1, 3), trimmed.events)
        assertEquals(1, trimmed.night.sleepSec)
        val straddling = Analysis.trim(original, from - 1, to - 1)
        assertTrue(straddling.samples.isEmpty())
        assertFalse(straddling.night.hasSleepEstimate)
        assertEquals(1, straddling.night.unknownSec)
        assertEquals(markers.take(2), straddling.events)
    }

    @Test fun aMergeCanKeepTheLastAllowedSampleEventTagAndCharacter() {
        val data = List(MAX_SAMPLES) { Sample(start + it * 1000L, 1, Phase.QUIET) }
        val markers = List(MAX_EVENTS) { Event(start + it * 1000L, EventType.NOTE, "Marker $it") }
        val tags = List(32) { "Tag$it" }
        val saved = Analysis.finish(run, start + MAX_SAMPLES * 1000L, data, markers)
        val (a, b) = Timeline.split(saved, MAX_SAMPLES / 2)
        val first = a.copy(night = a.night.copy(tags = tags.take(16), note = "a".repeat(7999)))
        val second = b.copy(night = b.night.copy(tags = tags.drop(16), note = "b".repeat(7999)))
        val merged = Timeline.merge(first, second)
        assertEquals(tags, merged.night.tags)
        assertEquals(first.night.note + "\n\n" + second.night.note, merged.night.note)
        assertEquals(data, merged.samples)
        assertEquals(markers, merged.events)
        assertEquals(saved.night.sleepSec, merged.night.sleepSec)
    }

    @Test fun trimHandlesBothEdgesAndTheEndOfAnInterruptedSession() {
        val trimmed = Analysis.trim(session, start + 90_000, start + 3 * MINUTE + 30_000)
        assertEquals(listOf(30, 60, 30), trimmed.samples.map { it.seconds })
        assertEquals(listOf(1, 2, 2), trimmed.samples.map { it.snoreSec })
        assertEquals(90, trimmed.night.sleepSec)
        assertEquals(0, trimmed.night.clipCount)
        assertTrue(trimmed.events.isEmpty())
        assertSame(session, Analysis.trim(session, start, session.night.end))
        illegal { Analysis.trim(session, start - 1, session.night.end) }
        illegal { Analysis.trim(session, start, session.night.end + 1) }
        illegal { Analysis.trim(session, start, start + 999) }
        val late = Analysis.finish(run, start + MAX_NIGHT * 2, emptyList(), events)
        assertEquals(MAX_NIGHT, late.night.end - late.night.start)
        val none = Analysis.finish(run, start - DAY, samples, events).night
        assertEquals(1, none.unknownSec)
        assertNull(none.efficiency)
        assertNull(none.awakeCount)
        assertNull(none.snoreSec)
    }
}
