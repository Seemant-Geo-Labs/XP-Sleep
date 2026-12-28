package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class AlarmRulesTest {
    private val zone = ZoneId.of("Europe/Paris")
    private val friday = LocalDate.of(2026, 3, 27)
    private val first = friday.toEpochDay()
    private val start = friday.at(380, zone)
    private val rule = RepeatRule(first, 2, 3)
    private val shift = Alarm(days = 127, repeat = rule)

    @Test fun shiftBlocksSkipDaysOffAndRespectBreaks() {
        assertEquals(friday, rule.begin(friday.minusDays(2)))
        assertFalse(rule.enabled(friday.minusDays(1), 127))
        assertTrue(rule.enabled(friday, 127))
        assertTrue(rule.enabled(friday.plusDays(1), 127))
        assertFalse(rule.enabled(friday.plusDays(2), 127))
        assertEquals(friday.at(420, zone), shift.next(start, zone))
        assertEquals(friday.plusDays(5).at(420, zone), shift.next(friday.plusDays(1).at(420, zone), zone))
        val paused = shift.copy(repeat = rule.copy(resumeDay = first + 101)).checked()
        assertEquals(friday.plusDays(101).at(420, zone), paused.next(start, zone))
        val skipped = paused.copy(skipDay = first + 101)
        assertEquals(friday.plusDays(105).at(420, zone), skipped.next(start, zone))
        val single = shift.copy(repeat = RepeatRule(first, 1, 30), skipDay = first + 31, consumedDay = first + 62)
        assertEquals(friday.plusDays(93).at(420, zone), single.next(friday.at(420, zone), zone))
        assertEquals(RepeatRule(), shift.followUp(start, true)!!.checked().repeat)
        assertEquals(RepeatRule(), shift.copy(options = WakeOptions(backupAfterMin = 1)).backup(start)!!.checked().repeat)
        val regular = Alarm(days = 31, repeat = RepeatRule(resumeDay = first + 1)).checked()
        assertEquals(friday.plusDays(3).at(420, zone), regular.next(start, zone))
    }

    @Test fun snoozeBudgetDeadlineAndEditingAreAppliedTogether() {
        val budget = SnoozeRule(halve = true, budgetMin = 14, editable = true)
        val a = Alarm(snoozes = 10, snoozeMin = 10, options = WakeOptions(snooze = budget))
        val b = requireNotNull(a.followUp(start, true, minutes = 8))
        assertEquals(start + 8 * MINUTE, b.fixed)
        assertEquals(8, b.snoozedMin)
        assertEquals(5, b.snoozeLength)
        val c = requireNotNull(b.followUp(start, true))
        assertEquals(13, c.snoozedMin)
        assertEquals(1, c.snoozeLength)
        val d = requireNotNull(c.followUp(start, true, minutes = 9))
        assertEquals(14, d.snoozedMin)
        assertFalse(d.canSnooze)
        assertNull(d.followUp(start, true))
        val locked = a.copy(options = WakeOptions(snooze = SnoozeRule(pastDeadline = false)))
        val limit = start + 13 * MINUTE
        assertEquals(13, locked.snoozeLimit(start, limit))
        val once = locked.followUp(start, true, limit, minutes = 2)!!
        assertEquals(start + 10 * MINUTE, once.fixed)
        assertEquals(limit, once.stopSnoozeAt)
        val twice = once.followUp(start + 10 * MINUTE, true, start + 10 * MINUTE)!!
        assertEquals(limit, twice.fixed)
        assertNull(twice.followUp(limit, true, limit))
        assertNull(locked.followUp(start, true))
        assertEquals(1, budget.duration(5, 4, false))
        assertEquals(1, SnoozeRule().duration(5, 6, true))
        assertEquals(60, SnoozeRule(budgetMin = 240).remaining(120))
        assertEquals(0, budget.remaining(15))
    }

    @Test fun choosingPowerNapPreservesItsMinimumAndNeverLosesTheDeadline() {
        val prefs = Preferences(alarmDefaults = shift.copy(challenge = Challenge.MEMORY)).checked()
        val standard = NapSettings().toAlarm(start, prefs).checked()
        assertEquals(start + 20 * MINUTE, standard.fixed)
        assertEquals(0, standard.smartMin)
        assertEquals(Challenge.NONE, standard.challenge)
        assertEquals(1, standard.snoozes)
        val nap = NapSettings(45, waitForRest = true, smartMin = 30, useDefaults = true)
        val alarm = nap.toAlarm(start, prefs).checked()
        assertEquals(start + 90 * MINUTE, alarm.fixed)
        assertEquals(30, alarm.smartMin)
        assertEquals(Challenge.MEMORY, alarm.challenge)
        assertEquals(45, nap.duration)
        assertEquals(15, nap.waitMin)
        assertEquals(0, alarm.days)
        assertTrue(alarm.enabled)
        assertEquals(AlarmKind.NAP, alarm.kind)
        NapSettings(5, smartMin = 0).checked()
        NapSettings(180, smartMin = 60).checked()
        for (bad in listOf(nap.copy(duration = 4), nap.copy(duration = 181), nap.copy(smartMin = -1), nap.copy(smartMin = 61))) {
            assertThrows(IllegalArgumentException::class.java) { bad.toAlarm(start, prefs) }
        }
    }

    @Test fun vibrationAndSoundCannotBothWait() {
        val a = Alarm(options = WakeOptions(soundDelaySec = 120)).checked()
        assertEquals(120_000L, a.delaySound)
        assertEquals(50_000L, a.copy(kind = AlarmKind.TEST, fixed = start).delaySound)
        assertEquals(0L, a.copy(tone = Tone.SILENT).delaySound)
        assertEquals(0L, Alarm(vibrate = false).delaySound)
        assertThrows(IllegalArgumentException::class.java) { a.copy(vibrate = false).checked() }
        assertThrows(IllegalArgumentException::class.java) { a.copy(options = a.options.copy(vibrationDelaySec = 5)).checked() }
    }

    @Test fun smartWindowHonorsMeasuredRestAndRequiresContiguousData() {
        val goal = WakeOptions(goalFirst = true, durationMin = 10)
        val now = start + 30 * MINUTE
        val due = Due(Alarm(smartMin = 10, options = goal), now + 10 * MINUTE)
        val history = (21 downTo 1).map { Sample(now - 30_000L * it, 30, if (it == 1) Phase.AWAKE else Phase.QUIET) }
        assertTrue(Analysis.smartWake(due, now, history))
        assertEquals(600, Analysis.estimatedSeconds(history))
        assertFalse(Analysis.smartWake(due, now, history.drop(1)))
        val standard = due.copy(alarm = Alarm())
        assertFalse(Analysis.smartWake(standard, now, history.dropLast(2) + history.last()))
        assertFalse(Analysis.smartWake(standard, now + 5001, history))
        assertTrue(Analysis.smartWake(standard, now + 5000, history))
        assertFalse(Analysis.smartWake(standard, now - 1, history))
        assertFalse(Analysis.smartWake(standard, standard.at, history))
        assertFalse(Analysis.smartWake(standard, now, history.dropLast(2) + history[19].copy(phase = Phase.PAUSED) + history.last()))
        val fallback = due.copy(alarm = Alarm(options = goal.copy(durationMin = 0)))
        assertFalse(Analysis.smartWake(fallback, now, history, 11))
        assertTrue(Analysis.smartWake(fallback, now, history, 10))
    }

    @Test fun alarmAndRuleBoundariesStayInclusive() {
        val highest = WakeOptions(vibrationDelaySec = 1440, difficulty = 3, backupAfterMin = 30, backupLengthMin = 10,
            backupCount = 3, durationMin = 960, reminderMin = 180, snooze = SnoozeRule(budgetMin = 240))
        val a = Alarm(title = "a".repeat(80), minute = 1439, days = 127, date = 47_500, skipDay = 47_500,
            consumedDay = 47_500, smartMin = 120, volume = 100, fadeSec = 1440, token = "z".repeat(128),
            snoozeMin = 60, snoozes = 20, checkMin = 60, count = 20, backupTurn = 3, snoozedMin = 1200,
            options = highest, repeat = RepeatRule(47_500, 30, 30, 47_500), stopSnoozeAt = 4_102_444_800_000L)
        assertEquals(a, json.decodeFromString<Alarm>(json.encodeToString(a.checked())))
        val b = Alarm(minute = 0, date = 0, skipDay = 0, consumedDay = 0, volume = 1, fadeSec = 0, smartMin = 0,
            snoozeMin = 1, snoozes = 0, vibrate = false, enabled = false, kind = AlarmKind.NAP, fixed = 1,
            options = WakeOptions(difficulty = 1, durationMin = 10, backupLengthMin = 1, reminderMin = 0))
        assertFalse(b.checked().vibrate)
        a.copy(days = 127, repeat = RepeatRule(0, 1, 1, 0), kind = AlarmKind.NAP, fixed = 4_102_444_800_000L).checked()
        Alarm(options = WakeOptions(soundDelaySec = 1440), stopSnoozeAt = 1).checked()
        val uri = "content://" + "a".repeat(2037)
        Alarm(audioUri = uri).checked()
        assertThrows(IllegalArgumentException::class.java) { Alarm(audioUri = uri + "a").checked() }
        val invalid = listOf(a.copy(days = 1), a.copy(stopSnoozeAt = 0), b.copy(stopSnoozeAt = 4_102_444_800_001L),
            a.copy(options = WakeOptions(soundDelaySec = -1)), a.copy(options = WakeOptions(soundDelaySec = 1441)),
            b.copy(repeat = RepeatRule(resumeDay = 1)), b.copy(snoozedMin = -1), a.copy(snoozedMin = 1201),
            b.copy(token = "a".repeat(129)), a.copy(audioUri = "abc"), a.copy(options = WakeOptions(snooze = SnoozeRule(budgetMin = 241))))
        invalid.forEach { item -> assertThrows(IllegalArgumentException::class.java) { item.checked() } }
        listOf(rule.copy(onDays = 0), rule.copy(offDays = 0), rule.copy(onDays = 31), rule.copy(offDays = 31),
            rule.copy(resumeDay = 47_501), rule.copy(resumeDay = -1), rule.copy(firstShift = 47_501), rule.copy(firstShift = -1))
            .forEach { r -> assertThrows(IllegalArgumentException::class.java) { r.validate(127) } }
    }

    @Test fun flipThresholdsAcceptBothDirectionsWithinPhysicalBounds() {
        for (z in listOf(7.5f, -7.5f, 12f, -12f)) {
            val f = FlipDetector()
            assertFalse(f.update(0, z))
            assertFalse(f.update(450, z))
            assertFalse(f.update(451, -z))
            assertTrue(f.update(901, -z))
        }
    }
}
