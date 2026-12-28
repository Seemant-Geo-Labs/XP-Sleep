package com.seemantgeolabs.xpsleep.core

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import java.time.LocalDate
import java.time.ZoneId

class RecordingsTest {
    @get:Rule val temp = TemporaryFolder()
    private val date = LocalDate.of(2026, 3, 8)
    private val zone = ZoneId.of("America/New_York")
    private val first = date.at(400, zone)

    private fun session(end: Long, count: Int): Session {
        val events = (1..count).map {
            Event(end - it * MINUTE, if (it % 2 == 0) EventType.NOISE else EventType.SNORE,
                clip = newId(), starred = it % 3 == 0)
        }
        val n = Night(end - HOUR, end, zone = zone.id, clipCount = count, starredCount = events.count { it.starred })
        return Session(n, events = events.reversed() + Event(end, EventType.SNORE)).checked()
    }
    private val a = session(first, 15)
    private val b = session(first - DAY, 12)
    private val c = session(first - 2 * DAY, 0)
    private val all = listOf(a, b, c)
    private val history = all.map { it.night }
    private val read = all.associateBy { it.night.id }

    @Test fun newestClipsComeFirstWithoutReadingFullPagesOfEarlierSessions() = runBlocking {
        val seen = mutableListOf<String>()
        val pages = (0..3).map { page -> RecordingFilter().page(history, page) { id -> seen += id; read[id] } }
        assertEquals(listOf(a.night.id, a.night.id, b.night.id, b.night.id), seen)
        assertEquals(listOf(12, 12, 3, 0), pages.map { it.clips.size })
        assertEquals(listOf(true, true, false, false), pages.map { it.more })
        assertEquals(0, pages.sumOf { it.unreadable })
        val events = all.flatMap { it.events }.filter { it.clip != null }.sortedByDescending { it.at }
        assertEquals(events, pages.flatMap { it.clips }.map { it.event })
    }

    @Test fun aPageStartingAtANightBoundaryDoesNotReadAnyAudioMetadataFromTheSkippedNight() = runBlocking {
        val next = session(first - 2 * DAY, 1)
        val entries = listOf(b.night, next.night)
        val page = RecordingFilter().page(entries, 1) { id ->
            assertEquals(next.night.id, id)
            next
        }
        assertEquals(next.events.first(), page.clips.single().event)
        assertFalse(page.more)
        assertEquals(0, page.unreadable)
        val last = RecordingFilter().page(listOf(b.night), 1) { error("No remaining recordings") }
        assertEquals(RecordingPage(emptyList(), false, 0), last)
    }

    @Test fun filtersUseTheRecordingsOwnWakeDateAndSkipUnrelatedRecords() = runBlocking {
        val query = RecordingFilter(starred = true, type = EventType.SNORE, wakeDay = date.toEpochDay())
        val matches = query.page(history, 0) { id -> assertEquals(a.night.id, id); a }
        assertEquals(listOf(3, 9, 15), matches.clips.map { ((first - it.event.at) / MINUTE).toInt() })
        assertFalse(matches.more)
        assertEquals(9, RecordingFilter(starred = true).page(history, 0, read::get).clips.size)
        assertTrue(RecordingFilter(type = EventType.TALK).page(history, 0, read::get).clips.isEmpty())
        val snoring = RecordingFilter(type = EventType.SNORE)
        assertTrue(snoring.page(history, 0, read::get).more)
        assertEquals(2, snoring.page(history, 1, read::get).clips.size)
        assertFalse(RecordingFilter(wakeDay = b.night.date.toEpochDay()).page(history, 0, read::get).more)
    }

