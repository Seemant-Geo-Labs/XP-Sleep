package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneOffset

/** Check the same short recordings in the alarm, journal and daily totals. */
class RestContinuityTest {
    private val start = 1_800_000_000_000L
    private val run = Running(start, Preferences(), zone = ZoneOffset.UTC.id)
    private val quiet = setOf(Phase.QUIET, Phase.STILL)
    private val measured = quiet + setOf(Phase.MOVING, Phase.AWAKE)
    private val deadline = Due(Alarm(smartMin = 10), start + 8 * MINUTE)

    private fun recording(first: Phase, second: Phase, gap: Long, last: Phase): List<Sample> = listOf(
        Sample(start, 60, first),
        Sample(start + MINUTE, 60, second),
        Sample(start + 2 * MINUTE + gap, 30, last),
        Sample(start + 2 * MINUTE + gap + 30_000, 30, last),
    )

    @Test fun earlyWakeNeedsTwoQuietMinutesFollowedByFreshActivityAcrossEveryPhasePair() {
        for (first in Phase.entries) for (second in Phase.entries) {
            for (gap in listOf(0L, 5000L, 5001L)) {
                val ready = first in quiet && second in quiet && gap <= 5000L
                for (last in Phase.entries) {
                    val samples = recording(first, second, gap, last)
                    val end = start + 3 * MINUTE + gap
                    val message = "$first, $second, ${gap}ms, $last"
                    val awake = ready && last == Phase.AWAKE
                    assertEquals(message, awake, Analysis.smartWake(deadline, end - 30_000, samples.take(3)))
                    assertEquals(message, awake || ready && last == Phase.MOVING, Analysis.smartWake(deadline, end, samples))
                    assertFalse(message, Analysis.smartWake(deadline, end + 5001, samples))
                }
            }
        }
    }

    @Test fun allThreeMinuteHistoriesKeepMissingTimeAndMeasuredZeroDistinctInReports() {
        for (first in Phase.entries) for (second in Phase.entries) for (last in Phase.entries) {
            val samples = recording(first, second, 0L, last)
            val night = Analysis.finish(run, start + 3 * MINUTE, samples, emptyList()).night
            val phases = listOf(first, second, last)
            val message = phases.toString()
            val observed = phases.any { it in measured }
            val absent = phases.count { it == Phase.UNKNOWN }
            val slept = phases.indices.count { i ->
                phases.take(i + 1).lastOrNull { it != Phase.MOVING } in quiet
            }
            assertEquals(message, absent * 60, night.unknownSec)
            assertEquals(message, observed, night.hasSleepEstimate)
            assertEquals(message, slept * 60, night.sleepSec)
            assertEquals(message, observed, night.awakeCount != null)
            val included = observed && absent <= 1
            val trends = Trends(listOf(night), 480, 1, night.date)
            assertEquals(message, included, night.score() != null)
            assertEquals(message, slept.takeIf { included }, trends.average)
            assertEquals(message, if (included) 480 - slept else 0, trends.debt)
        }
    }
}
