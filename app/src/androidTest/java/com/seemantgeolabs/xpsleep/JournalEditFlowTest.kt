package com.seemantgeolabs.xpsleep

import android.view.View
import android.widget.TimePicker
import androidx.compose.ui.test.*
import androidx.lifecycle.ViewModelProvider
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

/** Open the native time dialog from Compose and confirm through the platform's positive button. */
internal fun chooseTime(hour: Int, minute: Int) {
    onView(isAssignableFrom(TimePicker::class.java)).perform(object : ViewAction {
        override fun getConstraints() = isAssignableFrom(TimePicker::class.java)
        override fun getDescription() = "Set the Android clock to $hour:$minute"
        override fun perform(controller: UiController, view: View) {
            val picker = view as TimePicker
            picker.hour = hour
            picker.minute = minute
            controller.loopMainThreadUntilIdle()
        }
    })
    onView(withId(android.R.id.button1)).perform(click())
}

@RunWith(AndroidJUnit4::class)
class JournalEditFlowTest : TrackingFixture() {
    private val start = LocalDate.now().minusDays(74).at(240)
    private val end = start + 10 * MINUTE
    private val original = Night(start, end, sleepSec = 531, note = "Evening #Run", tags = listOf("Run"))

    private fun openEditor(record: Session) {
        store.configure { it.copy(use24h = true) }
        store.save(record)
        ui.runOnUiThread { ViewModelProvider(ui.activity)[SleepModel::class.java].report(record.night.id) }
        waitFor("Edit times, notes and tags")
        tap("Edit times, notes and tags")
        waitFor("Save changes")
    }

    @Test fun trimmingCanBeCanceledAndRequiresConfirmationBeforeDeletingAFavoriteClip() {
        val first = newId()
        val last = newId()
        val samples = List(10) { Sample(start + it * MINUTE, 60, Phase.QUIET, movement = it) }
        val recordings = listOf(Event(start, EventType.SNORE, clip = first, starred = true),
            Event(start + 5 * MINUTE, EventType.TALK, clip = last))
        val session = Analysis.finish(Running(start, Preferences()), end, samples, recordings)
        val id = session.night.id
        Wav.save(store.clip(first), ShortArray(220))
        Wav.save(store.clip(last), ShortArray(230))
        try {
            openEditor(session)
            tap("04:00")
            chooseTime(3, 59)
            tap("Save changes")
            waitFor("Recorded intervals can only be shortened.")
            assertEquals(session, store.session(id))
            tap("Reset times")
            tap("04:00")
            chooseTime(4, 2)
            waitFor("8 min")
            tap("Save changes")
            waitFor("Trim this recording?")
            ui.onNodeWithText("deletes 1 clip, including 1 starred", substring = true).assertExists()
            ui.onNodeWithText("Cancel").performClick()
            assertEquals(session, store.session(id))
            assertTrue(store.clip(first).exists())
            tap("Save changes")
            ui.activityRule.scenario.recreate()
            waitFor("Trim this recording?")
            ui.onNodeWithText("Trim").performClick()
            waitFor("Sleep report")
            assertEquals(Analysis.trim(session, start + 2 * MINUTE, end), store.session(id))
            assertFalse(store.clip(first).exists())
            assertTrue(store.clip(last).exists())
            assertEquals(previous + id, store.state.value.history.map { it.id }.toSet())
        } finally {
            store.clip(first).delete()
            store.clip(last).delete()
        }
    }

    @Test fun changingAManualNoteRetainsFractionalMinutesAndHonorsRemovedTags() {
        openEditor(Session(original))
        tap("04:00")
        chooseTime(4, 0)
        ui.onNode(hasText("Run") and isSelected()).performScrollTo().performClick()
        ui.onNodeWithText("Tags, separated by commas").assertTextEquals("Tags, separated by commas", "")
        ui.onNodeWithText("Notes").performScrollTo().performTextReplacement("Evening #Run #Yoga")
        ui.onNodeWithText("Dream journal").performScrollTo().performTextInput("A quiet lake")
        tap("Save changes")
        waitFor("Sleep report")
        waitFor("Yoga")
        val updated = original.copy(note = "Evening #Run #Yoga", dream = "A quiet lake", tags = listOf("Yoga"))
        assertEquals(Session(updated), store.session(original.id))
        tap("Edit times, notes and tags")
        waitFor("04:10")
        tap("04:10")
        chooseTime(4, 15)
        ui.onNodeWithContentDescription("One minute more awake").performScrollTo().performClick()
        tap("Save changes")
        waitFor("Sleep report")
        assertEquals(Session(updated.copy(end = end + 5 * MINUTE, sleepSec = 780)), store.session(original.id))
    }

