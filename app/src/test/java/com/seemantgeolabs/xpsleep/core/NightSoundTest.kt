package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneId

class NightSoundTest {
    private val settings = SoundSettings()
    private val start = LocalDate.of(2026, 12, 25).at(0, ZoneId.of("UTC"))
    private val events = listOf(
        Event(start, EventType.SNORE, clip = "clip1", confidence = 63),
        Event(start + MINUTE, EventType.TALK, clip = "clip2"),
        Event(start + 2 * MINUTE, EventType.TALK),
        Event(start + 3 * MINUTE, EventType.NOTE, "Diary"),
    )
    private val readings = (0..3).map { i ->
        Sample(start + i * MINUTE, 60, Phase.QUIET, movement = 0, echo = 2, db = -61, lux = i * 2,
            bpm = 67, rmssd = 23 + i, snoreSec = i)
    }
    private fun session(p: Preferences = Preferences()) = Analysis.finish(
        Running(start, p, tags = listOf("Book", "talk")), start + 4 * MINUTE, readings, events)

    @Test fun modelDecisionsUseAudioSetLabelsAndIgnoreSilence() {
        val ids = mapOf(0 to EventType.TALK, 1 to EventType.TALK, 2 to EventType.TALK, 12 to EventType.TALK,
            13 to EventType.LAUGH, 20 to EventType.BABY, 38 to EventType.SNORE, 42 to EventType.COUGH,
            43 to EventType.COUGH, 44 to EventType.SNEEZE, 70 to EventType.DOG, 78 to EventType.CAT,
            48 to EventType.STEPS, 348 to EventType.DOOR)
        for ((index, type) in ids) {
            assertEquals(type to 80, settings.recognize { if (it == index) 0.8f else 0.1f })
        }
        assertNull(settings.recognize { if (it == 494) 1f else .91f })
        assertNull(settings.recognize { .6f })
        assertNull(settings.recognize { 0f })
        assertNull(settings.recognize { Float.NaN })
        assertNull(settings.recognize { Float.POSITIVE_INFINITY })
        assertEquals(EventType.TALK to 95, settings.recognize { when (it) {
            38 -> .94f
            2 -> .95f
            else -> 0f
        } })
    }

    @Test fun sensitivityThresholdsApplyToEachCategoryAndRespectOff() {
        val levels = listOf(Sensitivity.LOW, Sensitivity.NORMAL, Sensitivity.HIGH)
        for (category in SoundCategory.entries) {
            val thresholds = if (category == SoundCategory.SNORE) listOf(40, 24, 12) else listOf(60, 38, 24)
            for ((level, threshold) in levels.zip(thresholds)) {
                val options = settings.adjust(category, level)
                fun classify(percent: Int) = options.recognize {
                    if (it == category.indices.first()) percent / 100f else 0f
                }
                assertNull(classify(threshold - 1))
                assertEquals(category.type to threshold, classify(threshold))
                assertEquals(category.type to 100, classify(100))
            }
            val off = settings.adjust(category, Sensitivity.OFF)
            assertNull(off.recognize { if (it in category.indices) 1f else 0f })
            assertEquals(settings, off.adjust(category, Sensitivity.NORMAL))
        }
    }

    @Test fun invalidSilenceScoresAbortClassificationEvenWhenOtherScoresLookPlausible() {
        val scores = FloatArray(521).apply { this[38] = 0.85f }
        for (invalid in listOf(-0.01f, 1.01f, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN)) {
            scores[494] = invalid
            assertNull(settings.recognize(scores::get))
        }
        scores[494] = 0f
        assertEquals(EventType.SNORE to 85, settings.recognize(scores::get))
        scores[494] = 1f
        assertNull(settings.recognize(scores::get))
    }

    @Test fun disabledCategoriesCannotSuppressOtherDetections() {
        assertTrue(settings.hasRecognition)
        val disabled = settings.copy(levels = SoundCategory.entries.associateWith { Sensitivity.OFF })
        assertFalse(disabled.hasRecognition)
        assertNull(disabled.recognize { 0f })
        assertFalse(disabled.snoreEnabled)
        assertTrue(settings.snoreEnabled)
        val talkOnly = disabled.adjust(SoundCategory.TALK, Sensitivity.NORMAL)
        assertEquals(EventType.TALK to 42, talkOnly.recognize { if (it == 0) .42f else if (it == 38) 1f else 0f })
        assertNull(talkOnly.recognize { if (it == 0) 1.1f else 0f })
    }

