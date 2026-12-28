package com.seemantgeolabs.xpsleep.core

import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class TagCountsTest {
    private val end = LocalDate.of(2026, 11, 30)
    private val zone = ZoneId.of("UTC")

    private fun night(ago: Int, minutes: Int, vararg tags: String): Night {
        val wake = end.minusDays(ago.toLong()).at(435, zone)
        return Night(wake - minutes * MINUTE, wake, tags = tags.toList(), zone = zone.id)
    }

    @Test fun zeroOneAndSuffixesRoundTripWithoutChangingTheOriginal() {
        for (i in listOf(0, 1, 2, 9, 10, 55, 100, 998, 999)) {
            val raw = "Green_Tea_${i}X"
            val tag = TagCount(raw)
            assertEquals(raw, tag.label)
            assertEquals("Green_Tea", tag.name)
            assertEquals("green_tea", tag.key)
            assertEquals(i, tag.amount)
            assertEquals("Green_Tea ×$i", tag.display)
            assertEquals("Green_Tea_0x", tag.changed(0))
            assertEquals("Green_Tea", tag.changed(1))
            assertEquals("Green_Tea_999x", tag.changed(999))
            assertNull(tag.changed(-1))
            assertNull(tag.changed(1000))
        }
        assertEquals("☕_2x", TagCount("☕").changed(2))
        assertEquals("चाय ×3", TagCount("चाय_3x").display)
    }

    @Test fun literalNamesAndFieldLimitsArePreserved() {
        for (raw in listOf("late meal", "_2x", "1x", "tea_01x", "tea_3", "tea_-2x", "tea_2x now",
                "tea_1.5x", "tea_2x\n", "tea_1000x", "tea _2x", "#tea_3x", "tea_2×")) {
            val tag = TagCount(raw)
            assertEquals(raw, tag.name)
            assertEquals(raw, tag.display)
            assertEquals(1, tag.amount)
        }
        assertNull(TagCount("Tea_2x_3x").changed(1))
        assertNull(TagCount("Tea\n").changed(2))
        assertNull(TagCount("a".repeat(38)).changed(2))
        val name = "a".repeat(35) + "🍵"
        assertEquals(37, name.length)
        assertEquals("${name}_9x", TagCount(name).changed(9))
        assertNull(TagCount(name).changed(10))
        assertNull(TagCount("${name}_9x").changed(10))
        assertEquals(name, TagCount("${name}_9x").changed(1))
    }

    @Test fun incrementAndDecrementKeepOneChipInPlaceWithoutDroppingOtherTags() {
        val tags = listOf("Run", "COFFEE_3X", "Late meal")
        val selection = TagSelection(tags, listOf("Reading", "Coffee", "RUN", "coffee_2x", "reading"))
        assertEquals(listOf("Reading", "COFFEE_3X", "Run", "Late meal"), selection.options.map { it.label })
        assertEquals(tags, selection.chosen.map { it.label })
        assertEquals(listOf("Run", "COFFEE_4x", "Late meal"), selection.adjust(TagCount(tags[1]), 4))
        assertEquals(listOf("Run", "COFFEE", "Late meal"), selection.adjust(TagCount(tags[1]), 1))
        assertEquals(listOf("Run", "COFFEE_3X", "Late meal_0x"), selection.adjust(TagCount("Late meal"), 0))
        assertNull(selection.adjust(TagCount(tags[1]), 1000))
        assertNull(selection.adjust(TagCount("COFFEE"), 2))
        assertNull(selection.adjust(TagCount("Reading"), 3))
        val ambiguous = TagSelection(listOf("Tea_2x", "TEA_3x"), listOf("tea"))
        assertEquals(listOf("Tea_2x", "TEA_3x"), ambiguous.options.map { it.label })
        assertNull(ambiguous.adjust(TagCount("Tea_2x"), 4))
        val full = List(32) { "Tag $it" }
        assertEquals(full.dropLast(1) + "Tag 31_2x", TagSelection(full, emptyList()).adjust(TagCount(full.last()), 2))
    }

    @Test fun amountsRequirePairedGroupsWithObservedValuesIncludingRealZeroes() {
        val input = listOf(
            night(9, 490, "Coffee_0x", "Tea").rated(5.0).copy(avgBpm = 63),
            night(8, 480, "coffee_0X", "Tea").rated(4.0),
            night(7, 450, "COFFEE", "Tea_2x").rated(0.0).copy(avgBpm = 70),
            night(6, 440, "coffee_1x", "Tea_2x").rated(3.0).copy(avgBpm = 68),
            night(5, 420, "Coffee_3x", "coffee_3X").rated(2.5).copy(avgBpm = 76),
            night(4, 430, "Coffee_3x").copy(avgBpm = 72),
            night(3, 300, "Coffee_2x", "Tea").rated(1.0),
            night(2, 300, "coffee_2x", "Coffee_0x").rated(1.0),
            night(1, 300, "Coffee_2x").copy(nap = true),
            night(0, 300).rated(1.0),
        )
        val data = Trends(input, 480, 10, end)
        val groups = data.countComparisons()
        assertEquals(listOf("Coffee", "Tea"), groups.map { it.name })
        assertEquals(listOf(6, 5), groups.map { it.nights })
        val readings = groups.first().readings
        assertEquals(listOf(
            CountReading(0, PeriodMean(2, 485.0)), CountReading(1, PeriodMean(2, 445.0)),
            CountReading(3, PeriodMean(2, 425.0))), readings[TrendMetric.SLEEP])
        assertEquals(listOf(CountReading(0, PeriodMean(2, 4.5)), CountReading(1, PeriodMean(2, 1.5))),
            readings[TrendMetric.RATING])
        assertEquals(listOf(CountReading(1, PeriodMean(2, 69.0)), CountReading(3, PeriodMean(2, 74.0))),
            readings[TrendMetric.PULSE])
        assertFalse(TrendMetric.OXYGEN in readings)
        assertTrue(TrendMetric.BED in readings)
        assertEquals(10, data.logged.size)
        assertEquals("coffee_0X", input[1].tags[0])
        assertTrue(Trends(input, 480, 4, end).countComparisons().isEmpty())
    }

    @Test fun amountGroupsSkipOverlapExclusionsAndNapTagsAndFollowTheMainSleepOnly() {
        val main = night(3, 420, "Walk_3x")
        val nap = Night(main.end + HOUR, main.end + 2 * HOUR, nap = true, tags = listOf("Walk"), zone = zone.id)
        val earlier = listOf(night(6, 360, "Walk"), night(5, 390, "Walk"), night(4, 410, "Walk_3x"))
        val only = earlier + main
        fun groups(nights: List<Night>) = Trends(nights, 480, 7, end).countComparisons()
        assertTrue(groups(earlier + nap).isEmpty())
        assertTrue(groups(earlier + main.copy(excluded = true)).isEmpty())
        assertTrue(groups(only + main.copy(id = newId())).isEmpty())
        assertEquals(4, groups(only + nap.copy(nap = false)).single().nights)
        val comparison = groups(only + nap).single()
        assertEquals(listOf(375.0, 415.0), comparison.readings.getValue(TrendMetric.SLEEP).map { it.mean.value })
        assertEquals(4, comparison.nights)
    }

    @Test fun importedNotesRetainExactQuantityLabelsThroughEditsAndCsv() {
        val csv = """
            Id,Tz,From,To,Sched,Hours,Rating,Comment,Framerate,Snore,Noise,Cycles,DeepSleep,LenAdjust,Geo
            0,UTC,28. 12. 2026 23:00,29. 12. 2026 7:00,,7.50,0,"#caffeine_3x #sport_2X #milk_0x",,55,2.2,4,0.35,0,
        """.trimIndent()
        val entry = buildList { SleepCsv.read(csv.byteInputStream()) { add(it) } }.single()
        val tags = entry.night.tags
        assertEquals(listOf("caffeine_3x", "sport_2X", "milk_0x"), tags)
        val labels = requireNotNull(TagSelection(tags, emptyList()).adjust(TagCount(tags[0]), 2))
        val changed = JournalEdit(entry, entry.night, entry.night.awakeMinutes).save(labels.joinToString(), entry.night.end)
        assertEquals(entry.night.note, changed.night.note)
        assertEquals(listOf("caffeine_2x", "sport_2X", "milk_0x"), changed.night.tags)
        val out = ByteArrayOutputStream()
        SleepCsv.write(listOf(changed.night), out)
        val back = buildList { SleepCsv.read(out.toByteArray().inputStream()) { add(it) } }.single()
        assertEquals(changed.night, back.night)
        assertEquals(listOf(2, 2, 0), back.night.tags.map { TagCount(it).amount })
    }
}
