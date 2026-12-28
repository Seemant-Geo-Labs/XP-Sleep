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
        assertEquals(listOf(200, 200, 200), record("23:58,00:05,00:08").samples.map { it.seconds })
        for (invalid in listOf("14:00,14:20", "00:00,00:00", "99:00,24:00", "00:02,00:01")) {
            assertEquals(listOf(300, 300), record(invalid).samples.map { it.seconds })
        }
        assertEquals(listOf(55, 545), record("23:58:00,23:58:55").samples.map { it.seconds })
    }

    @Test fun onlyWholeSecondsWithinTheSupportedIntervalLengthArePlotted() {
        val single = record("23:58", seconds = 1)
        assertEquals(1, single.samples.single().seconds)
        assertEquals(86_400, record("23:58", seconds = 86_400).samples.single().seconds)
        assertTrue(record("23:58", seconds = 86_401).samples.isEmpty())
        val short = record("23:58,23:59,00:00", seconds = 2)
        assertEquals(listOf(2.25, 3.25), short.samples.map { it.importedMotion })
        assertEquals(listOf(1, 1), short.samples.map { it.seconds })
    }

    @Test fun aLongSessionCanCrossTwoMidnightsWithoutMergingRepeatedClockLabels() {
        val session = record("23:58,00:02,00:02,00:07", seconds = 25 * 3600)
        assertEquals(listOf(240, 86_400, 300, 3060), session.samples.map { it.seconds })
        assertEquals(start + DAY + 4 * MINUTE, session.samples[2].at)
        assertEquals(25 * 3600, session.samples.sumOf { it.seconds })
        assertEquals(listOf(1.25, 2.25, 3.25, 4.25), session.samples.map { it.importedMotion })
    }

    @Test fun aFortyEightHourExportCanReachTheFourthCalendarDateWhenTheClockMovesForward() {
        val zone = ZoneId.of("America/New_York")
        val at = LocalDate.of(2026, 3, 6).at(23 * 60 + 40, zone)
        val header = "Id,Tz,From,To,Hours,23:40,23:50,00:05,23:40,00:00,03:00,23:58,00:06,Event"
        val pulse = at + 2848 * MINUTE
        val row = "$at,$zone,,${at + MAX_NIGHT},48,1,2,3,4,5,6,7,8,HR:$pulse:62"
        val session = read("$header\n$row").single()
        assertEquals(LocalDate.of(2026, 3, 9), session.night.date)
        val times = listOf(0, 10, 25, 1440, 1460, 1580, 2838, 2846, 2880)
        assertEquals(times.dropLast(1).map { at + it * MINUTE }, session.samples.map { it.at })
        assertEquals(times.zipWithNext { a, b -> (b - a) * 60 }, session.samples.map { it.seconds })
        assertEquals(8.0, session.samples.last().importedMotion)
        assertEquals(62, session.samples.last().bpm)
        assertTrue(session.samples.dropLast(1).all { it.bpm == null })
    }

    @Test fun aMidnightRollbackCanPutLaterMeasurementsOnThePreviousCalendarDate() {
        val zone = ZoneId.of("America/St_Johns")
        val at = LocalDate.of(2010, 11, 7).at(0, zone)
        val header = "Id,Tz,From,To,Hours,00:00,23:15,23:45,00:02,01:00"
        val session = read("$header\n$at,$zone,,${at + 3 * HOUR},3,1,2,3,4,5").single()
        assertEquals(listOf(0, 15, 45, 62, 120).map { at + it * MINUTE }, session.samples.map { it.at })
        assertEquals(listOf(900, 1800, 1020, 3480, 3600), session.samples.map { it.seconds })
    }

    @Test fun aMissingCalendarDateDoesNotMoveSubsequentMotionOrNoiseReadings() {
        val zone = ZoneId.of("Pacific/Apia")
        val at = LocalDate.of(2011, 12, 29).at(1420, zone)
        val header = "Id,Tz,From,To,Hours,23:40,23:59,00:01,08:00,23:40,00:02"
        val end = at + 25 * HOUR
        val session = read("$header\n$at,$zone,,$end,25,1,2,3,4,5,6\n,,,,,6,5,4,3,2,1").single()
        assertEquals(LocalDate.of(2012, 1, 1), session.night.date)
        assertEquals(listOf(0, 19, 21, 500, 1440, 1462).map { at + it * MINUTE }, session.samples.map { it.at })
        assertEquals(listOf(19, 2, 479, 940, 22, 38).map { it * 60 }, session.samples.map { it.seconds })
        assertEquals((1..6).map(Int::toDouble), session.samples.map { it.importedMotion })
        assertEquals((6 downTo 1).map(Int::toDouble), session.samples.map { it.importedNoise })
    }

    @Test fun subMinuteRepeatedHeadingsStayInOrderWithAHalfHourClockChange() {
        val zone = ZoneId.of("Australia/Lord_Howe")
        val at = LocalDate.of(2026, 4, 5).at(105, zone) + 12_345
        val header = "Id,Tz,From,To,Hours,01:45,01:59:59,01:30,01:45,01:45:03,02:02"
        val entry = read("$header\n$at,$zone,,${at + HOUR},1,11,12,13,14,15,16").single()
        val seconds = listOf(0, 886, 887, 1787, 1790, 2807, 3600)
        assertEquals(seconds.dropLast(1).map { at + it * 1000 }, entry.samples.map { it.at })
        assertEquals(seconds.zipWithNext { a, b -> b - a }, entry.samples.map { it.seconds })
        assertEquals((11..16).map(Int::toDouble), entry.samples.map { it.importedMotion })
    }

    @Test fun readingsShareAFilterOnlyWhenThereAreOtherEventsToReview() {
        val at = start + MINUTE
        val entry = record("", "PAUSE:$at", "HR:$start:60", "REM_OTHER:$at", "HR:$at:55", "HR:$at:0")
        val index = EventIndex(entry.events.reversed())
        val readings = index.forFilter("Imported readings")
        val others = index.forFilter("Other events")
        assertEquals(listOf("HR:$start:60", "HR:$at:55"), readings.map { it.note })
        assertEquals(setOf("PAUSE:$at", "REM_OTHER:$at", "HR:$at:0"), others.map { it.note }.toSet())
        assertEquals(EventType.PAUSE.label, others.first { it.type == EventType.PAUSE }.importedLabel())
        assertTrue(others.importedStages().isEmpty())
        for (events in listOf(others, readings)) {
            assertEquals(listOf("All"), EventIndex(events).choices)
        }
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

    @Test fun readingsBeforeTheFirstMotionBinKeepTheirTimesAndLeaveGapsOnTheChart() {
        val session = record("00:03,00:06",
            "HR:${start + 5 * MINUTE}:70", "SPO2:${start + MINUTE + 100}:96",
            "HR:${start + MINUTE + 900}:60", "HR:${start + MINUTE + 100}:64",
            "RR:${start + 299_999}:14", "HR:${start + 600_000}:66")
        val samples = session.samples
        assertEquals(listOf(60L, 299L, 300L, 480L), samples.map { (it.at - start) / 1000 })
        assertEquals(listOf(1, 1, 180, 120), samples.map { it.seconds })
        assertEquals(listOf(null, null, 1.25, 2.25), samples.map { it.importedMotion })
        assertEquals(listOf(62, null, 70, 66), samples.map { it.bpm })
        assertEquals(listOf(96, null, null, null), samples.map { it.oxygen })
        assertEquals(listOf(null, 14, null, null), samples.map { it.breaths })
        assertEquals(65, session.night.avgBpm)
        assertEquals(6, session.events.size)
        assertTrue(samples.all { it.phase == Phase.UNKNOWN })
        val report = SensorReport(session)
        assertEquals(298, report.gapSec)
        assertNull(report.indexAt(start + 61_000))
        assertEquals(1, report.indexAt(start + 299_999))
        assertEquals(2, report.indexAt(start + 300_000))
        assertEquals(1, report.trace(SignalMetric.OXYGEN).shared(report.trace(SignalMetric.HEART)))
        assertEquals(0, report.trace(SignalMetric.OXYGEN).shared(report.trace(SignalMetric.IMPORT_MOTION)))
    }

    @Test fun readingsInsideAndAfterAGapAreNeverAssignedToAnEarlierMotionBin() {
        val night = Night(start, start + 90_900, source = Source.SLEEP_AS_ANDROID)
        val motion = listOf(Sample(start, 15, Phase.UNKNOWN, importedMotion = 3.0),
            Sample(start + 40_000, 15, Phase.UNKNOWN, importedMotion = 2.0))
        val events = listOf(15_000L, 39_999L, 40_000L, 55_000L, 89_800L, 90_900L).mapIndexed { index, offset ->
            val at = start + offset
            Event(at, EventType.IMPORT, "HR:$at:${60 + index * 2}")
        }
        val session = importedSession(night, motion, events).checked()
        assertEquals(listOf(0L, 15L, 39L, 40L, 55L, 89L), session.samples.map { (it.at - start) / 1000 })
        assertEquals(listOf(null, 60, 62, 64, 66, 69), session.samples.map { it.bpm })
        assertEquals(listOf(15, 1, 1, 15, 1, 1), session.samples.map { it.seconds })
        assertEquals(events, session.events)
        assertEquals(65, session.night.avgBpm)
        assertEquals(56, SensorReport(session).gapSec)
    }

    @Test fun emptySourceColumnsDoNotTurnOneHeartReadingIntoSeveralMinutesOfCoverage() {
        val at = start + 153_400
        val csv = "Id,Tz,From,To,23:58,00:00,00:02,00:04,00:06,Event\r\n" +
            "$start,UTC,,${start + 10 * MINUTE},0,,-1,NaN,3.0,HR:$at:72\r\n" +
            ",,,,1,,-1,0,2.0,\r\n"
        val item = read(csv).single()
        val report = SensorReport(item)
        assertEquals(listOf(0L, 153L, 360L, 480L), item.samples.map { (it.at - start) / 1000 })
        assertEquals(listOf(120, 1, 120, 120), item.samples.map { it.seconds })
        assertEquals(listOf(0.0, null, null, 3.0), item.samples.map { it.importedMotion })
        assertEquals(listOf(1.0, null, 0.0, 2.0), item.samples.map { it.importedNoise })
        assertEquals(72, item.samples[1].bpm)
        assertEquals(at, item.events.single().at)
        assertEquals(239, report.gapSec)
        assertNull(report.indexAt(start + 120_000))
        assertNull(report.indexAt(start + 154_000))
        assertNull(report.indexAt(start + 359_999))
        assertEquals(0, report.trace(SignalMetric.HEART).shared(report.trace(SignalMetric.IMPORT_NOISE)))
    }

    @Test fun validVitalLimitsAreInclusiveAndOutOfRangeValuesStayAsEventsOnly() {
        for (kind in Vital.entries) {
            val low = kind.range.first
            val high = kind.range.last
            fun event(value: String) = Event(start, EventType.IMPORT, "${kind.name.lowercase()}:$start:$value")
            assertEquals(Observation(start, kind, low), event("$low").observation())
            assertEquals(Observation(start, kind, high), event("$high").observation())
            assertEquals(Observation(start, kind, low + 1), event("$low,5").observation())
            for (value in listOf("${low - 0.1}", "${high + 0.1}", "Infinity", "NaN", "", "4:2")) {
                assertNull(event(value).observation())
            }
        }
    }

    @Test fun aStageRequiresAMatchingPairAndAtLeastOneWholeSecond() {
        fun mark(offset: Long, label: String) = Event(start + offset, EventType.IMPORT, "$label:${start + offset}")
        val events = listOf(mark(0, "LIGHT_START"), mark(999, "LIGHT_END"), mark(1800, "LIGHT_END"),
            mark(2000, "DEEP_START"), mark(2100, "REM_START"), mark(3000, "DEEP_END"), mark(3100, "REM_END"))
        assertEquals(listOf(StageInterval(ImportedStage.REM, start + 2100, start + 3100)), events.reversed().importedStages())
        assertEquals("REM ended", events.last().importedLabel())
        for ((name, label) in listOf("ALARM_EARLIEST" to "Wake window opened",
            "ALARM_LATEST" to "Scheduled alarm time", "ALARM_DISMISS" to "Alarm dismissed")) {
            assertEquals(label, mark(0, name).importedLabel())
        }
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
