package com.seemantgeolabs.xpsleep

import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class JournalTagsFlowTest : TrackingFixture() {
    private val source = "XpFootpath"
    private val target = "XpPark"
    private val renamed = "XpEveningWalk"
    private val start = now() - 403 * DAY
    private val original = Night(start, start + HOUR, tags = listOf(source, target), note = "Before #$source")
    private val later = Night(start + DAY, start + DAY + HOUR, tags = listOf(source.lowercase()), nap = true)

    private fun open() {
        store.configure { it.copy(favoriteTags = listOf(source, target)) }
        store.save(Session(original))
        store.save(Session(later))
        shortcut("journal")
        waitFor("Manage tags")
        ui.onNodeWithText("Manage tags").performClick()
        waitFor("Find a tag")
        waitFor(source)
    }

    private fun choose(tag: String) {
        waitFor(tag)
        ui.onNodeWithText(tag).performClick()
        waitFor("Edit tag")
    }

    private fun draft(name: String) {
        ui.onNodeWithText("New tag name").performTextReplacement(name)
    }

    @Test fun confirmMergingTwoTagsThenRemoveTheTagWithoutErasingNotesOrSleepEntries() {
        open()
        ui.onNodeWithText("Find a tag").performTextInput("NoResults123")
        waitFor("No matching tags.")
        ui.onNodeWithContentDescription("Clear search").performClick()
        choose(source)
        draft("one,two")
        ui.onNodeWithText("Review rename").assertIsNotEnabled()
        draft(target.lowercase())
        ui.onNodeWithText("Review merge").performClick()
        waitFor("Merge tag?")
        ui.onNodeWithText("Entries with both", substring = true).assertExists()
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(original, store.session(original.id)?.night)
        ui.onNodeWithText("Review merge").performClick()
        ui.onNodeWithText("Merge").performClick()
        ui.waitUntil(8000) { store.open().prefs.favoriteTags == listOf(target) }
        assertEquals(listOf(target), store.session(later.id)?.night?.tags)
        choose(target)
        ui.onNodeWithText("Remove tag").performClick()
        waitFor("Remove tag?")
        ui.onNodeWithText("Remove").performClick()
        ui.waitUntil(8000) { store.open().prefs.favoriteTags.isEmpty() }
        assertEquals(original.copy(tags = emptyList()), store.session(original.id)?.night)
        assertEquals(later.copy(tags = emptyList()), store.session(later.id)?.night)
        back()
        waitFor("Notes, dreams or tags")
        ui.onNodeWithText("Notes, dreams or tags").performTextInput("#$source")
        waitFor("No matching entries. Try another filter.")
        ui.onNodeWithText("Notes, dreams or tags").performTextReplacement(source)
        waitFor("1 entry · by wake date")
    }

    @Test fun rotatingDuringARenameKeepsTheDraftAndRequiresReviewBeforeAnyWrite() {
        open()
        choose(source)
        draft(renamed)
        ui.onNodeWithText("Review rename").performClick()
        waitFor("Rename tag?")
        ui.activityRule.scenario.recreate()
        waitFor(renamed)
        assertEquals(original, store.session(original.id)?.night)
        ui.onNodeWithText("Review rename").performClick()
        ui.onNodeWithText("Rename").performClick()
        ui.waitUntil(8000) { store.open().prefs.favoriteTags == listOf(renamed, target) }
        assertEquals(original.copy(tags = listOf(renamed, target)), store.session(original.id)?.night)
        assertEquals(later.copy(tags = listOf(renamed)), store.session(later.id)?.night)
    }
}
