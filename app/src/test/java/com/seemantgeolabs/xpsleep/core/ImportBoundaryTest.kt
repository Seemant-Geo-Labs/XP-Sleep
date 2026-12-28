package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.Instant

class ImportBoundaryTest {
    private val first = Instant.parse("2026-11-01T05:30:00Z").toEpochMilli()
    private val second = first + HOUR
    private val end = second + HOUR
    private val header = "Id,Tz,From,To,Hours"
    private val repeated = "1.11.2026 01:30"
    private val fullHeader = "Id,Tz,From,To,Sched,Hours,Rating,Comment,Framerate,Snore,Noise,Cycles,DeepSleep,LenAdjust,Geo"

    private fun read(input: String): List<Session> = buildList {
        assertEquals(SleepCsv.SLEEP_EXPORT, SleepCsv.read(input.byteInputStream(), ::add))
    }

    @Test fun aNightWithoutAnIdUsesItsOwnDatesAndCannotSupplyNoiseToAnotherNight() {
        val csv = "$header,Comment,05:30,06:00\n" +
            "$first,UTC,,$second,1,First,3.0,4.0\n" +
            ",UTC,${first + DAY},${second + DAY},1,Second,0,2.0\n" +
            ",,,,,,12,14\n" +
            ",UTC,${first + 2 * DAY},,1,Third,6.0,7.0"
        val entries = read(csv)
        assertEquals(listOf("First", "Second", "Third"), entries.map { it.night.note })
        assertEquals(listOf(first, first + DAY, first + 2 * DAY), entries.map { it.night.start })
        assertEquals(listOf(3.0, 4.0, 0.0, 2.0, 6.0, 7.0), entries.flatMap { it.samples }.map { it.importedMotion })
        assertEquals(listOf(null, null, 12.0, 14.0, null, null), entries.flatMap { it.samples }.map { it.importedNoise })
    }

