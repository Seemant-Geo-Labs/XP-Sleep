package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class QuietHrvTest {
    private val start = 1_791_000_000_000L
    private val run = Running(start, Preferences())
    private val end = start + 8 * HOUR
    private val late = end - 5 * MINUTE
    private val first = windows(start, 47)
    private val last = windows(late, 61)
    private val summary = QuietHrv(start, 47, end, 61)

    private fun windows(at: Long, value: Int) = List(10) { i ->
        Sample(at + i * 30_000L, 30, if (i % 2 == 0) Phase.STILL else Phase.QUIET, rmssd = value)
    }

    @Test fun onlyTheFirstAndLastCompleteQuietWindowsCount() {
        val noisy = windows(start + 6 * MINUTE, 85) + windows(late - 10 * MINUTE, 2)
        val readings = first + noisy + last
        assertEquals(summary, readings.quietHrv(start, end))
        assertEquals(14, summary.changeMs)
        assertEquals(late, summary.lastAt)
        val ten = start + 10 * MINUTE
        val near = first + windows(ten - 5 * MINUTE, 0)
        assertEquals(QuietHrv(start, 47, ten, 0), near.quietHrv(start, ten + 800))
        assertEquals(-47, near.quietHrv(start, ten)?.changeMs)
        assertNull((first + last).quietHrv(start + 1, end))
        assertNull((first + last).quietHrv(start, end - 1))
        assertNull(near.quietHrv(start, ten - 1))
        assertNull(near.quietHrv(start, end))
        assertNull((windows(late - 5 * MINUTE, 1) + last).quietHrv(start, end))
        assertNull(emptyList<Sample>().quietHrv(start, end))
        assertNull(first.quietHrv(start, end))
        assertNull(last.quietHrv(start, end))
    }

    @Test fun aGapOrAdjustmentCannotBecomeAQuietReading() {
        for (i in listOf(0, 4, 9, 10, 17, 19)) {
            val samples = (first + last).toMutableList()
            val original = samples[i]
            val interruptions = listOf(
                original.copy(phase = Phase.AWAKE), original.copy(phase = Phase.PAUSED),
                original.copy(phase = Phase.UNKNOWN), original.copy(phase = Phase.MOVING),
                original.copy(estimatedPhase = Phase.MOVING), original.copy(estimatedPhase = Phase.AWAKE),
                original.copy(seconds = 0), original.copy(seconds = 29), original.copy(rmssd = null), original.copy(seconds = 61)
            )
            for (changed in interruptions) {
                samples[i] = changed
                assertNull("$i: $changed", samples.quietHrv(start, end))
            }
            samples[i] = original.copy(estimatedPhase = Phase.STILL)
            assertEquals(summary, samples.quietHrv(start, end))
            samples[i] = original.copy(estimatedPhase = Phase.QUIET)
            assertEquals(summary, samples.quietHrv(start, end))
        }
    }

    @Test fun outsideReadingsDoNotHideCompleteWindowsInsideTheRecording() {
        val before = Sample(start - 30_000, 30, Phase.STILL, rmssd = 5000)
        val after = Sample(end, 30, Phase.QUIET, rmssd = 0)
        val extended = listOf(before) + first + last + after
        assertEquals(summary, extended.quietHrv(start, end))
        val early = windows(start + 30_000, 80)
        val delayed = windows(late + 30_000, 5000)
        val inside = first + early.takeLast(1) + last.take(1) + delayed
        val expected = QuietHrv(start + 30_000, 50, end, 4506)
        assertEquals(expected, inside.quietHrv(start + 1, end + 999))
        expected.checkBounds(start + 1, end + 999)
    }

    @Test fun shortReadingsContributeTheirOwnDurationAndCannotCrossTheMidpoint() {
        val sixty = List(5) { Sample(start + it * MINUTE, 60, Phase.STILL, rmssd = 0) }
        val ones = List(300) { Sample(late + it * 1000, 1, Phase.QUIET, rmssd = 5000) }
        val result = requireNotNull((sixty + ones).quietHrv(start, end))
        assertEquals(QuietHrv(start, 0, end, 5000), result)
        result.checkBounds(start, end)
        QuietHrv(start, 5000, end, 0).checkBounds(start, end)
        val middle = start + 4 * HOUR
        assertNull((windows(middle - 5 * MINUTE + 1, 10) + last).quietHrv(start, end))
        assertNull((first + windows(middle - 1, 10)).quietHrv(start, end))
        assertEquals(10, (first + windows(middle, 10)).quietHrv(start, end)?.lastMs)
    }

    @Test fun windowsRestartAfterAGapAndAverageOnlyTheSecondsInsideEachWindow() {
        val early = start + 3 * MINUTE
        val far = end - 3 * MINUTE
        val firstPartial = listOf(Sample(early, 15, Phase.QUIET, rmssd = 0)) + windows(early + 15_000, 100)
        val lastPartial = windows(far - 315_000, 150) + Sample(far - 15_000, 15, Phase.QUIET, rmssd = 0)
        val all = first.take(3) + firstPartial + lastPartial + last.takeLast(2)
        assertEquals(QuietHrv(early, 95, far, 143), all.quietHrv(start, end))
        val interruptions = first.take(3) + first[3].copy(rmssd = null) + windows(start + 2 * MINUTE, 75)
        assertEquals(QuietHrv(start + 2 * MINUTE, 75, end, 61), (interruptions + last).quietHrv(start, end))
    }

    @Test fun correctionsAndSplitsRecalculateTheComparison() {
        val record = Analysis.finish(run, end, first + last, emptyList())
        assertEquals(summary, record.night.quietHrv)
        val awake = Timeline.correct(record, 5..5, Correction.AWAKE)
        assertNull(awake.night.quietHrv)
        assertEquals(summary, Timeline.correct(awake, 5..5, Correction.RESET).night.quietHrv)
        val (a, b) = Timeline.split(record, 10)
        assertNull(a.night.quietHrv)
        assertNull(b.night.quietHrv)
        assertEquals(summary, Timeline.merge(a, b).night.quietHrv)
        assertNull(Analysis.trim(record, start + MINUTE, end).night.quietHrv)
    }

    @Test fun journalAndCsvPreserveBothValuesAndTimeBounds() {
        val n = Night(start, end, quietHrv = summary)
        val text = json.encodeToString(n)
        assertEquals(n, json.decodeFromString<Night>(text).checked())
        val data = Trends(listOf(n), 480, 1, n.date)
        val day = data.calendar.single()
        assertEquals(14.0, TrendMetric.HRV_CHANGE.reading(day))
        assertEquals(61.0, TrendMetric.HRV_LAST.reading(day))
        val csv = ByteArrayOutputStream()
        SleepCsv.write(listOf(n), csv)
        val result = mutableListOf<Night>()
        SleepCsv.read(csv.toByteArray().inputStream()) { result += it.night }
        assertEquals(n, result.single())
        for (field in listOf(start, 47L, end, 61L)) {
            val invalid = csv.toString("UTF-8").replace("\"$field\"", "\"\"")
            assertThrows(IllegalArgumentException::class.java) { SleepCsv.read(invalid.byteInputStream()) {} }
        }
    }

    @Test fun malformedReadingsAndTimesFailValidation() {
        for (bad in listOf(
            summary.copy(firstAt = start - 1), summary.copy(lastEnd = end + 1), summary.copy(firstMs = -1),
            summary.copy(firstMs = 5001), summary.copy(lastMs = -1), summary.copy(lastMs = 5001),
            summary.copy(firstAt = start + 4 * HOUR - 5 * MINUTE + 1),
            summary.copy(lastEnd = start + 4 * HOUR + 5 * MINUTE - 1),
        )) {
            assertThrows(IllegalArgumentException::class.java) { Night(start, end, quietHrv = bad).checked() }
        }
        val edges = QuietHrv(start + 4 * HOUR - 5 * MINUTE, 0, start + 4 * HOUR + 5 * MINUTE, 5000)
        assertEquals(edges, Night(start, end, quietHrv = edges).checked().quietHrv)
    }
}
