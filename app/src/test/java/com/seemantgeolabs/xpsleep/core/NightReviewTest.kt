package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.roundToInt

class NightReviewTest {
    private val date = LocalDate.of(2026, 12, 28)
    private val start = date.at(0, ZoneOffset.UTC)
    private val today = Night(start, start + 8 * HOUR, zone = "UTC", awakeCount = 2, latencySec = 300)

    private fun prior(days: Int) = today.copy(
        id = "earlier$days", start = start - days * DAY, end = today.end - days * DAY,
    )

    @Test fun wholeSecondSamplesMayOverrunTheEndByLessThanASecond() {
        val run = Running(start, Preferences())
        val sample = Sample(start + 1000, 30, Phase.QUIET, bpm = 63)
        val end = sample.at + 30_000
        for (overrun in listOf(0L, 1L, 999L)) {
            val session = Analysis.finish(run, end - overrun, listOf(sample), emptyList())
            assertEquals(listOf(sample), session.samples)
            assertEquals(30, session.night.sleepSec)
            assertEquals(63, session.night.avgBpm)
            assertEquals(1, session.night.latencySec)
        }
        val stopped = Analysis.finish(run, end - 1000, listOf(sample), emptyList())
        assertTrue(stopped.samples.isEmpty())
        assertNull(stopped.night.avgBpm)
        assertEquals(30, stopped.night.unknownSec)
        assertFalse(stopped.night.hasSleepEstimate)
    }

    @Test fun displayedContributionsAlwaysMatchTheWeightedScore() {
        for (minutes in listOf(0, 1, 2, 197, 300, 383, 479, 480, 530)) {
            val n = today.copy(end = start + 600 * MINUTE, sleepSec = minutes * 60, unknownSec = 3600)
            val efficiency = (100.0 * minutes / 540).roundToInt()
            assertEquals(efficiency, n.efficiency)
            for (weight in 0..100) {
                val values = requireNotNull(n.breakdown(weight))
                val fraction = minOf(minutes / 480.0, 1.0)
                val expected = (weight * fraction + (100 - weight) * efficiency / 100.0).roundToInt()
                assertEquals(weight, values.durationWeight)
                assertEquals(100 - weight, values.efficiencyWeight)
                assertEquals((fraction * weight).roundToInt(), values.durationPoints)
                assertTrue(values.efficiencyPoints in 0..values.efficiencyWeight)
                assertEquals(expected, values.durationPoints + values.efficiencyPoints)
                assertEquals(expected, values.total)
                assertEquals(values.total, n.score(weight))
            }
        }
    }

    @Test fun aStretchNeverSpansAnInterruptionAndMissingSecondsAreNeverAdded() {
        val phases = listOf(Phase.MOVING, Phase.AWAKE, Phase.QUIET, Phase.STILL, Phase.MOVING, Phase.AWAKE,
            Phase.AWAKE, Phase.QUIET, Phase.PAUSED, Phase.QUIET, Phase.UNKNOWN, Phase.STILL, Phase.AWAKE)
        val samples = phases.mapIndexed { i, phase -> Sample(start + i * MINUTE, 60, phase) }
        val review = NightReview(samples)
        assertEquals(start + 2 * MINUTE, review.onset)
        assertEquals(start + 12 * MINUTE, review.lastRest)
        assertEquals(60, review.paused)
        assertEquals(120, review.awakeBetween)
        assertEquals(RestStretch(start + 2 * MINUTE, start + 5 * MINUTE, 180), review.longest)
        val early = Sample(start, 10, Phase.QUIET)
        val late = early.copy(at = start + 15_000, seconds = 20)
        val within = NightReview(listOf(early, late))
        assertEquals(RestStretch(start, start + 35_000, 30), within.longest)
        val after = NightReview(listOf(early, late.copy(at = late.at + 1)))
        assertEquals(RestStretch(start + 15_001, start + 35_001, 20), after.longest)
        assertEquals(0, after.awakeBetween)
        val sameLength = NightReview(listOf(early, late.copy(at = start + MINUTE, seconds = 10)))
        assertEquals(RestStretch(start, start + 10_000, 10), sameLength.longest)
        for (empty in listOf(emptyList(), samples.take(2), samples.filter { it.phase == Phase.PAUSED })) {
            val result = NightReview(empty)
            assertNull(result.onset)
            assertNull(result.lastRest)
            assertNull(result.awakeBetween)
            assertNull(result.longest)
        }
    }

    @Test fun correctionsUpdateTheLongestStretchAndCanBeUndone() {
        val phases = listOf(Phase.STILL, Phase.AWAKE, Phase.QUIET, Phase.MOVING)
        val samples = phases.mapIndexed { i, phase -> Sample(start + i * MINUTE, 60, phase) }
        val tracked = Analysis.finish(Running(start, Preferences()), start + 4 * MINUTE, samples, emptyList())
        assertEquals(120, NightReview(samples).longest?.seconds)
        val joined = Timeline.correct(tracked, 1..1, Correction.REST)
        assertEquals(240, NightReview(joined.samples).longest?.seconds)
        assertEquals(0, NightReview(joined.samples).awakeBetween)
        assertEquals(tracked, Timeline.correct(joined, 1..1, Correction.RESET))
    }

