package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class WindDownTest {
    private val mix = mapOf("rain" to 45, "fire" to 30)
    private val at = 1_795_000_000_000L
    private val quiet = List(10) { i ->
        Sample(at + i * 30_000, 30, if (i % 2 == 0) Phase.QUIET else Phase.STILL)
    }
    private val end = at + 5 * MINUTE

    @Test fun theMixerOffersADistinctLabelForEachLayerAndCanPlayEachPreset() {
        assertEquals(SoundLayer.entries.size, SOUNDS.size)
        assertEquals(SOUNDS.size, SOUNDS.values.toSet().size)
        assertTrue(SOUNDS.values.none { it.isBlank() })
        assertEquals("Binaural tones · 4 Hz", SOUNDS["beat"])
        assertEquals("Binaural tones · 2 Hz", SOUNDS["beat2"])
        for ((name, levels) in soundPresets) {
            assertTrue(name.isNotBlank())
            val prefs = Preferences(mix = levels).checked()
            assertEquals(levels, prefs.soundProgram().mix)
            assertNull(prefs.soundProgram().start(at, 0).playlist)
        }
    }

    @Test fun savedMixesRoundTripAndDoNotOverwritePresetsOrOtherNames() {
        val first = WindDown(fadeOnRest = true).save("  Cabin ", mix + ("brown" to 0))
        assertEquals(mapOf("Cabin" to mix), first.saved)
        assertTrue(first.fadeOnRest)
        val prefs = Preferences(windDown = first)
        assertEquals(prefs, json.decodeFromString<Preferences>(json.encodeToString(prefs)).checked())
        assertEquals(WindDown(), json.decodeFromString<Preferences>("{}").windDown)
        assertEquals(WindDown(fadeOnRest = true), first.remove("Cabin", mix))
        assertEquals(first, first.remove("Unused", mix))
        assertThrows(IllegalArgumentException::class.java) { first.save(" cabin ", mix) }
        assertEquals(setOf("Rainy cabin", "Night beach", "Soft air", "Distant bells"), soundPresets.keys)
        assertEquals(SoundLayer.entries.size, SOUNDS.size)
        assertTrue(SOUNDS.values.all { it.isNotBlank() })
        for (layer in SoundLayer.entries) assertEquals(SOUNDS.getValue(layer.key), layer.label)
        for ((name, preset) in soundPresets) {
            preset.checkedMix()
            assertThrows(IllegalArgumentException::class.java) { first.save(name.uppercase(), mix) }
        }
    }

    @Test fun removingAMixChecksTheReviewedLevelsAndKeepsOtherChanges() {
        val first = WindDown().save("Cabin", mix)
        val changed = mix + ("rain" to 46)
        val second = first.remove("Cabin", mix).save("Cabin", changed)
        invalid { second.remove("Cabin", mix) }
        val edited = second.copy(volume = 75).save("Dawn", mix)
        assertEquals(WindDown(volume = 75).save("Dawn", mix), edited.remove("Cabin", changed))
        assertEquals(changed, edited.saved["Cabin"])
    }

    @Test fun rejectInvalidOrAmbiguousSavedNamesAndLevelsOnImport() {
        val names = listOf("", " ", "x".repeat(41), "No\nline", " A", "A ", "A\u0000B")
        for (name in names) invalid { WindDown(mapOf(name to mix)).checked() }
        invalid { WindDown(mapOf("Day" to mix, "day" to mix)).checked() }
        WindDown().save("y".repeat(40), mapOf("pink" to 100, "fan" to 1)).checked()
        val levels = listOf(emptyMap(), mapOf("pink" to 0), mapOf("beat" to -1), mapOf("fire" to 101), mapOf("bad" to 45))
        for (level in levels) {
            invalid { WindDown().save("Rain", level) }
            invalid { Preferences(windDown = WindDown(mapOf("Test" to level))).checked() }
        }
        val full = WindDown((1..12).associate { it.toString() to mix })
        full.checked()
        invalid { full.save("Another", mix) }
    }

    @Test fun timedAndUnboundedPlaybackFollowElapsedTimeAndFadeForThirtySeconds() {
        val unlimited = PlaybackTimer.start(5000, 0, false)
        assertEquals(0L, unlimited.end)
        assertFalse(unlimited.fadeOnRest)
        assertEquals(1f, unlimited.volume(20 * DAY), 0f)
        assertNull(unlimited.fade(5 * MINUTE + 5000, end, quiet))
        val long = PlaybackTimer.start(5000, 720, true)
        assertEquals(5000L, long.start)
        assertEquals(5000L + 720 * MINUTE, long.end)
        assertFalse(long.fading)
        assertTrue(long.fadeOnRest)
        for ((remaining, expected) in listOf(60_000 to 1f, 30_000 to 1f, 15_000 to 0.5f, 0 to 0f, -1 to 0f))
            assertEquals(expected, long.volume(long.end - remaining), 0f)
        invalid { PlaybackTimer.start(0, -1, false) }
        invalid { PlaybackTimer.start(0, 721, false) }
    }

    @Test fun earlyFadeRequiresBothFiveMinutesOfPlaybackAndFiveQuietMinutes() {
        for (minutes in listOf(0, 10, 720)) {
            val timer = PlaybackTimer.start(0, minutes, true)
            val time = 5 * MINUTE
            assertNull(timer.fade(time - 1, end, quiet))
            assertNull(timer.fade(time, end, quiet.drop(1)))
            assertNull(timer.fade(time, end + 5001, quiet))
            assertNull(timer.fade(time, end, emptyList()))
            assertNull(timer.fade(time, end, quiet.take(4) + quiet.drop(5)))
            for (phase in listOf(Phase.UNKNOWN, Phase.PAUSED, Phase.AWAKE, Phase.MOVING)) {
                val interrupted = quiet.toMutableList()
                interrupted[3] = interrupted[3].copy(phase = phase)
                assertNull(timer.fade(time, end, interrupted))
            }
            val fading = requireNotNull(timer.fade(time, end, quiet))
            assertEquals(330_000L, fading.end)
            assertTrue(fading.fading)
            assertEquals(0.25f, fading.volume(322_500L), 0.0f)
            assertNull(fading.fade(time, end, quiet))
        }
    }

    @Test fun startingPlaybackLaterCountsTheMinimumFromWhenAudioBegan() {
        val began = 4 * DAY + 15 * MINUTE
        val timer = PlaybackTimer.start(began, 0, true).copy(minimumMin = 45, level = 37)
        val earliest = began + 45 * MINUTE
        assertNull(timer.fade(earliest - 1, end, quiet))
        val fading = requireNotNull(timer.fade(earliest, end, quiet))
        assertTrue(fading.fading)
        assertEquals(37, fading.level)
        assertEquals(0.37f, fading.volume(earliest), 0.0001f)
        assertEquals(0.185f, fading.volume(earliest + 15_000), 0.0001f)
        assertEquals(0f, fading.volume(earliest + 30_000), 0f)
    }

    @Test fun fadingOnRestNeverExtendsTheTimerOrAnExistingFade() {
        val timer = PlaybackTimer.start(0, 6, true)
        assertEquals(359_999L, timer.fade(329_999, end, quiet)?.end)
        assertNull(timer.fade(330_000, end, quiet))
        assertNull(timer.fade(360_000, end, quiet))
        assertNull(timer.fade(380_000, end, quiet))
        assertNull(timer.copy(fading = true).fade(300_000, end, quiet))
    }

    private fun invalid(test: () -> Unit) = assertThrows(IllegalArgumentException::class.java, test)
}
