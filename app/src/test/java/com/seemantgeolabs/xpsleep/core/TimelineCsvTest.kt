package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.Locale

class TimelineCsvTest {
    private val start = Instant.parse("2025-11-02T05:30:00.123Z").toEpochMilli()
    private val night = Night(start, start + 2 * HOUR, id = "privateidentifier", zone = "America/New_York",
        source = Source.TRACKED, note = "private note", tags = listOf("private tag"), dream = "private dream",
        rating = 4.25, clipCount = 1)
    private val samples = listOf(
        Sample(start, 30, Phase.QUIET, movement = 2, echo = 0, db = -40, lux = 0, bpm = 62, rmssd = 22,
            oxygen = 98, breaths = 15, snoreSec = 1, estimatedPhase = Phase.AWAKE, awakeCause = AwakeCause.UNLOCK,
            sparse = setOf(SignalMetric.HEART, SignalMetric.MOVE)),
        Sample(start + 30_000, 15, Phase.PAUSED),
        Sample(start + HOUR, 30, Phase.UNKNOWN),
    )
    private val events = listOf(
        Event(night.end, EventType.STOP, battery = Battery(69, false)),
        Event(start + 12_345, EventType.SNORE, "private conversation", "privateclip", 88),
        Event(start + 14_000, EventType.NOTE, "=private()"),
        Event(start + 15_000, EventType.SNOOZE, wake = WakeMark("privatealarm", AlarmKind.REGULAR, snoozeMin = 4)),
    )
    private val session = Session(night, samples, events)

    private fun encode(entry: Session, clock: Boolean = false, events: Boolean = false): String {
        val out = ByteArrayOutputStream()
        TimelineCsv(clock, events).write(entry, out)
        return out.toString("UTF-8")
    }

    private fun rows(text: String): List<Map<String, String>> {
        assertTrue(text.endsWith("\r\n"))
        val lines = text.dropLast(2).split("\r\n")
        val fields = lines.first().split(",")
        assertEquals(fields.size, fields.distinct().size)
        return lines.drop(1).map {
            val values = it.split(",")
            assertEquals(fields.size, values.size)
            fields.zip(values).toMap()
        }
    }

    @Test fun elapsedOnlyPreservesZeroSparseSignalsPausesAndGapsWithoutLeakingEvents() {
        val text = encode(session)
        assertFalse("private" in text || "2025" in text || "New_York" in text || "4.25" in text)
        assertFalse("UNLOCK" in text || "SNORE" in text || "SNOOZE" in text)
        val data = rows(text)
        assertEquals(listOf("INTERVAL", "INTERVAL", "GAP", "INTERVAL", "GAP"), data.map { it["kind"] })
        assertEquals(listOf("0", "30000", "45000", "3600000", "3630000"), data.map { it["offset_ms"] })
        assertEquals(2 * HOUR, data.sumOf { it.getValue("duration_ms").toLong() })
        val first = data.first()
        assertEquals("QUIET", first["activity"])
        assertEquals("AWAKE", first["original_activity"])
        assertEquals("HEART|MOVE", first["sparse_signals"])
        assertEquals(listOf("2", "0", "-40", "0", "62", "22", "98", "15", "1"),
            listOf("motion", "sonar", "noise_dbfs", "light_lux", "heart_bpm", "hrv_rmssd_ms", "oxygen_percent",
                "breaths_per_minute", "snore_seconds").map(first::get))
        assertEquals("PAUSED", data[1]["activity"])
        assertEquals("", data[1]["snore_seconds"])
        assertEquals("", data[2]["activity"])
        assertEquals("UNKNOWN", data[3]["activity"])
        assertTrue(data.all { it["local_start"] == "" && it["event_type"] == "" })
        val failure = assertThrows(IllegalArgumentException::class.java) { SleepCsv.read(text.byteInputStream()) {} }
        assertTrue(failure.message.orEmpty().contains("timeline"))
    }

