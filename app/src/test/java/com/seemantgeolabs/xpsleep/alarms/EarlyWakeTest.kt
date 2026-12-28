package com.seemantgeolabs.xpsleep.alarms

import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class EarlyWakeTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val deadline = LocalDate.of(2026, 10, 25).at(150, zone)
    private val alarm = Alarm(minute = 150, days = 127, smartMin = 20)
    private val due = Due(alarm, deadline)
    private val book = ClockState(alarms = listOf(alarm), planned = due)
    private val base = Timebase(3, deadline - DAY)
    private val start = deadline - 20 * MINUTE
    private val early = EarlyWake()
    private val requests = mutableListOf<String>()

    private fun propose(at: Long = start, state: ClockState = book, accepted: Boolean = true) =
        early.request(state, at, base) { requests += it; accepted }

    private fun take(id: String = requests.last(), at: Long = start, state: ClockState = book) =
        early.take(id, state, at, base, zone)

    @Test fun onlyAnOpenWindowWithNoRealRingingAlarmCanRequestPlayback() {
        assertFalse(propose(start - 1))
        assertFalse(propose(deadline))
        assertFalse(propose(deadline + 1))
        assertFalse(propose(state = ClockState()))
        assertFalse(propose(state = book.copy(planned = Due(alarm.copy(smartMin = 0), deadline))))
        val ring = Ring(due, start)
        assertFalse(propose(state = book.copy(ringing = listOf(ring))))
        assertTrue(requests.isEmpty())
        val test = Alarm(kind = AlarmKind.TEST, fixed = start)
        assertTrue(propose(deadline - 1, book.copy(ringing = listOf(Ring(Due(test, start), start)))))
        assertEquals(due, take(at = deadline - 1)?.due)
        assertEquals(1, requests.size)
    }

    @Test fun aRejectedLaunchLeavesNoPermissionForALateCallbackToRing() {
        assertFalse(propose(accepted = false))
        assertNull(take())
        assertTrue(propose())
        assertFalse(propose(start + 5000))
        assertEquals(2, requests.size)
        assertNotEquals(requests.first(), requests.last())
        assertNull(take(requests.first()))
        val ring = requireNotNull(take(at = start + 5000))
        assertEquals(Ring(due, start + 5000, true, base, requests.last()), ring)
        assertNull(take())
    }

    @Test fun aNewSignalCanReplaceAnExpiredRequestWithoutGivingTheOldIntentControl() {
        assertTrue(propose())
        assertTrue(propose(start + 5001))
        assertEquals(2, requests.size)
        assertNull(take(requests.first(), start + 5001))
        assertEquals(requests.last(), take(at = start + 5001)?.occurrence)
        assertTrue(propose())
        assertNull(take(at = start + 5001))
        assertNull(take())
    }

    @Test fun aPausedTrackerCannotReuseItsPreviousActivityAfterResuming() {
        assertTrue(propose())
        val previous = requests.single()
        early.cancel()
        assertTrue(propose(start + 1))
        assertNull(take(previous, start + 2))
        assertEquals(requests.last(), take(at = start + 2)?.occurrence)
        early.cancel()
        assertNull(take(at = start + 3))
    }

    @Test fun aChangeToTheDeadlineOrAlarmInvalidatesEvenARevertedEdit() {
        val changed = listOf(null, due.copy(at = deadline + HOUR), due.copy(alarm = alarm.copy(title = "New")))
        for (next in changed) {
            assertTrue(propose())
            early.scheduleChanged(next)
            early.scheduleChanged(due)
            assertNull(take())
            assertTrue(propose())
            assertNull(take(state = book.copy(planned = next)))
            assertNull(take())
        }
        assertTrue(propose())
        early.scheduleChanged(due.copy())
        assertEquals(due, take()?.due)
    }

    @Test fun anEarlyStartCannotCrossAnAlarmDeliveryOrClockChange() {
        assertTrue(propose())
        assertNull(take(state = book.copy(ringing = listOf(Ring(due, start)))))
        assertTrue(propose(deadline - 1))
        assertNull(take(at = deadline))
        assertTrue(propose())
        assertNull(take(at = start - 1))
        assertTrue(propose())
        assertNull(early.take(requests.last(), book, start, base.copy(origin = base.origin + 5000), zone))
        assertTrue(propose())
        assertNull(early.take(requests.last(), book, start + 1002, base.copy(origin = base.origin - 3999), zone))
        assertTrue(propose())
        val corrected = base.copy(origin = base.origin + 3999)
        val ring = early.take(requests.last(), book, start + 8999, corrected, zone)
        assertEquals(start + 8999, ring?.started)
        assertEquals(corrected, ring?.clock)
        assertTrue(propose())
        assertNull(early.take(requests.last(), book, start, base, ZoneId.of("UTC")))
        assertTrue(propose(deadline + HOUR - 1, book.copy(planned = Due(alarm, deadline + HOUR))))
        assertEquals(deadline + HOUR,
            take(at = deadline + HOUR - 1, state = book.copy(planned = Due(alarm, deadline + HOUR)))?.due?.at)
    }
}
