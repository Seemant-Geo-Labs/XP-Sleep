package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId

class AlarmCalendarTest {
    private val zone = ZoneId.of("Europe/Paris")
    private val fri = LocalDate.of(2026, 3, 27)
    private val sat = fri.plusDays(1)
    private val sun = fri.plusDays(2)
    private val mon = fri.plusDays(3)
    private val start = fri.at(360, zone)
    private val normal = Alarm(days = 31, minute = 420,
        options = WakeOptions(durationMin = 480, smartStart = true))
    private val changes = normal.changeDate(fri, null, start, zone)
        .changeDate(sat, 665, start, zone)
        .changeDate(mon, 465, start, zone)

    @Test fun aSkipAnExtraDayAndALaterWakeTimePreserveTheWeeklyPattern() {
        val saturdayAlarm = sat.at(665, zone)
        val mondayAlarm = mon.at(465, zone)
        assertEquals(listOf(fri, sat, mon), changes.upcomingChanges(fri))
        assertEquals(listOf(mon), changes.upcomingChanges(sun))
        assertNull(changes.minuteOn(fri))
        assertNull(changes.minuteOn(sun))
        assertEquals(665, changes.minuteOn(sat))
        assertEquals(saturdayAlarm, changes.next(start, zone))
        assertEquals(mondayAlarm, changes.next(saturdayAlarm, zone))
        assertEquals(mon.plusDays(1).at(420, zone), changes.next(mondayAlarm, zone))
        assertEquals(saturdayAlarm - 495 * MINUTE, changes.nextReminder(start, false, zone)?.at)
        assertEquals(mondayAlarm - 65 * MINUTE, changes.nextReminder(saturdayAlarm, true, zone)?.at)
        val consumed = requireNotNull(changes.consumed(saturdayAlarm, zone))
        assertFalse(consumed.canChange(sat))
        assertNull(consumed.minuteOn(sat))
        assertEquals(mondayAlarm, consumed.next(start, zone))
        assertEquals(normal, changes.changeDate(sat, null, start, zone)
            .changeDate(mon, 420, start, zone).withoutChange(fri))
        assertEquals(changes, json.decodeFromString<Alarm>(json.encodeToString(changes.checked())))
        assertEquals(RepeatRule(), json.decodeFromString<RepeatRule>("{}"))
    }

    @Test fun quickSkipHasPriorityAndCanBeUndoneSeparately() {
        val skipped = changes.copy(skipDay = sat.toEpochDay())
        assertEquals(listOf(fri, sat, mon), skipped.upcomingChanges(fri))
        assertEquals(mon.at(465, zone), skipped.next(start, zone))
        assertEquals(sat.at(665, zone), skipped.copy(skipDay = null).next(start, zone))
        assertEquals(sat.at(660, zone), skipped.changeDate(sat, 660, start, zone).next(start, zone))
        assertNull(skipped.withoutChange(sat).skipDay)
        assertNull(skipped.withoutChange(sat).minuteOn(sat))
        assertEquals(sat.toEpochDay(), skipped.withoutChange(mon).skipDay)
        assertEquals(RepeatRule(), requireNotNull(skipped.followUp(start, true)).repeat)
        assertEquals(RepeatRule(), Preferences(alarmDefaults = skipped).newAlarm().repeat)
    }

    @Test fun previewOrdersTiesAndPreservesDatesWhenTheClocksChange() {
        val extra = changes.changeDate(sun, 150, start, zone)
        val once = Alarm(minute = 390)
        val nap = Alarm(kind = AlarmKind.NAP, fixed = start + 20 * MINUTE)
        val other = Alarm(kind = AlarmKind.CHECK, fixed = nap.fixed)
        val old = once.copy(date = fri.minusDays(1).toEpochDay())
        val off = normal.copy(enabled = false)
        val disabled = off.copy(minute = 361)
        val preview = listOf(extra, once, nap, other, old, disabled).weekAhead(start, zone)
        assertEquals((0L..6).map { fri.plusDays(it) }, preview.keys.toList())
        val first = preview.getValue(fri)
        assertEquals(listOf(nap.id, other.id, once.id, extra.id), first.map { it.alarm.id })
        assertEquals(listOf(false, false, false, true), first.map { it.skipped })
        assertFalse(first[1].changed(fri))
        assertTrue(first.last().changed(fri))
        assertEquals(listOf(AlarmSlot(extra, sat.at(665, zone), false)), preview.getValue(sat))
        val gap = sun.at(210, zone)
        assertEquals(AlarmSlot(extra, gap, false), preview.getValue(sun).single())
        assertEquals(gap, extra.next(sat.at(665, zone), zone))
        assertEquals(mon.at(465, zone), extra.next(gap, zone))
        val before = listOf(changes.copy(skipDay = sat.toEpochDay())).weekAhead(start, zone)
        assertEquals(sat.at(665, zone), before.getValue(sat).single().at)
        assertTrue(before.getValue(sat).single().skipped)
        assertTrue(before.getValue(sun).isEmpty())
        assertTrue(listOf(extra).weekAhead(gap, zone).getValue(sun).isEmpty())
        val travelers = ZoneId.of("Asia/Kolkata")
        assertEquals(sat.at(665, travelers), extra.next(fri.at(365, travelers), travelers))
    }