    @Test fun explicitTimesKeepBothLocalOffsetsAndEventsStayChronologicalAndPrivate() {
        val text = encode(session, clock = true, events = true)
        val all = rows(text)
        assertFalse("private" in text || "4.25" in text)
        assertTrue("2025-11-02T01:30:00.123-04:00" in text)
        assertTrue("2025-11-02T01:30:00.123-05:00" in text)
        assertEquals("UNLOCK", all.first()["awake_cause"])
        val offsets = all.map { it.getValue("offset_ms").toLong() }
        assertEquals(offsets.sorted(), offsets)
        val marks = all.filter { it["kind"] == "EVENT" }
        assertEquals(listOf("SNORE", "NOTE", "SNOOZE", "STOP"), marks.map { it["event_type"] })
        assertEquals("12345", marks.first()["offset_ms"])
        assertEquals("88", marks.first()["confidence_percent"])
        assertEquals("4", marks[2]["snooze_minutes"])
        assertEquals("69", marks.last()["battery_percent"])
        assertEquals("false", marks.last()["charging"])
        assertEquals((2 * HOUR).toString(), marks.last()["offset_ms"])
    }

    @Test fun importsKeepMatchedStagesAndSensorUnitsWithoutExportingRawText() {
        val n = night.copy(source = Source.SLEEP_AS_ANDROID, clipCount = 0)
        val imported = listOf(Event(start, EventType.IMPORT, "DEEP_START:$start"),
            Event(start + 1000, EventType.IMPORT, "HR:${start + 1000}:70"),
            Event(start + 2000, EventType.IMPORT, "SPO2:${start + 2000}:96"),
            Event(start + 3000, EventType.IMPORT, "RR:${start + 3000}:12"),
            Event(start + 30_000, EventType.IMPORT, "DEEP_END:${start + 30_000}"),
            Event(start + MINUTE, EventType.IMPORT, "REM_START:${start + MINUTE}"),
            Event(start + HOUR, EventType.IMPORT, "private,=1"))
        val entry = importedSession(n, listOf(Sample(start, 60, Phase.UNKNOWN, importedMotion = 2.5, importedNoise = 3.5)), imported)
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val text = encode(entry, events = true)
            assertFalse("private" in text || "DEEP_START" in text || "REM" in text)
            val data = rows(text)
            val sample = data.single { it["kind"] == "INTERVAL" }
            assertEquals("2.5", sample["imported_motion"])
            assertEquals("3.5", sample["imported_noise"])
            val stage = data.single { it["kind"] == "IMPORTED_STAGE" }
            assertEquals("30000", stage["duration_ms"])
            assertEquals("DEEP", stage["imported_stage"])
            val readings = data.filter { it["kind"] == "EVENT" }
            assertEquals("70", readings.single { it["offset_ms"] == "1000" }["heart_bpm"])
            assertEquals("96", readings.single { it["offset_ms"] == "2000" }["oxygen_percent"])
            assertEquals("12", readings.single { it["offset_ms"] == "3000" }["breaths_per_minute"])
        } finally { Locale.setDefault(before) }
    }

    @Test fun anEventOnlyTimerHasNoSyntheticMeasurementsOrGaps() {
        val timer = Session(night.copy(source = Source.TIMER, clipCount = 0),
            events = listOf(Event(start, EventType.START), Event(night.end, EventType.STOP)))
        assertThrows(IllegalArgumentException::class.java) { encode(timer) }
        assertEquals(listOf("START", "STOP"), rows(encode(timer, events = true)).map { it["event_type"] })
        assertThrows(IllegalArgumentException::class.java) { encode(timer.copy(events = emptyList()), events = true) }
    }

    @Test fun aRoundedFinalSampleNeverExtendsPastTheRecordingAndMissingValuesStayBlank() {
        val n = night.copy(end = start + 3501, sleepSec = 0, clipCount = 0)
        val last = Sample(start + 1000, 3, Phase.AWAKE, awakeCause = AwakeCause.MOTION, db = -20, snoreMeasured = false)
        val data = rows(encode(Session(n, listOf(last))))
        assertEquals("1000", data.first()["duration_ms"])
        assertEquals("2501", data.last()["duration_ms"])
        assertEquals("MOTION", data.last()["awake_cause"])
        assertEquals("", data.last()["snore_seconds"])
        assertEquals("", data.last()["heart_bpm"])
        assertThrows(IllegalArgumentException::class.java) { encode(Session(n, listOf(last.copy(seconds = 4)))) }
    }
}
