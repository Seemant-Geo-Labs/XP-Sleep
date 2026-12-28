package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class WakeCheckTest {
    private val at = 1_800_000_000_000L
    private val rule = WakeCheck(afterMin = 10, attempts = 3)
    private val alarm = Alarm(checkMin = 5, options = WakeOptions(check = rule))
    private val first = requireNotNull(alarm.followUp(at, false))

    @Test fun legacyAlarmsPromptImmediatelyAndStopAfterOneCheck() {
        val daily = json.decodeFromString<Alarm>("""{"id":"old","checkMin":5}""")
        assertEquals(WakeCheck(), daily.options.check)
        val check = requireNotNull(daily.followUp(at, false))
        assertEquals(at + 5 * MINUTE, check.fixed)
        assertTrue(check.canConfirm(at))
        assertNull(check.checkOpensAt)
        assertNull(check.followUp(at + 6 * MINUTE, false))
        val legacy = json.decodeFromString<Alarm>("""{"id":"old","kind":"CHECK","fixed":${at + 1}}""")
        assertTrue(legacy.checked().canConfirm(at))
        assertNull(legacy.checkOpensAt)
        assertNull(legacy.followUp(at + 1, false))
        val noWindow = first.copy(checkMin = 0)
        assertNull(noWindow.checkOpensAt)
        assertTrue(noWindow.canConfirm(at))
        val incomplete = first.copy(fixed = null)
        assertFalse(incomplete.canConfirm(at))
        assertNull(PendingChecks(listOf(incomplete), at).first)
        assertNull(Alarm().followUp(at, false))
        assertNull(alarm.copy(kind = AlarmKind.TEST, fixed = at).followUp(at, false))
    }

    @Test fun askingAndRingingHaveDistinctDeadlinesAndMoveTogether() {
        for (delta in listOf(0L, -7 * HOUR, DAY, 99_999L)) {
            val shifted = first.shiftTimer(delta).checked()
            val opening = at + 10 * MINUTE + delta
            val deadline = opening + 5 * MINUTE
            assertEquals(opening, shifted.checkOpensAt)
            assertEquals(deadline, shifted.fixed)
            assertFalse(shifted.canConfirm(opening - 1))
            assertTrue(shifted.canConfirm(opening))
            assertTrue(shifted.canConfirm(deadline - 1))
            assertFalse(shifted.canConfirm(deadline))
            assertFalse(shifted.canConfirm(deadline + 1))
            assertFalse(shifted.copy(enabled = false).canConfirm(opening))
            assertFalse(shifted.copy(kind = AlarmKind.NAP).canConfirm(opening))
        }
    }

    @Test fun dismissalAfterEachMissUsesThatDismissalTimeAndStopsAtTheLimit() {
        val snooze = requireNotNull(alarm.followUp(at - 5 * MINUTE, true))
        assertEquals(0, snooze.checkNumber)
        var current = snooze
        for (step in 1..3) {
            val dismissed = at + (step - 1) * HOUR
            current = requireNotNull(current.followUp(dismissed, false)).checked()
            assertEquals(alarm.id, current.parent)
            assertEquals(AlarmKind.CHECK, current.kind)
            assertEquals(step, current.checkNumber)
            assertEquals(dismissed + 15 * MINUTE, current.fixed)
            assertEquals(dismissed + 10 * MINUTE, current.checkOpensAt)
            assertFalse(current.canSnooze)
            assertNull(current.followUp(dismissed, true))
            assertEquals(current, json.decodeFromString<Alarm>(json.encodeToString(current)))
        }
        assertNull(current.followUp(at + 4 * HOUR, false))
        val backup = requireNotNull(current.copy(options = current.options.copy(backupAfterMin = 1)).backup(at + 4 * HOUR))
        assertEquals(3, backup.checked().checkNumber)
        assertNull(backup.checkOpensAt)
        assertNull(backup.followUp(at + 5 * HOUR, false))
    }

    @Test fun onlyOpenChecksCompeteForTheNotification() {
        val soon = requireNotNull(alarm.copy(checkMin = 1).followUp(at + MINUTE, false))
        val disabled = first.copy(id = "off", fixed = at + 7 * MINUTE, enabled = false)
        val nap = first.copy(id = "nap", fixed = at + 6 * MINUTE, kind = AlarmKind.NAP, checkNumber = 0)
        val all = listOf(alarm, disabled, nap, first, soon)
        val upcoming = PendingChecks(all, at)
        assertEquals(0, upcoming.count)
        assertNull(upcoming.first)
        assertEquals(at + 10 * MINUTE, upcoming.nextPrompt)
        val visible = PendingChecks(all, at + 10 * MINUTE)
        assertEquals(first, visible.first)
        assertEquals(1, visible.count)
        assertEquals(at + 11 * MINUTE, visible.nextPrompt)
        val both = PendingChecks(all, at + 11 * MINUTE)
        assertEquals(2, both.count)
        assertEquals(soon, both.first)
        assertNull(both.nextPrompt)
        val sameTime = soon.copy(id = "same")
        assertEquals(soon, PendingChecks(all + sameTime, at + 11 * MINUTE).first)
        assertEquals(sameTime, PendingChecks(listOf(sameTime) + all, at + 11 * MINUTE).first)
        assertEquals(first, PendingChecks(all, at + 12 * MINUTE).first)
        assertNull(PendingChecks(all, at + 15 * MINUTE).first)
    }

    @Test fun importedLimitsRejectUnboundedRetriesAndStoredProgressOnOrdinaryAlarms() {
        for (bad in listOf(rule.copy(attempts = 0), rule.copy(attempts = 4), rule.copy(afterMin = -1), rule.copy(afterMin = 61))) {
            assertThrows(IllegalArgumentException::class.java) { alarm.copy(options = alarm.options.copy(check = bad)).checked() }
        }
        for (invalid in listOf(alarm.copy(checkNumber = 1), first.copy(checkNumber = -1), first.copy(checkNumber = 4))) {
            assertThrows(IllegalArgumentException::class.java) { invalid.checked() }
        }
        val longest = alarm.copy(checkMin = 60, options = WakeOptions(check = WakeCheck(60, 1))).checked()
        assertEquals(at + 2 * HOUR, longest.followUp(at, false)?.fixed)
    }
}
