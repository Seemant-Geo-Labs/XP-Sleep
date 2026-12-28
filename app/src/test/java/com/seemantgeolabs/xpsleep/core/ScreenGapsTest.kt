package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class ScreenGapsTest {
    private val start = 1_780_000_000_000L
    private val end = start + DAY
    private fun events() = ScreenGaps(start, end)
    private fun off(at: Long) = DisplayEvent(at, DisplayChange.OFF)
    private fun on(at: Long) = DisplayEvent(at, DisplayChange.ON)
    private fun restart(at: Long) = DisplayEvent(at, DisplayChange.RESTART)
    private fun find(vararg entries: DisplayEvent): List<ScreenGap> = events().apply { entries.forEach(::add) }
        .suggestions(emptyList())

    @Test fun onlyCompletedIntervalsInsideTheRequestedPeriod() {
        assertTrue(find().isEmpty())
        assertTrue(find(off(start)).isEmpty())
        assertTrue(find(on(end)).isEmpty())
        assertTrue(find(off(start - 1), on(start + 8 * HOUR)).isEmpty())
        assertTrue(find(off(end - 8 * HOUR), on(end + 1)).isEmpty())
        assertTrue(find(off(start), restart(start + HOUR), on(start + 3 * HOUR)).isEmpty())
        assertTrue(find(off(start + HOUR), on(start), on(start + 8 * HOUR)).isEmpty())
        assertTrue(find(off(start), on(start + 2 * HOUR - 1)).isEmpty())
        assertTrue(find(off(start), on(start + 16 * HOUR + 1)).isEmpty())
        val shortest = ScreenGap(start, start + 2 * HOUR)
        assertEquals(listOf(shortest), find(off(start), on(shortest.end)))
        val longest = ScreenGap(end - 16 * HOUR, end)
        assertEquals(listOf(longest), find(on(start), off(longest.start), on(end)))
        assertEquals(listOf(longest), find(off(start), off(longest.start), on(end)))
        assertEquals(listOf(longest, shortest), find(off(start), on(shortest.end), off(longest.start), on(end)))
    }

    @Test fun briefScreenChecksAreSubtractedAndTheDraftMustStillBeConfirmed() {
        val mid = start + 3 * HOUR
        val next = mid + MINUTE + 1
        val until = start + 8 * HOUR
        val gap = find(off(start), on(mid), off(next), on(until)).single()
        assertEquals(ScreenGap(start, until, MINUTE + 1), gap)
        assertEquals(2, gap.awakeMin)
        assertEquals(478, gap.offMin)
        val draft = Night(start, end, note = "Trip", tags = listOf("Train"), dream = "The map", rating = 3.0)
        val suggestion = gap.fill(draft)
        assertEquals(draft.copy(end = until, sleepSec = 478 * 60), suggestion)
        assertEquals(end, draft.end)
        assertThrows(IllegalArgumentException::class.java) { gap.fill(draft.copy(source = Source.TRACKED)) }
        assertThrows(IllegalArgumentException::class.java) { gap.copy(interactiveMs = -1).fill(draft) }
        assertThrows(IllegalArgumentException::class.java) { gap.copy(interactiveMs = 30 * MINUTE + 1).fill(draft) }
        assertThrows(IllegalArgumentException::class.java) { gap.copy(end = start + 2 * HOUR).fill(draft) }
    }

    @Test fun screenChecksRoundUpOnlyWhenThereIsAFractionOfAMinute() {
        val middle = start + 3 * HOUR
        val until = start + 8 * HOUR
        val draft = Night(start, until)
        for ((elapsed, minutes) in listOf(0L to 0, 1L to 1, MINUTE - 1 to 1, MINUTE to 1, 5 * MINUTE to 5)) {
            val gap = find(off(start), on(middle), off(middle + elapsed), on(until)).single()
            assertEquals(minutes, gap.awakeMin)
            assertEquals(480 - minutes, gap.offMin)
            assertEquals((480 - minutes) * 60, gap.fill(draft).sleepSec)
        }
    }

    @Test fun adjacentPairsHaveLimitsAndNeverSpanARestart() {
        val mid = start + 3 * HOUR
        val until = start + 6 * HOUR
        val a = ScreenGap(start, mid)
        val b = ScreenGap(mid + 5 * MINUTE, until)
        val together = ScreenGap(start, until, 5 * MINUTE)
        assertEquals(listOf(together), find(off(start), on(mid), off(b.start), on(until)))
        assertEquals(listOf(ScreenGap(start, until)), find(off(start), on(mid), off(mid), on(until)))
        assertEquals(listOf(b, a), find(off(start), on(mid), restart(mid), off(b.start), on(until)))
        assertEquals(listOf(b, a), find(off(start), on(mid), on(mid - 1), off(b.start), on(until)))
        val later = b.copy(start = b.start + 1)
        assertEquals(listOf(later, a), find(off(start), on(mid), off(later.start), on(until)))
        val morning = b.copy(end = start + 16 * HOUR + 1)
        assertEquals(listOf(together.copy(end = morning.end - 1)), find(off(start), on(mid), off(b.start), on(morning.end - 1)))
        assertEquals(listOf(morning, a), find(off(start), on(mid), off(morning.start), on(morning.end)))
        assertEquals(listOf(a), find(off(start), on(mid), off(b.start), on(b.start + 10 * MINUTE - 1)))
        assertEquals(listOf(a), find(off(start), on(mid), off(mid), on(mid + MINUTE), off(mid + MINUTE), on(mid + HOUR)))
        assertEquals(listOf(together.copy(end = b.start + 10 * MINUTE)),
            find(off(start), on(mid), off(b.start), on(b.start + 10 * MINUTE)))
        val periods = events()
        for (i in 0..7) {
            val from = start + i * 65 * MINUTE
            periods.add(off(from))
            periods.add(on(from + HOUR))
        }
        assertEquals(listOf(ScreenGap(start, start + 450 * MINUTE, 30 * MINUTE)), periods.suggestions(emptyList()))
    }

    @Test fun existingJournalEntriesNeverCreateADuplicate() {
        val review = events()
        val wake = start + 7 * HOUR
        review.add(off(start))
        review.add(on(wake))
        val earlier = Night(start - HOUR, start)
        val later = Night(wake, wake + HOUR)
        assertEquals(listOf(ScreenGap(start, wake)), review.suggestions(listOf(earlier, later)))
        assertTrue(review.suggestions(listOf(earlier.copy(end = start + 1))).isEmpty())
        assertTrue(review.suggestions(listOf(later.copy(start = wake - 1))).isEmpty())
        assertTrue(review.suggestions(listOf(Night(start, wake, excluded = true))).isEmpty())
        assertTrue(review.suggestions(listOf(Night(start + HOUR, wake + HOUR, nap = true))).isEmpty())
        assertEquals(listOf(ScreenGap(start, wake)), review.suggestions(emptyList()))
    }

    @Test fun requestsCannotReachFurtherBackThanAWeek() {
        ScreenGaps(0, 1)
        ScreenGaps(0, 7 * DAY)
        assertThrows(IllegalArgumentException::class.java) { ScreenGaps(0, 7 * DAY + 1) }
        assertThrows(IllegalArgumentException::class.java) { ScreenGaps(-1, 1) }
        assertThrows(IllegalArgumentException::class.java) { ScreenGaps(5, 5) }
        assertThrows(IllegalArgumentException::class.java) { ScreenGaps(5, 4) }
    }
}
