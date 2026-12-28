package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class WakeHistoryTest {
    private val start = 1_776_528_000_000L
    private val clock = Timebase(3, start - DAY)
    private val at = start + 5 * HOUR
    private val options = WakeOptions(snooze = SnoozeRule(budgetMin = 8, editable = true))
    private val alarm = Alarm(title = "Private name", challenge = Challenge.QR, token = "privateToken", options = options)
    private val early = Ring(Due(alarm, at + 8 * MINUTE), at, true, clock)
    private val snooze = requireNotNull(alarm.followUp(at, true, minutes = 11))
    private val repeat = Ring(Due(snooze, at + 8 * MINUTE), at + 8 * MINUTE, clock = clock)
    private val run = Running(start, Preferences(), clock = clock)
    private val markers = listOf(
        Event(at, EventType.ALARM, wake = early.wakeMark(EventType.ALARM)),
        Event(at + 1000L, EventType.SNOOZE, wake = early.wakeMark(EventType.SNOOZE, 8)),
        Event(repeat.started, EventType.ALARM, wake = repeat.wakeMark(EventType.ALARM)),
        Event(repeat.started + 1000L, EventType.DISMISS, wake = repeat.wakeMark(EventType.DISMISS)),
    )

    @Test fun anOccurrenceSurvivesRestartAndNeverCarriesPrivateDetails() {
        val encoded = json.encodeToString(early)
        assertEquals(early, json.decodeFromString<Ring>(encoded))
        assertTrue(early.occurrence.isId())
        assertNotEquals(early.occurrence, repeat.occurrence)
        assertEquals(480, early.wakeMark(EventType.ALARM).earlySec)
        assertEquals(0, early.copy(smart = false).wakeMark(EventType.ALARM).earlySec)
        assertNull(early.copy(due = Due(alarm.copy(smartMin = 0), at)).wakeMark(EventType.ALARM).earlySec)
        assertNull(repeat.wakeMark(EventType.ALARM).earlySec)
        assertNull(early.wakeMark(EventType.TIMEOUT).earlySec)
        assertEquals(8, AlarmResponse(early, snooze).snoozeMinutes)
        assertNull(AlarmResponse(early, null).snoozeMinutes)
        assertNull(AlarmResponse(early, alarm.copy(checkMin = 5).followUp(at, false)).snoozeMinutes)
        val saved = json.encodeToString(markers)
        assertFalse(saved.contains(alarm.title))
        assertFalse(saved.contains(alarm.token))
        assertFalse(saved.contains(alarm.id))
        assertEquals(markers, json.decodeFromString<List<Event>>(saved))
    }

    @Test fun firstAlarmLeadAndActualRequestedSnoozeAreCountedOncePerOccurrence() {
        val expected = WakeHistory(2, 1, 8, 480)
        val restarted = markers + markers.take(2) + Event(at, EventType.NOTE)
        assertEquals(expected, restarted.reversed().wakeHistory())
        assertEquals(expected, markers.wakeHistory())
        assertEquals(WakeHistory(1, 0, 0, null), markers.drop(1).wakeHistory())
        assertNull(listOf(markers[1], markers[3]).wakeHistory())
        assertNull(listOf(Event(at, EventType.ALARM), Event(at, EventType.SNOOZE)).wakeHistory())
        assertEquals(markers, EventIndex(markers + Event(at, EventType.NOTE)).forFilter("Alarms"))
        val timeout = Event(at, EventType.TIMEOUT, wake = early.wakeMark(EventType.TIMEOUT))
        assertEquals(listOf(timeout), EventIndex(listOf(timeout, Event(at, EventType.STOP))).forFilter("Alarms"))
    }

    @Test fun aSecondSnoozeAddsOnlyTheRemainingMinutesToWakeHistory() {
        val first = requireNotNull(alarm.followUp(at, true, minutes = 5))
        val due = requireNotNull(first.fixed)
        val followUp = Ring(Due(first, due), due, clock = clock)
        val second = requireNotNull(first.followUp(due, true, minutes = 5))
        val response = AlarmResponse(followUp, second)
        assertEquals(3, response.snoozeMinutes)
        assertEquals(due + 3 * MINUTE, second.fixed)
        assertFalse(second.canSnooze)
        val events = listOf(
            Event(at, EventType.ALARM, wake = early.wakeMark(EventType.ALARM)),
            Event(at, EventType.SNOOZE, wake = early.wakeMark(EventType.SNOOZE, AlarmResponse(early, first).snoozeMinutes)),
            Event(due, EventType.ALARM, wake = followUp.wakeMark(EventType.ALARM)),
            Event(due, EventType.SNOOZE, wake = followUp.wakeMark(EventType.SNOOZE, response.snoozeMinutes)),
        )
        assertEquals(WakeHistory(2, 2, 8, 480), events.wakeHistory())
    }

    @Test fun wakeHistoryFollowsTheTimelineAndConfirmedTimerAcrossExport() {
        val end = start + 6 * HOUR
        val samples = List(6) { Sample(start + it * HOUR, 3600, Phase.QUIET) }
        val tracked = Analysis.finish(run, end, samples, markers)
        val timer = Analysis.finish(run.copy(prefs = Preferences(timerOnly = true)), end, emptyList(), markers)
        assertEquals(markers.wakeHistory(), timer.night.wakeHistory)
        assertNull(Analysis.trim(tracked, start, at - 1).night.wakeHistory)
        val (left, right) = Timeline.split(tracked, 5)
        assertNull(left.night.wakeHistory)
        assertEquals(tracked.night.wakeHistory, right.night.wakeHistory)
        assertEquals(tracked, Timeline.merge(left, right))
        for (session in listOf(tracked, timer.withTimerEstimate(10))) {
            assertEquals(session, json.decodeFromString<Session>(json.encodeToString(session)).checked())
            val n = session.night
            val csv = ByteArrayOutputStream()
            SleepCsv.write(listOf(n), csv)
            val imported = mutableListOf<Session>()
            SleepCsv.read(csv.toByteArray().inputStream(), imported::add)
            assertEquals(n, imported.single().night)
            val main = Trends(listOf(n), 480, 1, n.date).calendar.single()
            assertEquals(480.0, TrendMetric.EARLY.reading(main))
            assertEquals(1.0, TrendMetric.SNOOZES.reading(main))
            assertEquals(480.0, TrendMetric.REQUESTED.reading(main))
            val invalid = csv.toString("UTF-8").replace("\"2\",\"1\",\"8\",\"480\"", "\"\",\"1\",\"8\",\"480\"")
            assertThrows(IllegalArgumentException::class.java) { SleepCsv.read(invalid.byteInputStream(), imported::add) }
        }
    }

    @Test fun malformedMetadataCannotBecomeAnObservation() {
        val incomplete = Event(at + 1000, EventType.SNOOZE, wake = WakeMark(early.occurrence, AlarmKind.REGULAR))
        assertThrows(IllegalArgumentException::class.java) { listOf(markers.first(), incomplete).wakeHistory() }
        for (mark in listOf(
            WakeMark("", AlarmKind.NAP), WakeMark("b", AlarmKind.TEST),
            WakeMark("a", AlarmKind.SNOOZE, 1), WakeMark("b", AlarmKind.REGULAR, -1),
            WakeMark("c", AlarmKind.NAP, 7201), WakeMark("d", AlarmKind.NAP, snoozeMin = 3),
        )) {
            val bad = Event(start, EventType.ALARM, wake = mark)
            assertThrows(IllegalArgumentException::class.java) { Session(Night(start, at), events = listOf(bad)).checked() }
        }
        assertThrows(IllegalArgumentException::class.java) { early.wakeMark(EventType.NOTE) }
        assertThrows(IllegalArgumentException::class.java) { WakeMark("a", AlarmKind.NAP, 1).checked(EventType.DISMISS) }
        for (value in listOf(null, 0, 61)) {
            assertThrows(IllegalArgumentException::class.java) { early.wakeMark(EventType.SNOOZE, value) }
        }
        for (value in listOf(1, 60)) assertEquals(value, early.wakeMark(EventType.SNOOZE, value).snoozeMin)
        WakeMark("a", AlarmKind.NAP, 7200).checked(EventType.ALARM)
        for (invalid in listOf(WakeHistory(0, 0, 0, null), WakeHistory(MAX_EVENTS + 1, 1, 2, 0),
            WakeHistory(1, -1, 0, 0), WakeHistory(1, 2, 2, 0), WakeHistory(1, 1, 0, 0),
            WakeHistory(1, 1, 61, 0), WakeHistory(1, 1, 1, -1), WakeHistory(1, 1, 1, 7201))) {
            assertThrows(IllegalArgumentException::class.java) { Night(start, at, wakeHistory = invalid).checked() }
        }
        WakeHistory(MAX_EVENTS, 1, 60, 7200).checked()
        WakeHistory(1, 0, 0, 0).checked()
        WakeHistory(1, 1, 1, null).checked()
    }
}
