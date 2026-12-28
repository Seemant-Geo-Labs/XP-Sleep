package com.seemantgeolabs.xpsleep

import android.view.View
import android.widget.DatePicker
import androidx.compose.ui.test.*
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

internal fun chooseDate(date: LocalDate) {
    onView(isAssignableFrom(DatePicker::class.java)).perform(object : ViewAction {
        override fun getConstraints() = isAssignableFrom(DatePicker::class.java)
        override fun getDescription() = "Select $date in the calendar"
        override fun perform(controller: UiController, view: View) {
            (view as DatePicker).updateDate(date.year, date.monthValue - 1, date.dayOfMonth)
            controller.loopMainThreadUntilIdle()
        }
    })
    onView(withId(android.R.id.button1)).perform(click())
}

@RunWith(AndroidJUnit4::class)
class JournalFilterFlowTest : TrackingFixture() {
    private val day = LocalDate.of(2021, 3, 16)
    private val wake = day.at(446)
    private val tag = "AlderGrove"

    private fun saveClip(night: Night, starred: Boolean) {
        val clip = newId()
        val sound = Event(night.start, EventType.NOISE, clip = clip, starred = starred)
        Wav.save(store.clip(clip), shortArrayOf(100, -100))
        store.save(Session(night.copy(clipCount = 1, starredCount = if (starred) 1 else 0), events = listOf(sound)))
    }

    @Test fun categoryAndWakeDateCombineWithTagSearchAndSurviveRotation() {
        val tags = listOf(tag)
        saveClip(Night(wake - 8 * HOUR, wake, tags = tags, dream = "A dream"), true)
        saveClip(Night(wake - HOUR, wake + HOUR, tags = tags), false)
        store.save(Session(Night(wake + 5 * HOUR, wake + 6 * HOUR, nap = true, tags = tags)))
        store.save(Session(Night(wake + DAY - HOUR, wake + DAY, source = Source.TIMER, tags = tags, excluded = true)))
        store.save(Session(Night(wake - DAY - HOUR, wake - DAY, note = tag)))
        val initial = store.open()
        ui.onNodeWithText("Journal").performClick()
        waitFor("Notes, dreams or tags")
        val search = ui.onNodeWithText("Notes, dreams or tags")
        search.performTextInput("#${tag.lowercase()}")
        waitFor("4 entries · by wake date")
        for ((filter, count) in mapOf("Nights" to 3, "Naps" to 1, "Audio" to 2, "Starred" to 1,
            "Dreams" to 1, "Excluded" to 1, "Overlaps" to 2, "Timers" to 1)) {
            tap(filter)
            waitFor(if (count == 1) "1 entry · by wake date" else "$count entries · by wake date")
            ui.onNodeWithText(filter).assertIsSelected()
        }
        tap("All")
        search.performTextReplacement(tag)
        waitFor("5 entries · by wake date")
        ui.onNodeWithContentDescription("Clear search").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Filter by wake date").performScrollTo().performClick()
        chooseDate(day)
        search.performTextInput("#$tag")
        waitFor("3 entries · by wake date")
        tap("Timers")
        waitFor("No matching entries. Try another filter.")
        ui.activityRule.scenario.recreate()
        waitFor("No matching entries. Try another filter.")
        ui.onNodeWithText("Timers").assertIsSelected()
        ui.onNodeWithContentDescription("Clear date").performScrollTo().performClick()
        waitFor("1 entry · by wake date")
        assertEquals(initial, store.open())
    }
}
