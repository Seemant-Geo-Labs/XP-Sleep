package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Synthetic rows matching the layouts in Urbandroid's CSV and Sleep Diary Core's ZIP examples. */
class ExportPrecisionTest {
    private val at = Instant.parse("2026-11-01T05:30:00Z").toEpochMilli()
    private val start = at + 10_452
    private val stop = at + 37_729
    private val header = "Id,Tz,From,To,Sched,Hours,Rating,Comment,Framerate,Snore,Noise,Cycles,DeepSleep,LenAdjust,Geo"
    private val date = "01. 11. 2026 5:30"

    private fun read(text: String): Session = buildList { SleepCsv.read(text.byteInputStream(), ::add) }.single()

    private fun short(to: String, event: String, comment: String = "") =
        "Id,Tz,From,To,Hours,Comment,5:30,5:30,5:30,Event\n" +
            "$start,UTC,$date,$to,0.010,$comment,0.0,0.1,0.0,$event"

    @Test fun aShortTestAndTheNextNightCanShareTheSameDisplayedMinute() {
        val text = short(date, "TRACKING_STOPPED_BY_USER-$stop") + "\n$header,12:00\n" +
            "$stop,UTC,$date,01. 11. 2026 12:00,,6.490,3,,10007,-1,-1,-1,-1,0,,0.0"
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("sleep-export.csv"))
            zip.write(text.toByteArray())
        }
        val cache = Files.createTempDirectory("xp-short").toFile()
        try {
            Archive.prepare(bytes.toByteArray().inputStream(), cache).use { batch ->
                assertEquals(2, batch.nights.size)
                val (one, two) = batch.nights
                val session = batch.session(one)
                assertEquals(start, one.start)
                assertEquals(stop, one.end)
                assertEquals(stop, two.start)
                assertEquals(27, one.sleepSec)
                assertEquals(listOf(9, 9, 9), session.samples.map { it.seconds })
                assertEquals(listOf(0.0, 0.1, 0.0), session.samples.map { it.importedMotion })
                assertEquals(Event(stop, EventType.STOP, "TRACKING_STOPPED_BY_USER-$stop"), session.events.single())
            }
        } finally { cache.deleteRecursively() }
    }

    @Test fun onlyAMatchingRecordingEndCanRefineAMinutePrecisionTime() {
        val note = "TRACKING_STOPPED_BY_USER:$stop"
        val earliest = start + 1000
        for (end in listOf(earliest, at + MINUTE - 1)) {
            val session = read(short(date, "TRACKING_STOPPED_BY_USER:$end,HR:$end:68"))
            assertEquals(end, session.night.end)
            assertEquals(68, session.night.avgBpm)
        }
        for (bad in listOf("HR:$stop:68", "ALARM_LATEST:$stop", "NEW_END:$stop", "",
                "TRACKING_STOPPED_BY_USER:${earliest - 1}", "TRACKING_STOPPED_BY_USER:${at + MINUTE}")) {
            assertThrows(IllegalArgumentException::class.java) { read(short(date, bad, note)) }
        }
        val exact = at + 25_000
        for (to in listOf("$date:25", "$exact", "2026-11-01T05:30:25Z")) {
            val session = read(short(to, note))
            assertEquals(exact, session.night.end)
            assertTrue(session.events.isEmpty())
        }
        assertEquals(stop, read(short("11/1/2026 5:30 AM", note)).night.end)
        assertEquals(stop, read(short(date, note).replace("0.1,0.0,$note", "0.1,$note,")).night.end)
    }

    @Test fun aStopIdentifiesTheRecordedOccurrenceOfARepeatedMinute() {
        val wall = "01. 11. 2026 1:30"
        fun local(end: Long) = read(short(date, "TRACKING_STOPPED_BY_USER:$end")
            .replace("UTC", "America/New_York").replace(date, wall)).night
        assertEquals(stop, local(stop).end)
        assertEquals(stop + HOUR, local(stop + HOUR).end)
    }

    @Test fun anEarlierStopCannotReplaceTheSecondOccurrenceOfTheEndMinute() {
        val later = start + HOUR
        val wall = "01. 11. 2026 1:30"
        val csv = short(date, "TRACKING_STOPPED_BY_USER:$stop,DEEP_START:$later,DEEP_END:${stop + HOUR}")
            .replace("UTC", "America/New_York").replace(date, wall).replaceFirst("$start,", "$later,")
        val session = read(csv)
        assertEquals(later, session.night.start)
        assertEquals(stop + HOUR, session.night.end)
        assertEquals(2, session.events.size)
        assertEquals(27, session.events.importedStages().single().seconds)
    }

    @Test fun onlyAPairedFinalBoundarySuppliesTheMissingSeconds() {
        val end = at + 10 * MINUTE
        val closed = end + 11_250
        fun imported(events: String) = read(short("01. 11. 2026 5:40", events)).night.end
        for (name in listOf("BROKEN", "LIGHT", "DEEP", "REM", "AWAKE")) {
            val begin = "${name}_START:$start"
            val finish = "${name}_END:$closed"
            assertEquals(closed, imported("$finish,$begin"))
            assertEquals(end, imported(finish))
            assertEquals(end, imported("${name}_START:${start - 1},$finish"))
            assertEquals(end, imported("$begin,${name}_END:${end - 1},$finish"))
            for (next in listOf("BROKEN_START", "AWAKE_START", "REM_START")) {
                assertEquals(end, imported("$begin,$next:$closed,$finish"))
                assertEquals(end, imported("$begin,$finish,$next:$closed"))
                assertEquals(end, imported("$begin,$finish,$next:${closed + 1}"))
            }
        }
    }

    @Test fun ambiguousAndIncompleteIntervalsCannotMoveAnEndPastTheReportedMinute() {
        val minute = at + 10 * MINUTE
        val close = minute + 38_000
        val open = "LIGHT_START:$start"
        val end = "LIGHT_END:$close"
        fun imported(fields: List<String>) = read(short("01. 11. 2026 5:40", fields.joinToString(","))).night.end
        val cases = listOf(
            listOf(open, "DEEP_START:$start", end),
            listOf(open, "BROKEN_START:$start", end, "BROKEN_END:$close"),
            listOf(open, "REM_START:${start + 1}", end),
            listOf(open, "LIGHT_END:$start", end),
            listOf(open, end, "BROKEN_END:${close + 1}"),
            listOf("LIGHT_START:${close - 999}", end),
            listOf("BROKEN_START:${close - 999}", "BROKEN_END:$close"),
        )
        for (markers in cases) {
            assertEquals(markers.toString(), minute, imported(markers))
            assertEquals(markers.toString(), minute, imported(markers.reversed()))
        }
        val change = minute + 12_000
        val consecutive = listOf(open, "LIGHT_START:$change", "LIGHT_END:$change", end)
        for (markers in listOf(consecutive, consecutive.reversed(), listOf(open, open, end, end),
                listOf("LIGHT_START:${close - 1000}", end))) {
            assertEquals(close, imported(markers))
        }
    }

    @Test fun aConflictingStageCannotExtendAStopEvenByAFewMilliseconds() {
        val late = stop + 5
        val markers = "TRACKING_STOPPED_BY_USER:$stop,DEEP_START:$start,REM_START:$start,REM_END:$late"
        val session = read(short(date, markers))
        assertEquals(stop, session.night.end)
        assertTrue(session.events.importedStages().isEmpty())
        assertFalse(session.events.any { it.at > stop })
    }

    @Test fun aLateBoundaryCanOnlyFollowAStopWithinTheSameSecondAndReportedMinute() {
        fun recorded(userStop: Long, closed: Long) = read(short(date,
            "LIGHT_START:$start,LIGHT_END:$closed,TRACKING_STOPPED_BY_USER:$userStop"))
        for (late in listOf(0, 7, 999)) {
            val result = recorded(stop, stop + late)
            assertEquals(stop + late, result.night.end)
            assertEquals(stop + late, result.events.importedStages().single().end)
        }
        for (offset in listOf(-1, 1000, 18_000)) {
            val result = recorded(stop, stop + offset)
            assertEquals(stop, result.night.end)
            assertEquals(offset < 0, result.events.importedStages().isNotEmpty())
        }
        val last = at + MINUTE - 1
        assertEquals(last, recorded(last, last + 1).night.end)
        assertEquals(stop, read(short(date, "TRACKING_STOPPED_BY_USER:$stop,REM_END:${stop + 7}")).night.end)
    }

    @Test fun endLabelsCoverTheFirstBinAndTheFinalFractionOfTheLastMinute() {
        val end = at + 10 * MINUTE + 32_789
        val text = "$header,5:33,5:35,5:40,Event,Event,Event,Event,Event\n" +
            "$start,UTC,$date,01. 11. 2026 5:40,,0.170,3,,10000,-1,2.0,1,0.5,-2,,1,2,3," +
            "LIGHT_START-$start,TRACKING_STOPPED_BY_USER-${end - 7},LIGHT_END-$end," +
            "ALARM_LATEST-${end + 1000},HR-${end + 1}-85"
        val session = read(text)
        assertEquals(end, session.night.end)
        assertEquals(492, session.night.sleepSec)
        assertEquals(listOf(169, 120, 333), session.samples.map { it.seconds })
        assertEquals(start, session.samples.first().at)
        assertEquals(listOf(1.0, 2.0, 3.0), session.samples.map { it.importedMotion })
        assertEquals(622, session.events.importedStages().single().seconds)
        assertNull(session.night.avgBpm)
        assertEquals(3, session.events.size)
    }

    @Test fun aSourceGapCanCloseInTheReportedFinalMinuteWithoutAUserStop() {
        val end = at + 10 * MINUTE + 56_999
        val row = "$header,Event,Event\n" +
            "$start,UTC,$date,01. 11. 2026 5:40,,0.180,3,,10000,-1,2.0,1,0.5,-9,," +
            "BROKEN_START-${start + MINUTE},BROKEN_END-$end"
        val record = read(row)
        assertEquals(end, record.night.end)
        assertEquals(108, record.night.sleepSec)
        assertEquals(2, record.events.size)
        assertEquals(listOf("Tracking gap started", "Tracking gap ended"), record.events.map { it.importedLabel() })
        assertTrue(record.samples.isEmpty())
    }

    @Test fun aDeepIntervalCanEndWithAnEmbeddedRemPeriodInEitherColumnOrder() {
        val rem = start + 40 * MINUTE
        val light = rem + 20 * MINUTE
        val end = light + 70_007
        val fields = listOf("DEEP_START:$start", "REM_START:$rem", "REM_END:$light", "LIGHT_START:$light",
            "DEEP_END:$light", "LIGHT_END:$end", "TRACKING_STOPPED_BY_USER:${end - 7}", "HR:${rem + 1000}:71")
        val expected = listOf(StageInterval(ImportedStage.DEEP, start, rem), StageInterval(ImportedStage.REM, rem, light),
            StageInterval(ImportedStage.LIGHT, light, end))
        for (source in listOf(fields, fields.reversed(), fields + fields.take(3))) {
            val saved = read(short("01. 11. 2026 6:31", source.joinToString(",")))
            assertEquals(source.size, saved.events.size)
            assertEquals(expected, saved.events.importedStages())
            assertEquals(end - start, expected.sumOf { it.end - it.start })
            val cursor = SensorTimeline(saved)
            assertEquals("Imported stage · Deep", cursor.activityAt(rem - 1))
            assertEquals("Imported stage · REM", cursor.activityAt(rem))
            assertEquals("Imported stage · Light", cursor.activityAt(light))
            assertNull(cursor.activityAt(end))
            val output = ByteArrayOutputStream()
            TimelineCsv(clock = false, events = false).write(saved, output)
            val rows = output.toString("UTF-8").lines().filter { ",IMPORTED_STAGE," in it }.map { it.split(",") }
            assertEquals(listOf("2400000", "1200000", "70007"), rows.map { it[4] })
            assertEquals(listOf("DEEP", "REM", "LIGHT"), rows.map { it[21] })
        }
    }

    @Test fun onlyACompleteRemSuffixWithASharedEndCanRecoverTheEarlierDeepStage() {
        fun stages(vararg values: String) = read(short("$stop", values.joinToString(","))).events.importedStages()
        val rem = start + 5000
        val deep = "DEEP_START:$start"
        val open = "REM_START:$rem"
        val end = "REM_END:$stop"
        val suffix = listOf(StageInterval(ImportedStage.REM, rem, stop))
        assertEquals(suffix, stages(deep, open, end))
        assertEquals(suffix, stages(deep, open, "DEEP_END:${stop - 1}", end))
        assertEquals(suffix, stages(deep, open, "DEEP_END:${stop - 1}", "DEEP_END:$stop", end))
        val adjacent = listOf(StageInterval(ImportedStage.DEEP, start, rem)) + suffix
        assertEquals(adjacent, stages(deep, "DEEP_END:$rem", open, end, "DEEP_END:$stop"))
        assertEquals(adjacent, stages(end, "DEEP_END:$stop", open, "DEEP_END:$rem", deep))
        assertEquals(suffix, stages("LIGHT_START:$start", open, "LIGHT_END:$stop", end))
        assertEquals(suffix, stages("DEEP_START:${rem - 999}", open, "DEEP_END:$stop", end))
        assertEquals(suffix, stages(deep, "LIGHT_START:$start", open, "DEEP_END:$stop", end))
        assertTrue(stages(deep, open, "DEEP_END:$stop").isEmpty())
        assertTrue(stages(deep, "REM_START:${stop - 999}", "DEEP_END:$stop", end).isEmpty())
        val split = listOf(StageInterval(ImportedStage.DEEP, rem - 1000, rem)) + suffix
        assertEquals(split, stages("DEEP_START:${rem - 1000}", open, "DEEP_END:$stop", end))
    }

    @Test fun overlappingTrackingGapsCannotBeDisplayedAsAContinuousSleepStage() {
        for (offset in listOf(0L, 5_000L)) {
            val markers = "DEEP_START:$start,BROKEN_START:${start + offset},BROKEN_END:${stop - 1000},DEEP_END:$stop"
            val session = read(short("$stop", markers))
            assertEquals(4, session.events.size)
            assertTrue(session.events.importedStages().isEmpty())
            assertNull(SensorTimeline(session).activityAt(stop - 2000))
        }
        val open = start + 5000
        val resume = stop - 3000
        val markers = "DEEP_START:$start,BROKEN_START:$open,DEEP_END:$open,REM_START:$resume,BROKEN_END:$resume,REM_END:$stop"
        val session = read(short("$stop", markers))
        assertEquals(listOf(StageInterval(ImportedStage.DEEP, start, open), StageInterval(ImportedStage.REM, resume, stop)),
            session.events.importedStages())
        assertNull(SensorTimeline(session).activityAt(open))
    }

    @Test fun aStageThatStartsDuringAnInterruptionNeedsANewStartAfterTheGap() {
        val interrupted = start + 3000
        val resumed = stop - 4000
        val expected = listOf(StageInterval(ImportedStage.AWAKE, resumed, stop))
        for (first in listOf(emptyList(), listOf("DEEP_START:$start"))) {
            val markers = first + listOf("BROKEN_START:$start", "LIGHT_START:$interrupted",
                "LIGHT_END:${interrupted + 2000}", "REM_START:${resumed - 3000}", "REM_END:$resumed",
                "AWAKE_START:$resumed", "BROKEN_END:$resumed", "AWAKE_END:$stop")
            for (order in listOf(markers, markers.reversed())) {
                val session = read(short("$stop", order.joinToString(",")))
                assertEquals(expected, session.events.importedStages())
                assertNull(SensorTimeline(session).activityAt(interrupted))
                assertEquals("Imported stage · Awake", SensorTimeline(session).activityAt(resumed))
                assertEquals(order.size, session.events.size)
            }
        }
        val spans = "BROKEN_START:$start,DEEP_START:$interrupted,BROKEN_END:$resumed,DEEP_END:$stop"
        assertTrue(read(short("$stop", spans)).events.importedStages().isEmpty())
        val isolated = "BROKEN_START:$start,BROKEN_END:$start,LIGHT_START:$interrupted,LIGHT_END:$stop"
        assertEquals(StageInterval(ImportedStage.LIGHT, interrupted, stop),
            read(short("$stop", isolated)).events.importedStages().single())
        val adjacent = "BROKEN_START:$start,BROKEN_END:$interrupted,BROKEN_START:$interrupted," +
            "LIGHT_START:${interrupted + 1},LIGHT_END:$resumed,BROKEN_END:$stop"
        assertTrue(read(short("$stop", adjacent)).events.importedStages().isEmpty())
    }

    @Test fun aSecondInterruptionMustEndBeforeStagesCanResume() {
        val first = start + 1000
        val inside = first + 2000
        val resume = start + 15_000
        val markers = listOf("BROKEN_START:$start", "BROKEN_START:$first", "BROKEN_END:$inside",
            "REM_START:$inside", "REM_END:${inside + 3000}", "BROKEN_END:$resume",
            "LIGHT_START:$resume", "LIGHT_END:$stop")
        for (order in listOf(markers, markers.reversed(), markers + markers)) {
            val session = read(short("$stop", order.joinToString(",")))
            val expected = listOf(StageInterval(ImportedStage.LIGHT, resume, stop))
            assertEquals(expected, session.events.importedStages())
            assertNull(SensorTimeline(session).activityAt(inside))
            assertEquals(order.size, session.events.size)
        }
        val unfinished = markers - "BROKEN_END:$resume"
        assertTrue(read(short("$stop", unfinished.joinToString(","))).events.importedStages().isEmpty())
    }

    @Test fun shorterLegacyNoiseRowsLeaveUnreportedBinsEmpty() {
        val text = "$header,5:31,5:32,5:33,5:34,5:35,5:36,Event\n" +
            "$at,UTC,$date,01. 11. 2026 5:36,,0.100,3,,10000,-1,2.0,1,0.5,0,,1,2,3,4,5,6,HR:$at:68\n"
        for (count in 3..6) {
            val readings = List(count) { 0.5 * it }
            val expected = readings + List(6 - count) { null }
            for (prefix in listOf(13, 15)) {
                val session = read(text + ",".repeat(prefix) + readings.joinToString(","))
                assertEquals(expected, session.samples.map { it.importedNoise })
                assertEquals(68, session.night.avgBpm)
                assertEquals(2.0, session.night.importedNoise)
            }
        }
        for (bad in listOf("0,1,broken", "1,2,NaN", "1,2,", "1,2,3,4,5,6,7", "-1", "-1,1234", "7,,,")) {
            assertThrows(IllegalArgumentException::class.java) { read(text + ",".repeat(13) + bad) }
        }
        val blanks = read(text + ",".repeat(13) + ",4.5,,0")
        assertEquals(listOf(null, 4.5, null, 0.0, null, null), blanks.samples.map { it.importedNoise })
        val aligned = read(text + ",".repeat(15) + "0,,,4.5")
        assertEquals(listOf(0.0, null, null, 4.5, null, null), aligned.samples.map { it.importedNoise })
        for (bad in listOf("0,NaN,2", "1,,bad", "3,Infinity", "0,HR:$at:72")) {
            assertThrows(IllegalArgumentException::class.java) { read(text + ",".repeat(15) + bad) }
        }
    }

    @Test fun completeOneAndTwoBinNoiseRowsDoNotNeedTrailingReadings() {
        for (count in 1..2) {
            val times = (1..count).joinToString(",") { "5:${30 + it}" }
            val values = (1..count).joinToString(",")
            val csv = "$header,$times\n$at,UTC,$date,01. 11. 2026 5:${30 + count},,,$count,,10000,-1,2.0,1,0.5,0,,$values\n"
            val expected = (1..count).map(Int::toDouble)
            for (prefix in listOf(13, 15)) {
                val saved = read(csv + ",".repeat(prefix) + values)
                assertEquals(expected, saved.samples.map { it.importedNoise })
                assertEquals(expected, saved.samples.map { it.importedMotion })
            }
        }
    }
}
