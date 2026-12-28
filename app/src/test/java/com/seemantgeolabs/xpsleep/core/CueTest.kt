package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class CueTest {
    private val start = 1_790_000_000_000L
    private val time = start + 3 * HOUR
    private val settings = CueSettings()
    private val prefs = Preferences(noise = true, nudge = true, lucidMin = 180)
    private val run = Running(start, prefs)
    private val quiet = (4 downTo 1).map { Sample(time - it * 30_000L, 30, Phase.STILL) }
    private val detections = listOf(Event(time - 90_000, EventType.SNORE), Event(time, EventType.SNORE))

    @Test fun cuesStopAtTheFinishLimitEvenIfTheLastUpdateArrivesLate() {
        val limited = run.copy(prefs = prefs.copy(endRule = EndRule(180)))
        assertEquals(settings.dream, run.copy(delayUntil = quiet.first().at).dreamCue(time, quiet, emptyList()))
        assertNull(limited.dreamCue(time, quiet, emptyList()))
        assertNull(limited.snoreCue(time, detections))
        assertNull(limited.snoreCue(time + 1, detections))
        assertEquals(settings.snore, limited.snoreCue(time - 1, detections.map { it.copy(at = it.at - 1) }))
        assertEquals(settings.snore, limited.copy(napMin = 30).snoreCue(time, detections))
    }

    @Test fun cuesNeedAnActiveSensorSessionAndSeparateApprovalOnRestore() {
        for (stopped in listOf(run.copy(paused = true), run.copy(savingPower = true),
            run.copy(delayUntil = time + 1), run.copy(prefs = prefs.copy(timerOnly = true)))) {
            assertNull(stopped.dreamCue(time, quiet, emptyList()))
            assertNull(stopped.snoreCue(time, detections))
        }
        assertNull(Running(start, Preferences()).dreamCue(time, quiet, emptyList()))
        assertNull(Running(start, Preferences()).snoreCue(time, detections))
        assertNull(run.copy(napMin = 30).dreamCue(time, quiet, emptyList()))
        val restore = RestoreOptions(preferences = true, sensors = true)
        assertEquals(prefs.copy(lucidMin = 0, nudge = false), restore.restoredPreferences(prefs))
        assertEquals(prefs, restore.copy(automation = true).restoredPreferences(prefs))
        assertFalse(restore.copy(sensors = false, automation = true).restoredPreferences(prefs).nudge)
    }

    @Test fun dreamCuesNeedSustainedQuietAfterTheFirstDelay() {
        val cue = settings.dream
        assertEquals(cue, run.dreamCue(time, quiet, detections))
        assertEquals(cue, run.dreamCue(time, quiet.map { it.copy(phase = Phase.QUIET) }, emptyList()))
        assertNull(run.dreamCue(time - 1, quiet.map { it.copy(at = it.at - 1) }, emptyList()))
        assertNull(run.dreamCue(time, quiet.drop(1), emptyList()))
        assertNull(run.dreamCue(time, quiet.map { it.copy(seconds = 29) }, emptyList()))
        assertNull(run.dreamCue(time + 5001, quiet, emptyList()))
        for (phase in listOf(Phase.UNKNOWN, Phase.PAUSED, Phase.MOVING, Phase.AWAKE)) {
            val disturbed = quiet.mapIndexed { i, s -> if (i == 1) s.copy(phase = phase) else s }
            assertNull(run.dreamCue(time, disturbed, emptyList()))
        }
        val last = Event(time - 90 * MINUTE, EventType.DREAM)
        assertNull(run.dreamCue(time, quiet, listOf(last)))
        val options = settings.copy(dreamCount = 2, quietMin = 1)
        val more = run.copy(prefs = prefs.copy(cues = options))
        assertEquals(cue, more.dreamCue(time, quiet.takeLast(2), listOf(last)))
        assertNull(more.dreamCue(time, quiet, listOf(last.copy(at = last.at + 1))))
        assertNull(more.dreamCue(time, quiet, listOf(last, last.copy(at = start))))
    }

    @Test fun snoringNeedsRecentDistinctDetectionsAndLimitsSurviveAServiceRestart() {
        val cue = settings.snore
        val first = detections.first()
        val last = detections.last()
        val sent = Event(time - 5 * MINUTE, EventType.NUDGE)
        assertEquals(cue, run.snoreCue(time, detections))
        assertNull(run.snoreCue(time, detections.drop(1)))
        assertNull(run.snoreCue(time, listOf(last, last)))
        assertNull(run.snoreCue(time, listOf(first.copy(at = first.at - 1), last)))
        assertNull(run.snoreCue(time, listOf(first, last.copy(at = time + 1))))
        assertNull(run.snoreCue(time, listOf(first.copy(type = EventType.TALK), last)))
        assertNull(run.copy(delayUntil = first.at + 1).snoreCue(time, detections))
        assertEquals(cue, run.copy(delayUntil = first.at).snoreCue(time, detections))
        assertEquals(cue, run.snoreCue(time, detections + sent))
        assertNull(run.snoreCue(time, detections + sent.copy(at = sent.at + 1)))
        assertEquals(cue, run.snoreCue(time, detections + List(11) { sent }))
        assertNull(run.snoreCue(time, detections + List(12) { sent }))
        val more = run.copy(prefs = prefs.copy(cues = settings.copy(snoreCount = 3, snoreGapMin = 30)))
        assertNull(more.snoreCue(time, detections))
        val three = detections + Event(time - MINUTE, EventType.SNORE)
        assertEquals(cue, more.snoreCue(time, three))
        assertNull(more.snoreCue(time, three + sent))
        for (type in listOf(EventType.RESUME, EventType.GAP, EventType.POWER)) {
            assertNull(run.snoreCue(time, listOf(first, Event(time - 1, type), last)))
            assertEquals(cue, run.snoreCue(time, listOf(Event(first.at, type), first, last)))
        }
    }

    @Test fun cueLimitsAreValidatedOnImportAndSettingsFromEarlierBackupsHaveDefaults() {
        val quiet = Cue(CueMode.VIBRATE, 1, 1, 100)
        val long = Cue(CueMode.BOTH, 5, 40, 500)
        val low = CueSettings(quiet, 1, 30, 1, quiet, 2, 5, 1)
        val high = CueSettings(long, 4, 180, 5, long, 5, 60, 30)
        for (config in listOf(low, high, settings)) {
            val p = prefs.copy(cues = config)
            assertEquals(p, json.decodeFromString<Preferences>(json.encodeToString(p)).checked())
        }
        assertEquals(settings, json.decodeFromString<Preferences>("{}").cues)
        val bad = listOf(low.copy(dreamCount = 0), high.copy(dreamCount = 5),
            low.copy(dreamGapMin = 29), high.copy(dreamGapMin = 181), low.copy(quietMin = 0), high.copy(quietMin = 6),
            low.copy(snoreCount = 1), high.copy(snoreCount = 6), low.copy(snoreGapMin = 4), high.copy(snoreGapMin = 61),
            low.copy(snoreLimit = 0), high.copy(snoreLimit = 31))
        for (value in bad) assertThrows(IllegalArgumentException::class.java) { prefs.copy(cues = value).checked() }
        val invalid = listOf(quiet.copy(volume = 0), long.copy(volume = 41), quiet.copy(vibrationMs = 99),
            long.copy(vibrationMs = 501), quiet.copy(pulses = 0), long.copy(pulses = 6))
        for (cue in invalid) {
            assertThrows(IllegalArgumentException::class.java) { settings.copy(snore = cue).checked() }
            assertThrows(IllegalArgumentException::class.java) { settings.copy(dream = cue).checked() }
        }
    }
}
