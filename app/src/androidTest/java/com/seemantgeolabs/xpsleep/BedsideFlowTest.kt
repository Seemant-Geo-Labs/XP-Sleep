package com.seemantgeolabs.xpsleep

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BedsideFlowTest : TrackingFixture() {
    @Test fun theLakeOpensAClockAndTheAlarmLabelStaysPrivate() {
        val alarm = Alarm(title = "Private wake", kind = AlarmKind.NAP, fixed = now() + 2 * HOUR)
        clock.schedule(alarm)
        val lake = SemanticsMatcher("Opens bedside clock") { node ->
            node.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick)?.label == "Open bedside clock"
        }
        ui.onNode(lake).performClick()
        waitFor("Tap to close")
        ui.onNodeWithText("Alarm · ", substring = true).assertIsDisplayed()
        ui.onNodeWithText(alarm.title, substring = true).assertDoesNotExist()
        ui.activityRule.scenario.recreate()
        waitFor("Tap to close")
        ui.onNodeWithText("Tap to close").performClick()
        ui.onNodeWithText("Tap to close").assertDoesNotExist()
        assertEquals(alarm, clock.book.planned?.alarm)
        assertEquals(-1f, ui.activity.window.attributes.screenBrightness, 0f)
    }

    @Test fun clockCustomizationAndManualAutoOpenDoNotChangeTrackingOrTimeouts() {
        ui.onNodeWithContentDescription("Settings").performClick()
        tap("Bedside clock")
        tap("Analog")
        tap("Mint")
        tap("Time left")
        tap("Show battery level")
        tap("15 min")
        tap("Open after starting")
        val selected = BedsideOptions(ClockInk.MINT, keepMin = 15, analog = true, alarm = ClockAlarm.LEFT,
            battery = true, autoOpen = true)
        ui.waitUntil(5000) { store.state.value.prefs.bedside == selected }
        tap("Open bedside clock")
        waitFor("Tap to close")
        val label = SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription) and
            hasAnyAncestor(isDialog())
        ui.onAllNodes(label).onFirst().assertIsDisplayed()
        ui.onNodeWithText("Tap to close").performClick()
        back()
        tap("Take a nap")
        ui.onNodeWithText("Start nap").performClick()
        waitFor("Tap to close")
        val active = requireNotNull(store.state.value.active)
        assertEquals(active.napAlarmId, clock.book.planned?.alarm?.id)
        ui.onNodeWithText("Alarm in ", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Tap to close").performClick()
        waitFor("Pause")
        tap("Pause")
        waitFor("Resume")
        tap("Resume")
        waitFor("Pause")
        ui.onNodeWithText("Tap to close").assertDoesNotExist()
        assertEquals(active.id, store.state.value.active?.id)
        assertEquals(selected, store.state.value.prefs.bedside)
    }
}
