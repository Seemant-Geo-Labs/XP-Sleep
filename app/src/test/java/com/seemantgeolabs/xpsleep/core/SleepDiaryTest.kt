package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class SleepDiaryTest {
    private val date = LocalDate.of(2026, 12, 14)
    private val end = date.at(420, ZoneId.of("UTC"))
    private val night = Night(end - 8 * HOUR, end, zone = "UTC", source = Source.TRACKED, id = "privateIdentity",
        sleepSec = 7 * 3600, unknownSec = 30 * 60, note = "privateNote", dream = "privateDream",
        rating = 3.5, tags = listOf("privateTag"), avgBpm = 61, avgOxygen = 97, avgRmssd = 44, avgBreaths = 13,
        snoreSec = 0)
    private val nap = Night(end + HOUR, end + HOUR + 30 * MINUTE, zone = "UTC", nap = true, avgBpm = 125)

    @Test fun defaultPrintoutHasOnlySleepTimingAndNoFreeTextOrIdentifiers() {
        val diary = Trends(listOf(night, nap), 480, 7, date).diary()
        assertEquals("XP-Sleep-2026-12-08-2026-12-14.pdf", diary.filename)
        assertFalse(diary.toString().contains("private"))
        assertFalse(diary.includeReadings || diary.includeRating || diary.filtered)
        assertEquals(450, diary.average)
        assertEquals(480, diary.goal)
        assertEquals(30, diary.debt)
        assertEquals(0, diary.met)
        assertEquals(1, diary.recorded)
        assertEquals(1, diary.pages.size)
        assertEquals(7, diary.pages.single().size)
        assertEquals(6, diary.rows.count { it.minutes == null })
        val row = diary.rows.last()
        assertEquals(date, row.day)
        assertEquals(1, row.naps)
        assertEquals(450, row.minutes)
        assertEquals(Source.TRACKED, row.main)
        assertEquals(1380, row.bed)
        assertEquals(420, row.wake)
        assertEquals(93, row.efficiency)
        assertEquals(1800, row.unmeasuredSec)
        assertEquals(listOf(ClockSpan(11 * HOUR, 19 * HOUR)), row.spans)
        assertNull(row.rating)
        assertNull(row.readings)
    }

    @Test fun sensorAndRatingConsentAreSeparateAndMissingIsDifferentFromZero() {
        val data = Trends(listOf(night, nap), 450, 1, date)
        val sensorsOnly = data.diary(includeReadings = true)
        assertTrue(sensorsOnly.includeReadings)
        assertFalse(sensorsOnly.includeRating)
        val readings = sensorsOnly.rows.single()
        assertNull(readings.rating)
        assertEquals(DiaryReadings(61, 97, 44, 13, 0), readings.readings)
        val ratingOnly = data.diary(includeRating = true)
        assertFalse(ratingOnly.includeReadings)
        assertTrue(ratingOnly.includeRating)
        val rating = ratingOnly.rows.single()
        assertNull(rating.readings)
        assertEquals(3.5, rating.rating)
        val manual = Night(night.start, end, zone = "UTC", sleepSec = 0)
        val empty = Trends(listOf(manual), 450, 1, date).diary(true, true).rows.single()
        assertEquals(0, empty.minutes)
        assertNull(empty.rating)
        assertNull(empty.readings)
        val naps = Trends(listOf(nap), 30, 1, date).diary(true, true)
        assertEquals(1, naps.met)
        assertEquals(30, naps.rows.single().minutes)
        assertTrue(naps.rows.single().spans.isEmpty())
        assertNull(naps.rows.single().main)
        assertNull(naps.rows.single().readings)
    }

    @Test fun filteredSleepDaysUseTheSameDatesAndExclusionsAsTheScreen() {
        val options = ReportOptions(sleepDay = SleepDay(720))
        val second = night.copy(id = newId(), start = night.start - DAY, end = end - DAY)
        val duplicate = second.copy(id = newId(), start = second.start + 1000L)
        val index = JournalDays(listOf(night, nap, second, duplicate), options.sleepDay)
        val data = Trends(index, 480, 365, date, options, "privateTag")
        val diary = data.diary(true, true)
        assertEquals(27, diary.pages.size)
        assertTrue(diary.pages.dropLast(1).all { it.size == 14 })
        assertEquals(1, diary.pages.last().size)
        assertEquals(data.calendar.map { it.date }, diary.pages.flatten().map { it.day })
        assertTrue(diary.filtered)
        assertFalse(diary.toString().contains("private"))
        assertEquals(options.sleepDay, diary.sleepDay)
        assertEquals(1, diary.recorded)
        assertEquals(date.minusDays(1), diary.rows.single { it.minutes != null }.day)
        val conflict = diary.rows.single { it.overlap }
        assertEquals(date.minusDays(2), conflict.day)
        assertNull(conflict.minutes)
        assertNull(conflict.readings)
        assertTrue(conflict.spans.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { Trends(emptyList(), 480, 7, date).diary() }
    }
}
