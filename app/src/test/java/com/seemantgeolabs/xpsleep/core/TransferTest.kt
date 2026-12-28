package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId

class TransferTest {
    private val start = Instant.parse("2026-11-01T06:30:20Z").toEpochMilli()
    private val sample = Night(start, start + HOUR, zone = "America/New_York")
    private val header = "Id,Tz,From,To,Hours,Rating,Comment"

    private fun read(csv: String) = buildList { SleepCsv.read(csv.byteInputStream(), ::add) }

    private fun write(night: Night): String {
        val stream = ByteArrayOutputStream()
        SleepCsv.write(listOf(night), stream)
        return stream.toString("UTF-8")
    }

    @Test fun repeatedHourKeepsTheTimestampOfTheSecondOccurrenceAndTheRightMotionBins() {
        val csv = "$header,1:30,01:35,01:40\n" +
            "$start,America/New_York,1.11.2026 1:30,1.11.2026 1:45,0.25,5,#nap,3,8,6"
        val record = read(csv).single()
        assertEquals(start, record.night.start)
        assertEquals(start + 880_000, record.night.end)
        assertEquals(880, record.night.sleepSec)
        assertEquals(listOf(280, 300, 300), record.samples.map { it.seconds })
        assertEquals(listOf(3.0, 8.0, 6.0), record.samples.map { it.importedMotion })
        assertEquals("saa-$start", record.night.id)
    }

    @Test fun repeatedWakeHourUsesDurationAndNeverChangesAnExplicitInstant() {
        val row = "$header\n0,America/New_York,1.11.2026 00:30,"
        val end = start - 20_000
        val late = read(row + "1.11.2026 1:30,2,0,").single().night
        val early = read(row + "1.11.2026 1:30,1,0,").single().night
        assertEquals(end, late.end)
        assertEquals(end - HOUR, early.end)
        assertEquals(early, read(row + "2026-11-01T05:30:00Z,2,0,").single().night)
        assertEquals(early, read(row + "${end - HOUR},2,0,").single().night)
        assertEquals(early, read(row + "1.11.2026 1:30,,0,").single().night)
        assertEquals(early, read(row + ",1,0,").single().night)
    }

    @Test fun originalAlarmAndAdjustmentSurviveEveryTransferWithoutChangingSleepTime() {
        val data = "$header,Sched,LenAdjust,Geo\n" +
            "$start,America/New_York,1.11.2026 01:30,1.11.2026 01:50,0.25,4,Note,1.11.2026 01:55,\"-1,5\",location"
        val night = read(data).single().night
        assertEquals(start - 20_000 + 25 * MINUTE, night.importedScheduledAt)
        assertEquals(-1.5, requireNotNull(night.importedLengthAdjustment), 0.0)
        assertEquals(900, night.sleepSec)
        val csv = write(night)
        assertFalse(csv.contains("location"))
        assertEquals(night, read(csv).single().night)
        assertEquals(night, json.decodeFromString<Night>(json.encodeToString(night)).checked())
        for (bad in listOf(0L, 4_102_444_800_001L)) invalid { night.copy(importedScheduledAt = bad).checked() }
        for (valid in listOf(1L, 4_102_444_800_000L)) night.copy(importedScheduledAt = valid).checked()
        invalid { night.copy(importedLengthAdjustment = Double.NaN).checked() }
        assertNull(read(data.replace("1.11.2026 01:55", "-1")).single().night.importedScheduledAt)
    }

    @Test fun unicodeCapsNeverCutAnEmojiInHalf() {
        val prefix = "a".repeat(39)
        assertEquals(prefix, parseTags("$prefix🌙").single())
        assertEquals(prefix, hashtags("#$prefix🌙").single())
        assertEquals("$prefix🌙", "$prefix🌙🌙".limitedTo(41))
        assertEquals("", "🌙".limitedTo(0))
        assertEquals("", "".limitedTo(40))
        assertEquals("अ", "अ".limitedTo(1))
    }

