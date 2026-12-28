package com.seemantgeolabs.xpsleep

import android.app.Application
import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.RESULT_ID
import com.seemantgeolabs.xpsleep.platform.notifications
import com.seemantgeolabs.xpsleep.tracking.Live
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import com.seemantgeolabs.xpsleep.ui.durationLabel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PersonalizationFlowTest : TrackingFixture() {
    private fun startTimer() {
        store.configure { it.copy(timerOnly = true) }
        waitFor("Start sleep timer")
        tap("Start sleep timer")
        waitFor("Pause")
    }

    private fun endTimer(): String {
        val id = requireNotNull(store.state.value.active).id
        tap("End sleep")
        ui.onNodeWithText("End & save").performClick()
        ui.waitUntil(15_000) { store.state.value.active == null && TrackingService.live.value.finishedId == null }
        return id
    }

    @Test fun savedScreenChoicesLeaveShortcutsAndInProgressSessionsIntact() {
        ui.onNodeWithContentDescription("Settings").performClick()
        tap("Home and mornings")
        tap("Alarms")
        tap("Stay on Sleep")
        tap("Time of day")
        tap("Report notification")
        val options = ScreenOptions(StartScreen.ALARMS, MorningScreen.SLEEP, reportNotification = false, alarmOrder = AlarmOrder.TIME)
        ui.waitUntil(5000) { store.state.value.prefs.screens == options }
        ui.activityRule.scenario.recreate()
        waitFor("When I open XP-Sleep")
        ui.onNodeWithText("Time of day").assertIsSelected()
        back()
        assertEquals(Page.ALARMS, launch())
        assertEquals(Page.JOURNAL, launch("journal"))
        startTimer()
        assertEquals(Page.SLEEP, launch())
        context.notifications().cancel(RESULT_ID)
        val id = endTimer()
        waitFor("Start sleep timer")
        assertTrue(requireNotNull(store.session(id)).night.pendingTimer)
        assertTrue(context.notifications().activeNotifications.none { it.id == RESULT_ID })
        assertEquals(options, store.state.value.prefs.screens)
    }

    private fun launch(shortcut: String? = null) = ui.runOnIdle {
        val model = SleepModel(context.applicationContext as Application, SavedStateHandle())
        val initial = Intent(Intent.ACTION_MAIN)
        if (shortcut != null) initial.putExtra("page", shortcut)
        model.open(initial)
        val page = model.route.page
        model.go(Page.SETTINGS)
        model.open(Intent(Intent.ACTION_MAIN))
        assertEquals(Page.SETTINGS, model.route.page)
        page
    }

    @Test fun ratingCanBeSkippedOrSavedBeforeResultsAndClearedAfterward() {
        ui.onNodeWithContentDescription("Settings").performClick()
        tap("Home and mornings")
        tap("Rate before results")
        ui.waitUntil(5000) { store.state.value.prefs.screens.rateFirst }
        back()
        startTimer()
        val id = endTimer()
        waitFor("See report without rating")
        ui.onNodeWithText("Confirm sleep time").assertDoesNotExist()
        tap("See report without rating")
        waitFor("Confirm sleep time")
        ui.activityRule.scenario.recreate()
        waitFor("Confirm sleep time")
        val original = requireNotNull(store.session(id))
        assertEquals(0.0, original.night.rating, 0.0)
        shortcut("sleep")
        waitFor("Latest night")
        tap(original.night.durationLabel())
        waitFor("See report without rating")
        ui.onNodeWithContentDescription("4 stars").performClick()
        waitFor("Confirm sleep time")
        assertEquals(original.copy(night = original.night.copy(rating = 4.0)), store.session(id))
        ui.onNodeWithContentDescription("4 stars").performScrollTo().performClick()
        ui.waitUntil(5000) { store.session(id) == original }
        ui.onNodeWithText("See report without rating").assertDoesNotExist()
    }

    @Test fun zeroAndFractionalRatingsSurviveRecreationAndCanBeCleared() {
        store.configure { it.copy(screens = it.screens.copy(rateFirst = true)) }
        startTimer()
        val id = endTimer()
        waitFor("See report without rating")
        tap("Set exact rating")
        val slider = ui.onNodeWithContentDescription("Rating")
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        ui.onNodeWithContentDescription("Decrease rating").assertIsNotEnabled()
        ui.activityRule.scenario.recreate()
        waitFor("Set rating")
        ui.onNodeWithText("${0.0.ratingText()} / 5").assertIsDisplayed()
        ui.onNodeWithText("Set rating").performClick()
        waitFor("Confirm sleep time")
        assertEquals(0.0, store.session(id)?.night?.morningRating)
        ui.activityRule.scenario.recreate()
        waitFor("Confirm sleep time")
        tap("Set exact rating")
        ui.onNodeWithContentDescription("Increase rating").performClick()
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(0.0, store.session(id)?.night?.morningRating)
        tap("Set exact rating")
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(5f) }
        ui.onNodeWithContentDescription("Increase rating").assertIsNotEnabled()
        ui.onNodeWithContentDescription("Decrease rating").performClick()
        ui.onNodeWithText("Set rating").performClick()
        waitFor("${4.75.ratingText()} / 5")
        assertEquals(4.75, store.session(id)?.night?.morningRating)
        tap("Clear rating")
        waitFor("No rating")
        assertNull(store.session(id)?.night?.morningRating)
    }

    @Test fun finishingCanOpenTheJournalOrTrendsWithoutStealingAnotherTab() {
        val at = now() - 303 * DAY
        val night = Night(at, at + HOUR)
        store.save(Session(night))
        fun finish(destination: MorningScreen) {
            store.configure { it.copy(screens = it.screens.copy(morning = destination)) }
            TrackingService.live.value = Live(finishedId = night.id)
            ui.waitUntil(5000) { TrackingService.live.value.finishedId == null }
        }
        finish(MorningScreen.JOURNAL)
        waitFor("Add sleep")
        finish(MorningScreen.REPORT)
        ui.onNodeWithText("Add sleep").assertExists()
        shortcut("sleep")
        waitFor("Start sleep tracking")
        finish(MorningScreen.TRENDS)
        waitFor("90 days")
        assertEquals(night, store.session(night.id)?.night)
    }
}