    @Test fun loudSoundAndRecordingThresholdsAreIndependentAndValidated() {
        assertTrue(settings.burst(-35, -48.0))
        assertFalse(settings.burst(-36, -70.0))
        assertFalse(settings.burst(-35, -47.0))
        assertFalse(settings.copy(loudEvents = false).burst(-18, -73.0))
        for (threshold in listOf(-60, -10)) {
            val p = Preferences(soundDetection = settings.copy(loudDb = threshold, clipDb = threshold))
            assertEquals(p, json.decodeFromString<Preferences>(json.encodeToString(p)).checked())
        }
        for (bad in listOf(settings.copy(loudDb = -61), settings.copy(loudDb = -9),
            settings.copy(clipDb = -76), settings.copy(clipDb = -9))) {
            assertThrows(IllegalArgumentException::class.java) { Preferences(soundDetection = bad).checked() }
        }
        val off = settings.adjust(SoundCategory.SNORE, Sensitivity.OFF)
        assertThrows(IllegalArgumentException::class.java) { Preferences(noise = true, nudge = true, soundDetection = off).checked() }
    }

    @Test fun starredClipsKeepTheirMarkerAndSurviveTimelineChanges() {
        val original = session()
        val saved = original.star("clip2")
        assertTrue(saved.events[1].starred)
        assertEquals(1, saved.night.starredCount)
        assertEquals(original, saved.star("clip2"))
        assertEquals(saved, json.decodeFromString<Session>(json.encodeToString(saved)).checked())
        val (a, b) = Timeline.split(saved, 1)
        assertEquals(0, a.night.starredCount)
        assertEquals(1, b.night.starredCount)
        assertEquals(1, Timeline.merge(a, b).night.starredCount)
        assertEquals(1, saved.removeClips(setOf("clip1")).checked().night.starredCount)
        assertEquals(0, saved.removeClips(setOf("clip2")).checked().night.starredCount)
        val stripped = saved.withoutClips().checked()
        assertEquals(0, stripped.night.clipCount)
        assertEquals(0, stripped.night.starredCount)
        assertEquals(events.map { it.type }, stripped.events.map { it.type })
        assertThrows(IllegalArgumentException::class.java) { original.star("missing") }
        assertThrows(IllegalArgumentException::class.java) { saved.copy(night = original.night).checked() }
        assertThrows(IllegalArgumentException::class.java) {
            original.copy(events = events + Event(start, EventType.NOISE, starred = true),
                night = original.night.copy(starredCount = 1)).checked()
        }
    }

    @Test fun readingsKeepAbsentSnoreDetectionSeparateFromMeasuredSilence() {
        val base = Running(start, Preferences())
        val volume = Sample(start, 30, Phase.QUIET, db = -55, snoreMeasured = false)
        val silent = volume.copy(at = start + 30_000, snoreMeasured = true)
        fun duration(vararg samples: Sample) = Analysis.finish(base, start + MINUTE, samples.toList(), emptyList()).night.snoreSec
        assertNull(duration(volume))
        assertNull(duration(Sample(start, 60, Phase.UNKNOWN)))
        assertEquals(0, duration(volume, silent))
        assertEquals(30, duration(silent.copy(snoreSec = 30)))
        assertEquals(6, session().night.snoreSec)
        assertThrows(IllegalArgumentException::class.java) { volume.copy(snoreSec = 1).checked() }
        assertThrows(IllegalArgumentException::class.java) { silent.copy(db = null).checked() }
    }

    @Test fun lightAndVariabilitySurviveCsvAndRemainMissingIfUnmeasured() {
        val n = session().star("clip1").night
        assertEquals(25, n.avgRmssd)
        assertEquals(3, n.avgLux)
        val out = ByteArrayOutputStream()
        SleepCsv.write(listOf(n), out)
        val entries = mutableListOf<Night>()
        SleepCsv.read(out.toByteArray().inputStream()) { entries += it.night }
        assertEquals(n.copy(clipCount = 0, starredCount = 0), entries.single())
        val day = Trends(listOf(n), 480, 1, n.date).logged.single()
        assertEquals(25.0, TrendMetric.HRV.reading(day))
        assertEquals(3.0, TrendMetric.LIGHT.reading(day))
        val missing = day.copy(nights = listOf(Night(start, start + MINUTE)))
        assertNull(TrendMetric.HRV.reading(missing))
        assertNull(TrendMetric.LIGHT.reading(missing))
        for (bad in listOf(n.copy(avgRmssd = -1), n.copy(avgRmssd = 5001), n.copy(avgLux = -1),
            n.copy(avgLux = 1_000_001), n.copy(starredCount = -1), n.copy(starredCount = 3))) {
            assertThrows(IllegalArgumentException::class.java) { bad.checked() }
        }
    }
}
