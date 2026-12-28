package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class CoreTest {
    private val zone = ZoneId.of("Europe/Prague")
    private val monday = LocalDate.of(2026, 12, 28)
    private val start = monday.at(23 * 60, zone)
    private val night = Night(start, start + 8 * HOUR, zone = zone.id)

    @Test fun weeklyScheduleSurvivesSkippingTheOnlySelectedDay() {
        val weekly = Alarm(days = 1, minute = 420)
        assertEquals(monday.plusDays(7).at(420, zone), weekly.next(start, zone))
        val skipped = weekly.copy(skipDay = monday.plusDays(7).toEpochDay())
        assertEquals(monday.plusDays(14).at(420, zone), skipped.next(start, zone))
    }

    @Test fun smartDismissalDoesNotScheduleSameAlarmAgain() {
        val due = monday.at(420, zone)
        val weekly = Alarm(days = 127).consumed(due, zone)!!
        assertEquals(monday.plusDays(1).at(420, zone), weekly.next(due - 10 * MINUTE, zone))
        assertFalse(Alarm().consumed(due)!!.enabled)
    }

    @Test fun daylightSavingAndOneTimeExpiry() {
        val spring = LocalDate.of(2026, 3, 29)
        val a = Alarm(minute = 150).prepared(spring.at(0, zone), zone)
        val due = a.next(spring.at(0, zone), zone)!!
        assertEquals(210, due.local(zone).toLocalTime().minutes())
        assertNull(a.next(due, zone))
        val fall = ZonedDateTime.parse("2026-10-25T02:30+02:00[Europe/Prague]").toInstant().toEpochMilli()
        assertEquals(fall, Alarm(minute = 150).next(fall - 1000, zone))
    }

    @Test fun snoozesShortenAndStopAndCheckIsOneTime() {
        val a = Alarm(shorten = true, snoozeMin = 5, snoozes = 2, checkMin = 8)
        val s1 = a.followUp(start, true)!!
        val s2 = s1.followUp(s1.fixed!!, true)!!
        assertEquals(start + 9 * MINUTE, s2.fixed)
        assertNull(s2.followUp(start, true))
        val check = s2.followUp(start, false)!!
        assertNull(check.followUp(start, false))
        assertNull(check.followUp(start, true))
    }

    @Test fun movementsOnlyWakeInsideWindowWithEnoughHistory() {
        val due = Due(Alarm(smartMin = 15), start + HOUR)
        val time = due.at - 5 * MINUTE
        val samples = (6 downTo 1).map { Sample(time - it * 30_000, 30, if (it > 2) Phase.QUIET else Phase.MOVING) }
        assertTrue(Analysis.smartWake(due, time, samples))
        assertFalse(Analysis.smartWake(due, time - HOUR, samples))
        assertFalse(Analysis.smartWake(due, time, samples.takeLast(3)))
        assertFalse(Analysis.smartWake(due, time, samples.dropLast(1) + samples.last().copy(phase = Phase.UNKNOWN)))
    }

    @Test fun noSleepIsInventedForInterruptedOrUnmeasuredPeriods() {
        val run = Running(start, Preferences())
        val result = Analysis.finish(run, start + 4 * MINUTE, listOf(
            Sample(start, 60, Phase.PAUSED), Sample(start + MINUTE, 60, Phase.QUIET),
            Sample(start + 2 * MINUTE, 60, Phase.UNKNOWN),
        ), emptyList())
        assertEquals(60, result.night.sleepSec)
        assertEquals(120, result.night.unknownSec)
        assertEquals(60, result.night.latencySec)
        assertNull(Analysis.finish(run, start + HOUR, emptyList(), emptyList()).night.score())
        assertEquals(Phase.UNKNOWN, Analysis.classify(Sample(start, 30, Phase.UNKNOWN), emptyList(), Preferences()).phase)
    }

    @Test fun trimPreservesTheObservedClockAndRemovesOutsideMarkers() {
        val original = Session(night, listOf(Sample(start, 180, Phase.QUIET)),
            listOf(Event(start, EventType.NOTE), Event(start + MINUTE, EventType.WAKE)))
        val result = Analysis.trim(original, start + MINUTE, start + 2 * MINUTE).checked()
        assertEquals(60, result.samples.single().seconds)
        assertEquals(EventType.WAKE, result.events.single().type)
        assertEquals(60, result.night.sleepSec)
    }

    @Test fun bedtimeMeansWrapAndMissingDaysAreNotSleepDebt() {
        assertEquals(0, Trends.clockMean(listOf(23 * 60, 60)))
        assertEquals(10, Trends.distance(5, 1435))
        val n = night.copy(sleepSec = 420 * 60)
        val nap = Night(night.end + HOUR, night.end + 90 * MINUTE, zone = zone.id, nap = true)
        val trends = Trends(listOf(n, nap), 480, 7, n.date)
        assertEquals(30, trends.debt)
        assertEquals(450, trends.average)
        assertEquals(1, trends.logged.size)
    }

    @Test fun heartRateContactAndOxygen() {
        val heart = BioSignals.heart(byteArrayOf(0x10, 65, 0, 4, 0, 2))!!
        assertEquals(65, heart.bpm)
        assertEquals(listOf(1000, 500), heart.intervals)
        assertEquals(73, BioSignals.heart(byteArrayOf(1, 73, 0))!!.bpm)
        assertNull(BioSignals.heart(byteArrayOf(4, 50)))
        assertNull(BioSignals.heart(byteArrayOf(1, 50)))
        assertEquals(20, BioSignals.rmssd(listOf(800, 820, 800)))
        assertEquals(98, BioSignals.oximeter(byteArrayOf(0, 98, 0, 66, 0))!!.oxygen)
        assertEquals(98, BioSignals.oximeter(byteArrayOf(0, 0xd4.toByte(), 0xf3.toByte(), 66, 0))!!.oxygen)
        assertNull(BioSignals.oximeter(byteArrayOf(0, -1, 7, -1, 7)))
    }

    @Test fun sonarRejectsSilenceAndDetectsMovingEchoAndPeriodicMotion() {
        val sonar = Sonar(19_000)
        assertNull(sonar.process(ShortArray(Sonar.FRAME)).movement)
        val probe = sonar.probe()
        repeat(30) { assertEquals(0, sonar.process(probe).movement) }
        val echo = ShortArray(Sonar.FRAME) { (probe[it] + 900 * cos(2 * PI * 19_000 * it / Sonar.RATE)).toInt().toShort() }
        assertTrue(sonar.process(echo).movement!! > 10)
        val envelope = DoubleArray(750) { 2000 + 20 * sin(2 * PI * 0.25 * it / 25) }
        assertEquals(15, respiration(envelope, 25))
        assertNull(respiration(DoubleArray(750) { 200.0 }, 25))
    }

    @Test fun csvRoundTripPreservesTextAndNeutralizesFormulas() {
        val notes = listOf("=1+1", "+sum(A1)", "@test", "'already quoted", " \t=1", "Line one,\r\n\"two\" 🌙")
        val nights = notes.mapIndexed { i, note -> night.copy(
            start = start + i, end = night.end + i, id = newId(), tags = listOf("Late meal", "गहरी नींद"), note = note, rating = 4.75,
        ) }
        val out = ByteArrayOutputStream()
        SleepCsv.write(nights, out)
        assertTrue(out.toString("UTF-8").contains("\"'=1+1\""))
        val restored = mutableListOf<Night>()
        SleepCsv.read(out.toByteArray().inputStream()) { restored.add(it.night) }
        assertEquals(nights, restored)
    }

    @Test fun urbandroidTwoAndThreeRowRecordsWithRepeatedHeaders() {
        val csv = """
            Id,Tz,From,To,Sched,Hours,Rating,Comment,Framerate,Snore,Noise,Cycles,DeepSleep,LenAdjust,Geo,23:00,03:00,Event
            "$start","Europe/Prague","28. 12. 2026 23:00","29. 12. 2026 7:00",,7.50,4.25,"Tea, milk #tea #read",,55,2.2,4,0.35,0,,0.25,1.5,AWAKE_START:${start + MINUTE}
            ,,,,,,,,,,,,,,,1.0,2.0,
            Id,Tz,From,To,Sched,Hours,Rating,Comment,Framerate,Snore,Noise,Cycles,DeepSleep,LenAdjust,Geo
            "0","Asia/Kolkata","29. 12. 2026 15:00","29. 12. 2026 15:30",,0.5,0,"#nap",,-1,-1,-1,-2,0,
        """.trimIndent()
        val rows = mutableListOf<Session>()
        SleepCsv.read(("\uFEFF" + csv).byteInputStream()) { rows.add(it) }
        assertEquals(2, rows.size)
        assertEquals(7 * 3600 + 1800, rows.first().night.sleepSec)
        assertEquals(4.25, rows.first().night.rating, 0.001)
        assertEquals(listOf("tea", "read"), rows.first().night.tags)
        assertEquals(2.0, rows.first().samples.last().importedNoise!!, 0.01)
        assertEquals(EventType.WAKE, rows.first().events.single().type)
        assertTrue(rows.last().night.nap)
    }

    @Test fun archiveRoundTripAndCleanup() {
        val dir = Files.createTempDirectory("xp").toFile()
        try {
            val clip = File(dir, "a.wav")
            Wav.save(clip, ShortArray(1000) { it.toShort() })
            val event = Event(start, EventType.SNORE, clip = "a", confidence = 86)
            val item = Session(night.copy(clipCount = 1), listOf(Sample(start, 30, Phase.QUIET)), listOf(event))
            val info = BackupInfo(records = 1, preferences = Preferences(), alarms = listOf(Alarm()), audio = true)
            val out = ByteArrayOutputStream()
            Archive.write(out, info, sequenceOf(item)) { clip }
            Archive.prepare(out.toByteArray().inputStream(), dir).use {
                assertEquals(info, it.info)
                assertEquals(item, it.session(it.nights.single()))
                assertArrayEquals(clip.readBytes(), it.clip("a").readBytes())
            }
            assertEquals(1, dir.listFiles()!!.size)
        } finally { dir.deleteRecursively() }
    }

    @Test fun invalidFilesNeverLeaveStagingData() {
        val dir = Files.createTempDirectory("xp").toFile()
        try {
            val out = ByteArrayOutputStream()
            ZipOutputStream(out).use {
                it.putNextEntry(ZipEntry("manifest.json"))
                it.write(json.encodeToString(BackupInfo(records = 1, preferences = Preferences(), alarms = emptyList(), audio = true)).toByteArray())
                it.closeEntry()
                it.putNextEntry(ZipEntry("clips/../../bad.wav"))
                it.write(byteArrayOf(1))
                it.closeEntry()
            }
            for (data in listOf(out.toByteArray(), "unknown".toByteArray(), "Id,From,To\n\"".toByteArray())) {
                assertTrue(runCatching { Archive.prepare(data.inputStream(), dir) }.isFailure)
                assertTrue(dir.listFiles()!!.isEmpty())
            }
        } finally { dir.deleteRecursively() }
    }
}
