package com.seemantgeolabs.xpsleep

import androidx.compose.ui.test.*
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import com.seemantgeolabs.xpsleep.ui.stamp
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class SearchFlowTest : TrackingFixture() {
    private fun open() {
        ui.onNodeWithContentDescription("Search XP-Sleep").performClick()
        waitFor("Common tasks")
    }

    private fun search(text: String) {
        ui.onNodeWithText("Search XP-Sleep").performTextReplacement(text)
    }

    @Test fun movingAverageSearchOpensTheWeekLineInAThreeMonthView() {
        val end = LocalDate.now().minusDays(49).at(451)
        store.save(Session(Night(end - 7 * HOUR, end)))
        open()
        search("rolling mean")
        waitFor("Moving averages")
        ui.onNodeWithText("Moving averages").performClick()
        waitFor("7-day average")
        ui.onNodeWithText("7-day average").assertIsSelected()
        ui.onNodeWithText("90 days").assertIsSelected()
        ui.onNodeWithText("30-day average").assertExists()
        back()
        waitFor("rolling mean")
    }

    @Test fun searchRevealsTheSettingAndOpensCollapsedOptionsWithoutChangingAnything() {
        val before = store.state.value.prefs
        open()
        search("echo")
        waitFor("Sonar")
        ui.onNodeWithText("Sonar").performClick()
        waitFor("Phone sensors")
        ui.waitForIdle()
        ui.onNodeWithText("Sonar").assertIsDisplayed().assertIsOff()
        back()
        waitFor("echo")
        search("cutoff")
        waitFor("Score and trends")
        ui.onNodeWithText("Score and trends").performClick()
        waitFor("Sleep day starts")
        ui.onNodeWithText("Sleep day starts").assertIsDisplayed()
        ui.activityRule.scenario.recreate()
        waitFor("Sleep day starts")
        back()
        waitFor("cutoff")
        search("qr")
        waitFor("Dismissal task")
        ui.onNodeWithText("Dismissal task").performClick()
        waitFor("QR code")
        ui.onNodeWithText("QR code").assertIsDisplayed()
        assertTrue(clock.book.alarms.isEmpty())
        assertNull(TrackingService.live.value.running)
        assertEquals(before, store.state.value.prefs)
    }

    @Test fun aPrivateQuerySurvivesRotationAndIsClearedWhenTheOwnerLeavesSearch() {
        val end = LocalDate.now().minusDays(110).at(332)
        val record = Night(end - 7 * HOUR, end, dream = "Midnight tram", note = "Private thought", tags = listOf("North"))
        store.save(Session(record))
        val label = "${record.date.format(stamp("EEE, MMM d yyyy"))} · 7 h"
        open()
        search("midnight tram")
        waitFor(label)
        ui.onNodeWithText("Private thought", substring = true).assertDoesNotExist()
        ui.activityRule.scenario.recreate()
        waitFor("midnight tram")
        waitFor(label)
        ui.onNodeWithText(label).performClick()
        waitFor("Sleep report")
        back()
        waitFor("midnight tram")
        search("#North")
        waitFor(label)
        search("NoMatchExample")
        ui.waitUntil(5000) { ui.onAllNodesWithText("No matches.", substring = true).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("Clear search").performClick()
        waitFor("Common tasks")
        search("Private thought")
        waitFor(label)
        back()
        waitFor("Start sleep tracking")
        val query = ui.runOnIdle { ViewModelProvider(ui.activity)[SleepModel::class.java].query }
        assertTrue(query.isEmpty())
        open()
        ui.onNodeWithText("Private thought").assertDoesNotExist()
        ui.onNodeWithText(label).assertDoesNotExist()
    }

    @Test fun anAlarmOpensAtItsOwnTimeAndCanBeRenamedFromSearch() {
        val alarm = Alarm(title = "Ferry", minute = 977, days = 127, enabled = false)
        clock.schedule(alarm)
        shortcut("alarms")
        waitFor("Add alarm")
        open()
        search("16:17 Ferry")
        waitFor("Off")
        ui.onNodeWithText(" · Ferry", substring = true).performClick()
        waitFor("Edit alarm")
        ui.onNodeWithText("Alarm name").performTextReplacement("Boat")
        ui.onNodeWithText("Save alarm").performClick()
        waitFor("16:17 Ferry")
        ui.waitUntil(5000) { clock.book.alarms.single().title == "Boat" }
        search("4:17 PM")
        waitFor("Off")
        ui.onNodeWithText(" · Boat", substring = true).assertExists()
        assertEquals(alarm.copy(title = "Boat"), clock.book.alarms.single())
        assertNull(clock.book.planned)
    }

    @Test fun timerModeExplainsWhyASensorIsHidden() {
        store.configure { it.copy(timerOnly = true) }
        waitFor("Start sleep timer")
        ui.onNodeWithContentDescription("Settings").performClick()
        open()
        search("oxygen")
        waitFor("Bluetooth sensor")
        ui.onNodeWithText("Bluetooth sensor").performClick()
        waitFor("Turn off Timer only to see Bluetooth sensor.")
        ui.onNodeWithText("Timer only").assertIsOn()
        tap("Timer only")
        waitFor("Find sensors")
        ui.waitForIdle()
        ui.onNodeWithText("Bluetooth sensor").assertIsDisplayed()
        ui.onNodeWithText("Turn off Timer only to see Bluetooth sensor.").assertDoesNotExist()
        assertFalse(store.state.value.prefs.usesBluetooth)
    }

    @Test fun searchingForAdviceOpensTheWeeklyReviewAndBackReturnsToTheQuery() {
        open()
        search("advice")
        waitFor("Weekly review")
        ui.onNodeWithText("Weekly review").performClick()
        waitFor("7 days")
        ui.waitForIdle()
        ui.onNodeWithText("Weekly review").assertIsDisplayed()
        ui.onNodeWithText("Each measure needs", substring = true).assertExists()
        back()
        waitFor("advice")
    }
}