    @Test fun longBreaksAndShiftsResumeEvenAfterSixtySkippedRotations() {
        val first = fri.toEpochDay()
        val shift = Alarm(days = 127, repeat = RepeatRule(first, 1, 30))
        val exceptions = (1L..60L).associate { first + 31 * it to null }
        val many = shift.copy(repeat = shift.repeat.copy(exceptions = exceptions)).checked()
        val due = fri.plusDays(31 * 61).at(420, zone)
        assertEquals(due, many.next(fri.at(420, zone), zone))
        assertThrows(IllegalArgumentException::class.java) { many.changeDate(sat, 700, start, zone) }
        val amended = many.changeDate(fri.plusDays(31), 680, start, zone)
        assertEquals(60, amended.repeat.exceptions.size)
        val paused = changes.copy(repeat = changes.repeat.copy(resumeDay = mon.toEpochDay()))
        assertNull(paused.minuteOn(sat))
        assertFalse(paused.canChange(sat))
        assertEquals(mon.at(465, zone), paused.next(start, zone))
        assertTrue(listOf(paused).weekAhead(start, zone).getValue(sat).isEmpty())
        assertTrue(listOf(shift).weekAhead(start - DAY, zone).getValue(fri.minusDays(1)).isEmpty())
        val pruned = changes.prepared(sun.at(900, zone), zone)
        assertEquals(mapOf(mon.toEpochDay() to 465), pruned.repeat.exceptions)
        assertEquals(changes.repeat, changes.prepared(start, zone).repeat)
    }

    @Test fun editingRejectsPastConsumedOneTimeOrInvalidDatesAndTimes() {
        fun rejected(block: () -> Unit) = assertThrows(IllegalArgumentException::class.java) { block() }
        for (minute in listOf(-1, 0, 360, 1440)) rejected { normal.changeDate(fri, minute, start, zone) }
        for (key in listOf(-1L, 47_501L)) rejected { normal.changeDate(LocalDate.ofEpochDay(key), 1, start, zone) }
        rejected { normal.changeDate(fri.minusDays(1), 1439, start, zone) }
        rejected { Alarm().changeDate(sat, 850, start, zone) }
        rejected { Alarm(kind = AlarmKind.NAP, fixed = start).changeDate(sat, 850, start, zone) }
        rejected { changes.copy(days = 0).checked() }
        rejected { changes.copy(repeat = RepeatRule(exceptions = (1L..61L).associateWith { 0 })).checked() }
        for (key in listOf(-1L, 47_501L)) rejected { RepeatRule(exceptions = mapOf(key to null)).validate(127) }
        for (minute in listOf(-1, 1440)) rejected { RepeatRule(exceptions = mapOf(0L to minute)).validate(1) }
        RepeatRule(exceptions = mapOf(0L to 0, 47_500L to 1439)).validate(127)
        assertEquals(361, normal.changeDate(fri, 361, start, zone).minuteOn(fri))
        assertEquals(0, normal.changeDate(sat, 0, start, zone).minuteOn(sat))
        assertEquals(1439, normal.changeDate(sat, 1439, start, zone).minuteOn(sat))
    }

    @Test fun backupAndRestoreKeepTheDatesWithoutEnablingAutomaticTracking() {
        val out = ByteArrayOutputStream()
        val info = BackupInfo(records = 0, preferences = Preferences(), alarms = listOf(changes), audio = false)
        Archive.write(out, info, emptySequence()) { error("No audio") }
        val cache = Files.createTempDirectory("calendar").toFile()
        try {
            Archive.prepare(out.toByteArray().inputStream(), cache).use {
                assertEquals(info, it.info)
                val restored = RestoreOptions(alarms = true).restoredAlarms(requireNotNull(it.info).alarms).single()
                assertEquals(changes.repeat, restored.repeat)
                assertFalse(restored.options.smartStart)
                assertEquals(sat.at(665, zone), restored.next(start, zone))
            }
        } finally { cache.deleteRecursively() }
    }
}
