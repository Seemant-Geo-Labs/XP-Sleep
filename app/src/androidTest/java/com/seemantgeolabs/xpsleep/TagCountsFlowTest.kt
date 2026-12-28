package com.seemantgeolabs.xpsleep

import androidx.compose.ui.test.*
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class TagCountsFlowTest : TrackingFixture() {
    private val end = LocalDate.now().minusDays(56)
    private val more = "Increase count for Caffeine"
    private val less = "Decrease count for Caffeine"

    private fun press(label: String) = ui.onNodeWithContentDescription(label).performScrollTo().performClick()
    private fun dialog(text: String) = ui.onNodeWithText(text).performClick()

    @Test fun startingEditingAndSavingCountsPreservesTheDraftAcrossRotation() {
        tap("Add tags")
        dialog("Caffeine")
        tap("Set tag counts")
        press(more)
        waitFor("Caffeine ×2")
        press(more)
        waitFor("Caffeine ×3")
        ui.activityRule.scenario.recreate()
        waitFor("Caffeine ×3")
        ui.onNodeWithContentDescription(more).assertIsEnabled()
        dialog("Done")
        waitFor("1 tag")
        tap("Start sleep tracking")
        waitFor("Session tags")
        assertEquals(listOf("Caffeine_3x"), store.checkpoint()?.run?.tags)
        tap("Session tags")
        tap("Set tag counts")
        press(less)
        waitFor("Caffeine ×2")
        dialog("Cancel")
        assertEquals(listOf("Caffeine_3x"), store.checkpoint()?.run?.tags)
        tap("Session tags")
        tap("Set tag counts")
        repeat(3) { press(less) }
        waitFor("Caffeine ×0")
        ui.onNodeWithContentDescription(less).assertIsNotEnabled()
        dialog("Done")
        ui.waitUntil(5000) { store.checkpoint()?.run?.tags == listOf("Caffeine_0x") }
        tap("End sleep")
        dialog("End & save")
        waitFor("Sleep report")
        val entry = store.open().history.single { it.id !in previous }
        assertEquals(listOf("Caffeine_0x"), entry.tags)
        tap("Edit times, notes and tags")
        tap("Set tag counts")
        press(more)
        ui.onNodeWithText("Caffeine ×0").assertDoesNotExist()
        ui.onNode(hasText("Caffeine") and isSelectable()).assertIsSelected()
        tap("Save changes")
        waitFor("Sleep report")
        assertEquals(listOf("Caffeine"), store.session(entry.id)?.night?.tags)
    }

    @Test fun conflictingImportedAmountsRemainSeparateUntilTheOwnerRemovesOne() {
        val wake = end.at(420)
        val original = Session(Night(wake - 8 * HOUR, wake, tags = listOf("Caffeine_2x", "Caffeine_4x"),
            note = "Morning #Caffeine_4x"))
        store.save(original)
        ui.runOnUiThread { ViewModelProvider(ui.activity)[SleepModel::class.java].report(original.night.id) }
        waitFor("Edit times, notes and tags")
        tap("Edit times, notes and tags")
        tap("Set tag counts")
        ui.onAllNodesWithContentDescription(more).assertCountEquals(2)
        ui.onAllNodesWithContentDescription(more)[0].assertIsNotEnabled()
        ui.onAllNodesWithContentDescription(less)[1].assertIsNotEnabled()
        tap("Caffeine ×4")
        press(more)
        waitFor("Caffeine ×3")
        val note = "Morning #Caffeine_4x. Walked."
        ui.onNodeWithText("Notes").performScrollTo().performTextReplacement(note)
        waitFor(note)
        Espresso.closeSoftKeyboard()
        ui.onNodeWithText("Save changes").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        waitFor("Sleep report")
        val saved = requireNotNull(store.session(original.night.id))
        assertEquals(listOf("Caffeine_3x"), saved.night.tags)
        assertEquals(note, saved.night.note)
    }

    @Test fun trendsShowReadingsForEachCountWhileExactTagsAndNapsStaySeparate() {
        for (i in 0..5) {
            val wake = end.minusDays(i.toLong()).at(420)
            val amount = when (i) {
                0, 1 -> "Caffeine_0x"
                2, 3 -> "Caffeine"
                else -> "Caffeine_3x"
            }
            val pulse = listOf(58, 60, 66, null, 75, 73)[i]
            val length = listOf(480, 480, 450, 450, 410, 430)[i]
            store.save(Session(Night(wake - length * MINUTE, wake, tags = listOf(amount), avgBpm = pulse)))
        }
        val nap = end.at(850)
        store.save(Session(Night(nap, nap + HOUR, nap = true, avgBpm = 99, tags = listOf("Caffeine_3x"))))
        val before = store.open().history
        ui.onNodeWithText("Trends").performClick()
        repeat(8) { press("Earlier") }
        tap("Tag counts")
        waitFor("Caffeine · 6 nights")
        for (amount in listOf(0, 1, 3)) waitFor("×$amount · 2 nights")
        waitFor("8 h")
        waitFor("7 h 30 min")
        waitFor("7 h")
        press("Change measure by Caffeine count")
        ui.onNode(hasText("Heart rate") and hasAnyAncestor(isPopup())).performScrollTo().performClick()
        waitFor("59 bpm")
        waitFor("74 bpm")
        ui.onNodeWithText("×1 · 2 nights").assertDoesNotExist()
        ui.activityRule.scenario.recreate()
        waitFor("59 bpm")
        waitFor("74 bpm")
        tap("#Caffeine_3x")
        waitFor("With tag · 2 nights")
        waitFor("Without tag · 4 nights")
        assertEquals(before, store.open().history)
    }
}