    @Test fun changesDuringLoadingDoNotMixNewDetailsWithAnOldSummary() = runBlocking {
        assertEquals(2, RecordingFilter().page(history, 0) { null }.unreadable)
        val page = RecordingFilter().page(history, 0) { b }
        assertEquals(1, page.unreadable)
        assertEquals(12, page.clips.size)
        assertTrue(page.clips.all { it.night == b.night })
        val limit = Archive.MAX_RECORDS * MAX_CLIPS / RecordingPage.SIZE
        assertEquals(RecordingPage(emptyList(), false, 0), RecordingFilter().page(history, limit) { error("Skipped") })
        for (invalid in listOf(-1, limit + 1, Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { RecordingFilter().page(history, invalid, read::get) }
            }
        }
        val job = launch {
            RecordingFilter(type = EventType.TALK).page(history, 0) {
                cancel()
                a
            }
            fail("Scanning continued after cancellation")
        }
        job.join()
        assertTrue(job.isCancelled)
    }

    @Test fun editsPreserveOtherEventsAndRejectStaleClipActions() {
        val event = a.events.first()
        val clip = Recording(a.night, event)
        val latest = a.copy(night = a.night.copy(note = "Later"))
        assertEquals(latest.star(clip.id), clip.update(latest, false))
        val removed = clip.update(latest, true)
        assertEquals(latest.removeClips(setOf(clip.id)), removed)
        assertEquals("Later", removed.night.note)
        assertEquals(event.type, removed.events.first().type)
        assertThrows(IllegalArgumentException::class.java) { clip.update(b, false) }
        assertThrows(IllegalArgumentException::class.java) { clip.update(removed, false) }
        assertThrows(IllegalArgumentException::class.java) { clip.update(latest.star(clip.id), true) }
        assertThrows(IllegalArgumentException::class.java) { Recording(a.night, a.events.last()) }
    }

    @Test fun starringAndRemovingClipsRecountOnlyTheAffectedRecordings() {
        val starred = a.events.first { it.starred }
        val other = a.events.first { it.clip != null && !it.starred }
        val id = requireNotNull(other.clip)
        val both = a.star(id).checked()
        assertEquals(a.night.copy(starredCount = 6), both.night)
        assertEquals(a.events.map { if (it == other) it.copy(starred = true) else it }, both.events)
        assertEquals(a, both.star(id))
        val removed = both.removeClips(setOf(requireNotNull(starred.clip), id, "absent")).checked()
        assertEquals(a.night.copy(clipCount = 13, starredCount = 4), removed.night)
        assertEquals(a.events.map {
            if (it == other || it == starred) it.copy(clip = null, starred = false) else it
        }, removed.events)
        assertEquals(removed, removed.removeClips(setOf(id)))
        assertEquals(a.withoutClips(), removed.withoutClips())
        assertThrows(IllegalArgumentException::class.java) { removed.star(id) }
    }

    @Test fun waveformIncludesNegativeFullScaleAtTheVeryEndAndPreservesSilence() {
        val file = temp.newFile()
        val samples = ShortArray(16_003)
        Wav.save(file, samples)
        val silent = ClipWaveform.load(file)
        assertEquals(1000, silent.milliseconds)
        assertNull(silent.peakDb)
        assertEquals(List(64) { 0f }, silent.peaks)
        samples[0] = 16_384
        samples[1] = 128
        samples[16_002] = Short.MIN_VALUE
        Wav.save(file, samples)
        val wave = ClipWaveform.load(file)
        assertEquals(0, wave.peakDb)
        assertEquals(0.5f, wave.peaks.first())
        assertEquals(1f, wave.peaks.last())
        assertEquals(2, wave.peaks.count { it > 0 })
        Wav.save(file, shortArrayOf(-16384))
        assertEquals(ClipWaveform(0, listOf(0.5f), -6), ClipWaveform.load(file))
    }

    @Test fun corruptOrExcessiveRecordingsHaveNoWaveform() {
        val file = temp.newFile()
        for (size in listOf(0, 44, 45, 46, 128, Archive.MAX_CLIP_BYTES, Archive.MAX_CLIP_BYTES + 1)) {
            RandomAccessFile(file, "rw").use { it.setLength(size.toLong()) }
            assertThrows(IllegalArgumentException::class.java) { ClipWaveform.load(file) }
        }
        Wav.save(file, ShortArray((Archive.MAX_CLIP_BYTES - 44) / 2))
        assertEquals(32_767, ClipWaveform.load(file).milliseconds)
    }
}
