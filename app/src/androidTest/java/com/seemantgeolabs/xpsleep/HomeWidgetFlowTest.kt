package com.seemantgeolabs.xpsleep

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.Library
import com.seemantgeolabs.xpsleep.platform.BedtimeWidget
import com.seemantgeolabs.xpsleep.platform.SleepWidget
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import com.seemantgeolabs.xpsleep.ui.stamp
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class HomeWidgetFlowTest : TrackingFixture() {
    private val monday = LocalDate.of(2026, 12, 28)
    private val bedtime = monday.at(1410)

    private fun widget(at: Long? = bedtime, use24: Boolean = true) = ui.runOnIdle {
        BedtimeWidget.views(context, at, use24).apply(ui.activity, FrameLayout(ui.activity))
    }
    private fun View.text(id: Int) = findViewById<TextView>(id).text.toString()
    private fun View.press(id: Int) = ui.runOnIdle { assertTrue(findViewById<View>(id).performClick()) }

    @Test fun twoPrivateWidgetProvidersAndBothPinActionsAreAvailable() {
        val providers = AppWidgetManager.getInstance(context).installedProviders.associateBy { it.provider }
        for (type in listOf(SleepWidget::class.java, BedtimeWidget::class.java)) {
            val component = ComponentName(context, type)
            val widget = requireNotNull(providers[component])
            assertEquals(0, widget.updatePeriodMillis)
            val receiver = context.packageManager.getReceiverInfo(component, 0)
            assertFalse(receiver.exported)
            assertFalse(receiver.directBootAware)
        }
        ui.onNodeWithContentDescription("Settings").performClick()
        tap("Home and mornings")
        for (label in listOf("Add alarms and tracking", "Add bedtime and timers")) {
            ui.onNodeWithText(label).performScrollTo().assertIsDisplayed().assertHasClickAction()
        }
        assertNull(store.open().active)
        assertTrue(clock.book.alarms.isEmpty())
    }

    @Test fun datedBedtimeHonorsSkippedDaysAlternateHoursAndBothPrivacySettings() {
        val schedule = BedSchedule(days = 3, alternateDays = 2, alternateMinute = 30, skipDay = monday.toEpochDay())
        val data = Library(prefs = Preferences(bedtime = 1410, schedule = schedule))
        val tuesday = monday.plusDays(1).at(30)
        assertEquals(tuesday, BedtimeWidget.nextBedtime(context, data, monday.at(0)))
        assertEquals(monday.plusWeeks(1).at(1410), BedtimeWidget.nextBedtime(context, data, tuesday))
        val regular = widget(tuesday)
        assertEquals("Bedtime · ${monday.plusDays(1).format(stamp("EEE, MMM d"))}", regular.text(R.id.widget_label))
        assertEquals("00:30", regular.text(R.id.widget_when))
        assertEquals(bedtime.local().format(stamp("h:mm a")), widget(use24 = false).text(R.id.widget_when))
        assertNull(BedtimeWidget.nextBedtime(context, null, bedtime))
        val hidden = data.prefs.copy(privacyScreen = true)
        assertNull(BedtimeWidget.nextBedtime(context, data.copy(prefs = hidden), bedtime))
        clock.setBedtime(hidden)
        assertNull(BedtimeWidget.nextBedtime(context, data, bedtime))
        val blank = widget(null)
        assertEquals("XP-Sleep", blank.text(R.id.widget_label))
        assertEquals("Open Sleep", blank.text(R.id.widget_when))
        assertTrue(clock.book.alarms.isEmpty())
    }

    @Test fun widgetActionsKeepTheirOwnReviewAndLeaveAnExistingGoalInPlace() {
        val tile = widget()
        tile.press(R.id.widget_bedtime)
        waitFor("Sleep schedule")
        back()
        tile.press(R.id.widget_nap)
        waitFor("Start nap")
        ui.onNodeWithText("Cancel").performClick()
        tile.press(R.id.widget_goal)
        waitFor("If you start now")
        ui.activityRule.scenario.recreate()
        waitFor("Start & set alarm")
        assertNull(store.open().active)
        assertTrue(clock.book.alarms.isEmpty())
        ui.onNodeWithText("Cancel").performClick()
        val pending = store.open().prefs.goalAlarm().toAlarm(now(), store.open().prefs)
        clock.schedule(pending)
        widget().press(R.id.widget_goal)
        waitFor("Add alarm")
        ui.onNodeWithText("If you start now").assertDoesNotExist()
        assertEquals(listOf(pending), clock.book.alarms)
        assertNull(TrackingService.live.value.running)
        widget(null).press(R.id.widget_bedtime)
        waitFor("Start sleep tracking")
        ui.onNodeWithText("Sleep schedule").assertDoesNotExist()
    }

    @Test fun aReviewClosesOnNavigationOrWhenTrackingIsAlreadyUnderway() {
        shortcut("goal_alarm")
        waitFor("If you start now")
        shortcut("nap")
        waitFor("Start nap")
        ui.onNodeWithText("Start & set alarm").assertDoesNotExist()
        shortcut("journal")
        waitFor("Add sleep")
        ui.onNodeWithText("Start nap").assertDoesNotExist()
        shortcut("sleep")
        tap("Start sleep tracking")
        waitFor("Pause")
        val active = requireNotNull(store.open().active)
        shortcut("goal_alarm")
        waitFor("Finish the current session before starting another.")
        ui.onNodeWithText("Start & set alarm").assertDoesNotExist()
        assertEquals(active.id, store.open().active?.id)
        assertTrue(clock.book.alarms.isEmpty())
    }
}
