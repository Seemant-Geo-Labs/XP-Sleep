package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.DateTimeException

internal fun invalid(check: () -> Unit) {
    assertThrows(IllegalArgumentException::class.java) { check() }
}

internal fun bounds(range: IntRange, check: (Int) -> Unit) {
    check(range.first)
    check(range.last)
    invalid { check(range.first - 1) }
    invalid { check(range.last + 1) }
}

class ValidationTest {
    private val start = 1_800_000_000_000L
    private val night = Night(start, start + HOUR, id = "night", zone = "UTC")
    private val sample = Sample(start, 30, Phase.STILL)
    private val event = Event(start, EventType.NOTE)

    @Test fun identityAndWallTimeLimits() {
        assertTrue("x-y_Z9".isId())
        assertTrue("a".repeat(64).isId())
        for (id in listOf("", "a".repeat(65), "..", "/", "file.name", "a/b", "a\\b", "id #")) {
            assertFalse(id.isId())
            invalid { night.copy(id = id).checked() }
        }
        assertThrows(DateTimeException::class.java) { night.copy(zone = "Utter/Nonsense").checked() }
        assertThrows(DateTimeException::class.java) { night.copy(zone = "z".repeat(80)).checked() }
        invalid { night.copy(zone = "z".repeat(81)).checked() }
        val last = 4_102_444_800_000L
        listOf(0L, last).forEach {
            Night(it, it + 1000).checked()
            Night(it, it + MAX_NIGHT).checked()
        }
        invalid { Night(last + 1, last + MINUTE).checked() }
        invalid { Night(-1, 1000).checked() }
        invalid { Night(start, start + 999).checked() }
        invalid { Night(start, start + MAX_NIGHT + 1).checked() }
    }

    @Test fun durationAndSleepRatingLimits() {
        bounds(1..1440) { night.copy(goalMin = it).checked() }
        bounds(0..3600) { night.copy(sleepSec = it).checked() }
        bounds(0..600) { night.copy(sleepSec = 3000, unknownSec = it).checked() }
        bounds(0..3600) { night.copy(latencySec = it).checked() }
        bounds(0..3600) { night.copy(snoreSec = it).checked() }
        bounds(0..MAX_SAMPLES) { night.copy(awakeCount = it).checked() }
        bounds(0..5) { night.copy(rating = it.toDouble()).checked() }
        invalid { night.copy(rating = Double.NaN).checked() }
        bounds(0..MAX_CLIPS) { night.copy(clipCount = it).checked() }
        bounds(0..5) { night.copy(clipCount = 5, starredCount = it).checked() }
    }

    @Test fun journalTextAndTagLimits() {
        val text = "न".repeat(16_000)
        val tags = List(32) { "t".repeat(40) }
        val filled = night.copy(note = text, dream = text, tags = tags)
        assertEquals(filled, json.decodeFromString<Night>(json.encodeToString(filled)).checked())
        invalid { filled.copy(note = "$text!").checked() }
        invalid { filled.copy(dream = "$text!").checked() }
        invalid { filled.copy(tags = tags + "extra").checked() }
        invalid { filled.copy(tags = listOf("")).checked() }
        invalid { filled.copy(tags = listOf(tags.first() + "x")).checked() }
        night.copy(tags = listOf("a")).checked()
        assertEquals(listOf("Reading", "Rain", "Tea"), parseTags(" #Reading, reading # Rain \nTea, ,"))
        assertEquals(32, parseTags((0..50).joinToString(",")).size)
        assertEquals(listOf("a".repeat(40)), parseTags("a".repeat(41)))
    }

    @Test fun sensorRangesApplyToSamplesAndSummaries() {
        bounds(0..100) { sample.copy(movement = it).checked() }
        bounds(0..100) { sample.copy(echo = it).checked() }
        bounds(-160..0) { sample.copy(db = it).checked() }
        bounds(-160..0) { night.copy(noiseDb = it).checked() }
        bounds(0..1_000_000) { sample.copy(lux = it).checked() }
        bounds(0..1_000_000) { night.copy(avgLux = it).checked() }
        bounds(20..250) { sample.copy(bpm = it).checked() }
        bounds(20..250) { night.copy(avgBpm = it).checked() }
        bounds(0..5000) { sample.copy(rmssd = it).checked() }
        bounds(0..5000) { night.copy(avgRmssd = it).checked() }
        bounds(1..100) { sample.copy(oxygen = it).checked() }
        bounds(1..100) { night.copy(avgOxygen = it).checked() }
        bounds(1..80) { sample.copy(breaths = it).checked() }
        bounds(1..80) { night.copy(avgBreaths = it).checked() }
        bounds(0..30) { sample.copy(snoreSec = it, db = -46, snoreMeasured = true).checked() }
        invalid { sample.copy(snoreSec = 1).checked() }
        invalid { sample.copy(snoreMeasured = true).checked() }
    }

