package com.seemantgeolabs.xpsleep.core

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class SensorTimelineTest {
    private val start = Instant.parse("2026-11-01T05:00:00Z").toEpochMilli()
    private val night = Night(start, start + 136 * MINUTE, zone = "America/New_York", source = Source.TRACKED)

    @Test fun zoomPreservesElapsedTimeAcrossRepeatedWallHours() {
        val at = start + HOUR + 5 * MINUTE
        val window = SignalWindow.around(night, at, 15)
        assertEquals(at - 450_000, window.start)
        assertEquals(at + 450_000, window.end)
        assertEquals(at, window.at(0.5f))
        assertEquals(window.start, window.at(0f))
        assertEquals(window.start, window.at(-1f))
        assertEquals(window.end - 1, window.at(1f))
        assertEquals(window.end - 1, window.at(2f))
        assertEquals(15 * MINUTE, window.length)
        assertEquals(window.end, window.shift(night, true)?.start)
        assertEquals(window.start, window.shift(night, false)?.end)
        assertEquals(start, SignalWindow.around(night, Long.MIN_VALUE, 60).start)
        assertEquals(night.end, SignalWindow.around(night, Long.MAX_VALUE, 60).end)
    }

    @Test fun noWindowCanSelectTimeOutsideTheRecording() {
        for (minutes in listOf(0, 136, 137, 2880)) {
            val all = SignalWindow.around(night, night.end, minutes)
            assertEquals(start, all.start)
            assertEquals(night.end, all.end)
            assertNull(all.shift(night, false))
            assertNull(all.shift(night, true))
        }
        invalid { SignalWindow.around(night, start, -1) }
        invalid { SignalWindow.around(night, start, 2881) }
        val begin = SignalWindow.around(night, start, 60)
        assertNull(begin.shift(night, false))
        val middle = requireNotNull(begin.shift(night, true))
        val last = requireNotNull(middle.shift(night, true))
        assertEquals(night.end, last.end)
        assertEquals(night.end - HOUR, last.start)
        assertNull(last.shift(night, true))
        val earlier = requireNotNull(last.shift(night, false))
        assertEquals(last.start, earlier.end)
        assertEquals(night.start, earlier.shift(night, false)?.start)
    }

    @Test fun cursorDistinguishesActivityPausesMissingDataAndManualCorrections() {
        val samples = listOf(
            Sample(start, 30, Phase.QUIET, movement = 3),
            Sample(start + 30_000, 30, Phase.PAUSED),
            Sample(start + 60_000, 30, Phase.UNKNOWN, db = -30),
            Sample(start + 90_000, 30, Phase.AWAKE, awakeCause = AwakeCause.SOUND),
            Sample(start + 120_000, 30, Phase.QUIET, estimatedPhase = Phase.AWAKE, awakeCause = AwakeCause.MOTION),
            Sample(start + 150_000, 30, Phase.AWAKE, estimatedPhase = Phase.STILL),
        )
        val report = SensorReport(Session(night, samples).checked())
        val timeline = report.timeline
        assertNull(timeline.activityAt(start - 1))
        assertEquals("Activity estimate · Quiet", timeline.activityAt(start))
        assertEquals("Activity estimate · Quiet", timeline.activityAt(start + 29_999))
        assertEquals("Paused", timeline.activityAt(start + 30_000))
        assertNull(report.indexAt(start + 30_000))
        assertEquals("Unmeasured", timeline.activityAt(start + MINUTE))
        assertEquals("Awake · Louder room and activity", timeline.activityAt(start + 90_000))
        assertEquals("Asleep · adjusted by hand", timeline.activityAt(start + 120_000))
        assertEquals("Awake · adjusted by hand", timeline.activityAt(start + 150_000))
        assertEquals("No saved interval", timeline.activityAt(start + 180_000))
        assertNull(timeline.activityAt(night.end))
        assertNull(SensorTimeline(Session(night.copy(source = Source.MANUAL))).activityAt(start))
        assertTrue(timeline.times.isEmpty())
        assertNull(timeline.eventAt(start))
        assertNull(timeline.step(start, true))
        assertNull(timeline.step(start, false))
    }

    @Test fun eventNavigationJoinsSimultaneousLabelsAndKeepsNoteTextOutOfTheChart() {
        val first = start + MINUTE
        val second = first + HOUR
        val events = listOf(
            Event(start, EventType.START), Event(second, EventType.ALARM),
            Event(first, EventType.NOTE, "Private"), Event(first, EventType.SNORE), Event(first, EventType.NOTE),
            Event(night.end - 1000, EventType.STOP), Event(night.end, EventType.DISMISS),
        )
        val timeline = SensorTimeline(Session(night, events = events).checked())
        assertEquals(listOf(first, second), timeline.times)
        assertEquals("Marker · Possible snoring", timeline.eventAt(first))
        assertEquals("Alarm", timeline.eventAt(second))
        assertNull(timeline.eventAt(second - 1))
        assertNull(timeline.eventAt(night.end))
        assertEquals(first, timeline.step(start, true))
        assertEquals(second, timeline.step(first, true))
        assertEquals(second, timeline.step(first + 1, true))
        assertEquals(first, timeline.step(second - 1, false))
        assertEquals(first, timeline.step(second, false))
        assertEquals(second, timeline.step(second + 1, false))
        assertNull(timeline.step(first, false))
        assertNull(timeline.step(second, true))
    }

    @Test fun anOutOfRangeMarkerCannotExtendTheChartOrBeSaved() {
        val markers = listOf(Event(start - 1, EventType.WAKE), Event(start, EventType.ALARM))
        val raw = Session(night, events = markers)
        invalid { raw.checked() }
        val plotted = SensorTimeline(raw)
        assertEquals(listOf(start), plotted.times)
        assertNull(plotted.eventAt(start - 1))
        assertEquals("Alarm", plotted.eventAt(start))
    }

    @Test fun importedStagesNeedMatchedBoundariesAndVitalSamplesStayOnThePlot() {
        val imported = night.copy(source = Source.SLEEP_AS_ANDROID)
        fun event(offset: Long, name: String, value: String = "") =
            Event(start + offset, EventType.IMPORT, "$name:${start + offset}$value")
        val items = listOf(event(0, "LIGHT_START"), event(1000, "HR", ":64"), event(2000, "LIGHT_END"),
            event(3000, "REM_START"), event(4000, "SOMETHING_ELSE"), event(5000, "REM_END"))
        val timeline = SensorTimeline(Session(imported, events = items))
        assertEquals("Imported stage · Light", timeline.activityAt(start))
        assertEquals("Imported stage · Light", timeline.activityAt(start + 1999))
        assertNull(timeline.activityAt(start + 2000))
        assertNull(timeline.activityAt(start + 2999))
        assertEquals("Imported stage · REM", timeline.activityAt(start + 3000))
        val incomplete = SensorTimeline(Session(imported, events = items.dropLast(1)))
        assertNull(incomplete.activityAt(start + 3001))
        assertEquals("Light started", timeline.eventAt(start))
        assertEquals(start + 2000, timeline.step(start, true))
        assertEquals("Light ended", timeline.eventAt(start + 2000))
        assertEquals("Imported event", timeline.eventAt(start + 4000))
    }
}
