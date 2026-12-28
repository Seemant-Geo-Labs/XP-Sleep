package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneId

class SleepExportTest {
    private val start = LocalDate.of(2026, 12, 25).at(23 * 60 + 58, ZoneId.of("UTC"))

    private fun read(input: String): List<Session> {
        val batch = mutableListOf<Session>()
        SleepCsv.read(input.byteInputStream()) { batch += it }
        return batch
    }

    private fun record(times: String = "", vararg events: String, seconds: Int = 600): Session {
        val headers = if (times.isBlank()) emptyList() else times.split(",")
        val values = headers.indices.map { "${it + 1}.25" }
        val header = listOf("Id", "Tz", "From", "To", "Hours", "Comment") + headers + events.map { "Event" }
        val fields = listOf("$start", "UTC", "", "${start + seconds * 1000L}", "", "#Books") + values + events
        return read(header.joinToString(",") + "\n" + fields.joinToString(",")).single()
    }

    @Test fun readingsUsePublishedTimeLabelsAcrossMidnightAndPreserveUnevenBins() {
        val session = record("23:58,23:59,00:03,00:07")
        assertEquals(listOf(60, 240, 240, 60), session.samples.map { it.seconds })
        assertEquals(listOf(0, 1, 5, 9).map { start + it * MINUTE }, session.samples.map { it.at })
        assertEquals(listOf(1.25, 2.25, 3.25, 4.25), session.samples.map { it.importedMotion })
        assertTrue(session.samples.all { it.phase == Phase.UNKNOWN })
        assertTrue(session.events.isEmpty())
        assertEquals(600, session.night.sleepSec)
        assertNull(session.night.avgBpm)
    }

    @Test fun periodEndLabelsAndInconsistentLabelsKeepAllSamples() {
        assertEquals(listOf(60, 360, 180), record("23:59,00:05,00:08").samples.map { it.seconds })
        for (invalid in listOf("14:00,14:20", "00:00,00:00", "99:00,24:00", "00:02,00:01")) {
            assertEquals(listOf(300, 300), record(invalid).samples.map { it.seconds })
        }
        assertEquals(listOf(55, 545), record("23:58:00,23:58:55").samples.map { it.seconds })
    }

    @Test fun heartOxygenAndBreathEventsAreAggregatedWithoutFillingMissingPeriods() {
        val signals = listOf(
            "HR:${start + 2000}:61.0", "SPO2:${start + 3000}:98.0", "HR:${start + 6000}:67",
            "RR:${start + 4 * MINUTE}:14.1", "HR:${start + 4 * MINUTE}:70.0", "HR:${start + 5 * MINUTE}:0",
            "SPO2:${start + 6 * MINUTE}:101", "RR:${start + 8 * MINUTE}:NaN", "HR:${start + 9 * MINUTE}:bad",
        )
        val session = record("23:58,00:00,00:02,00:04", *signals.toTypedArray())
        assertEquals(66, session.night.avgBpm)
        assertEquals(98, session.night.avgOxygen)
        assertEquals(14, session.night.avgBreaths)
        assertEquals(signals, session.events.map { it.note })
        assertEquals(listOf(64, null, 70, null), session.samples.map { it.bpm })
        assertEquals(listOf(98, null, null, null), session.samples.map { it.oxygen })
        assertEquals(listOf(null, null, 14, null), session.samples.map { it.breaths })
        assertEquals("Heart rate · 61 bpm", session.events.first().importedLabel())
        val csv = ByteArrayOutputStream()
        SleepCsv.write(listOf(session.night), csv)
        assertEquals(session.night, read(csv.toString("UTF-8")).single().night)
    }

    @Test fun timestampsOnlyProduceSparseObservationsWhenMotionIsUnavailable() {
        val events = listOf("HR:$start:64", "SPO2:$start:96", "RR:${start + 5 * MINUTE}:15")
        val session = record("", *events.toTypedArray())
        assertEquals(listOf(start, start + 5 * MINUTE), session.samples.map { it.at })
        assertEquals(64, session.samples.first().bpm)
        assertEquals(96, session.samples.first().oxygen)
        assertEquals(15, session.samples.last().breaths)
        assertTrue(session.samples.all { it.activity == null && it.phase == Phase.UNKNOWN })
        assertTrue(record().samples.isEmpty())
    }

    @Test fun annotationsCannotBecomeImportedSensorOrStageData() {
        val notes = listOf("DEEP_START", "DEEP_END", "HR", "SPO2", "RR", "ALARM_DISMISS").mapIndexed { i, name ->
            val at = start + i * MINUTE
            Event(at, EventType.NOTE, "$name:$at:64")
        }
        val session = importedSession(Night(start, start + HOUR, source = Source.SLEEP_AS_ANDROID), emptyList(), notes)
        assertEquals(notes, session.events)
        assertTrue(session.samples.isEmpty())
        assertTrue(notes.importedStages().isEmpty())
        assertTrue(notes.all { it.importedLabel() == null && !it.isVitalReading() })
        assertNull(Event(start, EventType.IMPORT, "DEEP_OTHER_START:$start").importedLabel())
        assertNull(Event(start, EventType.IMPORT, "REM_OTHER_END:$start").importedLabel())
    }

    @Test fun onlyCompleteStageIntervalsContributeAndUnknownEventsRemainAvailable() {
        val events = listOf(
            "LIGHT_END:$start", "DEEP_START:$start", "DEEP_END:${start + 2 * MINUTE}",
            "REM_START:${start + 3 * MINUTE}", "REM_END:${start + 5 * MINUTE}", "AWAKE_START:${start + 5 * MINUTE}",
            "AWAKE_END:${start + 6 * MINUTE}", "LIGHT_START:${start + 7 * MINUTE}",
            "TRACKING_PAUSED:${start + 8 * MINUTE}", "TRACKING_RESUMED:${start + 9 * MINUTE}",
            "ALARM_SNOOZE:${start + 10 * MINUTE}", "NEW_KIND:${start + 10 * MINUTE}:1.0",
            "OUT_OF_RANGE:${start - 1}", "BAD:date",
        )
        val session = record("", *events.toTypedArray())
        assertEquals(listOf(120, 120, 60), session.events.importedStages().map { it.seconds })
        assertEquals(listOf("Deep", "REM", "Awake"), session.events.importedStages().map { it.stage.label })
        assertEquals(12, session.events.size)
        assertEquals(EventType.PAUSE, session.events[8].type)
        assertEquals(EventType.RESUME, session.events[9].type)
        assertEquals(EventType.SNOOZE, session.events[10].type)
        assertEquals("NEW_KIND:${start + 10 * MINUTE}:1.0", session.events.last().note)
        assertNull(session.events.last().importedLabel())
        assertTrue(session.samples.isEmpty())
    }
}
