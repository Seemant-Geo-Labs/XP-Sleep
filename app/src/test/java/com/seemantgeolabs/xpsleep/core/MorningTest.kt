package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneId

class MorningTest {
    private val monday = LocalDate.of(2026, 12, 28)
    private fun night(day: Int, length: Int = 480, wake: Int = 420): Night {
        val end = monday.plusDays(day.toLong()).at(wake, ZoneId.of("UTC"))
        return Night(end - length * MINUTE, end, zone = "UTC")
    }

    @Test fun scoreReportsTheSameValueInDetailSummaryAndChart() {
        val item = night(0, 400).copy(sleepSec = 300 * 60)
        val standard = item.score()
        assertEquals(66, standard)
        for ((weight, expected) in listOf(0 to 75, 20 to 73, 50 to 69, 70 to 66, 100 to 63)) {
            val options = ReportOptions(durationWeight = weight)
            val data = Trends(listOf(item), 480, 1, monday, options)
            assertEquals(expected, item.score(weight))
            assertEquals(expected, data.score)
            assertEquals(expected.toDouble(), TrendMetric.SCORE.reading(data.logged.single()))
            assertEquals(expected.toDouble(), TrendSeries(data, TrendMetric.SCORE).average)
        }
        assertEquals(100, night(0, 600).score(100))
        assertNull(item.copy(nap = true).score())
        assertNull(item.copy(sleepSec = 0, unknownSec = 201 * 60).score())
        assertEquals(0, item.copy(sleepSec = 0, unknownSec = 200 * 60).score())
        assertNull(Night(0, 59_999).score())
    }

    @Test fun freeDaysFollowTheUsersWorkweekAndSupportNoWeeklyPattern() {
        val week = (0..6).map { day ->
            if (day == 0 || day == 1) night(day, 504, 504) else night(day, 420)
        }
        val options = ReportOptions(freeDays = 3)
        val t = Trends(week, 480, 7, monday.plusDays(6), options)
        assertEquals(42, t.jetLag)
        assertEquals(252, t.rhythm.freeMidpoint)
        assertEquals(210, t.rhythm.workMidpoint)
        assertEquals(222, t.rhythm.correctedMidpoint)
        assertNull(Rhythm(week, 0).correctedMidpoint)
        assertNull(Rhythm(week, 127).correctedMidpoint)
        assertNull(Rhythm(week, 0).freeMidpoint)
        assertNull(Rhythm(week, 127).workMidpoint)
        val p = Preferences(reports = options)
        assertEquals(p, json.decodeFromString<Preferences>(json.encodeToString(p)).checked())
        for (invalid in listOf(options.copy(freeDays = -1), options.copy(freeDays = 128),
            options.copy(durationWeight = -1), options.copy(durationWeight = 101))) {
            assertThrows(IllegalArgumentException::class.java) { p.copy(reports = invalid).checked() }
        }
    }

    @Test fun comparisonNeedsCompleteEarlierNightsEvenAcrossAWakeDateBoundary() {
        val subject = night(0)
        val baseline = listOf(night(-2), night(-3))
        val adjacent = night(-1, wake = 23 * 60)
        assertEquals(subject.start, adjacent.end)
        val overlap = adjacent.copy(end = subject.start + 1)
        assertNull(MorningComparison.of(subject, baseline + overlap))
        val complete = MorningComparison.of(subject, baseline + adjacent)
        assertEquals(3, complete?.count)
        assertEquals(0, complete?.durationMin)
    }

    @Test fun comparisonUsesEarlierUsableNightsOncePerDayWithWraparound() {
        val subject = night(0, 420, 430).copy(awakeCount = 3, latencySec = 11 * 60, avgBpm = 62)
        val earlier = listOf(night(-1), night(-2), night(-28)).map {
            it.copy(awakeCount = 2, latencySec = 15 * 60, avgBpm = 64)
        }
        val ignore = listOf(subject, night(0, 10), night(1), night(-29), night(-1, 100),
            night(-3).copy(nap = true), night(-4).copy(excluded = true),
            night(-5).copy(sleepSec = 1, unknownSec = 470 * 60))
        val result = MorningComparison.of(subject, ignore + earlier)
        assertNotNull(result)
        requireNotNull(result)
        assertEquals(3, result.count)
        assertEquals(-60, result.durationMin)
        assertEquals(70, result.bedShiftMin)
        assertEquals(10, result.wakeShiftMin)
        assertEquals(1, result.wakeCountChange)
        assertEquals(-240, result.latencyChangeSec)
        assertEquals(-2, result.pulseChange)
        assertNull(MorningComparison.of(subject, earlier.dropLast(1)))
        assertNull(MorningComparison.of(subject.copy(nap = true), earlier))
        assertNull(MorningComparison.of(subject.copy(excluded = true), earlier))
        assertNull(MorningComparison.of(subject.copy(sleepSec = 0, unknownSec = subject.totalSec), earlier))
    }

    @Test fun missingSensorValuesAndOppositeTimesGiveNoComparison() {
        val subject = night(0).copy(awakeCount = 4, avgBpm = 62)
        val earlier = (-4..-1).map { night(it, wake = if (it < -2) 1140 else 420) }
        val result = requireNotNull(MorningComparison.of(subject, earlier + night(-5).copy(awakeCount = 0, avgBpm = 70)))
        assertNull(result.pulseChange)
        assertNull(result.wakeCountChange)
        assertNull(result.latencyChangeSec)
        assertEquals(0, result.durationMin)
        val opposed = requireNotNull(MorningComparison.of(subject, earlier))
        assertNull(opposed.bedShiftMin)
        assertNull(opposed.wakeShiftMin)
    }

    @Test fun exclusionSurvivesEditingAndTransfersWithoutRemovingHistory() {
        val n = night(0).copy(excluded = true)
        val data = Trends(listOf(n, night(-1, 420)), 480, 2, monday)
        assertEquals(1, data.logged.size)
        assertEquals(420, data.average)
        assertEquals(60, data.debt)
        assertNull(data.calendar.last().main)
        val recorded = n.copy(source = Source.TRACKED)
        val readings = listOf(Sample(n.start, 60, Phase.QUIET), Sample(n.start + MINUTE, 60, Phase.MOVING))
        val original = Session(recorded, readings)
        val halves = Timeline.split(original, 1)
        assertTrue(halves.first.night.excluded)
        assertTrue(halves.second.night.excluded)
        assertTrue(Timeline.correct(original, 0..0, Correction.AWAKE).night.excluded)
        assertTrue(Timeline.merge(halves.first, halves.second).night.excluded)
        assertTrue(Analysis.trim(original, n.start, n.end - MINUTE).night.excluded)
        val csv = ByteArrayOutputStream()
        SleepCsv.write(listOf(n), csv)
        val text = csv.toString("UTF-8")
        val saved = mutableListOf<Night>()
        SleepCsv.read(text.byteInputStream()) { saved += it.night }
        val old = text.trimEnd().lines().joinToString("\n") { it.substringBeforeLast(',') }
        SleepCsv.read(old.byteInputStream()) { saved += it.night }
        assertEquals(listOf(n, n.copy(excluded = false)), saved)
    }
}
