package com.seemantgeolabs.xpsleep

import android.Manifest
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.audio.SoundService
import com.seemantgeolabs.xpsleep.core.Preferences
import com.seemantgeolabs.xpsleep.core.soundPresets
import com.seemantgeolabs.xpsleep.data.SleepStore
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val store get() = SleepStore.get(context)

    private fun find(label: String) = ui.onNodeWithText(label)
    private fun waitText(label: String) {
        ui.waitUntil(15_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun back() = ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }

    @Before fun ready() {
        if (Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        waitText("Start sleep tracking")
    }

    @Test fun canVisitAllTabsAndSettings() {
        find("Alarms").performClick()
        find("Add alarm").assertIsDisplayed()
        find("Journal").performClick()
        find("Add sleep").assertIsDisplayed()
        find("Trends").performClick()
        find("30 days").performClick()
        find("Sounds").performClick()
        find("Guided breathing").performClick()
        find("Start breathing").performScrollTo()
        ui.mainClock.autoAdvance = false
        try {
            find("Start breathing").performClick()
            ui.mainClock.advanceTimeBy(500)
            find("Stop exercise").performClick()
            ui.mainClock.advanceTimeBy(500)
        } finally { ui.mainClock.autoAdvance = true }
        back()
        find("Sleep").performClick()
        ui.onNodeWithContentDescription("Settings").performClick()
        find("Your data").performClick()
        find("Save backup").assertExists()
        find("Choose file").performScrollTo().assertIsDisplayed()
        back()
        find("Tracking setup").performClick()
        find("Test sensors").assertIsDisplayed()
        find("Sonar").performScrollTo().assertIsDisplayed()
        find("Find sensors").performScrollTo().assertIsDisplayed()
    }

    @Test fun saveReviewEditRateAndDeleteAManualEntry() {
        val previous = store.state.value.history.map { it.id }.toSet()
        try {
            find("Journal").performClick()
            find("Add sleep").performClick()
            find("Exercise").performScrollTo().performClick()
            find("Notes").performScrollTo().performTextInput("Synthetic journal check")
            find("Save entry").performScrollTo().performClick()
            waitText("Sleep report")
            waitText("Synthetic journal check")
            ui.onNodeWithContentDescription("4 stars").performClick()
            ui.waitUntil(10_000) { store.state.value.history.any { it.id !in previous && it.rating == 4.0 } }
            find("Edit times, notes and tags").performScrollTo().performClick()
            waitText("Save changes")
            find("Dream journal").performScrollTo().performTextInput("A walk on the shore")
            find("Save changes").performScrollTo().performClick()
            waitText("A walk on the shore")
            find("Delete this entry").performScrollTo().performClick()
            find("Delete").performClick()
            waitText("Add sleep")
            assertEquals(previous, store.state.value.history.map { it.id }.toSet())
        } finally {
            store.state.value.history.filter { it.id !in previous }.forEach { store.delete(it.id) }
        }
    }

    @Test fun createSkipAndRemoveWeekdayAlarm() {
        val clock = AlarmClock.get(context)
        val previous = clock.book.alarms.map { it.id }.toSet()
        try {
            find("Alarms").performClick()
            find("Add alarm").performClick()
            find("Weekdays").performScrollTo().performClick()
            find("Alarm name").performScrollTo().performTextInput("Synthetic test")
            find("Save alarm").assertIsDisplayed().performClick()
            waitText("Synthetic test · Weekdays")
            val created = clock.book.alarms.single { it.id !in previous }
            assertEquals(31, created.days)
            ui.onNode(hasText("Skip ", substring = true)).performClick()
            waitText("Undo skip")
            find("Synthetic test · Weekdays").performClick()
            find("Delete alarm").performScrollTo().performClick()
            waitText("Delete")
            find("Delete").performClick()
            waitText("Add alarm")
            assertTrue(clock.book.alarms.none { it.id == created.id })
        } finally {
            clock.book.alarms.filter { it.id !in previous }.forEach { clock.remove(it.id) }
        }
    }

    @Test fun playbackStartsAndStops() {
        find("Sounds").performClick()
        find("Play mix").performClick()
        ui.waitUntil(10_000) { SoundService.current.value != null }
        ui.onNode(hasText("Stop", substring = true)).performClick()
        ui.waitUntil(10_000) { SoundService.current.value == null }
    }

    @Test fun saveLoadAndRemoveAPersonalMixWithoutResettingTheRunningTimer() {
        val original = store.open().prefs
        try {
            store.configure { Preferences() }
            find("Sounds").performClick()
            find("Save mix").performScrollTo().performClick()
            find("Mix name").performTextInput("Night beach")
            find("Save").assertIsNotEnabled()
            find("Mix name").performTextReplacement("Cabin rain")
            ui.activityRule.scenario.recreate()
            waitText("Cabin rain")
            find("Save").performClick()
            ui.waitUntil(5000) { store.state.value.prefs.windDown.saved["Cabin rain"] == Preferences().mix }
            find("Play mix").performScrollTo().performClick()
            ui.waitUntil(5000) { SoundService.current.value != null }
            val timer = requireNotNull(SoundService.current.value)
            assertTrue(timer.end - SystemClock.elapsedRealtime() in 1_780_000L..1_800_000L)
            find("Fade when I settle").performScrollTo().performClick()
            ui.waitUntil(5000) { SoundService.current.value?.fadeOnRest == true }
            find("Soft air").performScrollTo().performClick()
            ui.waitUntil(5000) { store.state.value.prefs.mix == soundPresets["Soft air"] }
            find("Cabin rain").performScrollTo().performClick()
            ui.waitUntil(5000) { store.state.value.prefs.mix == Preferences().mix }
            assertEquals(timer.copy(fadeOnRest = true), SoundService.current.value)
            ui.onNodeWithContentDescription("Remove Cabin rain").performScrollTo().performClick()
            find("Remove").performClick()
            ui.waitUntil(5000) { store.state.value.prefs.windDown.saved.isEmpty() }
            assertEquals(Preferences().mix, store.state.value.prefs.mix)
            find("Until stopped").performScrollTo().performClick()
            ui.waitUntil(5000) { SoundService.current.value?.end == 0L }
            find("Clear").performScrollTo().performClick()
            ui.waitUntil(5000) { SoundService.current.value == null }
            find("Play mix").assertIsNotEnabled()
        } finally {
            SoundService.stop(context)
            store.configure { original }
        }
    }

    @Test fun trackingCanPauseResumeMarkAndSave() {
        val previous = store.state.value.history.map { it.id }.toSet()
        require(store.state.value.active == null)
        try {
            find("Start sleep tracking").performClick()
            waitText("Pause")
            find("Pause").performClick()
            waitText("Resume")
            find("Resume").performClick()
            waitText("Pause")
            find("I’m awake").performClick()
            find("End sleep").performClick()
            find("End & save").performClick()
            waitText("Sleep report")
            ui.waitUntil(10_000) { store.state.value.active == null }
            val n = store.state.value.history.single { it.id !in previous }
            val events = requireNotNull(store.session(n.id)).events
            assertTrue(events.any { it.type.name == "PAUSE" })
            assertTrue(events.any { it.type.name == "WAKE" })
        } finally {
            if (TrackingService.live.value.running != null) TrackingService.command(context, TrackingService.DISCARD)
            store.state.value.history.filter { it.id !in previous }.forEach { store.delete(it.id) }
        }
    }
}
