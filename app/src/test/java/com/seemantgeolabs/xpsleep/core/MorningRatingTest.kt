package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

class MorningRatingTest {
    private val date = LocalDate.of(2026, 12, 4)
    private val end = date.at(420, ZoneId.of("UTC"))
    private fun night(offset: Int = 0): Night {
        val wake = end - offset * DAY
        return Night(wake - 8 * HOUR, wake, zone = "UTC", source = Source.TRACKED)
    }

    @Test fun zeroMeansAnAnswerOnlyWhenThePersonChoseIt() {
        val blank = night()
        val zero = blank.rated(0.0).checked()
        val ask = ScreenOptions(rateFirst = true)
        assertTrue(ask.askForRating(blank))
        assertNull(blank.morningRating)
        assertFalse(ask.askForRating(zero))
        assertEquals(0.0, zero.morningRating)
        assertEquals(blank, zero.rated(null))
        assertEquals(blank.copy(rating = 0.25), zero.rated(0.25))
        assertEquals("0.0", zero.rating.ratingText(Locale.ROOT))
        assertEquals("4.75", 4.75.ratingText(Locale.ROOT))
        assertEquals("4,25", 4.25.ratingText(Locale.GERMANY))
        assertEquals("%.2f".format(Locale.getDefault(), 4.25), 4.25.ratingText())
        assertEquals("4.5", 4.5.ratingText(Locale.ROOT))
        assertThrows(IllegalArgumentException::class.java) { zero.copy(rating = 4.0).checked() }
        assertThrows(IllegalArgumentException::class.java) { zero.rated(-0.25).checked() }
    }

    @Test fun oldJournalAndSpreadsheetZerosStayUnanswered() {
        val blank = night()
        val old = json.encodeToString(blank).replace(",\"ratedZero\":false", "")
        assertFalse(old.contains("ratedZero"))
        assertEquals(blank, json.decodeFromString<Night>(old).checked())
        val csv = csv(listOf(blank)).replace(",rated_zero,", ",").replace(",\"false\",\"false\"\r\n", ",\"false\"\r\n")
        assertFalse(csv.contains("rated_zero"))
        assertEquals(listOf(blank), read(csv))
        val exact = csv(listOf(blank.rated(0.0)))
        assertThrows(IllegalArgumentException::class.java) { read(exact.replace("\"0.0\"", "\"\"")) }
        assertThrows(IllegalArgumentException::class.java) { read(exact.replace("\"0.0\"", "\"3.0\"")) }
        assertThrows(IllegalArgumentException::class.java) { read(exact.replace("\"true\"", "\"yes\"")) }
    }

    @Test fun csvAndFullBackupPreserveEveryQuarterAndTheMissingValue() {
        val list = List(21) { night(it).rated(it / 4.0) } + night(21)
        assertEquals(list, read(csv(list)))
        val out = ByteArrayOutputStream()
        val info = BackupInfo(records = list.size, preferences = Preferences(), alarms = emptyList(), audio = false)
        Archive.write(out, info, list.asSequence().map { Session(it) }) { error("No audio") }
        val cache = Files.createTempDirectory("xp-rating").toFile()
        try {
            Archive.prepare(out.toByteArray().inputStream(), cache).use { staged ->
                assertEquals(list, staged.nights)
                for (n in list) assertEquals(Session(n), staged.session(n))
            }
        } finally { cache.deleteRecursively() }
    }

    private fun csv(list: List<Night>): String {
        val stream = ByteArrayOutputStream()
        SleepCsv.write(list, stream)
        return stream.toString("UTF-8")
    }

    private fun read(csv: String) = buildList { SleepCsv.read(csv.byteInputStream()) { add(it.night) } }

    @Test fun importedZeroAndQuarterAreDifferentFromMissingOrNegativeRatings() {
        fun exported(value: String) =
            read("Id,Tz,From,To,Hours,Rating,Comment\n${end - HOUR},UTC,,$end,1,$value,").single().morningRating
        assertNull(exported(""))
        assertNull(exported("-1"))
        assertEquals(0.0, exported("0.0"))
        assertEquals(0.25, exported("0.25"))
        assertEquals(4.75, exported("\"4,75\""))
    }

    @Test fun zeroCountsInSummariesComparisonsChartsAndOptedInPrintouts() {
        val entries = listOf(night().rated(0.0), night(1).rated(4.0)).map { it.copy(tags = listOf("Test")) } +
            listOf(night(2).rated(3.75), night(3).rated(3.25), night(4))
        val data = Trends(entries, 480, 5, date)
        assertEquals(2.75, data.rating)
        assertEquals(-1.5, data.tags.single().differenceRating)
        assertEquals(listOf(null, 3.25, 3.75, 4.0, 0.0), TrendSeries(data, TrendMetric.RATING).values)
        assertEquals(4, Milestones(JournalDays(entries), 480, date).rated)
        assertNull(data.diary().rows.last().rating)
        assertEquals(0.0, data.diary(includeRating = true).rows.last().rating)
        val history = (0..13).map { night(it).rated(if (it < 7) 0.0 else 4.25) }
        val review = WeeklyReview(JournalDays(history), date, ReportOptions())
        assertEquals(-4.25, review.changes.getValue(TrendMetric.RATING).difference, 0.0)
        assertEquals(WeeklyFocus.RATING, review.focus)
    }

    @Test fun editingSplittingCorrectingAndRejoiningPreserveTheFirstAnswer() {
        val n = Night(end - 2 * MINUTE, end, source = Source.TRACKED)
        val raw = Session(n, List(2) { Sample(n.start + it * MINUTE, 60, Phase.STILL) })
        val changed = JournalEdit(raw, n.rated(0.0), 0).save("", end)
        assertEquals(0.0, changed.night.morningRating)
        val (first, second) = Timeline.split(Timeline.correct(changed, 0..0, Correction.AWAKE), 1)
        assertEquals(0.0, first.night.morningRating)
        assertNull(second.night.morningRating)
        val combined = Timeline.merge(first, second.copy(night = second.night.rated(1.5)))
        assertEquals(0.0, combined.night.morningRating)
        val cleared = JournalEdit(combined, combined.night.rated(null), 1).save("", end)
        assertNull(cleared.night.morningRating)
    }
}