    @Test fun aMarkerChangeInvalidatesDraftAndDeleteConsentAcrossRecreation() {
        val before = Session(original)
        openEditor(before)
        ui.onNodeWithText("Notes").performScrollTo().performTextReplacement("Draft")
        val first = before.copy(events = listOf(Event(start, EventType.NOTE, "Earlier")))
        store.save(first, before)
        ui.activityRule.scenario.recreate()
        waitFor("Go back")
        ui.onNodeWithText("Save changes").assertDoesNotExist()
        ui.onNodeWithText("Go back").performClick()
        waitFor("Delete this entry")
        tap("Delete this entry")
        waitFor("Delete")
        val latest = first.copy(events = listOf(Event(start, EventType.NOTE, "Changed")))
        store.save(latest, first)
        ui.activityRule.scenario.recreate()
        waitFor("Delete this entry")
        ui.onNodeWithText("Delete").assertDoesNotExist()
        assertThrows(IllegalArgumentException::class.java) { store.delete(original.id, first) }
        assertEquals(latest, store.session(original.id))
        tap("Delete this entry")
        ui.onNodeWithText("Delete").performClick()
        waitFor("Add sleep")
        assertNull(store.session(original.id))
    }

    @Test fun splitAndJoinConsentBelongToTheOriginalTimelinesAcrossRecreation() {
        val readings = List(10) { Sample(start + it * MINUTE, 60, Phase.STILL) }
        val source = Analysis.finish(Running(start, Preferences()), end, readings, emptyList())
        store.save(source)
        ui.runOnUiThread { ViewModelProvider(ui.activity)[SleepModel::class.java].report(source.night.id) }
        waitFor("Edit timeline")
        tap("Edit timeline")
        tap("Split here")
        val split = hasText("Split") and hasClickAction() and hasAnyAncestor(isDialog())
        ui.onNode(split).assertIsDisplayed()
        ui.activityRule.scenario.recreate()
        waitFor("Split here")
        ui.onNode(split).assertIsDisplayed()
        val updated = source.copy(events = listOf(Event(start, EventType.NOTE, "Added marker")))
        store.save(updated, source)
        ui.activityRule.scenario.recreate()
        waitFor("Split here")
        ui.onNode(split).assertDoesNotExist()
        ui.onNode(isDialog()).assertDoesNotExist()
        assertEquals(updated, store.session(source.night.id))
        tap("Split here")
        ui.onNode(split).performClick()
        waitFor("Join recordings")
        val other = store.state.value.history.single { it.id !in previous && it.id != source.night.id }
        val label = other.date.format(com.seemantgeolabs.xpsleep.ui.stamp("EEE, MMM d"))
        tap(label)
        waitFor("Join these recordings?")
        ui.activityRule.scenario.recreate()
        waitFor("Join these recordings?")
        val latter = requireNotNull(store.session(other.id))
        val edited = latter.copy(events = listOf(Event(other.start, EventType.NOTE, "Changed marker")))
        store.save(edited, latter)
        ui.activityRule.scenario.recreate()
        waitFor("A recording changed. Review both entries before joining them.")
        ui.onNodeWithText("Join").assertDoesNotExist()
        tap("Close")
        assertEquals(edited, store.session(other.id))
        tap(label)
        waitFor("Join these recordings?")
        ui.onNodeWithText("Join").performClick()
        ui.waitUntil(10_000) { store.state.value.history.size == previous.size + 1 }
        assertEquals(updated.events + edited.events, store.session(source.night.id)?.events)
    }

    @Test fun csvSummariesShowReadOnlyTimesAndPreserveAllMeasurements() {
        val imported = original.copy(source = Source.SLEEP_AS_ANDROID, zone = "Pacific/Auckland",
            avgBpm = 67, avgBreaths = 17, importedScheduledAt = end + HOUR, importedLengthAdjustment = -0.5)
        openEditor(Session(imported))
        waitFor("The original times preserve this entry’s readings and estimates.")
        ui.onNodeWithText("Times in Pacific/Auckland").assertExists()
        ui.onNodeWithText("Minutes awake").assertDoesNotExist()
        tap("Nap")
        tap("Include in trends")
        tap("Save changes")
        waitFor("Sleep report")
        waitFor("Original alarm time")
        waitFor("Original LenAdjust value")
        assertEquals(Session(imported.copy(nap = true, excluded = true)), store.session(imported.id))
    }
}