    @Test fun datedAndNumericRowsUseDocumentedFallbacksAndIncludeTheOriginalEventText() {
        val events = listOf("TRACKING_STOPPED_BY_USER", "LUCID_CUE", "ALARM", "ALARM_STARTED", "SNORING",
            "SNORE", "AWAKE", "PAUSE", "PAUSED", "RESUME", "RESUMED", "ALARM_SNOOZE_AFTER_KILL")
        val labels = events.map { "$it:$start:0" }
        val csv = "$header${",Event".repeat(events.size)}\n${start / 1000},,,${start + HOUR},1,0,," +
            labels.joinToString(",")
        val item = read(csv).single()
        assertEquals(ZoneId.systemDefault().id, item.night.zone)
        assertEquals(labels, item.events.map { it.note })
        assertEquals(listOf(EventType.STOP, EventType.DREAM, EventType.ALARM, EventType.ALARM, EventType.SNORE,
            EventType.SNORE, EventType.WAKE, EventType.PAUSE, EventType.PAUSE, EventType.RESUME, EventType.RESUME,
            EventType.SNOOZE), item.events.map { it.type })
        assertEquals(4.75, read("$header\n0,UTC,2026-11-01 0:00,$start,1,4.75,").single().night.rating, 0.0)
    }

    @Test fun invalidRecordReportsItsNumberAndStagingIsRemoved() {
        val first = "$header\r\n$start,UTC,,${start + HOUR},1,4,\"Line 1\r\nLine 2\""
        val dir = Files.createTempDirectory("xp-invalid").toFile()
        try {
            for (bad in listOf("0,UTC,,,1,4,", "$start,UTC,,$start,0,0,", "$start,badZone,,,1,0,",
                "$start,UTC,,${start + MAX_NIGHT + 1},0,0,", "$start,UTC,,,1,5.1,")) {
                val exception = assertThrows(IllegalArgumentException::class.java) {
                    Archive.prepare("$first\n$header\n$bad".byteInputStream(), dir)
                }
                assertTrue(exception.message.orEmpty().contains("record 2"))
                assertTrue(dir.listFiles().orEmpty().isEmpty())
            }
        } finally { dir.deleteRecursively() }
        invalid { read(first + "\n$header") }
        invalid { read(header) }
    }

    @Test fun csvRejectsInvalidEncodingAndOversizeFinalFieldWithoutAClosingNewline() {
        val input = "$header\n$start,UTC,,,1,5,".toByteArray() + byteArrayOf(0xc3.toByte(), 0x28)
        assertThrows(IOException::class.java) { SleepCsv.read(input.inputStream()) { fail("Damaged text was accepted") } }
        val prefix = "$header,Ignored\n$start,UTC,,,1,4,Note,"
        assertEquals("Note", read(prefix + "x".repeat(65_536)).single().night.note)
        invalid { read(prefix + "x".repeat(65_537)) }
        invalid { read(prefix + "one\"two") }
        invalid { read(prefix + "\"one\"two") }
        invalid { read(prefix + "\"one") }
        invalid { read(prefix + ",".repeat(20_000)) }
        assertEquals(1, read(prefix + "\"ok\"  ").size)
    }

    @Test fun spreadsheetRoundTripPreservesUnusualTagListsAndHonorsEdits() {
        for (tags in listOf(listOf("A, B", "Tag #2", "🏕️"), listOf("Tea", "Tea", "tea"), listOf(" x "))) {
            val original = sample.copy(tags = tags, note = "\t=5", dream = "'a\n\"b\"")
            val text = write(original)
            assertEquals(original, read(text).single().night)
            val changed = text.replace("\"${tags.joinToString(", ")}\"", "\"Day shift\"")
            assertEquals(listOf("Day shift"), read(changed).single().night.tags)
        }
        val normal = sample.copy(tags = listOf("Tea", "गहरी नींद"))
        assertEquals(normal, read(write(normal)).single().night)
    }

    @Test fun invalidSpreadsheetStructureFailsBeforeItCanChangeTheJournal() {
        val csv = write(sample)
        val row = csv.substringAfter("\r\n")
        val fields = csv.substringBefore("\r\n")
        for (text in listOf(" ", fields.replace("dream", "note") + "\n" + row,
            fields.replace("dream", "other") + "\n" + row, fields + "\n" + row.substringBeforeLast(','),
            fields + "\n" + row.replaceFirst("\"1\"", "\"2\""), csv.replace("\"false\"", "\"maybe\""))) {
            invalid { read(text) }
        }
        assertEquals(sample, read("\uFEFF\r\n$csv").single().night)
    }
}
