package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class SleepTimerTest {
    private val at = 1_798_215_600_000L
    private val full = Preferences(sonar = true, noise = true, clips = true, nudge = true, delayMin = 30,
        bleName = "Pulse", bleAddress = "11:22:33:44:55:66", lucidMin = 200, autoTrack = true, autoSound = true)
    private val timer = full.copy(timerOnly = true)
    private val run = Running(at, timer.forSession(false, false, false), tags = listOf("Book"))
    private val markers = listOf(
        Event(at, EventType.START), Event(at + 10 * MINUTE, EventType.PAUSE),
        Event(at + 30 * MINUTE, EventType.RESUME), Event(at + HOUR, EventType.NOTE, "Tea"),
        Event(at + 2 * HOUR, EventType.STOP),
    )
    private val result = Analysis.finish(run, at + 2 * HOUR, emptyList(), markers)

    @Test fun timerSnapshotNeverUsesSensorsButKeepsTheOwnersChoices() {
        assertTrue(timer.checked().timerOnly)
        assertFalse(timer.usesMic)
        assertFalse(timer.usesBluetooth)
        assertTrue(timer.requestedSignals().isEmpty())
        assertTrue(full.usesMic && full.usesBluetooth)
        for (auto in listOf(true, false)) for (nap in listOf(true, false)) {
            val profile = timer.forSession(nap, auto, auto).checked()
            assertEquals(run.prefs, profile)
            assertFalse(profile.motion || profile.light || profile.sonar || profile.detectUnlock || profile.noise)
            assertFalse(profile.clips || profile.nudge)
            assertEquals("", profile.bleAddress)
            assertEquals("", profile.bleName)
            assertEquals(0, profile.lucidMin)
            assertEquals(0, profile.delayMin)
        }
        assertEquals(full, json.decodeFromString<Preferences>(json.encodeToString(timer)).copy(timerOnly = false))
        assertFalse(json.decodeFromString<Preferences>("{}").timerOnly)
        val nap = NapSettings(50, true, 20, true)
        assertEquals(NapSettings(50, false, 0, true), nap.forSession(timer))
        assertSame(nap, nap.forSession(full))
        assertEquals(at + 50 * MINUTE, nap.forSession(timer).toAlarm(at, timer).fixed)
    }

    @Test fun aSmartNapNeedsAnActivitySourceEvenWhenLightSoundOrOxygenAreRecorded() {
        val nap = NapSettings(20, true, 10, true)
        val ambient = Preferences(motion = false, light = true, noise = true, napDefaults = nap)
        val oxygen = ambient.copy(oximeter = BleSensor("Oxygen", "11:22:33:44:55:66"))
        for (prefs in listOf(ambient, oxygen, Preferences(motion = false, light = false))) {
            val plan = nap.forSession(prefs.checked())
            assertEquals(NapSettings(20, false, 0, true), plan)
            assertEquals(at + 20 * MINUTE, plan.toAlarm(at, prefs).fixed)
        }
        for (prefs in listOf(ambient.copy(motion = true), ambient.copy(sonar = true),
                ambient.copy(bleAddress = "11:22:33:44:55:66", bleName = "Strap"))) {
            assertSame(nap, nap.forSession(prefs.checked()))
            assertEquals(at + 45 * MINUTE, nap.toAlarm(at, prefs).fixed)
        }
        assertEquals(nap, ambient.napDefaults)
    }

    @Test fun automaticStartsAlwaysLimitSensorAccessAndRegularNapsSkipSettlingAndDreamCues() {
        assertSame(full, full.forSession(false, false, false))
        assertEquals(full.copy(lucidMin = 0, delayMin = 0), full.forSession(true, false, false))
        val safe = full.copy(bleAddress = "", bleName = "", sonar = false, noise = false, clips = false, nudge = false)
        val off = full.copy(motion = false)
        assertEquals(safe, off.forSession(false, true, false).checked())
        assertEquals(safe.copy(delayMin = 0), off.forSession(false, true, true).checked())
    }

    @Test fun elapsedTimeIsOnlyTimeInBedUntilTheUserConfirmsSleep() {
        val n = result.night
        assertEquals(7200, n.totalSec)
        assertEquals(7200, n.unknownSec)
        assertEquals(0, n.sleepSec)
        assertEquals(Source.TIMER, n.source)
        assertEquals(run.tags, n.tags)
        assertTrue(n.pendingTimer)
        assertFalse(n.eligible)
        assertNull(n.efficiency)
        assertNull(n.score())
        assertEquals(20 * 60, result.pausedSeconds())
        val confirmed = result.withTimerEstimate(27)
        assertTrue(confirmed.night.eligible)
        assertFalse(confirmed.night.pendingTimer)
        assertEquals(93 * 60, confirmed.night.sleepSec)
        assertEquals(0, confirmed.night.unknownSec)
        assertEquals(n.id, confirmed.night.id)
        assertEquals(markers, confirmed.events)
        assertEquals(result, confirmed.withTimerEstimate(null))
        val csv = ByteArrayOutputStream()
        SleepCsv.write(listOf(confirmed.night), csv)
        val rows = mutableListOf<Session>()
        SleepCsv.read(csv.toByteArray().inputStream(), rows::add)
        assertEquals(confirmed.night, rows.single().night)
        assertEquals(confirmed, json.decodeFromString<Session>(json.encodeToString(confirmed)).checked())
    }

    @Test fun pausesAccountForUnmatchedMarkersAndTheEndOfTheSession() {
        val events = listOf(Event(at, EventType.RESUME), Event(at + 10_101, EventType.PAUSE),
            Event(at + 10_102, EventType.PAUSE), Event(at + 11_900, EventType.RESUME),
            Event(at + HOUR - 400, EventType.PAUSE))
        assertEquals(3602, result.copy(events = events.reversed()).pausedSeconds())
        assertEquals(0, result.copy(events = emptyList()).pausedSeconds())
        val napRun = run.copy(napMin = 30)
        val nap = Analysis.finish(napRun, at + 30 * MINUTE, listOf(Sample(at, 60, Phase.QUIET, bpm = 65)), markers)
        assertTrue(nap.night.nap)
        assertEquals(30, nap.night.goalMin)
        assertEquals(3, nap.events.size)
        assertTrue(nap.samples.isEmpty())
        assertTrue(nap.requested.isEmpty())
        assertEquals(1200, nap.pausedSeconds())
        assertEquals(1800, nap.withTimerEstimate(0).night.sleepSec)
        assertEquals(0, nap.withTimerEstimate(30).night.sleepSec)
    }

    @Test fun invalidEstimatesAndSensorDataInTimersAreRejected() {
        val n = result.night
        for (bad in listOf(Int.MIN_VALUE, -1, 121, Int.MAX_VALUE)) {
            invalid { result.withTimerEstimate(bad) }
        }
        invalid { result.copy(night = n.copy(source = Source.TRACKED)).withTimerEstimate(0) }
        invalid { n.copy(unknownSec = 5).checked() }
        invalid { result.copy(samples = listOf(Sample(at, 60, Phase.QUIET))).checked() }
        invalid { result.copy(requested = setOf(SignalMetric.MOVE)).checked() }
        invalid { result.copy(night = n.copy(clipCount = 1), events = listOf(Event(at, EventType.TALK, clip = "clip"))).checked() }
        assertFalse(n.copy(source = Source.MANUAL).pendingTimer)
    }

    @Test fun aTimerCanOnlyDeductCompleteMinutesWithinItsSavedDuration() {
        for (millis in listOf(1000L, 59_999L, MINUTE, MINUTE + 999, 119_999L, 2 * MINUTE, MAX_NIGHT)) {
            val entry = Analysis.finish(run, at + millis, emptyList(), emptyList())
            val maximum = (millis / MINUTE).toInt()
            val confirmed = entry.withTimerEstimate(maximum)
            assertEquals((millis % MINUTE / 1000).toInt(), confirmed.night.sleepSec)
            assertEquals(entry, confirmed.withTimerEstimate(null))
            assertEquals((millis / 1000).toInt(), entry.withTimerEstimate(0).night.sleepSec)
            invalid { entry.withTimerEstimate(maximum + 1) }
        }
    }

    private fun invalid(test: () -> Unit) = assertThrows(IllegalArgumentException::class.java, test)
}
