package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class JournalEditTest {
    private val start = 1_785_612_345_678L
    private val end = start + 8 * HOUR
    private val night = Night(start, end, sleepSec = 28_735, note = "Slept #well", tags = listOf("Evening"))
    private val entry = Session(night)
    private val at = end + 3 * DAY

    @Test fun onlyAddingNotesPreservesFractionalMinutesAndAnnotatedManualData() {
        assertEquals(1, night.awakeMinutes)
        val n = night.copy(unknownSec = 5, clipCount = 1)
        assertEquals(0, night.copy(unknownSec = 6).awakeMinutes)
        assertEquals(1, n.awakeMinutes)
        val events = listOf(Event(start, EventType.NOTE, clip = "kept"))
        val saved = Session(n, events = events)
        val draft = n.copy(note = "Slept #well #Hike #evening", rating = 4.5, excluded = true, dream = "Moon")
        val edit = JournalEdit(saved, draft, n.awakeMinutes)
        assertFalse(edit.trimming)
        assertNull(edit.problem(end))
        assertEquals(saved.copy(night = draft.copy(tags = listOf("Evening", "Hike"))), edit.save("Evening", at))
        assertEquals(n.copy(sleepSec = 28_675), JournalEdit(saved, n, 2).save("Evening", at).night)
        assertEquals(55, JournalEdit(saved, n, 480).save("Evening", at).night.sleepSec)
        assertEquals(0, n.copy(sleepSec = 40_000).awakeMinutes)
    }

    @Test fun tagsFromUnchangedNotesStayRemovedAndNewTagsRespectSpellingAndTheLimit() {
        val original = night.copy(tags = listOf(" A, B", "tag", "TAG", "#early"))
        val entered = original.tags.joinToString(", ")
        val session = Session(original)
        assertEquals(session, JournalEdit(session, original, 1).save(entered, at))
        val draft = original.copy(note = "#Well #tag #early #Late #late")
        val edit = JournalEdit(session, draft, 1)
        assertEquals(original.tags + listOf("early", "Late"), edit.save(entered, at).night.tags)
        assertEquals(listOf("TAG", "early", "Late"), edit.save("TAG", at).night.tags)
        val many = (1..32).map { "T$it" }
        assertEquals(many, edit.save(many.joinToString(","), at).night.tags)
    }

    @Test fun manualTimeChangesRecalculateOnlyTheElapsedAndAwakeValues() {
        val moved = night.copy(start = end - 3 * MINUTE, nap = true)
        assertTrue(JournalEdit(entry, moved, 20).canChangeTimes)
        assertEquals(moved.copy(sleepSec = 0), JournalEdit(entry, moved, 20).save("Evening", at).night)
        assertEquals(180, JournalEdit(entry, moved, -1).save("Evening", at).night.sleepSec)
        val short = night.copy(start = end - 1000)
        assertEquals(1, JournalEdit(entry, short, 20).save("", at).night.sleepSec)
        val longest = night.copy(start = end - MAX_NIGHT)
        assertEquals(172_740, JournalEdit(entry, longest, 1).save("", at).night.sleepSec)
        assertNull(JournalEdit(entry, night.copy(end = end + MINUTE), 1).problem(end))
        assertNull(JournalEdit(entry, night, 1).problem(start))
    }

    @Test fun aChangedIntervalCannotInvalidateOrMoveObservations() {
        val candidates = listOf(
            entry.copy(events = listOf(Event(end, EventType.NOTE))),
            entry.copy(samples = listOf(Sample(start, 10, Phase.QUIET))),
            Session(night.copy(unknownSec = 5)),
            Session(night.copy(quietHrv = QuietHrv(start, 18, end, 24))),
            Session(night.copy(latencySec = 30)),
            Session(night.copy(snoreSec = 45)),
            Session(night.copy(source = Source.TRACKED)),
            Session(night.copy(source = Source.SLEEP_AS_ANDROID)),
            Session(night.copy(source = Source.TIMER)),
        )
        for (item in candidates) {
            val n = item.checked().night
            val changed = JournalEdit(item, n.copy(start = start + 30_000), 1)
            assertFalse(changed.canChangeTimes)
            assertEquals("Keep the original times for this entry.", changed.problem(at))
            invalid { changed.save("", at) }
            assertEquals(item, JournalEdit(item, n, n.awakeMinutes).save("Evening", at))
        }
    }

    @Test fun invalidDatesAreRejectedBeforeAnyDataChanges() {
        val zero = JournalEdit(entry, night.copy(start = end), 0)
        val message = "End must come after start. Check the dates."
        assertEquals(message, zero.problem(at))
        assertEquals(message, assertThrows(IllegalArgumentException::class.java) { zero.save("", at) }.message)
        for (bad in listOf(night.copy(start = end), night.copy(start = end + 1), night.copy(start = end - 999),
            night.copy(start = end - MAX_NIGHT - 1), night.copy(start = -1), night.copy(start = 4_102_444_800_001),
            night.copy(end = end + MINUTE + 1))) {
            val edit = JournalEdit(entry, bad, 1)
            assertNotNull(edit.problem(end))
            invalid { edit.save("", end) }
        }
        val epoch = night.copy(start = 0, end = 1000)
        val last = epoch.copy(start = 4_102_444_800_000, end = 4_102_444_801_000)
        for (item in listOf(epoch, last)) {
            assertNull(JournalEdit(entry, item, 0).problem(item.end))
        }
    }

    @Test fun trimPreviewsOnlyClipsOutsideTheRetainedIntervalIncludingFavorites() {
        val samples = List(5) { Sample(start + it * MINUTE, 60, Phase.QUIET) }
        val events = listOf(Event(start, EventType.NOISE, clip = "one", starred = true),
            Event(start, EventType.START), Event(start + MINUTE, EventType.COUGH, clip = "two"),
            Event(start + 4 * MINUTE, EventType.NOISE, clip = "three"),
            Event(start + 5 * MINUTE, EventType.TALK, clip = "four"))
        val tracked = Analysis.finish(Running(start, Preferences()), start + 5 * MINUTE, samples, events)
        val n = tracked.night
        val draft = n.copy(start = start + MINUTE, end = start + 4 * MINUTE, note = "#Walk", nap = true)
        val edit = JournalEdit(tracked, draft, 3)
        assertTrue(edit.canChangeTimes)
        assertTrue(edit.trimming)
        assertNull(edit.problem(at))
        for (oneEdge in listOf(n.copy(start = draft.start), n.copy(end = draft.end))) {
            assertNull(JournalEdit(tracked, oneEdge, 0).problem(at))
        }
        assertEquals(listOf(events.first(), events.last()), edit.removedClips)
        val result = edit.save("Tea", at)
        assertEquals(180, result.night.sleepSec)
        assertTrue(result.night.nap)
        assertEquals(listOf("Tea", "Walk"), result.night.tags)
        assertEquals(0, result.night.starredCount)
        assertEquals(events.subList(2, 4), result.events)
        for (extra in listOf(n.copy(start = start - 1), n.copy(end = n.end + 1))) {
            assertEquals("Recorded intervals can only be shortened.", JournalEdit(tracked, extra, 0).problem(at))
        }
    }
}
