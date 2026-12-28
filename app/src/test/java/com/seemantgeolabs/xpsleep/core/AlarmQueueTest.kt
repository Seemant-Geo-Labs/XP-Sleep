package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class AlarmQueueTest {
    private val at = 1_777_000_000_000L
    private val elapsed = 8 * HOUR
    private val clock = Timebase(3, at - elapsed)
    private val alarm = Alarm()
    private val primary = Ring(Due(alarm, at), at, clock = clock)
    private val short = Alarm(options = WakeOptions(backupAfterMin = 1, backupCount = 2))
    private val other = Ring(Due(short, at), at, clock = clock)
    private val test = Ring(Due(Alarm(kind = AlarmKind.TEST, fixed = at), at), at, clock = clock)
    private val waiting = listOf(primary, other)

    @Test fun genuineDeliveriesAlwaysTakePriorityOverAlarmTests() {
        assertEquals(listOf(test), emptyList<Ring>().enqueue(listOf(test)))
        assertEquals(waiting, listOf(test).enqueue(waiting))
        assertEquals(waiting, waiting.enqueue(listOf(test)))
        assertEquals(waiting, listOf(primary).enqueue(listOf(test, other)))
        assertEquals(waiting, emptyList<Ring>().enqueue(waiting))
        assertEquals(emptyList<Ring>(), emptyList<Ring>().enqueue(emptyList()))
    }

    @Test fun queuedAlarmsDoNotExpireWhileWaitingForTheFirstOne() {
        assertEquals(RingRecovery(emptyList()), emptyList<Ring>().resumeRings(elapsed, clock))
        for (age in listOf(0, MINUTE, 29 * MINUTE, 30 * MINUTE - 1)) {
            assertSame(waiting, waiting.resumeRings(elapsed + age, clock).ringing)
            assertSame(waiting, waiting.resumeRings(elapsed + age, clock.copy(origin = clock.origin - 3 * HOUR)).ringing)
        }
        for (age in listOf(30 * MINUTE, 30 * MINUTE + 1, 40 * MINUTE)) {
            assertEquals(listOf(other.copy(started = at + age)), waiting.resumeRings(elapsed + age, clock).ringing)
        }
        assertEquals(RingRecovery(emptyList()), waiting.resumeRings(elapsed + 40 * MINUTE + 1, clock))
        assertEquals(RingRecovery(emptyList()), waiting.resumeRings(elapsed - 1, clock))
        val later = other.copy(started = at + HOUR - 1)
        assertEquals(listOf(later.copy(started = at + HOUR)), (waiting + later).resumeRings(elapsed + HOUR, clock).ringing)
        val reboot = Timebase(4, at + 30 * MINUTE)
        assertEquals(listOf(other.copy(started = reboot.origin, clock = reboot)), waiting.resumeRings(0, reboot).ringing)
    }

    @Test fun recoveringDuringEscalationStartsTheBackupOnceAfterOtherAlarms() {
        val recover = listOf(other, primary).resumeRings(elapsed + MINUTE, clock).ringing
        assertEquals(2, recover.size)
        assertEquals(primary.copy(started = at + MINUTE), recover.first())
        val backup = recover.last()
        assertEquals(AlarmKind.BACKUP, backup.due.alarm.kind)
        assertEquals(short.id, backup.due.alarm.parent)
        assertEquals(at + MINUTE, backup.started)
        assertEquals(1, backup.due.alarm.backupTurn)
        assertEquals(at + MINUTE, backup.due.at)
        assertSame(recover, recover.resumeRings(elapsed + MINUTE, clock).ringing)
        val next = listOf(backup).resumeRings(elapsed + 3 * MINUTE, clock)
        assertTrue(next.ringing.isEmpty())
        assertEquals(at + 13 * MINUTE, next.timer?.fixed)
        assertEquals(2, next.timer?.backupTurn)
        assertEquals(RingRecovery(emptyList()), listOf(other).resumeRings(elapsed + 11 * MINUTE + 1, clock))
    }

    @Test fun aStaleQueueKeepsArrivalsFromTheCurrentInstantUntilTheirOwnExpiry() {
        val now = at + HOUR
        val arrivals = listOf(-1L, 0L, MINUTE - 1, MINUTE).map { age ->
            val arrival = now - age
            Ring(Due(short.copy(id = newId()), arrival), arrival, clock = clock)
        }
        val recovery = (listOf(primary) + arrivals).resumeRings(elapsed + HOUR, clock)
        assertEquals(listOf(arrivals[1], arrivals[2]), recovery.ringing)
        assertNull(recovery.timer)
    }

    @Test fun recoveryPreservesAttemptSpacingAcrossClockChangesAndRestarts() {
        val longGap = short.copy(snoozeMin = 27, options = short.options.copy(backupCount = 3))
        val first = requireNotNull(longGap.backup(at))
        val ring = Ring(Due(first, at), at, clock = clock)
        val queue = listOf(ring)
        val deadline = at + 29 * MINUTE
        for (delay in listOf(2 * MINUTE, 4 * MINUTE, 29 * MINUTE - 1)) {
            for (shift in listOf(-HOUR, 0L, 3 * HOUR)) {
                val result = queue.resumeRings(elapsed + delay, clock.copy(origin = clock.origin + shift))
                assertEquals(deadline + shift, result.timer?.fixed)
                assertEquals(2, result.timer?.backupTurn)
                assertEquals(longGap.id, result.timer?.parent)
                assertTrue(result.ringing.isEmpty())
            }
        }
        val afterBoot = queue.resumeRings(60_000, Timebase(4, at + 9 * MINUTE))
        assertEquals(deadline, afterBoot.timer?.fixed)
        for (delay in listOf(29 * MINUTE, 30 * MINUTE, 39 * MINUTE)) {
            val result = queue.resumeRings(elapsed + delay, clock)
            assertNull(result.timer)
            val next = result.ringing.single()
            assertEquals(at + delay, next.started)
            assertEquals(deadline, next.due.at)
            assertEquals(deadline, next.due.alarm.fixed)
            assertEquals(2, next.due.alarm.backupTurn)
            val third = result.ringing.resumeRings(elapsed + delay + first.ringDuration, clock)
            assertEquals(at + delay + 29 * MINUTE, third.timer?.fixed)
            assertEquals(3, third.timer?.backupTurn)
            assertFalse(requireNotNull(third.timer).hasBackup)
        }
        assertEquals(RingRecovery(emptyList()), queue.resumeRings(elapsed + 39 * MINUTE + 1, clock))
    }

    @Test fun aRecoveredAttemptQueuesAfterTheWaitingAlarmWhenPermissionIsLost() {
        val first = requireNotNull(short.backup(at))
        val queue = listOf(Ring(Due(first, at), at, clock = clock), primary)
        val result = queue.resumeRings(elapsed + 2 * MINUTE, clock, exact = false)
        assertNull(result.timer)
        assertEquals(2, result.ringing.size)
        assertEquals(primary.copy(started = at + 2 * MINUTE), result.ringing.first())
        val second = result.ringing.last()
        assertEquals(2, second.due.alarm.backupTurn)
        assertEquals(second.started, second.due.at)
        assertEquals(second.due.at, second.due.alarm.fixed)
        assertFalse(second.due.alarm.hasBackup)
        assertEquals(RingRecovery(emptyList()), listOf(second).resumeRings(elapsed + 4 * MINUTE, clock))
    }
}
