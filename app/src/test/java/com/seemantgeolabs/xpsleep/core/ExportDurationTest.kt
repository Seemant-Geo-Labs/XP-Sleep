package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ExportDurationTest {
    private val start = Instant.parse("2026-12-05T23:58:00Z").toEpochMilli()
    private val header = "Id,Tz,From,To,Hours,LenAdjust,Comment"

    private fun csv(value: String, hours: String = "8.000", to: String = "${start + 8 * HOUR}") =
        "$header\n$start,UTC,,$to,$hours,\"$value\",#tea"

    private fun read(text: String) = buildList { SleepCsv.read(text.byteInputStream()) { add(it.night) } }.single()

    @Test fun settlingAndAwakeMinutesChangeOnlySleepTime() {
        for (deduction in listOf(1, 2, 60, 479, 480)) {
            val night = read(csv(" -$deduction "))
            assertEquals(start, night.start)
            assertEquals(start + 8 * HOUR, night.end)
            assertEquals((480 - deduction) * 60, night.sleepSec)
            assertEquals(-deduction.toDouble(), requireNotNull(night.importedLengthAdjustment), 0.0)
            assertTrue(night.importedAdjustmentApplied)
            assertTrue(night.hasSleepEstimate)
            assertEquals(0, night.unknownSec)
        }
        assertEquals(75, read(csv("-120")).efficiency)
        assertEquals(0, read(csv("-480")).score())
    }

    @Test fun manualMarkersFractionalValuesAndOutOfRangeMinutesAreNeverDeducted() {
        for (token in listOf("-1.0", "-1,0", "-1.5", "-2.00", "1", "0", "-0", "-481", "-2147483648",
                "-2147483649", "3.4E9", "  ", "NaN", "-Infinity", "-1 hour")) {
            val night = read(csv(token))
            assertEquals(token, 8 * 3600, night.sleepSec)
            assertFalse(token, night.importedAdjustmentApplied)
        }
        assertEquals(-1.0, read(csv("-1.0")).importedLengthAdjustment)
        assertEquals(-1.5, read(csv("-1,5")).importedLengthAdjustment)
        assertNull(read(csv("NaN")).importedLengthAdjustment)
        assertNull(read(csv("")).importedLengthAdjustment)
    }

    @Test fun roundedTimesUseHoursAndDisagreementsDoNotSubtractAwakeTimeTwice() {
        for (seconds in listOf(-59, 0, 59)) {
            val night = read(csv("-20", to = "${start + 8 * HOUR + seconds * 1000}"))
            assertTrue(night.importedAdjustmentApplied)
            assertEquals(460 * 60, night.sleepSec)
        }
        for (seconds in listOf(-60, 60)) {
            val night = read(csv("-20", to = "${start + 8 * HOUR + seconds * 1000}"))
            assertFalse(night.importedAdjustmentApplied)
            assertEquals(minOf(night.totalSec, 8 * 3600), night.sleepSec)
        }
        assertEquals(450 * 60, read(csv("-30", "7.5")).sleepSec)
        assertEquals(450 * 60, read(csv("-30", "")).sleepSec)
        assertEquals(450 * 60, read(csv("-30", to = "")).sleepSec)
        assertEquals(0, read(csv("-2880", "48", "")).sleepSec)
    }

    @Test fun theOriginalColumnSurvivesRoundTripsAndLegacySummariesKeepTheirSavedSleep() {
        val night = read(csv("-12"))
        val output = ByteArrayOutputStream()
        SleepCsv.write(listOf(night), output)
        val text = output.toString("UTF-8")
        assertEquals(night, read(text))
        assertEquals(night, json.decodeFromString<Night>(json.encodeToString(night)).checked())
        val lines = text.trim().lines()
        val index = lines.first().split(',').indexOf("imported_adjustment_applied")
        assertTrue(index >= 0)
        val old = lines.joinToString("\n") { row ->
            row.split(',').filterIndexed { column, _ -> column != index }.joinToString(",")
        }
        assertEquals(night.copy(importedAdjustmentApplied = false), read(old))
        val invalid = lines.last().split(',').toMutableList()
        invalid[index] = "yes"
        assertThrows(IllegalArgumentException::class.java) { read(lines.first() + "\n" + invalid.joinToString(",")) }
    }

    @Test fun aSummaryCannotClaimAnImpossibleDeduction() {
        val night = read(csv("-30"))
        val bad = listOf(night.copy(source = Source.TRACKED), night.copy(unknownSec = 1),
            night.copy(sleepSec = night.sleepSec + 60), night.copy(sleepSec = night.sleepSec - 60),
            night.copy(end = start + MAX_NIGHT, sleepSec = 1, importedLengthAdjustment = -2880.0))
        val numbers = listOf(null, 0.0, 1.0, -0.5, -30.5, -2881.0, Double.NEGATIVE_INFINITY, Double.NaN)
        for (item in bad + numbers.map { night.copy(importedLengthAdjustment = it) }) {
            assertThrows(IllegalArgumentException::class.java) { item.checked() }
        }
        assertSame(night, night.checked())
    }

    @Test fun zippedHistoryAndAFullBackupKeepTheSameDurationAndTimeline() {
        val stream = ByteArrayOutputStream()
        val line = csv("-15").replace("Comment", "Comment,Event,Event") +
            ",AWAKE_START:$start,AWAKE_END:${start + 15 * MINUTE}"
        ZipOutputStream(stream).use { zip ->
            zip.putNextEntry(ZipEntry("sleep-export.csv"))
            zip.write(line.toByteArray())
        }
        val cache = Files.createTempDirectory("xp-adjustment").toFile()
        try {
            val source = Archive.prepare(stream.toByteArray().inputStream(), cache).use { it.session(it.nights.single()) }
            assertEquals(465 * 60, source.night.sleepSec)
            assertEquals(15 * 60, source.events.importedStages().single().seconds)
            stream.reset()
            val info = BackupInfo(records = 1, preferences = Preferences(), alarms = emptyList(), audio = false)
            Archive.write(stream, info, sequenceOf(source)) { error("No audio") }
            Archive.prepare(stream.toByteArray().inputStream(), cache).use { batch ->
                assertEquals(source, batch.session(batch.nights.single()))
            }
        } finally { cache.deleteRecursively() }
    }
}
