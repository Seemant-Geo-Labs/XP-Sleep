package com.seemantgeolabs.xpsleep

import androidx.compose.ui.test.*
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class ConfirmationFlowTest : TrackingFixture() {
    private val goal = SleepGoal(GoalMetric.DURATION, 480, LocalDate.now().minusDays(2).toEpochDay(), 7, "Read more")

    /** Change the data while the old screen is stopped, before Compose sees the new value. */
    private fun recreateAfter(change: () -> Unit) {
        val scenario = ui.activityRule.scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        try {
            change()
            scenario.recreate()
        } finally {
            scenario.moveToState(Lifecycle.State.RESUMED)
        }
    }

    @Test fun removingAMixRequiresTheSameLevelsAfterRotation() {
        val wind = WindDown().save("Shore", mapOf("surf" to 40))
        store.configure { it.copy(windDown = wind) }
        shortcut("sounds")
        waitFor("Shore")
        fun remove() = ui.onNodeWithContentDescription("Remove Shore").performScrollTo().performClick()
        remove()
        waitFor("Remove")
        ui.activityRule.scenario.recreate()
        waitFor("Remove")
        val replaced = WindDown().save("Shore", mapOf("surf" to 41))
        recreateAfter { store.configure { it.copy(windDown = replaced) } }
        waitFor("Shore")
        ui.onNodeWithText("Remove").assertDoesNotExist()
        assertEquals(replaced, store.open().prefs.windDown)
        remove()
        ui.onNodeWithText("Remove").performClick()
        ui.waitUntil(5000) { store.open().prefs.windDown.saved.isEmpty() }
    }

    @Test fun namingAMixKeepsTheLevelsChosenBeforeTheDialogOpened() {
        val reviewed = store.open().prefs.mix
        shortcut("sounds")
        waitFor("Save mix")
        tap("Save mix")
        ui.onNodeWithText("Mix name").performTextInput("Reading")
        val changed = mapOf("fire" to 17)
        recreateAfter { store.configure { it.copy(mix = changed) } }
        waitFor("Reading")
        ui.onNodeWithText("Save").performClick()
        ui.waitUntil(5000) { "Reading" in store.open().prefs.windDown.saved }
        assertEquals(mapOf("Reading" to reviewed), store.open().prefs.windDown.saved)
        assertEquals(changed, store.open().prefs.mix)
    }

    private fun openChallenge() {
        store.configure { it.copy(personalGoal = goal) }
        waitFor("Sleep challenge")
        tap("Sleep challenge")
        waitFor(goal.reason)
    }

    @Test fun aReplacedChallengeClosesAnOldDraftInsteadOfOverwritingTheReplacement() {
        openChallenge()
        tap("Edit challenge")
        ui.onNodeWithText("Why this matters to me (optional)").performScrollTo().performTextReplacement("Earlier draft")
        ui.activityRule.scenario.recreate()
        waitFor("Earlier draft")
        val latest = goal.copy(reason = "Morning walk")
        recreateAfter { store.configure { it.copy(personalGoal = latest) } }
        waitFor("Edit challenge")
        ui.onNodeWithText("Save changes").assertDoesNotExist()
        ui.onNodeWithText(latest.reason).assertExists()
        tap("Edit challenge")
        waitFor(latest.reason)
        ui.onNodeWithText("Earlier draft").assertDoesNotExist()
        tap("Cancel")
        assertEquals(latest, store.open().prefs.personalGoal)
    }

    @Test fun removalAndRestartApplyOnlyToTheReviewedChallenge() {
        openChallenge()
        tap("Remove challenge")
        waitFor("Remove this challenge?")
        ui.activityRule.scenario.recreate()
        waitFor("Remove this challenge?")
        val next = goal.copy(target = 420)
        recreateAfter { store.configure { it.copy(personalGoal = next) } }
        waitFor("Restart challenge")
        ui.onNode(isDialog()).assertDoesNotExist()
        assertEquals(next, store.open().prefs.personalGoal)
        tap("Restart challenge")
        waitFor("Restart tomorrow?")
        val latest = next.copy(reason = "Regular mornings")
        store.configure { it.copy(personalGoal = latest) }
        waitFor(latest.reason)
        ui.onNode(isDialog()).assertDoesNotExist()
        assertEquals(latest, store.open().prefs.personalGoal)
    }

    @Test fun aNewBedtimeOrFavoriteListInvalidatesOnlyTheAffectedPrompt() {
        shortcut("bedtime")
        waitFor("Start at bedtime")
        tap("Start at bedtime")
        waitFor("Enable")
        recreateAfter { store.configure { it.copy(favoriteTags = listOf("Tea")) } }
        waitFor("Enable")
        recreateAfter { store.configure { it.copy(bedtime = 1250) } }
        waitFor("Start at bedtime")
        ui.onNodeWithText("Enable").assertDoesNotExist()
        assertFalse(store.open().prefs.autoTrack)
        tap("Favorite tags")
        ui.onNodeWithText("Separate with commas").performTextReplacement("Walk")
        recreateAfter { store.configure { it.copy(favoriteTags = listOf("Read")) } }
        waitFor("Favorite tags")
        ui.onNodeWithText("Separate with commas").assertDoesNotExist()
        tap("Favorite tags")
        ui.onNodeWithText("Separate with commas").assertTextContains("Read")
        assertEquals(listOf("Read"), store.open().prefs.favoriteTags)
    }

    @Test fun aWakeCheckWithANewDeadlineNeedsFreshConsentAfterRecreation() {
        val original = Alarm(checkMin = 5, options = WakeOptions(check = WakeCheck(10)))
        val check = requireNotNull(original.followUp(now(), false))
        checkCancellation(check, check.copy(fixed = requireNotNull(check.fixed) + MINUTE), "Cancel check")
    }

    @Test fun anUpdatedGoalAlarmNeedsFreshConsentEvenAtTheSameTime() {
        val settings = store.open().prefs
        val alarm = settings.goalAlarm().toAlarm(now(), settings)
        checkCancellation(alarm, alarm.copy(title = "Revised goal"), "Cancel alarm")
    }

    private fun checkCancellation(before: Alarm, after: Alarm, button: String) {
        clock.schedule(before)
        shortcut("alarms")
        waitFor("Cancel")
        tap("Cancel")
        waitFor(button)
        ui.activityRule.scenario.recreate()
        waitFor(button)
        recreateAfter { clock.schedule(after, before) }
        waitFor("Cancel")
        ui.onNodeWithText(button).assertDoesNotExist()
        assertEquals(after, clock.book.planned?.alarm)
        assertThrows(IllegalArgumentException::class.java) { clock.remove(before.id, before) }
        tap("Cancel")
        ui.onNodeWithText(button).performClick()
        ui.waitUntil(5000) { clock.book.alarms.isEmpty() }
        assertNull(clock.book.planned)
    }
}