    @Test fun morningComparisonSkipsOverlapsEvenIfTheConflictingEntryWasANap() {
        val prior = listOf(prior(28), prior(3), prior(2), prior(1))
        val second = prior(2)
        val nap = Night(second.end - HOUR, second.end + HOUR, zone = "UTC", nap = true)
        val shorter = Night(start - 10 * HOUR, start - 7 * HOUR, zone = "UTC")
        val log = prior + prior(29) + shorter + today
        val result = requireNotNull(JournalDays(log + nap).morning(today))
        assertEquals(3, result.count)
        assertEquals(0, result.durationMin)
        assertEquals(4, JournalDays(log + nap.copy(excluded = true)).morning(today)?.count)
        assertNull(JournalDays(log + Night(start, start + MINUTE, zone = "UTC")).morning(today))
        assertNull(JournalDays(log.drop(1) + nap).morning(today))
    }

    @Test fun eachSensorNeedsThreePriorNightsAndItsOwnCurrentReading() {
        val baseline = (1..4).map { day -> prior(day).copy(
            avgRmssd = 35, avgLux = if (day == 1) null else 0, avgOxygen = 96, avgBreaths = 17,
            noiseDb = -41, snoreSec = if (day <= 2) 0 else null,
        ) }
        val n = today.copy(avgRmssd = 27, avgLux = 4, avgOxygen = 97, avgBreaths = 15, noiseDb = -41, snoreSec = 0)
        val result = requireNotNull(JournalDays(baseline).morning(n))
        assertEquals(listOf(
            RelativeReading(MorningMetric.SOUND, 4, 0), RelativeReading(MorningMetric.LIGHT, 3, 4),
            RelativeReading(MorningMetric.HRV, 4, -8), RelativeReading(MorningMetric.OXYGEN, 4, 1),
            RelativeReading(MorningMetric.BREATH, 4, -2),
        ), result.signals)
        assertTrue(requireNotNull(JournalDays(baseline).morning(today)).signals.isEmpty())
        val brighter = requireNotNull(JournalDays(baseline + prior(5).copy(snoreSec = 90)).morning(n))
        assertEquals(RelativeReading(MorningMetric.SNORE, 3, -30), brighter.signals.first())
    }

    @Test fun reviewExplainsTheMostRelevantMeasuredChangeWithoutGuessingAtACause() {
        val usual = requireNotNull(JournalDays((1..3).map(::prior)).morning(today))
        val shorter = today.copy(sleepSec = today.sleepSec - 1800)
        val window = shorter.copy(end = today.end - 30 * MINUTE)
        val missing = usual.copy(bedShiftMin = null, wakeShiftMin = null, latencyChangeSec = null, wakeCountChange = null)
        assertNull(shorter.reviewNote(missing))
        assertEquals(ReviewNote.SHORT_WINDOW, window.reviewNote(missing))
        assertEquals(ReviewNote.EARLIER_WAKE, window.reviewNote(missing.copy(wakeShiftMin = -30)))
        assertNull(today.reviewNote(null))
        assertNull(today.reviewNote(usual))
        assertNull(shorter.reviewNote(usual.copy(bedShiftMin = 29, wakeShiftMin = -29)))
        assertNull(today.reviewNote(usual.copy(wakeCountChange = 1, latencyChangeSec = 899, durationMin = 29)))
        assertNull(shorter.copy(end = window.end + 1000).reviewNote(null))
        assertEquals(ReviewNote.SHORT_WINDOW, window.reviewNote(null))
        assertEquals(ReviewNote.SETTLING, window.reviewNote(usual.copy(latencyChangeSec = 900, wakeCountChange = 2)))
        assertEquals(ReviewNote.INTERRUPTIONS, window.reviewNote(usual.copy(wakeCountChange = 2, bedShiftMin = 30)))
        assertEquals(ReviewNote.LATER_BED, shorter.reviewNote(usual.copy(bedShiftMin = 30)))
        assertEquals(ReviewNote.EARLIER_WAKE, window.reviewNote(usual.copy(wakeShiftMin = -30)))
        assertEquals(ReviewNote.LONGER_REST, today.reviewNote(usual.copy(durationMin = 30)))
        assertNull(today.reviewNote(usual.copy(bedShiftMin = 50, wakeShiftMin = -48)))
        assertNull(window.copy(excluded = true).reviewNote(usual))
        assertNull(window.copy(nap = true).reviewNote(usual))
        val gaps = today.copy(sleepSec = 25_920, unknownSec = 2880)
        assertNull(gaps.copy(unknownSec = 2879).reviewNote(usual))
        assertEquals(ReviewNote.INCOMPLETE, gaps.reviewNote(usual.copy(wakeCountChange = 2)))
        val short = Night(start, start + HOUR, sleepSec = 3000, goalMin = 60, unknownSec = 600)
        assertEquals(ReviewNote.INCOMPLETE, short.reviewNote(null))
        assertNull(short.copy(unknownSec = 599).reviewNote(null))
        assertNull(short.copy(sleepSec = 10, unknownSec = 3590).reviewNote(null))
    }
}
