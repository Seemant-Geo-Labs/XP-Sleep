package com.seemantgeolabs.xpsleep

import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.RING_ID
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WakeHistoryFlowTest : TrackingFixture() {
    private fun wake() = store.checkpoint()?.events.orEmpty().filter { it.wake != null }

    private fun dismissOnce(end: Boolean, check: Int = 0): Alarm {
        val next = (now() + 10 * MINUTE).local()
        val options = WakeOptions(removeOnce = true, stopOnDismiss = end)
        val alarm = Alarm(minute = next.toLocalTime().minutes(), smartMin = 15, tone = Tone.SILENT,
            date = next.toLocalDate().toEpochDay(), options = options, checkMin = check)
        clock.schedule(alarm)
        val due = requireNotNull(clock.book.planned)
        assertEquals(alarm, due.alarm)
        assertTrue(clock.fire(alarm.id, due.at, true))
        ui.waitUntil(10_000) { AlarmService.active.value?.due == due && wake().lastOrNull()?.type == EventType.ALARM }
        assertFalse(clock.book.alarms.contains(alarm))
        AlarmService.respond(context, clock.book.ringing.single(), false)
        ui.waitUntil(10_000) { AlarmService.active.value == null }
        return alarm
    }

    @Test fun oneTimeDismissalCanContinueAnActiveNightAndLeaveAFollowUp() {
        tap("Start sleep tracking")
        waitFor("Pause")
        val id = requireNotNull(store.state.value.active).id
        val alarm = dismissOnce(false, 15)
        ui.waitUntil(10_000) { wake().lastOrNull()?.type == EventType.DISMISS }
        assertEquals(id, store.state.value.active?.id)
        assertTrue(requireNotNull(store.state.value.active).prefs.stopOnDismiss)
        val check = clock.book.alarms.single()
        assertEquals(AlarmKind.CHECK, check.kind)
        assertEquals(alarm.id, check.parent)
        assertEquals(false, check.options.stopOnDismiss)
        clock.confirm(check.id, requireNotNull(check.fixed))
        assertTrue(clock.book.alarms.isEmpty())
    }

    @Test fun oneTimeDismissalCanEndTrackingEvenWithTheGeneralSettingOff() {
        store.configure { it.copy(stopOnDismiss = false) }
        tap("Start sleep tracking")
        waitFor("Pause")
        val active = requireNotNull(store.state.value.active)
        assertFalse(active.prefs.stopOnDismiss)
        dismissOnce(true)
        ui.waitUntil(10_000) { store.state.value.active == null }
        assertTrue(clock.book.alarms.isEmpty())
        val history = requireNotNull(store.session(active.id)).events.filter { it.wake != null }
        assertEquals(listOf(EventType.ALARM, EventType.DISMISS), history.map { it.type })
        assertEquals(history.first().wake, history.last().wake?.copy(earlySec = history.first().wake?.earlySec))
    }

    @Test fun afterRingingPreferencesAreSavedAndOneTimeRemovalIsHiddenForRepeats() {
        shortcut("add_alarm")
        waitFor("New alarm")
        tap("After ringing")
        tap("Keep tracking")
        tap("Remove after ringing")
        tap("Weekdays")
        ui.onNodeWithText("Remove after ringing").assertDoesNotExist()
        tap("Once")
        ui.onNodeWithText("Remove after ringing").assertIsOn()
        ui.onNodeWithText("Save alarm").performClick()
        ui.waitUntil(10_000) { clock.book.alarms.size == 1 }
        val options = clock.book.alarms.single().options
        assertTrue(options.removeOnce)
        assertEquals(false, options.stopOnDismiss)
        assertTrue(store.state.value.prefs.stopOnDismiss)
    }

    @Test fun aRealAlarmInterruptsTheTestAndLogsTheActualSnoozeAndDismissal() {
        tap("Start sleep tracking")
        waitFor("Pause")
        val id = requireNotNull(store.state.value.active).id
        clock.test(Alarm(tone = Tone.SILENT))
        ui.waitUntil(8000) { AlarmService.active.value != null }
        val mock = clock.book.ringing.single()
        assertTrue(wake().isEmpty())
        val options = WakeOptions(snooze = SnoozeRule(editable = true, budgetMin = 4))
        val deadline = now() + 12 * MINUTE
        val alarm = Alarm(kind = AlarmKind.NAP, fixed = deadline, tone = Tone.SILENT, smartMin = 15, options = options)
        clock.schedule(alarm)
        assertTrue(clock.fire(alarm.id, deadline, true))
        ui.waitUntil(10_000) { AlarmService.active.value?.due?.alarm == alarm && wake().size == 1 }
        val ring = clock.book.ringing.single()
        assertEquals(alarm.id, ring.due.alarm.id)
        assertNull(clock.resolve(mock.occurrence, mock.due.at, false))
        assertEquals(ring.wakeMark(EventType.ALARM), wake().single().wake)
        TrackingService.record(context, EventType.ALARM, ring.wakeMark(EventType.ALARM))
        AlarmService.respond(context, ring, true, minutes = 12)
        ui.waitUntil(10_000) { clock.book.planned?.alarm?.kind == AlarmKind.SNOOZE && wake().size >= 2 }
        assertEquals(listOf(EventType.ALARM, EventType.SNOOZE), wake().map { it.type })
        val snooze = requireNotNull(clock.book.planned).alarm
        assertEquals(4, snooze.snoozedMin)
        assertEquals(4, wake().last().wake?.snoozeMin)
        clock.remove(snooze.id)
        val second = alarm.copy(id = newId(), fixed = now() + 4000, smartMin = 0)
        clock.schedule(second)
        ui.waitUntil(15_000) { AlarmService.active.value?.due?.alarm == second && wake().size == 3 }
        val note = runBlocking { context.awaitNotice(RING_ID, clock.book.ringing.single().started) }
        note.actions.single { it.title == "Dismiss" }.actionIntent.send()
        ui.waitUntil(12_000) { store.state.value.active == null && AlarmService.active.value == null }
        val session = requireNotNull(store.session(id))
        val history = requireNotNull(session.night.wakeHistory)
        assertEquals(2, history.rings)
        assertEquals(1, history.snoozes)
        assertEquals(4, history.requestedMin)
        assertTrue(requireNotNull(history.firstEarlySec) in 705..720)
        assertEquals(listOf(EventType.ALARM, EventType.SNOOZE, EventType.ALARM, EventType.DISMISS),
            EventIndex(session.events).forFilter("Alarms").map { it.type })
        waitFor("Wake-up history")
        tap("Wake-up history")
        waitFor("Snooze time requested")
        ui.onNodeWithText("4 min").assertExists()
        assertNull(clock.book.planned)
    }

    @Test fun smartWakeWaitsForARealRingingAlarmAndDoesNotDisarmTheNextOne() {
        val deadline = now() + 5 * MINUTE
        val first = Alarm(kind = AlarmKind.NAP, fixed = deadline, tone = Tone.SILENT)
        val second = first.copy(id = newId(), fixed = deadline + MINUTE)
        clock.schedule(first)
        clock.schedule(second)
        assertTrue(clock.fire(first.id, deadline, true))
        ui.waitUntil(8000) { AlarmService.active.value?.due?.alarm == first }
        assertFalse(clock.fire(second.id, deadline + MINUTE, true))
        assertEquals(second.id, clock.book.planned?.alarm?.id)
        val ring = clock.book.ringing.single()
        assertNull(clock.resolve(ring.occurrence, snooze = false, deadline = deadline + 1))
        AlarmService.respond(context, ring, false)
        ui.waitUntil(8000) { AlarmService.active.value == null }
        assertTrue(clock.fire(second.id, deadline + MINUTE, true))
        ui.waitUntil(8000) { AlarmService.active.value?.due?.alarm == second }
        AlarmService.respond(context, clock.book.ringing.single(), false)
        ui.waitUntil(8000) { AlarmService.active.value == null }
        assertNull(clock.book.planned)
        assertNull(store.checkpoint())
    }
}
