package com.seemantgeolabs.xpsleep.alarms

import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test

class AlarmCommitTest {
    private val at = 1_800_000_000_000L
    private val old = Alarm(kind = AlarmKind.NAP, fixed = at + 8 * MINUTE)
    private val original = ClockState(listOf(old), Due(old, requireNotNull(old.fixed)))
    private val earlier = old.copy(id = newId(), fixed = at + 5 * MINUTE)
    private val target = ClockState(listOf(old, earlier), Due(earlier, requireNotNull(earlier.fixed)))
    private val ringing = original.copy(ringing = listOf(Ring(requireNotNull(target.planned), at)))

    @Test fun pendingTimesPersistSeparatelyFromTheAlarmRules() {
        val upcoming = mapOf(old.id to requireNotNull(old.fixed), earlier.id to requireNotNull(earlier.fixed))
        val state = target.copy(deadlines = upcoming)
        assertEquals(state, json.decodeFromString<ClockState>(json.encodeToString(state)))
        val legacy = json.decodeFromString<ClockState>("""{"alarms":[${json.encodeToString(old)}]}""")
        assertTrue(legacy.deadlines.isEmpty())
        assertEquals(original.planned, legacy.alarms.plan(legacy.alarms, null, at, deadlines = legacy.deadlines).next)
    }

    @Test fun successfulChangesAlwaysPersistBeforeRegistrationIncludingCancellation() {
        for (next in listOf(target, ClockState())) {
            val calls = mutableListOf<String>()
            val change = AlarmCommit({
                assertEquals(next, it)
                calls += "saved"
                true
            }) { due, time ->
                assertEquals(next.planned, due)
                assertEquals(at, time)
                calls += "registered"
            }.change(original, next.copy(problem = ScheduleProblem.RECOVERY, snoozeFailed = true), at, true)
            assertEquals(listOf("saved", "registered"), calls)
            assertEquals(ClockUpdate(next), change)
        }
    }

    @Test fun aFailedEditRestoresStorageAndReRegistersTheOriginalIntent() {
        val storage = mutableListOf<ClockState>()
        val registered = mutableListOf<Due?>()
        val driver = AlarmCommit({ storage.add(it) }) { due, _ ->
            registered += due
            if (due == target.planned) throw SecurityException("access changed")
        }
        assertEquals(ClockUpdate(original, ScheduleProblem.DELIVERY), driver.change(original, target, at, true))
        assertEquals(listOf(target, original), storage)
        assertEquals(listOf(target.planned, original.planned), registered)
    }

    @Test fun aRejectedDiskWriteNeverRegistersTheProposedEditAndReportsRollbackProblems() {
        for (throws in listOf(false, true)) {
            val driver = AlarmCommit({
                if (throws) error("disk full")
                it == original
            }) { due, _ -> assertEquals(original.planned, due) }
            val restored = if (throws) original.copy(problem = ScheduleProblem.STORAGE) else original
            assertEquals(ClockUpdate(restored, ScheduleProblem.STORAGE), driver.change(original, target, at, true))
        }
        val failure = AlarmCommit({ true }) { _, _ -> error("schedule unavailable") }
        assertEquals(ClockUpdate(original.copy(problem = ScheduleProblem.DELIVERY), ScheduleProblem.DELIVERY),
            failure.change(original, target, at, true))
    }

    @Test fun deliveryAndDismissalSurviveStorageAndSchedulingFailures() {
        for (next in listOf(ringing, ClockState())) {
            var registered = false
            val storage = AlarmCommit({ false }) { due, _ ->
                assertEquals(next.planned, due)
                registered = true
            }
            assertEquals(ClockUpdate(next.copy(problem = ScheduleProblem.STORAGE)), storage.change(target, next, at, false))
            assertTrue(registered)
            val failed = AlarmCommit({ true }) { _, _ -> throw SecurityException() }
            val change = failed.change(target, next, at, false)
            assertEquals(ClockUpdate(next.copy(problem = ScheduleProblem.DELIVERY)), change)
            assertEquals(next, json.decodeFromString<ClockState>(json.encodeToString(change.state.copy(snoozeFailed = true))))
        }
    }
}
