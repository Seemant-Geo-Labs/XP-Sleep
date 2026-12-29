package com.seemantgeolabs.xpsleep.core

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class TagFilterTest {
    private val today = LocalDate.of(2026, 12, 20)
    private val options = ReportOptions()

    private fun night(offset: Int, tag: String, minutes: Int = 480): Night {
        val end = today.minusDays(offset.toLong()).at(420, ZoneOffset.UTC)
        return Night(end - minutes * MINUTE, end, zone = "UTC", tags = listOf(tag))
    }

    @Test fun selectingATagUsesTheSameLettersAsJournalCountsAndBulkEdits() {
        val labels = listOf("I", "i", "ı", "İ", "i\u0307", "ΟΣ", "ος", "οσ", "I_2x", "I_0x")
        val history = labels.mapIndexed { index, tag -> night(index, tag) }
        val index = JournalDays(history)
        val counts = journalTags(emptyList(), history)
        assertEquals(listOf(2, 1, 2, 2, 1, 1, 1), counts.map { it.entries })
        assertEquals(counts.map { it.name }.toSet(), index.tags.toSet())
        for (name in labels) {
            val remove = TagChange(name, null)
            val expected = history.filter { remove.applyTo(it.tags).isEmpty() }.map { it.date }.sorted()
            val data = Trends(index, 480, labels.size, today, options, name)
            assertEquals(name, expected, data.logged.map { it.date })
            assertEquals(name, expected, data.diary().rows.filter { it.minutes != null }.map { it.day })
        }
    }

    @Test fun theWeeklyReviewAndTagComparisonUseTheSameGroupAsTheFilteredDiary() {
        val tag = "I"
        val marked = (0..9).map { night(it, if (it % 2 == 0) tag else "i", 420) }
        val other = (10..13).map { night(it, "ı", 510) }
        val index = JournalDays(marked + other)
        val data = Trends(index, 480, 14, today, options)
        val reading = data.tagReadings(tag).single { it.metric == TrendMetric.SLEEP }
        assertEquals(PeriodMean(10, 420.0), reading.withTag)
        assertEquals(PeriodMean(4, 510.0), reading.withoutTag)
        val filtered = Trends(index, 480, 14, today, options, tag)
        assertEquals(10, filtered.diary().recorded)
        assertEquals(420, filtered.average)
        assertEquals(600, filtered.debt)
        val review = WeeklyReview(index, today, options, tag)
        assertEquals(7, review.recentDays)
        assertEquals(3, review.previousDays)
        assertTrue(review.changes.isEmpty())
    }

    @Test fun aConflictOnAnotherTagDoesNotMarkAnUnselectedDayInTheDiary() {
        val one = night(0, "İ")
        val other = night(1, "i")
        val index = JournalDays(listOf(one, other, other.copy(id = newId())))
        assertTrue(index.hasOverlap(other.date))
        val diary = Trends(index, 480, 2, today, options, "İ").diary()
        assertTrue(diary.filtered)
        assertFalse(diary.rows.first().overlap)
        assertNull(diary.rows.first().minutes)
        assertEquals(480, diary.rows.last().minutes)
    }
}