    @Test fun aDamagedLaterEntryCannotDisappearAsAnOptionalNoiseRow() {
        for (bad in listOf(",,bad,,,1", ",,,$end,,2", ",,,,1,3")) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                read("$header,05:30\n$first,UTC,,$second,1,0\n$bad")
            }
            assertTrue(error.message.orEmpty().contains("record 2"))
        }
    }

    @Test fun datesInAnOtherwiseNumericRowBelongToASeparateNightEvenWithLegacyNoiseColumns() {
        val labels = "$fullHeader,05:30,06:00,06:15"
        val firstRow = "$first,UTC,,$second,,1" + ",".repeat(10) + "2,1,3"
        val followUp = ",,${first + DAY},${second + DAY},,1" + ",".repeat(10) + "4,5,6"
        val (a, b) = read("$labels\n$firstRow\n$followUp")
        assertEquals(first, a.night.start)
        assertEquals(first + DAY, b.night.start)
        assertEquals(listOf(2.0, 1.0, 3.0), a.samples.map { it.importedMotion })
        assertEquals(listOf(4.0, 5.0, 6.0), b.samples.map { it.importedMotion })
        assertTrue((a.samples + b.samples).all { it.importedNoise == null })
        val bad = assertThrows(IllegalArgumentException::class.java) {
            read("$labels\n$firstRow\n" + ",".repeat(12) + "0.25,4,5,6")
        }
        assertTrue(bad.message.orEmpty().contains("record 2"))
    }

    @Test fun noiseAfterThirteenOrFifteenLeadingFieldsUsesTheSameTimeBins() {
        val record = "$fullHeader,05:30,05:40,06:00,Event\n" +
            "$first,UTC,,$second,,1,3.25,#rest,10000,-1,7.0,1,0.1,-2,,0.5,1.5,2.5,HR-$first-67\n"
        for (prefix in listOf(13, 15)) {
            val entry = read(record + ",".repeat(prefix) + "\"3.5\",\"-1\",\"2.5\"\n").single()
            assertEquals(listOf(3.5, null, 2.5), entry.samples.map { it.importedNoise })
            assertEquals(listOf(0.5, 1.5, 2.5), entry.samples.map { it.importedMotion })
            assertEquals(listOf(600, 1200, 1800), entry.samples.map { it.seconds })
            assertEquals(3480, entry.night.sleepSec)
            assertEquals(7.0, entry.night.importedNoise)
            assertEquals(67, entry.night.avgBpm)
        }
        val partial = read(record + ",".repeat(15) + "4.5").single()
        assertEquals(listOf(4.5, null, null), partial.samples.map { it.importedNoise })
        val sparse = read(record + ",".repeat(13) + "1,,0").single()
        assertEquals(listOf(1.0, null, 0.0), sparse.samples.map { it.importedNoise })
        for (invalid in listOf("3,5", "bad,2,3", "1,2,3,4")) {
            assertThrows(IllegalArgumentException::class.java) { read(record + ",".repeat(13) + invalid) }
        }
        val shifted = ",".repeat(13) + "1,2,3"
        assertThrows(IllegalArgumentException::class.java) { read(record.replace(",Geo,", ",Other,") + shifted) }
        assertThrows(IllegalArgumentException::class.java) { read(record + ",UTC" + ",".repeat(12) + "1,2,3") }
        assertThrows(IllegalArgumentException::class.java) { read(record + ",".repeat(19) + "4") }
    }

    @Test fun aCompleteShortNoiseRowCanFitEntirelyUnderTheOmittedMetadata() {
        val row = "$first,UTC,,$second,,1,3.25,#rest,10000,-1,7.0,1,0.1,-2,,"
        val blanks = ",".repeat(13)
        for (labels in listOf("05:30", "05:30,05:55")) {
            val readings = labels.split(',').indices.map { it.toDouble() }
            val text = readings.joinToString(",")
            val entry = read("$fullHeader,$labels\n$row$text\n$blanks$text").single()
            assertEquals(readings, entry.samples.map { it.importedNoise })
            assertEquals(readings, entry.samples.map { it.importedMotion })
            assertEquals(-2.0, entry.night.importedLengthAdjustment)
            assertEquals(3480, entry.night.sleepSec)
            assertThrows(IllegalArgumentException::class.java) {
                read("$fullHeader,$labels,06:10\n$row$text,0\n$blanks$text")
            }
        }
    }

    @Test fun eachSleepExportHeaderNeedsAnIdColumnAndBothDateColumns() {
        val row = "$first,UTC,$first,$second,1"
        for (field in listOf("Id", "From", "To")) {
            val incomplete = header.replace(field, "Other")
            assertThrows(IllegalArgumentException::class.java) { read("$header\n$row\n$incomplete\n$row") }
        }
    }

    @Test fun anImportedEventAtTheTextLimitKeepsItsOriginalValueAndTime() {
        val prefix = "REM_START-$first-"
        val longest = prefix.padEnd(1000, 'x')
        assertEquals(ExportEvent("REM_START", first, longest.removePrefix(prefix)), longest.exportEvent())
        assertNull((longest + "x").exportEvent())
        val record = read("$header,Event\n$first,UTC,,$second,1,$longest,REM_END-$second").single()
        assertEquals(longest, record.events.first().note)
        assertEquals(listOf(StageInterval(ImportedStage.REM, first, second)), record.events.importedStages())
    }

    @Test fun minutePrecisionKeepsTheFirstBinWithinItsActualMinuteAcrossMidnight() {
        val day = Instant.parse("2026-11-01T23:59:00Z").toEpochMilli()
        val night = Night(day + 59_999, day + 5 * MINUTE, zone = "UTC")
        val labels = listOf("23:59", "00:01", "00:03")
        assertTrue(ExportTimes.boundaries(night, emptyList()).isEmpty())
        assertEquals(listOf(0, 60, 180, 240), ExportTimes.boundaries(night, labels))
        val next = night.copy(start = day + MINUTE)
        assertEquals(listOf(0, 80, 160, 240), ExportTimes.boundaries(next, labels))
        val longer = Night(day, day + MAX_NIGHT, zone = "UTC")
        assertEquals(listOf(0, 60, 86400, 86460, 172800),
            ExportTimes.boundaries(longer, listOf("23:59", "00:00", "23:59", "00:00")))
    }

    @Test fun eventFieldsCanShiftWithinTheMeasurementColumnsWithoutTurningNotesIntoReadings() {
        val csv = "$header,Comment,05:30,05:40,Event\n" +
            "$first,UTC,,$second,1,HR:$first:100,0,HR:${first + MINUTE}:64,LIGHT_START:$first," +
            "LIGHT_END:$second,SPO2:$second:95\n" +
            "$second,UTC,,$end,1,SPO2:$second:80,HR:$second:50"
        val (one, two) = read(csv)
        assertEquals("HR:$first:100", one.night.note)
        assertEquals(64, one.night.avgBpm)
        assertEquals(95, one.night.avgOxygen)
        assertEquals(4, one.events.size)
        assertEquals(listOf(0.0, null), one.samples.map { it.importedMotion })
        assertEquals(listOf(600, 1), one.samples.map { it.seconds })
        assertEquals(listOf(StageInterval(ImportedStage.LIGHT, first, second)), one.events.importedStages())
        assertEquals("SPO2:$second:80", two.night.note)
        assertNull(two.night.avgOxygen)
        assertEquals(50, two.night.avgBpm)
        assertEquals(1, two.samples.single().seconds)
        assertEquals(1, two.events.size)
    }

    @Test fun extraCellsAfterMetadataDoNotCountAsSensorOrStageEvents() {
        val text = "$header,Comment,Geo\n$first,UTC,,$second,1,HR:$first:62,RR:$first:14," +
            "LIGHT_START:$first,LIGHT_END:$second,SPO2:$first:91"
        val entry = read(text).single()
        assertEquals("HR:$first:62", entry.night.note)
        assertTrue(entry.events.isEmpty())
        assertTrue(entry.samples.isEmpty())
        assertNull(entry.night.avgBpm)
        assertNull(entry.night.avgOxygen)
        assertNull(entry.night.avgBreaths)
    }

    @Test fun dashAndColonSeparatedEventsKeepTheirOriginalTextAndTiming() {
        val at = first + 10_000
        val fields = listOf("DEEP_START-$first", "HR-$first-60.5", "SPO2-$at-98", "RR:$at:14",
            "DEEP_END-$at", "AWAKE_START-$at", "ALARM_SNOOZE-$at", "AWAKE_END-$second", "NEW_LABEL-$second--1")
        val session = read("$header,Comment,Event\n$first,UTC,,$second,1,HR-$first-100,${fields.joinToString(",")}").single()
        assertEquals(fields, session.events.map { it.note })
        assertEquals(61, session.night.avgBpm)
        assertEquals(98, session.night.avgOxygen)
        assertEquals(14, session.night.avgBreaths)
        assertEquals(listOf(first, at), session.samples.map { it.at })
        assertEquals("Heart rate · 61 bpm", session.events[1].importedLabel())
        assertEquals("Deep started", session.events.first().importedLabel())
        assertEquals(EventType.WAKE, session.events[5].type)
        assertEquals(EventType.SNOOZE, session.events[6].type)
        assertEquals(listOf(StageInterval(ImportedStage.DEEP, first, at), StageInterval(ImportedStage.AWAKE, at, second)),
            session.events.importedStages())
        val saved = json.decodeFromString<Session>(json.encodeToString(session))
        assertEquals(session, saved)
        assertEquals(3, EventIndex(saved.events).forFilter("Imported readings").size)
        assertEquals(session.events.importedStages(), saved.events.importedStages())
    }

    @Test fun mixedSeparatorsAndMisdatedReadingsCannotCreateMeasurements() {
        val fields = listOf("HR-$first:80", "SPO2:$first-88", "HR-${first - 1}-60", "RR-${second + 1}-12",
            "HR-$first--60", "HR-$first-65-70", "HR-$first", "SPO2-$first-99:0", "HR::70", "RR--10")
        val entry = read("$header,Event\n$first,UTC,,$second,1,${fields.joinToString(",")}").single()
        assertTrue(entry.samples.isEmpty())
        assertTrue(entry.events.none { it.isVitalReading() })
        assertNull(entry.night.avgBpm)
        assertNull(entry.night.avgOxygen)
        assertNull(entry.night.avgBreaths)
        for (separator in listOf(':', '-')) {
            val wrong = Event(second, EventType.IMPORT, "HR$separator$first${separator}65")
            assertNull(wrong.observation())
            assertNull(wrong.importedLabel())
        }
    }

    private fun night(hours: String, to: String = "1.11.2026 02:30", id: String = "") =
        read("$header\n$id,America/New_York,$repeated,$to,$hours").single().night

    @Test fun durationCanResolveAnAmbiguousStartWhenTheOriginalTimestampIsMissing() {
        assertEquals(second, night("1").start)
        assertEquals(second, night("1", "$end", "invalid").start)
        assertEquals(second, night("1", "2026-11-01T07:30:00Z", "0").start)
        assertEquals(first, night("2").start)
        assertEquals(first, night("").start)
        assertEquals(first, night("1", "").start)
        assertEquals(first, night("1", repeated).start)
        assertEquals(first, night("1.5").start)
        assertEquals(first + 1000, night("1", id = "${first + 1000}").start)
        assertEquals(second, night("2", id = "$second").start)
        assertEquals(second, night("1", id = "${first - DAY}").start)
        for (offset in listOf(-59_999L, 59_999L)) assertEquals(second, night("1", "${end + offset}").start)
        for (offset in listOf(-MINUTE, MINUTE)) assertEquals(first, night("1", "${end + offset}").start)
    }

    @Test fun consecutiveStagesUseBothMarkersWhenTheNextStartComesFirstInTheFile() {
        val boundary = first + 2 * MINUTE
        val wake = boundary + 3 * MINUTE
        val events = listOf("LIGHT_START:$first", "DEEP_START:$boundary", "HR:$boundary:61",
            "LIGHT_END:$boundary", "AWAKE_START:$wake", "DEEP_END:$wake", "AWAKE_END:$second")
        val data = "$header${",Event".repeat(events.size)}\n$first,UTC,,$second,1,${events.joinToString(",")}"
        val session = read(data).single()
        assertEquals(events, session.events.map { it.note })
        val expected = listOf(StageInterval(ImportedStage.LIGHT, first, boundary),
            StageInterval(ImportedStage.DEEP, boundary, wake), StageInterval(ImportedStage.AWAKE, wake, second))
        assertEquals(expected, session.events.importedStages())
        assertEquals(expected, session.events.reversed().importedStages())
        val output = ByteArrayOutputStream()
        TimelineCsv(clock = false, events = false).write(session, output)
        val stages = output.toString("UTF-8").lines().filter { ",IMPORTED_STAGE," in it }
        assertEquals(listOf("120000", "180000", "3300000"), stages.map { it.split(',')[4] })
        assertEquals(listOf("LIGHT", "DEEP", "AWAKE"), stages.map { it.split(',')[21] })
    }

    @Test fun coincidentOrConflictingStartsCannotInventALongerStage() {
        fun mark(name: String, at: Long = first) = Event(at, EventType.IMPORT, "$name:$at")
        val closing = mark("LIGHT_END", second)
        val opening = mark("LIGHT_START")
        val zero = listOf(opening, mark("LIGHT_END"), closing)
        val conflict = listOf(mark("DEEP_START"), opening, closing, mark("DEEP_END", end))
        for (events in listOf(zero, conflict)) {
            assertTrue(events.importedStages().isEmpty())
            assertTrue(events.reversed().importedStages().isEmpty())
        }
        val again = mark("LIGHT_START", second)
        val expected = listOf(StageInterval(ImportedStage.LIGHT, first, second), StageInterval(ImportedStage.LIGHT, second, end))
        assertEquals(expected, listOf(opening, again, closing, mark("LIGHT_END", end)).importedStages())
        assertEquals(expected.take(1), listOf(opening, opening, closing, closing).importedStages())
    }
}
