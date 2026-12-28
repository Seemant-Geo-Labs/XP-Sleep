package com.seemantgeolabs.xpsleep

import com.seemantgeolabs.xpsleep.core.*
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class LocalSearchTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val day = LocalDate.of(2026, 12, 2)
    private val at = day.at(60, zone)
    private val morning = Alarm(title = "Forest Run", minute = 450)
    private val evening = morning.copy(id = newId(), minute = 1170, enabled = false)
    private val override = Alarm(title = "Studio", days = 127, minute = 585,
        repeat = RepeatRule(exceptions = mapOf(day.toEpochDay() to 590)))
    private val alarms = listOf(morning, evening, override)
    private val first = Night(at - 8 * HOUR, at, zone = zone.id, tags = listOf("Walk"), note = "Pine forest", dream = "Train")
    private val second = first.copy(id = newId(), start = at + 9 * DAY, end = at + 10 * DAY, note = "Walk", tags = listOf("Bus"))
    private val history = listOf(second, first)

    private fun search(query: String, entries: List<Alarm> = alarms) = runBlocking {
        LocalSearch(query).find(entries, history, at, zone)
    }

    @Test fun blankPunctuationAndMissingTermsRevealNoPersonalData() {
        for (text in listOf("", "  \t", "#", "ZZ-not-found", "25:61")) assertTrue(search(text).empty)
        assertTrue(search(first.id).empty)
        assertTrue(search(morning.id).empty)
        assertTrue(search("snooze", listOf(requireNotNull(morning.followUp(at, true)))).alarms.isEmpty())
        assertTrue(search("Forest", listOf(requireNotNull(morning.followUp(at, true)))).alarms.isEmpty())
    }

    @Test fun aSingleMatchInAnySectionIsEnoughToShowResults() {
        for (term in listOf("sonar", "Studio", "#Bus")) {
            val results = search(term)
            assertFalse(term, results.empty)
            assertEquals(term, 1, results.settings.size + results.alarms.size + results.nights.size)
        }
    }

    @Test fun cancellingASearchStopsItBeforeTheNextPrivateEntry() = runBlocking {
        var read = 0
        val search = launch {
            val entries = object : AbstractList<Night>() {
                override val size = 1000
                override fun get(index: Int): Night {
                    read++
                    if (index == 0) cancel()
                    return first
                }
            }
            LocalSearch("Train").find(alarms, entries, at, zone)
            fail("A cancelled search returned matches.")
        }
        search.join()
        assertTrue(search.isCancelled)
        assertEquals(1, read)
    }

    @Test fun rankingIncludesAliasesAndOpensTheExactSection() {
        assertEquals("Sonar", search("SonaR").settings.first().target)
        assertEquals("Bluetooth sensor", search("  heart    rAte  ").settings.single().target)
        assertEquals("Bluetooth sensor", search("oximeter battery").settings.single().target)
        assertEquals("Bluetooth sensor", search("skin contact").settings.single().target)
        assertEquals("Dismissal task", search("qr").settings.single().target)
        assertEquals("Dismissal task", search("scan barcode").settings.single().target)
        assertEquals("Score and trends", search("cutoff").settings.single().target)
        assertEquals("Spreadsheet", search("export csv").settings.single().target)
        assertEquals(Page.DATA, search("Sleep as Android").settings.single().page)
        assertEquals(Page.TRENDS, search("PDF").settings.single().page)
        assertEquals("Weekly review", search("advice").settings.single().target)
        assertEquals("Tags and sleep", search("compare tagged").settings.single().target)
        assertEquals("Tag counts", search("caffeine quantity").settings.single().target)
        assertEquals("Morning rating patterns", search("bedtime regression").settings.single().target)
        assertEquals(Page.TRENDS, search("paired charts").settings.single().page)
        assertEquals("Moving averages", search("rolling average").settings.single().target)
        assertEquals("Flip to pause", search("timed pause").settings.single().target)
        assertEquals("Backup alarm", search("backup alarm").settings.first().title)
        assertEquals("Smart wake-up", search("wake-up smart").settings.single().title)
        assertEquals("Sleep goal alarm", search("goal countdown").settings.single().title)
        assertEquals("Home and mornings", search("quick settings tile").settings.single().title)
        assertEquals("Home and mornings", search("bedtime widget").settings.single().title)
        assertEquals(Page.TAGS, search("rename tag").settings.single().page)
        assertEquals(Page.SOUNDS, search("local playlist").settings.single().page)
        assertEquals(Page.SOUNDS, search("stereo mixer").settings.single().page)
        assertEquals("Sound and light", search("40 Hz beat").settings.single().target)
        assertEquals("Sound and light", search("gentle volume").settings.single().target)
        assertEquals("Sound and light", search("vibration delay").settings.single().target)
        assertEquals(topics.size, topics.distinctBy { it.title }.size)
    }

    @Test fun timesDistinguishExactDayPeriodsAndIncludeDisabledAlarms() {
        assertEquals(listOf(morning, evening), search("Forest 7:30").alarms)
        assertEquals(listOf(morning, evening), search("RUN").alarms)
        for (query in listOf("7:30 AM", "07:30", "7:30am forest", "07:30 aM")) {
            assertEquals(query, listOf(morning), search(query).alarms)
        }
        for (query in listOf("7:30 pm", "19:30", "run 7:30PM")) {
            assertEquals(query, listOf(evening), search(query).alarms)
        }
        for (query in listOf("7:31", "7:30 Stella", "19:30am", "00:30 PM")) {
            assertTrue(query, search(query).alarms.isEmpty())
        }
        assertEquals(listOf(override), search("9:45").alarms)
        assertEquals(listOf(override), search("09:50").alarms)
        assertEquals(listOf(override), search("9:50am studio").alarms)
        assertTrue(search("9:50pm studio").alarms.isEmpty())
    }

    @Test fun noonMidnightAndTenOClockWorkInBothFormats() {
        val midnight = Alarm(minute = 0)
        val noon = Alarm(minute = 720)
        val late = Alarm(minute = 1320)
        val entries = listOf(midnight, noon, late)
        assertEquals(entries.take(2), search("12:00", entries).alarms)
        assertEquals(listOf(midnight), search("12:00 am", entries).alarms)
        assertEquals(listOf(midnight), search("00:00", entries).alarms)
        assertEquals(listOf(noon), search("12:00 pm", entries).alarms)
        assertEquals(listOf(late), search("10:00", entries).alarms)
        assertEquals(listOf(late), search("22:00", entries).alarms)
        assertTrue(search("00:00 am", entries).alarms.isEmpty())
        assertTrue(search("22:00 PM", entries).alarms.isEmpty())
        val one = Alarm(minute = 60)
        val afternoon = Alarm(minute = 780)
        val pair = listOf(one, afternoon)
        assertEquals(listOf(one), search("1:00am", pair).alarms)
        assertEquals(listOf(afternoon), search("01:00 pm", pair).alarms)
        assertTrue(search("13:00 PM", pair).alarms.isEmpty())
    }

    @Test fun matchesJournalFieldsAcrossWordsAndUsesEachEntriesRecordedZone() {
        assertEquals(listOf(first), search("Train Walk Pine").nights)
        assertEquals(history, search("walk").nights)
        assertEquals(listOf(first), search("#waLk").nights)
        assertEquals(listOf(second), search("#bus").nights)
        assertEquals(listOf(first), search("2026-12-02").nights)
        assertEquals(listOf(second), search("2026-12-12").nights)
        assertTrue(search("#Train").empty)
        assertTrue(search("#2026").empty)
        assertTrue(search("#sonar").settings.isEmpty())
        assertTrue(search("#forest").alarms.isEmpty())
        assertEquals(history, search("train").nights)
    }

    @Test fun bedtimeAndWakeTimesCanBeCombinedWithDatesNotesAndTags() {
        assertEquals(history, search("1:00 am").nights)
        assertEquals(listOf(first), search("5:00 PM").nights)
        assertEquals(listOf(first), search("17:00 Pine").nights)
        assertEquals(listOf(first), search("2026-12-02 1:00").nights)
        assertEquals(listOf(second), search("1:00 bus").nights)
        assertTrue(search("1:00 pm").nights.isEmpty())
        assertTrue(search("#1:00").empty)
        assertTrue(search("05:00 Pine").nights.isEmpty())
        assertTrue(search("1:01").nights.isEmpty())
    }
}
