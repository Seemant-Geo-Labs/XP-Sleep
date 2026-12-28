package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class JournalTagsTest {
    private val at = 1790000000000L
    private val history = listOf(
        Night(at, at + HOUR, nap = true, tags = listOf("Tea", "tea", "Walk")),
        Night(at - DAY, at - DAY + HOUR, tags = listOf("walk", "TEA", "Jog"), excluded = true),
        Night(at - 2 * DAY, at - 2 * DAY + HOUR, tags = listOf("Lunch", "Coffee")),
    )

    @Test fun countsUseEachEntryOnceWithFavoriteOrLatestSpelling() {
        val favorites = listOf("COFFEE", "Unused", "tEA", "Tea")
        val directory = journalTags(favorites, history)
        assertEquals(listOf(
            JournalTag("COFFEE", 1, true), JournalTag("Unused", 0, true), JournalTag("tEA", 2, true),
            JournalTag("Walk", 2, false), JournalTag("Jog", 1, false), JournalTag("Lunch", 1, false),
        ), directory)
        assertEquals(listOf(JournalTag("Unused", 0, true)), journalTags(listOf("Unused"), emptyList()))
        assertEquals(emptyList<JournalTag>(), journalTags(emptyList(), emptyList()))
    }

    @Test fun editingFavoritesCannotUndoARenameWhileTheEditorIsOpen() {
        val prefs = Preferences(favoriteTags = listOf("Walk", "Reading"))
        val changed = prefs.withFavorites(prefs.favoriteTags, "Hike, #Tea, Tea")
        assertEquals(prefs.copy(favoriteTags = listOf("Hike", "Tea")), changed)
        assertThrows(IllegalArgumentException::class.java) { changed.withFavorites(prefs.favoriteTags, "Walk") }
        assertEquals(emptyList<String>(), changed.withFavorites(changed.favoriteTags, "").favoriteTags)
    }

    @Test fun removalOrMergingTouchesOnlyTheNamedTagsInTheOriginalOrder() {
        val original = listOf("Dawn", "Hike", "Field", "HIKE", "Walk", "walk", "FIELD", "Trail", "Hikes")
        val renamed = TagChange("hike", "Long walk")
        assertEquals(listOf("Dawn", "Long walk", "Field", "Walk", "walk", "FIELD", "Trail", "Hikes"),
            renamed.applyTo(original))
        assertEquals(listOf("Dawn", "Field", "Walk", "walk", "FIELD", "Trail", "Hikes"),
            TagChange("hike", null).applyTo(original))
        val merged = listOf("Dawn", "Walk", "Field", "FIELD", "Trail", "Hikes")
        assertEquals(merged, TagChange("hike", "Walk").applyTo(original))
        assertEquals(merged, TagChange("Walk", "Hike").applyTo(original).map { if (it == "Hike") "Walk" else it })
        assertEquals(listOf("HIKE"), TagChange("hike", "HIKE").applyTo(listOf("Hike", "hike")))
        assertEquals(emptyList<String>(), TagChange("Walk", null).applyTo(listOf("walk", "WALK")))
        assertSame(original, TagChange("Run", "Walk").applyTo(original))
        assertEquals(9, original.size)
    }

    @Test fun blankCutOffOrCompoundReplacementNamesCannotBeApplied() {
        val long = "🌱".repeat(20)
        for (valid in listOf("a", "晚餐", "Early walk", "Coffee_3x", long)) {
            assertTrue(valid.validTagName())
            assertEquals(listOf(valid), TagChange("Old", valid).applyTo(listOf("old")))
            assertEquals(listOf("New"), TagChange(valid, "New").applyTo(listOf(valid)))
        }
        for (bad in listOf("", " ", " walk", "walk ", "#Many", "A,B", "a\nb", "a\u0000b", long + "a", "x\uD83C")) {
            assertFalse(bad.validTagName())
            assertThrows(IllegalArgumentException::class.java) { TagChange("Old", bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { TagChange("Walk", "Walk") }
        assertThrows(IllegalArgumentException::class.java) { TagChange("", null) }
        assertThrows(IllegalArgumentException::class.java) { TagChange(long + "b", null) }
        assertEquals(listOf("Repaired"), TagChange("Bad,label", "Repaired").applyTo(listOf("Bad,label")))
    }
}
