package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class SleepDayTest {
    private val utc = ZoneId.of("UTC")
    private val day = LocalDate.of(2026, 6, 7)
    private val early = SleepDay(240)
    private val late = SleepDay(1080, true)
    private val choices = ReportOptions(sleepDay = late)
    private val first = Night(day.at(60, utc), day.at(420, utc), zone = utc.id)
    private val nap = Night(day.at(1060, utc), day.at(1080, utc), zone = utc.id, nap = true, tags = listOf("Ferry"))
    private val nextDay = day.plusDays(1)
    private val second = Night(nextDay.at(0, utc), nextDay.at(480, utc), zone = utc.id)

    @Test fun cutoffIsInclusiveAndTheSavedZoneAlwaysWins() {
        for (minute in listOf(1, 240, 720, 1080, 1439)) {
            val time = day.at(minute, utc)
            val start = SleepDay(minute)
            val end = start.copy(endDate = true)
            assertEquals(day.minusDays(1), start.dateAt(time - 1, utc))
            assertEquals(day, start.dateAt(time, utc))
            assertEquals(day, end.dateAt(time - 1, utc))
            assertEquals(nextDay, end.dateAt(time, utc))
            assertEquals(day, SleepDay().dateAt(time - 1, utc))
        }
        assertEquals(day, early.date(first))
        assertEquals(day.minusDays(1), early.date(first.copy(zone = "America/New_York")))
        assertEquals(nextDay, late.date(nap))
        assertEquals(day, nap.date)
        assertEquals(day, late.date(nap.copy(zone = "America/New_York")))
        assertEquals(day, SleepDay().dateAt(day.at(0, utc), utc))
    }

    @Test fun missingOrRepeatedLocalTimesChangeTheReportedDayOnlyOnce() {
        val ny = ZoneId.of("America/New_York")
        fun date(cutoff: Int, stamp: String) = SleepDay(cutoff).dateAt(Instant.parse(stamp).toEpochMilli(), ny)
        val spring = LocalDate.of(2026, 3, 8)
        assertEquals(spring.minusDays(1), date(150, "2026-03-08T06:59:59.999Z"))
        assertEquals(spring, date(150, "2026-03-08T07:00:00Z"))
        assertEquals(spring, date(150, "2026-03-08T07:29:59Z"))
        val autumn = LocalDate.of(2026, 11, 1)
        assertEquals(autumn.minusDays(1), date(90, "2026-11-01T05:29:59Z"))
        assertEquals(autumn, date(90, "2026-11-01T05:30:00Z"))
        assertEquals(autumn, date(90, "2026-11-01T06:00:00Z"))
        assertEquals(autumn, date(90, "2026-11-01T06:30:00Z"))
    }

    @Test fun aRollbackIntoYesterdayCannotReopenASleepDayAfterItsCutoff() {
        val casey = ZoneId.of("Antarctica/Casey")
        val friday = LocalDate.of(2010, 3, 5)
        val thursday = friday.minusDays(1)
        // At 02:00 on Friday the local clock returned to Thursday at 23:00.
        val rollback = Instant.parse("2010-03-04T15:00:00Z").toEpochMilli()
        assertEquals(friday, SleepDay().dateAt(rollback - 1, casey))
        assertEquals(thursday, SleepDay().dateAt(rollback, casey))
        for (minute in listOf(1, 30, 90, 119)) {
            val rule = SleepDay(minute)
            val cutoff = friday.at(minute, casey)
            assertEquals(thursday, rule.dateAt(cutoff - 1, casey))
            for (at in listOf(cutoff, rollback - 1, rollback, rollback + HOUR - 1, rollback + HOUR, cutoff + 3 * HOUR)) {
                assertEquals(friday, rule.dateAt(at, casey))
                assertEquals(friday.plusDays(1), rule.copy(endDate = true).dateAt(at, casey))
            }
        }
        // The clock never reached Friday's 02:00 cutoff before the rollback.
        val later = SleepDay(120)
        assertEquals(thursday, later.dateAt(rollback, casey))
        assertEquals(thursday, later.dateAt(rollback + 3 * HOUR - 1, casey))
        assertEquals(friday, later.dateAt(rollback + 3 * HOUR, casey))
    }

    @Test fun groupingMatchesAcrossFiltersGoalsWeekdaysAndMilestones() {
        val list = listOf(nap, first, second)
        val data = Trends(list, 500, 2, nextDay, choices)
        assertEquals(listOf(360, 500), data.logged.map { it.minutes })
        assertEquals(1, data.rhythm.pairs)
        assertEquals(240, data.rhythm.freeMidpoint)
        assertEquals(240, data.rhythm.workMidpoint)
        assertEquals(1, data.met)
        assertEquals(140, data.debt)
        assertEquals(500, data.weekdays.first().minutes)
        val index = JournalDays(list, late)
        assertEquals(listOf(nap, second), Trends(index, 500, 2, nextDay, choices, "Ferry").logged.single().nights)
        val goal = SleepGoal(GoalMetric.DURATION, 500, day.toEpochDay(), 7)
        val progress = GoalProgress(goal, list, nextDay, late)
        assertEquals(listOf(-8400L, 0L), progress.days.take(2).map { it.changeSec })
        assertEquals(1, progress.onTarget)
        val summary = Milestones(index, 500, nextDay)
        assertEquals(1, summary.goals)
        assertEquals(nextDay, summary.onTarget?.start)
        assertEquals(listOf(380, 480), Trends(list, 500, 2, nextDay).logged.map { it.minutes })
        assertThrows(IllegalArgumentException::class.java) { Trends(index, 500, 2, nextDay, ReportOptions()) }
    }

    @Test fun aSplitCalendarDayCanRepresentTwoSleepDaysAndSeparateConflicts() {
        val evening = nap.copy(nap = false)
        val index = JournalDays(listOf(first, evening), late)
        val data = Trends(index, 480, 2, nextDay, choices)
        assertEquals(1, data.rhythm.pairs)
        assertEquals(240, data.rhythm.freeMidpoint)
        assertEquals(1070, data.rhythm.workMidpoint)
        assertEquals(610, data.jetLag)
        val midpoints = TrendSeries(data, TrendMetric.MIDPOINT)
        assertEquals(listOf(240.0, 1070.0), midpoints.values)
        assertNull(midpoints.average)
        assertNull(data.midpoint)
        val conflicting = nap.copy(id = newId(), end = nap.end - MINUTE, sleepSec = 19 * 60)
        val conflictIndex = JournalDays(listOf(first, nap, conflicting, second), late)
        assertTrue(conflictIndex.hasOverlap(day))
        assertTrue(conflictIndex.hasOverlap(nextDay))
        assertTrue(Trends(conflictIndex, 480, 2, nextDay, choices).logged.isEmpty())
    }

    @Test fun morningBaselineUsesTheChosenDatesAndRetainsTheTwentyEightDayLimit() {
        val history = (0L..2L).map { offset ->
            val at = day.minusDays(offset).at(1140, utc)
            Night(at - HOUR, at, zone = "UTC")
        }
        val old = day.minusDays(29).at(1140, utc)
        val subject = Night(nextDay.at(1160, utc), nextDay.at(1280, utc), zone = "UTC")
        val index = JournalDays(history + first + Night(old - 2 * HOUR, old, zone = "UTC"), late)
        val comparison = requireNotNull(index.morning(subject))
        assertEquals(3, comparison.count)
        assertEquals(-40, comparison.durationMin)
        assertEquals(60, JournalDays(history, late).morning(subject)?.durationMin)
        assertEquals(nextDay.plusDays(1), late.date(subject))
    }

    @Test fun olderSettingsUseMidnightAndNewSettingsValidateOnRestore() {
        val old = json.decodeFromString<ReportOptions>("""{"durationWeight":50,"freeDays":15}""")
        assertEquals(SleepDay(), old.sleepDay)
        val prefs = Preferences(reports = choices)
        assertEquals(prefs, json.decodeFromString<Preferences>(json.encodeToString(prefs)).checked())
        assertEquals(late, RestoreOptions(preferences = true).restoredPreferences(prefs).reports.sleepDay)
        for (invalid in listOf(SleepDay(-1), SleepDay(1440), SleepDay(0, true))) {
            assertThrows(IllegalArgumentException::class.java) {
                prefs.copy(reports = choices.copy(sleepDay = invalid)).checked()
            }
        }
    }
}
