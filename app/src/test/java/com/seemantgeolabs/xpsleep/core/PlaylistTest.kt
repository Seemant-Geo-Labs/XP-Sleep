package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class PlaylistTest {
    private val first = "content://local.provider/document/primary%3AMusic%2FBirds%20one.wav"
    private val second = "content://local.provider/other/2"
    private val third = "content://media/external/audio/media/451"
    private val list = Playlist(listOf(first, second, third))
    private val settings = WindDown(useFiles = true, playlist = list, fileVolume = 35, volume = 81)
    private val chosen = Preferences(windDown = settings, soundMin = 45, autoSound = true)

    private fun invalid(block: () -> Unit) = assertThrows(IllegalArgumentException::class.java, block)

    @Test fun addingAndReorderingRetainOneReferencePerTrackInTheChosenOrder() {
        assertEquals(list, Playlist().add(listOf(first, first, second)).add(listOf(first, third, second)))
        val changed = list.moveUp(2).moveUp(1)
        assertEquals(listOf(third, first, second), changed.files)
        assertEquals(listOf(third, second), changed.remove(first).files)
        assertEquals(list, list.remove("missing"))
        assertEquals(listOf(first, second, third), list.files)
        invalid { list.moveUp(0) }
        invalid { list.moveUp(3) }
        invalid { list.copy(files = list.files + first).checked() }
        val full = list.add((1..9).map { "content://player/$it" })
        assertEquals(12, full.checked().files.size)
        assertEquals(full, full.add(listOf(first)))
        invalid { full.add(listOf("content://player/10")) }
    }

    @Test fun backupCannotInsertNetworkAddressesPrivatePathsOrBrokenDocuments() {
        val longest = "content://a/" + "x".repeat(2035)
        assertEquals(2047, longest.length)
        assertTrue(longest.isDocument())
        val rejected = listOf("", "/sdcard/file.mp3", "file:///private/test.wav", "https://music.example/audio",
            "content:///root", "content://user@host/song", "content://a", "content://a/%ZZ", "content://a/\n",
            "content://a/domain with spaces", "content://", "content://%20/song",
            "content://a?track=1", "content://a#fragment", longest + "x")
        for (value in rejected) {
            assertFalse(value, value.isDocument())
            invalid { Playlist(listOf(value)).checked() }
            invalid { chosen.copy(windDown = settings.copy(playlist = Playlist(listOf(value)))).checked() }
        }
        val jsonText = json.encodeToString(chosen)
        assertEquals(chosen, json.decodeFromString<Preferences>(jsonText).checked())
        assertEquals(Playlist(), json.decodeFromString<Preferences>("{}").windDown.playlist)
        assertFalse(RestoreOptions(preferences = true).restoredPreferences(chosen).autoSound)
        assertEquals(list, RestoreOptions(preferences = true).restoredPreferences(chosen).windDown.playlist)
    }

    @Test fun aTrackChangePreservesTheTimerAndVolumeAndFinishesOnceUnlessRepeatIsOn() {
        val program = chosen.soundProgram()
        assertEquals(SoundProgram(emptyMap(), list, 45, false, 5, 35), program)
        val at = 2200L
        val end = at + 45 * MINUTE
        val timer = program.start(at, 0)
        assertEquals(0.35f, timer.volume(at), 0f)
        assertEquals(0.175f, timer.volume(end - 15_000), 0.0001f)
        assertEquals(0f, timer.volume(end), 0f)
        assertEquals(0, timer.index)
        assertEquals(2, program.start(at, 2).index)
        assertEquals(end, timer.end)
        assertEquals(timer.copy(index = 1), timer.advance(end - 1))
        assertEquals(timer.copy(index = 2), program.start(at, 1).advance(at + 5))
        assertNull(program.start(at, 2).advance(at + 1))
        assertNull(timer.advance(end))
        assertNull(timer.advance(end + 1))
        val loop = program.copy(playlist = list.copy(repeat = true), minutes = 0)
        assertEquals(loop.start(at, 0), loop.start(at, 2).advance(at + DAY))
        assertEquals(0, Playlist(listOf(first), true).following(0))
        assertNull(Playlist().following(0))
        assertNull(list.following(-1))
        assertNull(list.copy(repeat = true).following(3))
        invalid { program.start(at, -1) }
        invalid { program.start(at, 3) }
    }

    @Test fun mixerVolumeAndPlaylistVolumeAreSeparateAndDoNotChangeEitherSource() {
        val mixer = chosen.copy(windDown = settings.copy(useFiles = false)).soundProgram()
        assertEquals(SoundProgram(chosen.mix, null, 45, false, 5, 81), mixer)
        assertNull(mixer.start(0, 0).advance(30))
        assertEquals(0.81f, mixer.start(0, 0).volume(30), 0f)
        assertEquals(0.35f, chosen.soundProgram().start(0, 0).volume(30), 0f)
        assertEquals(list, chosen.windDown.playlist)
        invalid { mixer.start(0, 1) }
        invalid { mixer.copy(mix = emptyMap()).checked() }
        invalid { mixer.copy(mix = mapOf("rain" to 0)).checked() }
        invalid { mixer.copy(mix = mapOf("bad" to 90)).checked() }
        invalid { mixer.copy(playlist = list).checked() }
        invalid { chosen.soundProgram().copy(playlist = Playlist()).checked() }
    }

    @Test fun delayBeforeTheQuietFadeIsConfigurableAndCannotExtendTheTimer() {
        val at = 15 * MINUTE
        val samples = List(10) { Sample(at - 300_000 + it * 30_000, 30, Phase.STILL) }
        val timer = chosen.soundProgram().copy(fadeOnRest = true, minimumMin = 15).start(0, 1)
        assertNull(timer.fade(at - 1, at, samples))
        val faded = requireNotNull(timer.fade(at, at, samples))
        assertEquals(timer.copy(fading = true, end = at + 30_000), faded)
        assertEquals(0.175f, faded.volume(at + 15_000), 0.0001f)
        assertEquals(faded.copy(index = 2), faded.advance(at + 5000))
        assertNull(timer.copy(end = at + 30_000).fade(at, at, samples))
        assertNull(timer.copy(end = at).fade(at, at, samples))
        assertNull(timer.copy(fadeOnRest = false).fade(at, at, samples))
    }

    @Test fun volumeTimeAndDelayBoundsApplyToSavedPreferencesAndEveryPlaybackStart() {
        val program = chosen.soundProgram()
        for (level in listOf(1, 100)) {
            settings.copy(fileVolume = level, volume = level).checked()
            program.copy(volume = level).checked()
        }
        for (level in listOf(-1, 0, 101)) {
            invalid { settings.copy(volume = level).checked() }
            invalid { settings.copy(fileVolume = level).checked() }
            invalid { program.copy(volume = level).start(0, 0) }
        }
        assertEquals(listOf(5, 10, 15, 20, 30, 45, 60), WindDown.minimums)
        for (min in WindDown.minimums) settings.copy(minimumMin = min).checked()
        for (min in listOf(0, 1, 6, 61)) {
            invalid { settings.copy(minimumMin = min).checked() }
            invalid { program.copy(minimumMin = min).start(0, 0) }
        }
        bounds(0..720) { program.copy(minutes = it).checked() }
        for (min in listOf(-1, 721)) invalid { program.copy(minutes = min).start(0, 0) }
        assertEquals(720 * MINUTE, program.copy(minutes = 720).start(0, 0).end)
    }
}
