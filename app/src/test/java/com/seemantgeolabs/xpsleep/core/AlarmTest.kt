package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class AlarmTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val monday = LocalDate.of(2026, 12, 28)
    private val evening = monday.at(19 * 60, zone)
    private val alarm = Alarm(days = 127, smartMin = 15, minute = 420, title = "Weekdays",
        options = WakeOptions(backupAfterMin = 3, backupCount = 2, durationMin = 480, reminderMin = 15, smartStart = true))

    @Test fun timerLabelsDistinguishNamedAndUnnamedAlarmsAndTests() {
        for (title in listOf("", "   ", "Work")) {
            val label = title.ifBlank { "Alarm" }
            val base = Alarm(title = title, options = WakeOptions(backupAfterMin = 1))
            assertEquals(label, base.label)
            assertEquals("Snooze · $label", base.followUp(evening, true)?.label)
            assertEquals("Backup · $label", base.backup(evening)?.label)
            assertEquals("Test alarm", base.copy(kind = AlarmKind.TEST, fixed = evening).label)
        }
    }

    @Test fun newAlarmUsesDefaultsWithFreshIdentity() {
        val prefs = Preferences(alarmDefaults = alarm, bedtime = 1350, goalMin = 450).checked()
        val added = prefs.newAlarm()
        assertEquals(360, added.minute)
        assertEquals(alarm.options, added.options)
        assertNotEquals(added.id, prefs.newAlarm().id)
        assertEquals(0, added.days)
        assertEquals("Alarm", added.label)
        assertEquals(alarm, json.decodeFromString<Preferences>(json.encodeToString(prefs)).alarmDefaults)
    }

    @Test fun aDaytimeSleepGoalCanEndBeforeMidnightAtMidnightOrAfterIt() {
        val cases = listOf(435 to 915, 959 to 1439, 960 to 0, 961 to 1, 1439 to 479)
        for ((bedtime, expected) in cases) {
            val prefs = Preferences(bedtime = bedtime, goalMin = 480, delayMin = 20, alarmDefaults = alarm)
            assertEquals(expected, prefs.newAlarm().checked().minute)
        }
    }

    @Test fun individualReminderCrossesMidnightAndSkipsConsumedOccurrences() {
        val reminder = requireNotNull(alarm.nextReminder(evening, false, zone))
        assertEquals(monday.at(22 * 60 + 45, zone), reminder.at)
        val smart = requireNotNull(alarm.nextReminder(evening, true, zone))
        assertEquals(monday.plusDays(1).at(6 * 60, zone), smart.at)
        assertEquals(reminder.at + DAY, alarm.nextReminder(reminder.at, false, zone)?.at)
        val used = alarm.consumed(monday.plusDays(1).at(420, zone), zone)!!
        assertNull(used.skipDay)
        assertEquals(reminder.at + DAY, used.nextReminder(evening, false, zone)?.at)
        assertNull(Alarm().nextReminder(evening, false, zone))
        assertNull(Alarm().nextReminder(evening, true, zone))
        assertNull(alarm.copy(smartMin = 0).nextReminder(evening, true, zone))
        assertNull(alarm.copy(enabled = false).nextReminder(evening, false, zone))
        assertNull(alarm.followUp(evening, true)!!.nextReminder(evening, true, zone))
    }

    @Test fun escalationPlaysImmediatelyThenRepeatsAtMostTwice() {
        assertEquals(3 * MINUTE, alarm.ringDuration)
        val first = requireNotNull(alarm.backup(evening)).checked()
        assertEquals(evening, first.fixed)
        assertEquals(2 * MINUTE, first.ringDuration)
        assertEquals("Backup · Weekdays", first.label)
        assertEquals(Tone.PULSE, first.tone)
        assertEquals(100, first.volume)
        assertFalse(first.canSnooze)
        assertTrue(first.vibrate)
        val second = requireNotNull(first.backup(evening + first.ringDuration)).checked()
        assertEquals(evening + 12 * MINUTE, second.fixed)
        assertEquals(alarm.id, second.parent)
        assertNull(second.backup(evening))
        val test = alarm.copy(kind = AlarmKind.TEST, fixed = evening)
        assertNull(test.backup(evening))
        assertEquals(MINUTE, test.ringDuration)
        assertFalse(test.canSnooze)
        assertNull(Alarm().backup(evening))
        assertEquals(30 * MINUTE, Alarm().ringDuration)
        assertTrue(Alarm().canSnooze)
    }

    @Test fun fixedNapAndFollowUpHaveNoFutureOccurrenceAfterFiring() {
        val nap = Alarm(kind = AlarmKind.NAP, fixed = evening)
        assertNull(nap.next(evening, zone))
        assertNull(nap.consumed(evening))
        assertEquals(evening, nap.next(evening - 1, zone))
        assertEquals("Nap", nap.label)
        val snooze = nap.copy(checkMin = 1).followUp(evening, true)!!
        assertEquals("Snooze · Alarm", snooze.label)
        assertEquals(5, snooze.snoozeLength)
        assertEquals(nap.id, snooze.parent)
        assertEquals("Wake-up check", snooze.followUp(evening, false)?.label)
    }

    @Test fun sortSkipsExpiredDisabledAndOutOfRangeDates() {
        val tomorrow = monday.plusDays(1)
        val morning = alarm.copy(days = 0, date = tomorrow.toEpochDay())
        val weekly = alarm.copy(days = 4)
        val late = alarm.copy(days = 0, date = monday.toEpochDay())
        val disabled = alarm.copy(enabled = false)
        val next = listOf(weekly, late, disabled, morning).upcoming(evening, zone)
        assertEquals(listOf(morning, weekly), next.map { it.alarm })
        assertEquals(morning, morning.prepared(evening, zone))
        assertEquals(morning, late.prepared(evening, zone))
        assertNull(weekly.copy(date = monday.toEpochDay()).prepared(evening, zone).date)
        assertFalse(disabled.prepared(evening, zone).enabled)
        val vacation = morning.copy(enabled = false, date = monday.plusMonths(3).toEpochDay())
        assertEquals(vacation, vacation.prepared(evening, zone))
        val enabled = vacation.prepared(evening, zone).copy(enabled = true)
        assertEquals(monday.plusMonths(3).at(420, zone), enabled.prepared(evening, zone).next(evening, zone))
    }

    @Test fun invalidAlarmOptionsFailBeforeScheduling() {
        val o = alarm.options
        val invalid = listOf(
            o.copy(difficulty = 4), o.copy(backupCount = 4), o.copy(backupLengthMin = 0), o.copy(backupAfterMin = -1),
            o.copy(durationMin = 4), o.copy(reminderMin = -1), o.copy(vibrationDelaySec = 1441),
        )
        invalid.forEach { assertThrows(IllegalArgumentException::class.java) { alarm.copy(options = it).checked() } }
        listOf(
            alarm.copy(minute = 1440), alarm.copy(days = 128), alarm.copy(date = -1), alarm.copy(skipDay = -1),
            alarm.copy(consumedDay = -1), alarm.copy(title = "a".repeat(81)), alarm.copy(smartMin = 121),
            alarm.copy(volume = 0), alarm.copy(fadeSec = 1441), alarm.copy(tone = Tone.SILENT, vibrate = false),
            alarm.copy(challenge = Challenge.QR), alarm.copy(challenge = Challenge.NFC), alarm.copy(id = ""),
            alarm.copy(audioUri = "file:///bad"), alarm.copy(snoozeMin = 0), alarm.copy(snoozes = 21),
            alarm.copy(checkMin = -1), alarm.copy(fixed = evening), alarm.copy(parent = "not an id"),
            alarm.copy(count = 21), alarm.copy(backupTurn = 4), alarm.copy(kind = AlarmKind.NAP, fixed = 0),
        ).forEach { assertThrows(IllegalArgumentException::class.java) { it.checked() } }
    }

    @Test fun elapsedMotionTimesAreUsableForLessThanTwoSecondsAndNeverBeforeBoot() {
        assertFalse((-1L).isRecentMotion(0))
        assertFalse(1L.isRecentMotion(0))
        assertTrue(0L.isRecentMotion(0))
        assertTrue(0L.isRecentMotion(1999))
        assertFalse(0L.isRecentMotion(2000))
    }

    @Test fun flipsInEitherDirectionRequireAStableFaceEvenAtTheThreshold() {
        for (side in listOf(-1f, 1f)) {
            val detector = FlipDetector()
            assertFalse(detector.update(0, side * 7.5f))
            assertFalse(detector.update(450, side * 12f))
            assertFalse(detector.update(500, side * -12.1f))
            assertFalse(detector.update(950, side * -12.1f))
            assertFalse(detector.update(1000, side * -12f))
            assertFalse(detector.update(1449, side * -7.5f))
            assertTrue(detector.update(1450, side * -7.5f))
        }
    }

    @Test fun missingMotionCannotCompleteEitherFaceOfAFlip() {
        for (z in listOf(9.81f, -9.81f)) {
            val detector = FlipDetector()
            assertFalse(detector.update(0, z))
            assertFalse(detector.update(1001, z))
            assertFalse(detector.update(1050, -z))
            assertFalse(detector.update(1500, -z))
            assertFalse(detector.update(1550, z))
            assertFalse(detector.update(2551, z))
            assertFalse(detector.update(3001, z))
            assertFalse(detector.update(4001, -z))
            assertTrue(detector.update(4451, -z))
            assertFalse(detector.update(6451, z))
            assertFalse(detector.update(6901, z))
        }
    }

    @Test fun lateEventsCannotTurnAnEarlierOrientationIntoANewGesture() {
        val detector = FlipDetector()
        assertFalse(detector.update(1500, 9f))
        assertFalse(detector.update(1950, 9f))
        // A contradictory callback at the same timestamp cannot start the opposite face early.
        assertFalse(detector.update(1950, -9f))
        assertFalse(detector.update(800, -9f))
        assertFalse(detector.update(1250, -9f))
        assertFalse(detector.update(2000, -9f))
        assertFalse(detector.update(2449, -9f))
        assertTrue(detector.update(2450, -9f))
    }

    @Test fun flipToSnoozeRequiresStableOppositeFaces() {
        val detector = FlipDetector()
        assertFalse(detector.update(0, 0f))
        assertFalse(detector.update(50, 9f))
        assertFalse(detector.update(500, 9.8f))
        assertFalse(detector.update(900, -8f))
        assertFalse(detector.update(940, 0f))
        assertFalse(detector.update(950, 15f))
        assertFalse(detector.update(990, -9f))
        assertFalse(detector.update(1439, -10f))
        assertTrue(detector.update(1440, -10f))
        assertFalse(detector.update(2000, -10f))
    }
}