    @Test fun onlyObservedPhasesCanBeCorrectedToSleepOrAwake() {
        for (estimated in Phase.entries) {
            for (choice in Phase.entries) {
                val changed = sample.copy(phase = choice, estimatedPhase = estimated)
                val editable = estimated in setOf(Phase.AWAKE, Phase.QUIET, Phase.STILL, Phase.MOVING)
                val correction = choice == Phase.AWAKE || choice == Phase.QUIET
                if (editable && correction) changed.checked() else invalid { changed.checked() }
            }
        }
    }

    @Test fun importedFloatingPointValuesMustBeFinite() {
        for (bad in listOf(Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN)) {
            invalid { sample.copy(importedMotion = bad).checked() }
            invalid { sample.copy(importedNoise = bad).checked() }
            invalid { night.copy(importedSnore = bad).checked() }
            invalid { night.copy(importedNoise = bad).checked() }
            invalid { night.copy(importedDeep = bad).checked() }
        }
        sample.copy(importedMotion = 0.0, importedNoise = 1.0).checked()
        night.copy(importedSnore = 0.0, importedNoise = 1.0, importedDeep = 0.23).checked()
    }

    @Test fun sessionsAcceptAdjacentSamplesAndRoundTheLastSecondOnly() {
        val full = Night(start, start + MAX_NIGHT)
        fun with(vararg samples: Sample) = Session(full, samples.toList()).checked()
        with(sample, sample.copy(at = start + 30_000))
        bounds(1..86400) { with(sample.copy(seconds = it)) }
        with(sample.copy(at = full.end - 29_001))
        invalid { with(sample.copy(bpm = 0)) }
        invalid { with(sample.copy(sparse = setOf(SignalMetric.MOVE))) }
        invalid { with(sample.copy(phase = Phase.PAUSED, estimatedPhase = Phase.AWAKE)) }
        invalid { with(sample.copy(at = full.end - 29_000)) }
        invalid { with(sample.copy(at = full.end + 1)) }
        invalid { with(sample.copy(at = start - 1)) }
        invalid { with(sample, sample.copy(at = start + 29_999)) }
        val readings = List(MAX_SAMPLES) { sample.copy(at = start + it * 1000L, seconds = 1) }
        Session(full, readings).checked()
        invalid { Session(full, readings + sample.copy(at = start + MAX_SAMPLES * 1000L)).checked() }
    }

    @Test fun eventAndAudioMetadataMustAgree() {
        fun events(vararg entries: Event, clips: Int = 0, stars: Int = 0) =
            Session(night.copy(clipCount = clips, starredCount = stars), events = entries.toList()).checked()
        events(event, event.copy(at = night.end, note = "x".repeat(1000)))
        invalid { events(event.copy(note = "x".repeat(1001))) }
        invalid { events(event.copy(at = start - 1)) }
        invalid { events(event.copy(at = night.end + 1)) }
        bounds(0..100) { events(event.copy(confidence = it)) }
        val clip = event.copy(clip = "wav")
        events(clip, clips = 1)
        events(clip.copy(starred = true), clips = 1, stars = 1)
        invalid { events(clip) }
        invalid { events(clip, clip, clips = 2) }
        invalid { events(clip.copy(clip = "../bad"), clips = 1) }
        invalid { events(clip.copy(starred = true), clips = 1) }
        invalid { events(clip, event.copy(starred = true), clips = 1, stars = 1) }
        Session(night, events = List(MAX_EVENTS) { event }).checked()
        invalid { Session(night, events = List(MAX_EVENTS + 1) { event }).checked() }
    }

    @Test fun scoreThresholdsAndEfficiencyStayBounded() {
        assertEquals(100, night.efficiency)
        assertEquals(0, night.copy(sleepSec = 0).efficiency)
        assertEquals(33, night.copy(sleepSec = 600, unknownSec = 1800).efficiency)
        assertNull(night.copy(sleepSec = 0, unknownSec = 3600).efficiency)
        assertNull(night.copy(sleepSec = 0, unknownSec = 1801).score())
        assertNull(night.copy(nap = true).score())
        assertNull(Night(start, start + 59_999).score())
        val minute = Night(start, start + MINUTE, goalMin = 1)
        assertEquals(100, minute.score())
        assertEquals(100, night.copy(goalMin = 1).score())
        assertEquals(0, minute.copy(sleepSec = 0).score())
        val half = night.copy(goalMin = 60, sleepSec = 1800, unknownSec = 1800)
        assertEquals(65, half.score())
        assertEquals(50, half.score(100))
        assertEquals(100, half.score(0))
        invalid { night.score(-1) }
        invalid { night.score(101) }
    }
}
