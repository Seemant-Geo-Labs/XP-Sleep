package com.seemantgeolabs.xpsleep.alarms

import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class AlarmSettingsSyncTest {
    private val zone = ZoneId.of("America/Nuuk")
    private val saturday = LocalDate.of(2026, 3, 28)
    private val sunday = saturday.plusDays(1)
    private val at = saturday.at(1320, zone)
    private val overnight = Alarm(minute = 1439, days = 127)
    private val deadline = saturday.at(1439, zone)
    private val delivery = Due(overnight, deadline)
    private val current = ClockState(listOf(overnight), delivery, deadlines = mapOf(overnight.id to deadline))

    @Test fun anAlarmRestoredBeforeUnlockHasTheSamePrivacyAndTimeFormatAsTheJournal() {
        for (format in listOf(null, false, true)) for (hidden in listOf(false, true)) {
            val prefs = Preferences(
                privacyScreen = hidden, use24h = format, favoriteTags = listOf("PrivateTag"),
                remindMin = 25, goalMin = 450, delayMin = 15, bedtime = 1439,
            ).checked()
            val text = json.encodeToString(current.withBedtime(prefs))
            assertFalse(text.contains("PrivateTag"))
            val restored = json.decodeFromString<ClockState>(text)
            assertEquals(format, restored.use24h)
            assertEquals(hidden, restored.privacyScreen)
            assertEquals(BedtimeInputs(450, 15, false), restored.bedtimeInputs)
            assertEquals(25, restored.remindMin)
            assertEquals(1439, restored.bedtime)
            assertTrue(restored.acceptsBedtime(deadline - 25 * MINUTE, deadline - 25 * MINUTE, false, zone))
            assertEquals(delivery, restored.armed)
            assertEquals(deadline, restored.deadline(overnight))
            assertEquals(current, restored.withBedtime(Preferences()))
        }
    }

    @Test fun switchingOffPromptsPreservesTheScheduleAndStopsBothEarlyAndOnTimeReminders() {
        val original = Preferences(bedtime = 1439, remindMin = 10)
        val prompt = current.withBedtime(original)
        val onTime = prompt.withBedtime(original.copy(remindMin = 0))
        val stopped = onTime.withBedtime(original.copy(remindMin = -1))
        val early = deadline - 10 * MINUTE
        assertTrue(prompt.bedtimePrompt)
        assertTrue(onTime.bedtimePrompt)
        assertFalse(stopped.bedtimePrompt)
        assertTrue(prompt.acceptsBedtime(early, early, false, zone))
        assertFalse(onTime.acceptsBedtime(early, early, false, zone))
        assertFalse(stopped.acceptsBedtime(early, early, false, zone))
        assertFalse(stopped.acceptsBedtime(deadline, deadline, false, zone))
        assertEquals(delivery, stopped.armed)
    }

    @Test fun aTestInFrontOfARealAlarmCannotHideTheWakeUpFromTheBedtimeScheduler() {
        val prefs = Preferences(bedtime = 1439, autoTrack = true)
        val testing = Alarm(kind = AlarmKind.TEST, fixed = deadline, smartMin = 0)
        val check = Ring(Due(testing, deadline), deadline)
        val wake = Ring(delivery, deadline)
        val alone = ClockState(ringing = listOf(check)).withBedtime(prefs)
        assertFalse(alone.waking)
        assertTrue(alone.acceptsBedtime(deadline, deadline, true, zone))
        for (queue in listOf(listOf(check, wake), listOf(wake, check))) {
            val pending = alone.copy(ringing = queue)
            assertTrue(pending.waking)
            assertFalse(pending.acceptsBedtime(deadline, deadline, true, zone))
        }
    }

    @Test fun theLastShiftedMinuteRetainsItsOriginalDateOnlyWhileStillPending() {
        assertEquals(sunday.at(59, zone), deadline)
        assertEquals(saturday, firstScheduleDate(deadline - 1, zone))
        assertEquals(sunday, firstScheduleDate(deadline, zone))
        val pending = overnight.changeDate(saturday, 1439, at, zone)
        assertEquals(deadline, pending.next(deadline - 1, zone))
        assertEquals(sunday.at(1439, zone), pending.next(deadline, zone))
        assertThrows(IllegalArgumentException::class.java) { pending.changeDate(saturday, null, deadline, zone) }
        val removed = pending.changeDate(saturday, null, deadline - 1, zone)
        assertEquals(mapOf<Long, Int?>(saturday.toEpochDay() to null), removed.repeat.exceptions)
        assertTrue(removed.prepared(deadline, zone).repeat.exceptions.isEmpty())
    }

    @Test fun twoOneTimeAlarmsAtTheSameInstantEachKeepTheDateTheirOwnerSelected() {
        val shifted = Alarm(minute = 1439).prepared(at, zone)
        val regular = Alarm(minute = 59, date = sunday.toEpochDay())
        val pair = listOf(shifted, regular)
        assertEquals(saturday, shifted.scheduledDay(deadline, zone))
        assertEquals(sunday, regular.scheduledDay(deadline, zone))
        assertEquals(listOf(Due(shifted, deadline), Due(regular, deadline)), pair.upcoming(at, zone))
        val slots = pair.weekAhead(at, zone).getValue(sunday)
        assertEquals(listOf(saturday, null), slots.map { it.shiftedFrom })
        assertEquals(2, slots.ringCount())
        val arrivals = pair.arrivals(Due(shifted, deadline), deadline, false, zone)
        assertEquals(pair.upcoming(at, zone), arrivals)
        assertTrue(pair.afterDelivery(arrivals, zone).none { it.enabled })
    }

    @Test fun simultaneousPromptsUseTheFirstEligibleAlarmInTheSavedOrder() {
        val options = WakeOptions(durationMin = 60, reminderMin = 0, smartStart = true)
        val first = overnight.copy(smartMin = 15, options = options)
        val normal = first.copy(id = newId(), minute = 59)
        val disabled = first.copy(id = newId(), enabled = false)
        val prompt = deadline - HOUR
        for (tracking in listOf(false, true)) {
            for (pair in listOf(listOf(first, normal), listOf(normal, first))) {
                val state = ClockState(listOf(disabled) + pair)
                val next = state.nextAlarmReminder(at, tracking, zone)
                assertEquals(Due(pair.first(), prompt), next)
                assertEquals(pair.first(), state.alarmForReminder(pair.first().id, prompt, prompt, tracking, zone))
                assertNull(state.alarmForReminder(disabled.id, prompt, prompt, tracking, zone))
                assertTrue(requireNotNull(state.nextAlarmReminder(prompt, tracking, zone)).at > prompt)
            }
        }
    }
}
