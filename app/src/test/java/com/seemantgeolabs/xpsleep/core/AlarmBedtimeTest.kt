package com.seemantgeolabs.xpsleep.core

import com.seemantgeolabs.xpsleep.alarms.ClockState
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class AlarmBedtimeTest {
    private val zone = ZoneId.of("Europe/London")
    private val date = LocalDate.of(2026, 12, 21)
    private val at = date.at(420, zone)
    private val inputs = BedtimeInputs(480, 15)
    private val options = WakeOptions(bedtimeRule = BedtimeRule.SMART, extraRestMin = 30, smartStart = true)
    private val alarm = Alarm(days = 127, minute = 420, smartMin = 30, options = options)
    private val smart = BedtimePlan(480, 15, 30, 30, 15)

    @Test fun choicesUseTheNightlyGoalOrAPerAlarmDuration() {
        assertEquals(inputs, Preferences(delayMin = 15).bedtimeInputs())
        assertEquals(smart, alarm.checked().bedtimePlan(inputs))
        assertEquals(555, smart.inBed)
        assertEquals(570 * MINUTE, smart.lead)
        assertEquals(date.minusDays(1).at(1305, zone), smart.bedtime(at))
        val goal = alarm.copy(options = WakeOptions(bedtimeRule = BedtimeRule.GOAL))
        assertEquals(BedtimePlan(480, 0, 0, 0, 15), goal.bedtimePlan(inputs))
        assertEquals(BedtimePlan(60, 0, 0, 0, 15), goal.bedtimePlan(inputs.copy(goalMin = 60)))
        val custom = alarm.copy(options = WakeOptions(durationMin = 20, reminderMin = 10))
        assertEquals(BedtimePlan(20, 0, 0, 0, 10), custom.bedtimePlan(inputs))
        assertEquals(custom.bedtimePlan(inputs), custom.bedtimePlan(BedtimeInputs(300, 60, true)))
        assertNull(Alarm().bedtimePlan(inputs))
        assertNull(Alarm().nextReminder(at, false, zone, inputs))
        val nap = NapSettings(useDefaults = true).toAlarm(at, Preferences(alarmDefaults = alarm))
        assertFalse(nap.options.hasReminder)
        assertNull(nap.bedtimePlan(inputs))
        assertNull(nap.nextReminder(at, false, zone, inputs))
        assertNull(nap.nextReminder(at, true, zone, inputs))
    }

    @Test fun onlyAnExplicitSmartRuleCanAddRest() {
        for (rule in BedtimeRule.entries) {
            val base = WakeOptions(bedtimeRule = rule)
            base.checked()
            invalid { base.copy(extraRestMin = -1).checked() }
            invalid { base.copy(extraRestMin = 46).checked() }
            if (rule != BedtimeRule.SMART) invalid { base.copy(extraRestMin = 1).checked() }
            if (rule != BedtimeRule.CUSTOM) invalid { base.copy(durationMin = 480).checked() }
        }
        options.copy(extraRestMin = 45).checked()
        assertEquals(WakeOptions(durationMin = 300), json.decodeFromString<WakeOptions>("""{"durationMin":300}"""))
        val book = ClockState(listOf(alarm), bedtimeInputs = inputs)
        assertEquals(book, json.decodeFromString<ClockState>(json.encodeToString(book)))
        assertEquals(BedtimeInputs(), json.decodeFromString<ClockState>("{}").bedtimeInputs)
    }

    @Test fun timerOnlySkipsTheWindowSettlingAndAutomaticSmartStart() {
        val timer = inputs.copy(timerOnly = true)
        val plan = BedtimePlan(480, 0, 0, 30, 15)
        assertEquals(plan, alarm.bedtimePlan(timer))
        val reminder = at - plan.lead
        assertEquals(Due(alarm, reminder), alarm.nextReminder(reminder - 1, false, zone, timer))
        assertTrue(alarm.acceptsReminder(reminder, reminder, false, zone, timer))
        assertFalse(alarm.acceptsReminder(reminder, reminder, false, zone, inputs))
        val window = at - 75 * MINUTE
        assertEquals(Due(alarm, window), alarm.nextReminder(window - 1, true, zone, inputs))
        assertTrue(alarm.acceptsReminder(window, window, true, zone, inputs))
        assertNull(alarm.nextReminder(window - 1, true, zone, timer))
        assertFalse(alarm.acceptsReminder(window, window, true, zone, timer))
    }

    @Test fun remindersFollowDateChangesAndUseElapsedMinutesAcrossBothClockTransitions() {
        val spring = LocalDate.of(2026, 3, 29)
        val autumn = LocalDate.of(2026, 10, 25)
        for ((morning, time) in listOf(spring to 1230, autumn to 1350, date to 1290)) {
            val expected = morning.minusDays(1).at(time, zone)
            assertEquals(Due(alarm, expected), alarm.nextReminder(expected - 1, false, zone, inputs))
            assertTrue(alarm.acceptsReminder(expected, expected, false, zone, inputs))
            assertEquals(morning.at(alarm.minute, zone), expected + smart.lead)
            assertFalse(alarm.acceptsReminder(expected, expected, false, zone, inputs.copy(delayMin = 14)))
            assertFalse(alarm.acceptsReminder(expected, expected, false, zone, inputs.copy(goalMin = 481)))
            val moved = alarm.copy(repeat = RepeatRule(exceptions = mapOf(morning.toEpochDay() to 450)))
            val later = expected + 30 * MINUTE
            assertEquals(Due(moved, later), moved.nextReminder(expected - 1, false, zone, inputs))
            assertFalse(moved.acceptsReminder(expected, expected, false, zone, inputs))
            assertTrue(moved.acceptsReminder(later, later, false, zone, inputs))
            assertEquals(morning.plusDays(1).at(420, zone) - smart.lead,
                alarm.nextReminder(expected, false, zone, inputs)?.at)
        }
    }

    private fun night(offset: Int, minutes: Int = 450): Night {
        val end = date.plusDays(offset.toLong()).at(420, zone)
        return Night(end - minutes * MINUTE, end, zone = zone.id)
    }

    private fun suggestion(history: List<Night>) = JournalDays(history).suggestRest(date, 480)

    @Test fun adviceRequiresThreeRecentMainNightsAndIgnoresIncompleteDays() {
        val pair = listOf(night(-4), night(0))
        assertNull(suggestion(pair + night(-5) + night(1)))
        val third = night(-2)
        assertEquals(RestSuggestion(3, 30), suggestion(pair + third))
        assertNull(suggestion(pair + third + third.copy(id = newId())))
        assertNull(suggestion(pair + third.copy(nap = true)))
        assertNull(suggestion(pair + third.copy(excluded = true)))
        val gap = third.copy(sleepSec = 420 * 60)
        assertNull(suggestion(pair + gap.copy(unknownSec = 900)))
        assertEquals(RestSuggestion(3, 40), suggestion(pair + gap.copy(unknownSec = 899)))
        val nap = Night(third.end, third.end + 30 * MINUTE, zone = zone.id, nap = true)
        assertEquals(RestSuggestion(3, 20), suggestion(pair + third + nap))
        assertEquals(RestSuggestion(3, 20), suggestion(pair + night(-2, 520)))
    }

    @Test fun theSuggestedAllowanceIsRoundedAndBoundedAndUsesTheReportingCutoff() {
        for ((short, extra) in listOf(0 to 0, 10 to 0, 11 to 10, 12 to 10, 13 to 15, 43 to 45, 90 to 45)) {
            val input = (-4..0).map { night(it, 480 - short) }
            assertEquals(RestSuggestion(5, extra), suggestion(input))
            val shifted = JournalDays(input, SleepDay(720))
            assertEquals(RestSuggestion(4, extra), shifted.suggestRest(date, 480))
        }
    }
}
