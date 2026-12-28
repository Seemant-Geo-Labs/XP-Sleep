package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class DismissalTest {
    private val day = LocalDate.of(2026, 12, 26)
    private val zone = ZoneId.of("Europe/London")
    private val due = day.at(420, zone)
    private val one = Alarm(date = day.toEpochDay(), checkMin = 5, options = WakeOptions(backupAfterMin = 1))

    @Test fun oldAlarmsFollowTheOwnerAndRemainInTheList() {
        val legacy = json.decodeFromString<WakeOptions>("{}")
        assertNull(legacy.stopOnDismiss)
        assertFalse(legacy.removeOnce)
        assertEquals(one.copy(enabled = false), one.consumed(due, zone))
    }

    @Test fun removalNeverDeletesARepeatingAlarmOrItsNextScheduledDay() {
        val remove = one.copy(options = one.options.copy(removeOnce = true))
        assertNull(remove.consumed(due, zone))
        val repeat = remove.copy(days = 127, date = null)
        val pending = requireNotNull(repeat.consumed(due, zone))
        assertEquals(repeat.copy(consumedDay = day.toEpochDay()), pending)
        assertEquals(due + DAY, pending.next(due - 1, zone))
    }

    @Test fun oneTimeFollowUpsRetainTheOverrideEvenWhenTheirParentIsGone() {
        for (choice in listOf(null, true, false)) {
            val options = one.options.copy(stopOnDismiss = choice, removeOnce = true)
            val alarm = one.copy(options = options)
            assertEquals(options, Preferences(alarmDefaults = alarm).newAlarm().options)
            assertEquals(alarm, json.decodeFromString<Alarm>(json.encodeToString(alarm)))
            val snooze = requireNotNull(alarm.followUp(due, true))
            val check = requireNotNull(snooze.followUp(due + 5 * MINUTE, false))
            val backup = requireNotNull(snooze.backup(due + 6 * MINUTE))
            for (next in listOf(snooze, check, backup)) {
                assertEquals(alarm.id, next.parent)
                assertEquals(choice, next.options.stopOnDismiss)
                assertNull(next.consumed(requireNotNull(next.fixed), zone))
            }
        }
    }
}
