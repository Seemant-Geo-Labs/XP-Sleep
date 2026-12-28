package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class GoalAlarmTest {
    private val zone = ZoneId.of("America/New_York")
    private val start = LocalDate.of(2026, 10, 9).at(23 * 60 + 51, zone) + 49_321
    private val defaults = Alarm(
        id = "defaults", title = "Ignored", enabled = false, minute = 700, days = 31, smartMin = 30,
        challenge = Challenge.MATH, tone = Tone.HARP, snoozes = 4, checkMin = 10, sunrise = true,
        options = WakeOptions(bedtimeRule = BedtimeRule.SMART, extraRestMin = 35, smartStart = true,
            backupAfterMin = 3, stopOnDismiss = false, snooze = SnoozeRule(pastDeadline = false)),
    )
    private val prefs = Preferences(goalMin = 450, delayMin = 15, alarmDefaults = defaults).checked()

    @Test fun startsAtTheActualInstantAndCarriesOnlyApplicableWakeSettings() {
        val plan = prefs.goalAlarm(10)
        assertEquals(start + 475 * MINUTE, plan.earliest(start))
        val due = start + 505 * MINUTE
        assertEquals(due, plan.deadline(start))
        val alarm = plan.toAlarm(start, prefs).checked()
        assertEquals(AlarmKind.GOAL, alarm.kind)
        assertEquals("Sleep goal", alarm.label)
        assertNotEquals(defaults.id, alarm.id)
        assertNotEquals(alarm.id, plan.toAlarm(start, prefs).id)
        assertTrue(alarm.enabled)
        assertEquals(0, alarm.days)
        assertNull(alarm.date)
        assertEquals(due, alarm.fixed)
        assertEquals(30, alarm.smartMin)
        assertEquals(Challenge.MATH, alarm.challenge)
        assertEquals(Tone.HARP, alarm.tone)
        assertEquals(4, alarm.snoozes)
        assertEquals(10, alarm.checkMin)
        assertTrue(alarm.sunrise)
        assertEquals(false, alarm.options.stopOnDismiss)
        assertTrue(alarm.hasBackup)
        assertTrue(alarm.options.goalFirst)
        assertFalse(alarm.options.smartStart || alarm.options.hasReminder)
        assertNull(alarm.nextReminder(start, true))
        assertNull(alarm.nextReminder(start, false))
        assertNull(alarm.consumed(due))
        assertEquals(due, alarm.next(due - 1))
        assertNull(alarm.next(due))
        assertEquals(plan, json.decodeFromString<GoalAlarm>(json.encodeToString(plan)))
    }

    @Test fun timerOnlyAndAnExplicitFixedWakeTimeSkipTheWindow() {
        val timer = prefs.copy(timerOnly = true)
        for (smart in listOf(true, false)) {
            val plan = timer.goalAlarm(45, smart)
            assertEquals(0, plan.settling)
            assertEquals(0, plan.window)
            assertEquals(start + 495 * MINUTE, plan.earliest(start))
            assertEquals(start + 495 * MINUTE, plan.deadline(start))
            assertFalse(plan.toAlarm(start, timer).options.goalFirst)
        }
        val fixed = prefs.goalAlarm(smart = false)
        assertEquals(15, fixed.settling)
        assertEquals(0, fixed.window)
        assertEquals(start + 465 * MINUTE, fixed.toAlarm(start, prefs).fixed)
        assertEquals(0, prefs.copy(alarmDefaults = defaults.copy(smartMin = 0)).goalAlarm().window)
        assertFalse(fixed.toAlarm(start, prefs).options.goalFirst)
    }

    @Test fun smartGoalUsesOnlyTheNightThatSetItAndNeedsAnActivitySensor() {
        val quiet = prefs.copy(motion = false, light = true, noise = true)
        val oxygen = quiet.copy(oximeter = BleSensor("Oxygen", "00:11:22:33:44:55"))
        assertEquals(0, quiet.goalAlarm().window)
        assertEquals(0, oxygen.goalAlarm().window)
        assertEquals(30, quiet.copy(sonar = true).goalAlarm().window)
        assertEquals(30, quiet.copy(bleAddress = "11:22:33:44:55:66").goalAlarm().window)
        val goal = prefs.goalAlarm().toAlarm(start, prefs)
        val original = Running(start, prefs, goalAlarmId = goal.id)
        assertTrue(original.canEvaluate(goal))
        assertTrue(original.canEvaluate(goal.shiftTimer(HOUR)))
        assertFalse(original.canEvaluate(goal.copy(id = newId())))
        val later = Running(start + HOUR, prefs.copy(goalMin = 60))
        assertFalse(later.canEvaluate(goal))
        assertTrue(later.canEvaluate(Alarm()))
        val fixedNap = NapSettings().toAlarm(start, prefs)
        assertFalse(later.canEvaluate(fixedNap))
        assertTrue(later.copy(napMin = 20, napAlarmId = fixedNap.id).canEvaluate(fixedNap))
        assertEquals(original, json.decodeFromString<Running>(json.encodeToString(original)))
    }

    @Test fun theCountdownDoesNotMoveToTheWrongSideOfARepeatedOrSkippedHour() {
        val p = prefs.copy(goalMin = 60, delayMin = 0)
        val plan = p.goalAlarm()
        val spring = LocalDate.of(2026, 3, 8).at(60, zone)
        assertEquals(180, plan.earliest(spring).local(zone).toLocalTime().minutes())
        assertEquals(210, plan.deadline(spring).local(zone).toLocalTime().minutes())
        val fall = LocalDate.of(2026, 11, 1).at(30, zone)
        val alarm = plan.toAlarm(fall, p)
        assertEquals(90, plan.earliest(fall).local(zone).toLocalTime().minutes())
        assertEquals(60, plan.deadline(fall).local(zone).toLocalTime().minutes())
        assertEquals(fall + 90 * MINUTE, alarm.next(fall, zone))
        assertEquals(fall + 90 * MINUTE, alarm.next(fall, ZoneId.of("Asia/Kolkata")))
    }

    @Test fun anEarlyNapAlarmUsesOnlyActivityFromItsOwnSession() {
        val alarm = NapSettings(5, smartMin = 10).toAlarm(start, prefs)
        val nap = Running(start, prefs, napMin = 5, napAlarmId = alarm.id)
        val next = Running(start + 3 * MINUTE, prefs)
        assertTrue(nap.canEvaluate(alarm))
        assertTrue(nap.canEvaluate(alarm.shiftTimer(HOUR)))
        assertFalse(next.canEvaluate(alarm))
        assertFalse(nap.canEvaluate(alarm.copy(id = newId())))
        assertFalse(nap.canEvaluate(alarm.copy(kind = AlarmKind.GOAL)))
        for (kind in listOf(AlarmKind.TEST, AlarmKind.SNOOZE, AlarmKind.CHECK, AlarmKind.BACKUP)) {
            assertFalse(nap.canEvaluate(alarm.copy(kind = kind)))
        }
    }

    @Test fun repeatRequestsAndChangedSettingsCannotReplaceAReviewedCountdown() {
        val plan = prefs.goalAlarm()
        val goal = plan.toAlarm(start, prefs)
        for (extra in listOf(-1, 46)) assertThrows(IllegalArgumentException::class.java) { prefs.goalAlarm(extra) }
        for (changed in listOf(prefs.copy(goalMin = 480), prefs.copy(delayMin = 16), prefs.copy(timerOnly = true),
            prefs.copy(alarmDefaults = defaults.copy(tone = Tone.BIRDS)))) {
            assertThrows(IllegalArgumentException::class.java) { plan.toAlarm(start, changed) }
        }
        assertEquals(goal.fixed, plan.toAlarm(start, prefs.copy(bedtime = 42)).fixed)
        val automaticOnly = prefs.copy(chargeOnly = false, screenOffMin = 10)
        assertEquals(plan, automaticOnly.goalAlarm())
        assertEquals(goal.fixed, plan.toAlarm(start, automaticOnly).fixed)
        val other = Alarm(minute = 0)
        val alarms = listOf(other).withAlarm(goal, null, start, zone)
        assertEquals(listOf(other, goal), alarms)
        assertEquals(other, alarms.plan(emptyList(), null, start, zone).next?.alarm)
        assertThrows(IllegalArgumentException::class.java) { alarms.withAlarm(plan.toAlarm(start, prefs), null, start) }
        assertEquals(alarms, alarms.withAlarm(goal, null, start))
    }

    @Test fun earlyWakeRequiresTheGoalAndCountsAsTheFirstAlarm() {
        val p = prefs.copy(goalMin = 60, delayMin = 0)
        val alarm = p.goalAlarm().toAlarm(start, p)
        val due = Due(alarm, requireNotNull(alarm.fixed))
        val at = start + 61 * MINUTE
        val samples = List(61) { minute ->
            Sample(start + minute * MINUTE, 60, if (minute == 60) Phase.AWAKE else Phase.QUIET)
        }
        assertFalse(Analysis.smartWake(due, at, samples.drop(1), p.goalMin))
        assertTrue(Analysis.smartWake(due, at, samples, p.goalMin))
        val mark = Ring(due, at, smart = true).wakeMark(EventType.ALARM)
        assertEquals(AlarmKind.GOAL, mark.kind)
        assertEquals(WakeHistory(1, 0, 0, 1740), listOf(Event(at, EventType.ALARM, wake = mark)).wakeHistory())
        val snooze = requireNotNull(alarm.followUp(at, true, due.at)).checked()
        assertTrue(snooze.countdownDeadline)
        val stored = json.encodeToString(snooze)
        assertTrue(stored.contains("\"napDeadline\":true"))
        assertEquals(snooze, json.decodeFromString<Alarm>(stored))
        assertEquals(due.at - HOUR, snooze.shiftTimer(-HOUR).stopSnoozeAt)
        assertEquals(at - HOUR + 5 * MINUTE, snooze.shiftTimer(-HOUR).fixed)
    }

    @Test fun calendarAndAlarmListShowWindowsOnlyWhenTrackingCanUseThem() {
        val goal = prefs.goalAlarm().toAlarm(start, prefs)
        val nap = NapSettings(smartMin = 5).toAlarm(start, prefs)
        val regular = Alarm(smartMin = 15)
        val original = Running(start, prefs, goalAlarmId = goal.id)
        val napping = Running(start, prefs, napAlarmId = nap.id, napMin = 20)
        val timer = prefs.copy(timerOnly = true, autoTrack = true)
        val light = prefs.copy(motion = false)
        assertTrue(goal.hasSmartWindow(prefs, original))
        assertTrue(goal.hasSmartWindow(timer, original))
        assertFalse(goal.hasSmartWindow(prefs, napping))
        assertFalse(goal.hasSmartWindow(prefs, null))
        assertFalse(goal.copy(smartMin = 0).hasSmartWindow(prefs, original))
        assertTrue(nap.hasSmartWindow(prefs, napping))
        assertFalse(nap.hasSmartWindow(prefs, original))
        assertFalse(nap.hasSmartWindow(prefs, null))
        assertTrue(regular.hasSmartWindow(prefs, null))
        assertFalse(regular.hasSmartWindow(timer, null))
        assertFalse(regular.hasSmartWindow(light, null))
        assertTrue(regular.hasSmartWindow(light, original))
        assertFalse(regular.hasSmartWindow(light, Running(start, light)))
        assertFalse(regular.hasSmartWindow(timer, Running(start, timer)))
        assertTrue(regular.hasSmartWindow(light.copy(autoTrack = true), null))
        assertTrue(regular.copy(options = WakeOptions(smartStart = true)).hasSmartWindow(light, null))
        assertFalse(regular.copy(kind = AlarmKind.TEST, fixed = start).hasSmartWindow(prefs, original))
    }
}
