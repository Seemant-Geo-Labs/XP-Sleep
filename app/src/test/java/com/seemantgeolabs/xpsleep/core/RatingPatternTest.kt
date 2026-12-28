package com.seemantgeolabs.xpsleep.core

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class RatingPatternTest {
    private val sunday = LocalDate.of(2026, 12, 27)
    private val utc = ZoneId.of("UTC")
    private val week = (0..6).map { sunday.minusDays(6L - it) }

    private fun night(
        date: LocalDate, minutes: Int = 450, wake: Int = 450, rating: Double? = 3.0, zone: ZoneId = utc,
    ): Night {
        val end = date.at(wake, zone)
        return Night(end - minutes * MINUTE, end, zone = zone.id).rated(rating).checked()
    }

    private fun week(lengths: List<Int>, stars: List<Double>) = week.mapIndexed { i, date ->
        night(date, lengths[i], rating = stars[i])
    }

    private fun pattern(
        nights: List<Night>, axis: RatingAxis = RatingAxis.LENGTH, group: RatingGroup = RatingGroup.ALL,
    ) = RatingPattern(Trends(nights, 480, 7, sunday), axis, group)

    @Test fun longerSleepAndEarlierBedtimesHaveOppositeSlopesEvenAcrossMidnight() {
        val nights = week((0..6).map { 360 + 30 * it }, (0..6).map { it * 0.75 })
        val length = pattern(nights.reversed())
        assertNull(length.issue)
        assertEquals(week, length.points.map { it.date })
        assertEquals(nights.map { it.id }, length.points.map { it.id })
        assertEquals(360.0, length.left, 0.0)
        assertEquals(540.0, length.right, 0.0)
        assertEquals(0f, length.fraction(length.points.first()), 0f)
        assertEquals(0.5f, length.fraction(length.points[3]), 0f)
        assertEquals(1f, length.fraction(length.points.last()), 0f)
        val line = requireNotNull(length.line)
        assertEquals(1.5, line.starsPerHour, 1e-9)
        for (point in length.points) assertEquals(point.rating, line.at(point.minutes), 1e-9)
        val bed = pattern(nights, RatingAxis.BED)
        assertEquals(1350.0, bed.left, 0.0)
        assertEquals(1530.0, bed.right, 0.0)
        assertEquals(1440.0, bed.points[3].minutes, 0.0)
        val reverse = requireNotNull(bed.line)
        assertEquals(-1.5, reverse.starsPerHour, 1e-9)
        for (point in bed.points) assertEquals(point.rating, reverse.at(point.minutes), 1e-9)
        val fixed = pattern(nights, RatingAxis.WAKE)
        assertNull(fixed.line)
        assertEquals(RatingIssue.LITTLE_VARIATION, fixed.issue)
        assertEquals(450.0, fixed.left, 0.0)
        assertEquals(fixed.left, fixed.right, 0.0)
        assertEquals(0.5f, fixed.fraction(fixed.points.first()), 0f)
    }

    @Test fun durationsUseSleepAloneAndClocksUseTheLocalTimeOfEachRecording() {
        val zones = listOf(utc, ZoneId.of("America/Los_Angeles"), ZoneId.of("Asia/Kolkata"))
        val nights = week.mapIndexed { i, date ->
            night(date, minutes = 495, wake = 360 + i * 20, rating = 4.5 - i * 0.5, zone = zones[i % 3])
                .copy(sleepSec = (380 + i * 15) * 60 + 15, unknownSec = 300)
        }
        val wake = pattern(nights, RatingAxis.WAKE)
        assertEquals(360.0, wake.left, 0.0)
        assertEquals(480.0, wake.right, 0.0)
        assertEquals(-1.5, requireNotNull(wake.line).starsPerHour, 1e-9)
        val length = pattern(nights)
        assertEquals(380.25, length.left, 0.0)
        assertEquals(470.25, length.right, 0.0)
        assertEquals(-2.0, requireNotNull(length.line).starsPerHour, 1e-9)
    }

    @Test fun skipGapsOverlapsUnconfirmedTimersAndUnansweredNightsWithoutLosingZero() {
        val a = night(week[0], rating = 0.0)
        val b = night(week[1], rating = 3.25)
        val nights = listOf(
            a, night(week[0], 45, 840, 5.0).copy(nap = true), b, night(week[1], 60, 740, 5.0),
            night(week[2], rating = null), night(week[2], 90, 840, 5.0),
            night(week[3]), night(week[3], 60, 420), night(week[4]).copy(excluded = true),
            night(week[5]).copy(sleepSec = 0, unknownSec = 450 * 60, source = Source.TIMER),
            night(week[6]).copy(nap = true), night(sunday.minusDays(7)),
        )
        val result = pattern(nights)
        assertEquals(listOf(a.id, b.id), result.points.map { it.id })
        assertEquals(listOf(0.0, 3.25), result.points.map { it.rating })
        assertEquals(RatingIssue.TOO_FEW, result.issue)
        assertNull(result.line)
        for (axis in RatingAxis.entries) {
            val empty = pattern(emptyList(), axis)
            assertTrue(empty.points.isEmpty())
            assertEquals(RatingIssue.TOO_FEW, empty.issue)
            assertNull(empty.line)
        }
    }

    @Test fun daysFollowTheSleepDayCutoffFreeDaySelectionAndCurrentTagFilter() {
        val custom = ReportOptions(freeDays = 3, sleepDay = SleepDay(720))
        val nights = week.mapIndexed { i, day ->
            night(day.plusDays(1), rating = 0.25 * i).copy(tags = if (i == 1) emptyList() else listOf("Walk"))
        }
        val data = Trends(JournalDays(nights, custom.sleepDay), 480, 7, sunday, custom, "walk")
        val free = RatingPattern(data, RatingAxis.BED, RatingGroup.FREE)
        val work = RatingPattern(data, RatingAxis.BED, RatingGroup.WORK)
        val all = RatingPattern(data, RatingAxis.BED, RatingGroup.ALL)
        assertEquals(week.first(), free.points.single().date)
        assertEquals(week.drop(2), work.points.map { it.date })
        assertEquals(free.points + work.points, all.points)
        assertEquals(RatingIssue.TOO_FEW, all.issue)
    }

    @Test fun anyWeekdayCanBeTheOnlyFreeDay() {
        val nights = week.map { night(it) }
        for ((index, day) in week.withIndex()) {
            val data = Trends(nights, 480, 7, sunday, ReportOptions(freeDays = 1 shl index))
            fun dates(group: RatingGroup) = RatingPattern(data, RatingAxis.LENGTH, group).points.map { it.date }
            assertEquals(listOf(day), dates(RatingGroup.FREE))
            assertEquals(week - day, dates(RatingGroup.WORK))
            assertEquals(week, dates(RatingGroup.ALL))
        }
    }

    @Test fun equallySpacedShiftsUseAConsistentClockEvenWhenThereIsNoTypicalTime() {
        val times = listOf(0, 480, 960, 0, 480, 960, 0)
        val shifts = week.mapIndexed { index, date -> night(date, 60, times[index]) }
        val scatter = pattern(shifts, RatingAxis.WAKE)
        assertEquals(RatingIssue.SCATTERED, scatter.issue)
        assertEquals(times.map { it.toDouble() }, scatter.points.map { it.minutes })
        assertNull(scatter.line)
    }

    @Test fun requireAnHourOfSpreadAndAtLeastHalfAnHourWithoutTheExtremes() {
        val stars = (0..6).map { 2.0 + it / 4.0 }
        fun fit(vararg values: Int) = pattern(week(values.toList(), stars))
        val borderline = fit(400, 415, 420, 430, 440, 445, 460)
        assertNull(borderline.issue)
        assertNotNull(borderline.line)
        for (limited in listOf(
            fit(400, 415, 420, 430, 440, 445, 459),
            fit(400, 415, 420, 430, 440, 444, 460),
            fit(400, 400, 400, 400, 400, 400, 600),
        )) {
            assertEquals(RatingIssue.LITTLE_VARIATION, limited.issue)
            assertNull(limited.line)
        }
    }

    @Test fun widelySeparatedSchedulesCanStillBeExploredWithoutFittingAClockTrend() {
        val wakes = listOf(0, 0, 0, 0, 60, 120, 720)
        val nights = week.mapIndexed { i, day -> night(day, 60, wakes[i], i * 0.25) }
        val scattered = pattern(nights, RatingAxis.WAKE)
        assertEquals(RatingIssue.SCATTERED, scattered.issue)
        assertNull(scattered.line)
        assertEquals(7, scattered.points.size)
        assertEquals(720.0, scattered.right - scattered.left, 0.0)
        val duration = week(listOf(30, 60, 180, 360, 540, 720, 750), (0..6).map { it * 0.25 })
        assertNull(pattern(duration).issue)
    }

    @Test fun doNotInferADirectionFromFlatRatingsOrAnInfluentialNight() {
        val lengths = (0..6).map { 390 + 15 * it }
        for (stars in listOf(
            List(7) { 2.0 },
            listOf(2.0, 3.0, 4.0, 4.0, 4.0, 3.0, 2.0),
            listOf(3.0, 3.0, 3.0, 3.0, 3.0, 3.0, 5.0),
            listOf(3.0, 2.75, 2.5, 2.25, 2.0, 1.75, 5.0),
        )) {
            val result = pattern(week(lengths, stars))
            assertEquals(RatingIssue.UNSTEADY, result.issue)
            assertNull(result.line)
        }
    }
}
