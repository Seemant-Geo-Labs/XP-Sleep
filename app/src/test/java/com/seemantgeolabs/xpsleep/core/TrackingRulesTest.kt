package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class TrackingRulesTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val mon = LocalDate.of(2026, 12, 28)
    private val start = mon.at(22 * 60, zone)
    private val rule = EndRule(540, true)
    private val run = Running(start, Preferences(endRule = rule))

    private fun invalid(block: () -> Unit) = assertThrows(IllegalArgumentException::class.java, block)

    @Test fun remindersBeforeMidnightFollowTheBedtimeDate() {
        val weekly = BedSchedule(days = 1)
        val sunday = mon.minusDays(1)
        val at = sunday.at(23 * 60, zone)
        assertEquals(sunday.at(23 * 60 + 45, zone), weekly.next(at, 15, 30, zone))
        assertEquals(mon.at(15, zone), weekly.next(at, 15, zone = zone))
        assertEquals(mon.plusWeeks(1).at(15, zone), weekly.next(mon.at(15, zone), 15, zone = zone))
        val skipped = weekly.copy(skipDay = mon.plusWeeks(1).toEpochDay())
        assertEquals(mon.plusWeeks(2).at(15, zone), skipped.next(mon.at(15, zone), 15, zone = zone))
        assertEquals(mon.plusWeeks(2).at(15, zone) - 180 * MINUTE, skipped.next(at, 15, 180, zone))
        assertNull(weekly.minute(sunday, 15))
        assertNull(skipped.minute(mon.plusWeeks(1), 15))
        assertEquals(15, skipped.minute(mon, 15))
    }

    @Test fun anAlternateTimeAppliesOnlyOnAnEnabledDayAndHandlesDst() {
        val s = BedSchedule(alternateDays = 96, alternateMinute = 2 * 60 + 15)
        assertEquals(1000, s.minute(mon, 1000))
        assertEquals(135, s.minute(mon.plusDays(5), 1000))
        assertNull(s.copy(days = 31).minute(mon.plusDays(5), 1000))
        val spring = LocalDate.of(2026, 3, 29)
        val at = spring.at(0, zone)
        val bed = s.next(at, 1000, zone = zone)
        assertEquals(195, bed.local(zone).toLocalTime().minutes())
        assertEquals(105, s.next(at, 1000, 30, zone).local(zone).toLocalTime().minutes())
        val fall = LocalDate.of(2026, 10, 25)
        val earlier = s.next(fall.at(0, zone), 1000, zone = zone)
        assertEquals(7200, earlier.local(zone).offset.totalSeconds)
        assertEquals(fall.plusDays(1).at(1000, zone), s.next(earlier, 1000, zone = zone))
    }

    @Test fun scheduleValidatesFilesAndIncludesBoundaries() {
        BedSchedule(1, 0, 0, 0).checked()
        BedSchedule(127, 127, 1439, 47_500).checked()
        for (s in listOf(BedSchedule(0), BedSchedule(128), BedSchedule(alternateDays = -1), BedSchedule(alternateDays = 128),
            BedSchedule(alternateMinute = -1), BedSchedule(alternateMinute = 1440),
            BedSchedule(skipDay = -1), BedSchedule(skipDay = 47_501))) {
            invalid { Preferences(schedule = s).checked() }
            invalid { s.next(start, 60, zone = zone) }
        }
        invalid { BedSchedule().next(start, 60, -1, zone) }
        invalid { BedSchedule().next(start, 60, 181, zone) }
        for (value in listOf(0, 60, 1440)) EndRule(value).checked()
        for (value in listOf(-1, 1, 59, 1441)) invalid { Preferences(endRule = EndRule(value)).checked() }
        assertEquals(run, json.decodeFromString<Running>(json.encodeToString(run)))
        assertFalse(run.powerNap)
        val settling = run.copy(powerNap = true, napMin = 20, napAlarmId = "nap")
        assertTrue(json.decodeFromString<Running>(json.encodeToString(settling)).powerNap)
    }

    @Test fun customBedtimesAndNapOptionsSurviveASettingsRoundTrip() {
        val bedtime = BedSchedule(63, 48, 10, mon.toEpochDay())
        val nap = NapSettings(45, waitForRest = true, smartMin = 15, useDefaults = true)
        val prefs = Preferences(schedule = bedtime, napDefaults = nap,
            alarmDefaults = Alarm(options = WakeOptions(snooze = SnoozeRule(true, 15, false, true))))
        val restored = json.decodeFromString<Preferences>(json.encodeToString(prefs)).checked()
        assertEquals(prefs, restored)
        assertNull(restored.schedule.minute(mon, restored.bedtime))
        assertEquals(10, restored.schedule.minute(mon.plusDays(4), restored.bedtime))
        assertEquals(start + 75 * MINUTE, restored.napDefaults.toAlarm(start, restored).fixed)
    }

    @Test fun autoFinishIncludesPausesAndDoesNotOverrideNaps() {
        assertFalse(rule.expires(run, start + 9 * HOUR - 1))
        assertTrue(rule.expires(run, start + 9 * HOUR))
        assertTrue(rule.expires(run.copy(paused = true), start + 9 * HOUR + 1))
        assertFalse(rule.expires(run.copy(napMin = 60), start + DAY))
        assertFalse(EndRule().expires(run, start + DAY))
    }

    @Test fun earlyUnlockAndShortRestlessBurstsNeverEndTracking() {
        val at = start + 6 * HOUR
        val unlock = at - 3 * MINUTE
        val active = (0..5).map { Sample(unlock + it * 30_000, 30, if (it == 5) Phase.AWAKE else Phase.MOVING) }
        assertTrue(rule.awake(run, at, active, unlock))
        val beforeUnlock = Sample(unlock - 30_000, 30, Phase.AWAKE)
        assertTrue(rule.awake(run, at, listOf(beforeUnlock) + active, unlock))
        assertTrue(rule.awake(run, at, active, at - 8 * MINUTE))
        assertFalse(rule.awake(run, at, active, at - 8 * MINUTE - 1))
        assertFalse(rule.awake(run, at, active, unlock + 1))
        assertFalse(rule.awake(run, at, active, null))
        assertFalse(rule.awake(run, at, active.drop(1), unlock))
        assertFalse(rule.awake(run, at, active.map { it.copy(phase = Phase.MOVING) }, unlock))
        for (phase in listOf(Phase.UNKNOWN, Phase.PAUSED, Phase.STILL, Phase.QUIET)) {
            assertFalse(rule.awake(run, at, active.mapIndexed { i, s -> if (i == 1) s.copy(phase = phase) else s }, unlock))
        }
        assertFalse(EndRule().awake(run, at, active, unlock))
        for (other in listOf(run.copy(start = start + 1), run.copy(napMin = 60), run.copy(paused = true),
            run.copy(prefs = run.prefs.copy(detectUnlock = false)))) {
            assertFalse(rule.awake(other, at, active, unlock))
        }
        val short = run.copy(start = at - HOUR, prefs = run.prefs.copy(goalMin = 60))
        assertTrue(rule.awake(short, at, active, unlock))
        assertFalse(rule.awake(short.copy(start = short.start + 1), at, active, unlock))
        assertTrue(rule.awake(run.copy(prefs = run.prefs.copy(goalMin = 960)), at, active, unlock))
    }

    @Test fun powerNapRequiresAnUnbrokenPeriodAndCanOnlyMoveEarlierOnce() {
        val nap = NapSettings(20, true, 5).toAlarm(start, run.prefs)
        val n = run.copy(powerNap = true, napMin = 20, napAlarmId = nap.id)
        val at = start + 5 * MINUTE
        val samples = (4 downTo 1).map { Sample(at - it * 30_000, 30, Phase.STILL) }
        val adjusted = start + 28 * MINUTE
        assertEquals(adjusted, n.napAdjustment(samples, nap, at))
        assertEquals(adjusted, n.napAdjustment(samples.map { it.copy(phase = Phase.QUIET) }, nap, at))
        assertEquals(adjusted, n.napAdjustment(samples, nap, at + 5000))
        assertNull(n.napAdjustment(samples, nap, at + 5001))
        assertNull(n.napAdjustment(samples, nap, at - 1))
        assertNull(n.napAdjustment(samples.drop(1), nap, at))
        assertNull(n.napAdjustment(samples.drop(1) + samples.last().copy(phase = Phase.AWAKE), nap, at))
        assertNull(n.napAdjustment(samples, nap.copy(fixed = adjusted), at))
        assertNull(n.napAdjustment(samples, nap.copy(fixed = adjusted - 1), at))
        assertNull(n.napAdjustment(samples, nap.copy(kind = AlarmKind.SNOOZE), at))
        assertThrows(IllegalArgumentException::class.java) { n.napAdjustment(samples, nap.copy(fixed = null), at) }
        assertNull(run.napAdjustment(samples, nap, at))
        assertNull(n.copy(powerAdjusted = true).napAdjustment(samples, nap, at))
        assertNull(n.copy(napAlarmId = null).napAdjustment(samples, nap, at))
        assertNull(n.copy(napMin = 2).napAdjustment(samples, nap.copy(smartMin = 0), at))
        val interrupted = samples.mapIndexed { i, s -> if (i == 0) s.copy(at = s.at - MINUTE) else s }
        assertNull(n.napAdjustment(interrupted, nap, at))
        assertNull(n.napAdjustment(samples.map { it.copy(seconds = 15) }, nap, at))
    }
}
