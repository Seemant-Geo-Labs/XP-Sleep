package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId

class JournalReviewTest {
    private val day = LocalDate.of(2026, 12, 28)
    private val at = day.at(0, ZoneId.of("UTC"))
    private fun entry(begin: Int, end: Int) = Night(at + begin * MINUTE, at + end * MINUTE, zone = "UTC")

    @Test fun theFirstTrendDayFollowsTheCutoffAndIgnoresIneligibleEntries() {
        val early = entry(-120, 360)
        val later = entry(420, 450).copy(nap = true)
        val ignored = entry(-2 * 1440, -1440).copy(excluded = true)
        val short = entry(-1300, -1299).copy(end = at - 1300 * MINUTE + 59_999, sleepSec = 59)
        val days = listOf(later, ignored, early, short)
        assertEquals(day, JournalDays(days).first)
        assertEquals(day.minusDays(1), JournalDays(days, SleepDay(420)).first)
        assertEquals(day, JournalDays(days, SleepDay(420, endDate = true)).first)
        assertNull(JournalDays(listOf(ignored, short)).first)
        for (invalid in listOf(SleepDay(-1), SleepDay(1440), SleepDay(0, endDate = true))) {
            assertThrows(IllegalArgumentException::class.java) { JournalDays(days, invalid) }
        }
    }

    @Test fun trendEligibilityHasAnInclusiveMinuteAndSignalBoundary() {
        val minute = entry(0, 1).copy(sleepSec = 30, unknownSec = 30)
        assertTrue(minute.eligible)
        assertFalse(minute.copy(excluded = true).eligible)
        assertFalse(minute.copy(end = minute.end - 1, sleepSec = 59, unknownSec = 0).eligible)
        assertFalse(minute.copy(sleepSec = 29, unknownSec = 31).eligible)
        val noise = listOf(minute.copy(id = newId(), excluded = true), minute.copy(id = newId(), sleepSec = 0, unknownSec = 60))
        assertTrue(overlappingIds(noise + minute).isEmpty())
        val trends = Trends(noise + minute, 60, 1, day)
        assertEquals(listOf(minute), trends.logged.single().nights)
    }

    @Test fun separateSplitsAndRepeatedReferencesDoNotCreateWarnings() {
        val first = entry(0, 120)
        val second = entry(120, 300)
        assertFalse(first.overlaps(first.copy(note = "Edited")))
        assertFalse(first.overlaps(second))
        assertFalse(second.overlaps(first))
        assertTrue(first.overlaps(second.copy(start = first.end - 1)))
        assertTrue(second.overlaps(first.copy(end = second.start + 1)))
        assertTrue(overlappingIds(emptyList()).isEmpty())
        assertTrue(overlappingIds(listOf(second, first, first)).isEmpty())
        assertEquals(300, Trends(listOf(first, second), 480, 1, day).average)
    }

    @Test fun nestedAndChainedEntriesAreFlaggedRegardlessOfOrdering() {
        val long = entry(0, 500)
        val nested = listOf(entry(20, 40), entry(50, 150).copy(nap = true), entry(220, 500))
        val chain = listOf(entry(499, 520), entry(505, 540))
        val outside = listOf(entry(-20, 0), entry(540, 600), entry(540, 580).copy(excluded = true))
        val group = nested + long + chain
        val ids = group.map { it.id }.toSet()
        val items = group + outside
        assertEquals(ids, overlappingIds(items))
        assertEquals(ids, overlappingIds(items.reversed()))
        val data = Trends(items, 480, 1, day)
        assertEquals(setOf(day), data.overlapDates)
        assertTrue(data.logged.isEmpty())
        assertNull(data.average)
        assertNull(data.score)
        assertEquals(0, data.debt)
    }

    @Test fun overlappingAcrossWakeDatesSurvivesFilteringAndCanBeResolvedByExclusion() {
        val before = entry(-120, -1)
        val after = entry(-10, 390)
        val nap = entry(500, 530).copy(nap = true)
        val all = listOf(after, before, nap)
        val both = Trends(all, 480, 2, day)
        assertEquals(setOf(day.minusDays(1), day), both.overlapDates)
        assertTrue(Trends(all, 480, 1, day).logged.isEmpty())
        assertTrue(Trends(all, 480, 1, day.minusDays(1)).logged.isEmpty())
        val goal = SleepGoal(GoalMetric.DURATION, 480, day.toEpochDay(), 7)
        assertEquals(1, GoalProgress(goal, all, day).conflicts)
        val revised = listOf(before.copy(excluded = true), after, nap)
        val progress = GoalProgress(goal, revised, day)
        assertEquals(0, progress.conflicts)
        assertEquals(-3000L, progress.days.first().changeSec)
        val data = Trends(revised, 480, 1, day)
        assertTrue(data.overlapDates.isEmpty())
        assertEquals(430, data.average)
        assertEquals(50, data.debt)
        assertEquals(after, data.logged.single().main)
    }

    @Test fun importPreviewRechecksOverlapsWhenAMatchingSummaryIsReplaced() {
        val a = entry(0, 100)
        val b = entry(100, 120)
        val longer = a.copy(end = b.end)
        ImportBatch(Files.createTempDirectory("xp-review").toFile()).use { batch ->
            batch.info = BackupInfo(records = 2, preferences = Preferences(), alarms = emptyList(), audio = false)
            batch.stage(Session(longer))
            batch.stage(Session(b))
            val adding = RestorePlan(listOf(a), batch)
            assertEquals(0, adding.overlappingCount(false))
            assertEquals(2, adding.overlappingCount(true))
            val replacing = RestorePlan(listOf(a, b), batch)
            assertEquals(0, replacing.overlappingCount(false))
            assertEquals(2, replacing.overlappingCount(true))
            val extra = entry(115, 180)
            val conflict = RestorePlan(listOf(extra, a.copy(excluded = true)), batch)
            assertEquals(1, conflict.overlappingCount(false))
            assertEquals(2, conflict.overlappingCount(true))
        }
    }

    @Test fun replacingALongSummaryCanResolveAnOverlapWithANewNap() {
        val original = entry(0, 140)
        val shorter = original.copy(end = at + 100 * MINUTE, sleepSec = 6000)
        val nap = entry(100, 120).copy(nap = true)
        ImportBatch(Files.createTempDirectory("xp-shorter").toFile()).use { batch ->
            batch.info = BackupInfo(records = 2, preferences = Preferences(), alarms = emptyList(), audio = false)
            batch.stage(Session(shorter))
            batch.stage(Session(nap))
            val plan = RestorePlan(listOf(original), batch)
            assertEquals(listOf(shorter), plan.matches)
            assertEquals(listOf(nap), plan.additions)
            assertEquals(1, plan.overlappingCount(false))
            assertEquals(0, plan.overlappingCount(true))
            assertEquals(1, plan.overlappingCount(false))
        }
    }
}
