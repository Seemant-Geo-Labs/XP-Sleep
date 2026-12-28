package com.seemantgeolabs.xpsleep.sensors

import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDate

/** Synthetic motion and Bluetooth packets over a fall-back night. No wall clock or device needed. */
class OvernightTest {
    private val start = Instant.parse("2026-11-01T03:30:00Z").toEpochMilli()
    private val prefs = Preferences(
        goalMin = 480, delayMin = 5, light = false, alarmDefaults = Alarm(smartMin = 30),
        bleAddress = "11:22:33:44:55:66", bleName = "Test strap",
        oximeter = BleSensor("Test oximeter", "11:22:33:44:55:77"),
    ).checked()
    private val alarm = prefs.goalAlarm().toAlarm(start, prefs)
    private val due = Due(alarm, requireNotNull(alarm.fixed))
    private val run = Running(start, prefs, zone = "America/New_York", goalAlarmId = alarm.id)
    private val pulse = requireNotNull(BioSignals.heart(byteArrayOf(22, 60, -10, 3, 10, 4)))
    private val plx = requireNotNull(BioSignals.oximeter(byteArrayOf(0, 97, 0, 79, 0)))
    private val oxygen = requireNotNull(BleRole.OXYGEN.reading(plx, fromHeart = false, heartSubscribed = true))
    private var elapsed = 0L
    private val sensors = SensorWindow { elapsed }
    private val history = mutableListOf<Sample>()
    private val wakeTimes = mutableListOf<Long>()

    private fun at(minute: Int) = start + minute * MINUTE

    private fun measure(moving: Boolean, strap: Boolean, phone: Boolean) {
        val time = start + elapsed
        var acceleration = if (moving) 2.0 else 0.0
        repeat(300) { tick ->
            if (phone) sensors.acceleration(acceleration, 0.0, 9.8)
            acceleration = -acceleration
            if (strap && tick % 20 == 0) sensors.pulse(pulse)
            if (tick % 50 == 0) sensors.pulse(oxygen)
            elapsed += 100
        }
        history += Analysis.classify(sensors.sample(time, 30), history, prefs)
        if (Analysis.smartWake(due, start + elapsed, history, prefs.goalMin)) wakeTimes += start + elapsed
    }

    private fun until(minute: Int, moving: Boolean = false, strap: Boolean = true, phone: Boolean = true) {
        while (elapsed < minute * MINUTE) measure(moving, strap, phone)
    }

    private fun skip(minutes: Int, paused: Boolean) {
        if (paused) history += Sample(start + elapsed, minutes * 60, Phase.PAUSED)
        elapsed += minutes * MINUTE
        sensors.discardInterval()
    }

    private fun record(): Session {
        skip(5, paused = true)
        until(150)
        skip(10, paused = true)
        until(220)
        skip(5, paused = false)
        until(292)
        sensors.lost(BleRole.PULSE)
        until(294, strap = false)
        until(295, strap = false, phone = false)
        until(300, strap = false)
        until(485)
        until(486, moving = true)
        assertTrue(wakeTimes.isEmpty())
        assertEquals(464 * 60, Analysis.estimatedSeconds(history))
        until(502)
        assertEquals(480 * 60, Analysis.estimatedSeconds(history))
        measure(moving = true, strap = true, phone = true)
        assertEquals(Phase.AWAKE, history.last().phase)
        assertEquals(listOf(at(502) + 30_000), wakeTimes)
        val wake = wakeTimes.single()
        val ringing = Ring(due, wake, smart = true)
        val markers = listOf(Event(start, EventType.START), Event(at(150), EventType.PAUSE),
            Event(at(160), EventType.RESUME), Event(at(225), EventType.GAP),
            Event(wake, EventType.ALARM, wake = ringing.wakeMark(EventType.ALARM)),
            Event(wake, EventType.DISMISS, wake = ringing.wakeMark(EventType.DISMISS)), Event(wake, EventType.STOP))
        return Analysis.finish(run, wake, history, markers)
    }

    @Test fun goalNeedsEightHoursOfRestEvenWhenTheClockRepeatsAndActivityResumesTwice() {
        val saved = record()
        val night = saved.night
        assertEquals(at(515), due.at)
        assertEquals(at(502) + 30_000, night.end)
        assertEquals(LocalDate.of(2026, 11, 1), night.date)
        assertEquals(6 * 60 + 52, night.wakeMinute)
        assertEquals(480 * 60, night.sleepSec)
        assertEquals(6 * 60, night.unknownSec)
        assertEquals(300, night.latencySec)
        assertEquals(2, night.awakeCount)
        assertEquals(WakeHistory(1, 0, 0, 750), night.wakeHistory)
        assertEquals(600, saved.pausedSeconds())
        assertEquals(900, NightReview(saved.samples).paused)
        assertEquals(QuietHrv(at(5), 20, at(502), 20), night.quietHrv)
        val trends = Trends(listOf(night), prefs.goalMin, 7, night.date)
        assertEquals(0, trends.debt)
        assertEquals(1, trends.met)
        assertEquals(480, trends.average)
    }

    @Test fun losingTheStrapKeepsOxygenAndCannotReplaceMissingActivityWithItsPulse() {
        val saved = record()
        val report = SensorReport(saved)
        assertTrue(report.absent.isEmpty())
        assertEquals(300, report.gapSec)
        assertNull(report.indexAt(at(220)))
        assertEquals(60, saved.night.avgBpm)
        assertEquals(97, saved.night.avgOxygen)
        assertNull(saved.night.snoreSec)
        assertNull(saved.night.avgBreaths)
        val disconnected = report.samples.filter { it.at in at(292) until at(300) }
        assertEquals(16, disconnected.size)
        for (sample in disconnected) {
            assertEquals(97, sample.oxygen)
            assertNull(sample.bpm)
            assertNull(sample.rmssd)
            if (sample.at in at(294) until at(295)) assertEquals(Phase.UNKNOWN, sample.phase)
            else assertTrue(sample.quiet)
        }
    }

    @Test fun localTransfersRetainTheTwoDistinctOneThirtyReadingsAndAllMissingTime() {
        val entry = record()
        val backup = ByteArrayOutputStream()
        val info = BackupInfo(records = 1, preferences = prefs, alarms = emptyList(), audio = false)
        Archive.write(backup, info, sequenceOf(entry)) { error("This session has no audio.") }
        val cache = Files.createTempDirectory("xp-overnight").toFile()
        try {
            Archive.prepare(backup.toByteArray().inputStream(), cache).use { batch ->
                assertEquals(entry, batch.session(batch.nights.single()))
            }
        } finally { cache.deleteRecursively() }
        val csv = ByteArrayOutputStream()
        SleepCsv.write(listOf(entry.night), csv)
        val summaries = buildList { SleepCsv.read(csv.toByteArray().inputStream(), ::add) }
        assertEquals(Session(entry.night), summaries.single())
        val output = ByteArrayOutputStream()
        TimelineCsv(clock = true, events = true).write(entry, output)
        val text = output.toString("UTF-8")
        assertTrue("INTERVAL,TRACKED,7200000,30000,2026-11-01T01:30:00-04:00" in text)
        assertTrue("INTERVAL,TRACKED,10800000,30000,2026-11-01T01:30:00-05:00" in text)
        assertTrue("GAP,TRACKED,13200000,300000," in text)
        for (identity in listOf(prefs.bleAddress, prefs.bleName, entry.night.id)) assertFalse(identity in text)
    }
}
