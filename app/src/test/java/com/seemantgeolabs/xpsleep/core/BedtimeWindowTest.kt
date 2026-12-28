package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class BedtimeWindowTest {
    private val at = 411_172L
    private val wait = BedtimeWindow(at, 5)
    private val pending = Preferences(autoTrack = true, screenOffMin = 15)

    @Test fun anInteractivePhoneNeverStartsAndTheWindowClosesAfterTwoHours() {
        assertEquals(at + 2 * HOUR, wait.closesAt)
        assertEquals(wait.closesAt, wait.nextCheck)
        assertEquals(BedtimeDecision.SKIP, wait.decide(at - 1))
        assertEquals(BedtimeDecision.WAIT, wait.decide(at))
        assertEquals(BedtimeDecision.WAIT, wait.decide(wait.closesAt - 1))
        assertEquals(BedtimeDecision.SKIP, wait.decide(wait.closesAt))
        assertEquals(BedtimeDecision.SKIP, wait.decide(wait.closesAt + 1))
    }

    @Test fun timeBeforeBedtimeIsNeverCountedAndTheDeadlineUsesElapsedTime() {
        val off = wait.screen(at - HOUR, false)
        assertEquals(at, off.offSince)
        assertEquals(at + 5 * MINUTE, off.nextCheck)
        assertSame(off, off.screen(at + MINUTE, false))
        assertEquals(BedtimeDecision.WAIT, off.decide(off.nextCheck - 1))
        assertEquals(BedtimeDecision.START, off.decide(off.nextCheck))
        assertEquals(BedtimeDecision.START, off.decide(off.nextCheck + 1))
        assertEquals(BedtimeDecision.SKIP, off.decide(wait.closesAt))
    }

    @Test fun aScreenCheckRestartsTheEntireCountdownAndLateAlarmsCannotStartANight() {
        val off = wait.screen(at + MINUTE, false)
        val on = off.screen(off.nextCheck - 1, true)
        assertEquals(wait, on)
        val again = on.screen(off.nextCheck, false)
        assertEquals(at + 11 * MINUTE, again.nextCheck)
        assertEquals(BedtimeDecision.WAIT, again.decide(off.nextCheck))
        assertEquals(BedtimeDecision.START, again.decide(again.nextCheck))
        val late = wait.screen(wait.closesAt - 5 * MINUTE, false)
        assertEquals(wait.closesAt, late.nextCheck)
        assertEquals(BedtimeDecision.WAIT, late.decide(late.nextCheck - 1))
        assertEquals(BedtimeDecision.SKIP, late.decide(late.nextCheck))
    }

    @Test fun editsToTheStartRuleCancelTheWaitAndSavedPreferencesNeedAutomationConsent() {
        val plan = pending.bedtimeStart()
        assertTrue(pending.stillWaitingFor(plan))
        assertTrue(pending.copy(noise = true, goalMin = 500).stillWaitingFor(plan))
        for (other in listOf(pending.copy(autoTrack = false), pending.copy(screenOffMin = 0),
            pending.copy(bedtime = 1300), pending.copy(schedule = BedSchedule(31)), pending.copy(chargeOnly = false),
            pending.copy(timerOnly = true))) assertFalse(other.stillWaitingFor(plan))
        val restored = json.decodeFromString<Preferences>(json.encodeToString(pending)).checked()
        assertEquals(pending, restored)
        val options = RestoreOptions(preferences = true)
        assertFalse(options.restoredPreferences(restored).stillWaitingFor(plan))
        assertEquals(pending, options.copy(automation = true).restoredPreferences(restored))
        assertEquals(0, json.decodeFromString<Preferences>("{}").screenOffMin)
    }

    @Test fun confirmationAndPermissionResultsAreBoundToTheReviewedStartConditions() {
        val reviewed = pending.copy(autoTrack = false)
        val plan = reviewed.bedtimeStart()
        assertEquals(plan, json.decodeFromString<BedtimeStart>(json.encodeToString(plan)))
        assertEquals(pending, reviewed.enableAutoStart(plan))
        assertEquals(pending.copy(goalMin = 435), reviewed.copy(goalMin = 435).enableAutoStart(plan))
        for (changed in listOf(reviewed.copy(bedtime = 1350), reviewed.copy(screenOffMin = 1),
            reviewed.copy(schedule = BedSchedule(96)), reviewed.copy(chargeOnly = false), reviewed.copy(timerOnly = true))) {
            assertThrows(IllegalArgumentException::class.java) { changed.enableAutoStart(plan) }
        }
    }

    @Test fun unsupportedDelaysAreRejectedAtTheBackupBoundary() {
        for (minutes in listOf(-1, 2, 61, Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { pending.copy(screenOffMin = minutes).checked() }
            assertThrows(IllegalArgumentException::class.java) { BedtimeWindow(at, minutes) }
        }
        assertThrows(IllegalArgumentException::class.java) { BedtimeWindow(at, 0) }
        assertThrows(IllegalArgumentException::class.java) { BedtimeWindow(at, 60, at - 1) }
        for (minutes in listOf(0, 1, 5, 10, 15, 20, 30, 45, 60)) {
            pending.copy(screenOffMin = minutes).checked()
            if (minutes > 0) assertEquals(at + minutes * MINUTE, BedtimeWindow(at, minutes, at).nextCheck)
        }
    }
}
