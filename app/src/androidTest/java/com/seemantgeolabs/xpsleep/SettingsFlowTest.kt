package com.seemantgeolabs.xpsleep

import android.app.Activity
import android.app.Instrumentation
import android.content.IntentFilter
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.notifications
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class SettingsFlowTest : TrackingFixture() {
    private val settings get() = store.state.value.prefs

    private fun open() {
        ui.onNodeWithContentDescription("Settings").performClick()
        waitFor("Appearance")
    }

    private fun choice(label: String) {
        ui.onNode(hasText(label) and isSelectable()).performScrollTo().performClick()
    }

    private fun secureWindow() = ui.runOnIdle {
        ui.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
    }

    @Test fun homeAppearanceTimeAndPrivacyArePersistentAndReachTheAlarmClock() {
        open()
        tap("Home and mornings")
        choice("Sounds")
        choice("Stay on Sleep")
        tap("Report notification")
        tap("Rate before results")
        choice("Time of day")
        val expected = ScreenOptions(StartScreen.SOUNDS, MorningScreen.SLEEP, true, false, AlarmOrder.TIME)
        ui.waitUntil(5000) { settings.screens == expected }
        tap("Home and mornings")
        for ((label, theme) in listOf("Day" to ThemeMode.DAY, "Black" to ThemeMode.BLACK, "Night" to ThemeMode.NIGHT)) {
            choice(label)
            ui.waitUntil(5000) { settings.theme == theme }
        }
        ui.onAllNodes(hasText("System") and isSelectable()).onFirst().performScrollTo().performClick()
        ui.waitUntil(5000) { settings.theme == ThemeMode.SYSTEM }
        choice("24-hour")
        ui.waitUntil(5000) { clock.book.use24h == true }
        choice("12-hour")
        ui.waitUntil(5000) { clock.book.use24h == false }
        assertFalse(secureWindow())
        tap("Hide screen contents")
        ui.waitUntil(5000) { clock.book.privacyScreen }
        assertTrue(secureWindow())
        ui.activityRule.scenario.recreate()
        waitFor("Appearance")
        assertTrue(secureWindow())
        assertEquals(expected, settings.screens)
        assertEquals("Open Sleep", widgetLabel())
        tap("Hide screen contents")
        ui.onAllNodes(hasText("System") and isSelectable()).onLast().performScrollTo().performClick()
        ui.waitUntil(5000) { clock.book.use24h == null && !clock.book.privacyScreen }
        assertFalse(secureWindow())
        assertTrue(clock.book.alarms.isEmpty())
    }

    @Test fun trackingPrinciplesAndLicensesAreReadableWithBothDisclosuresOpen() {
        open()
        tap("About XP-Sleep")
        waitFor("How tracking works")
        val installed = context.packageManager.getPackageInfo(context.packageName, 0)
        ui.onNodeWithText("XP-Sleep ${installed.versionName}").assertExists()
        ui.onNodeWithText("A phone cannot confirm sleep stages.", substring = true).assertExists()
        ui.onNodeWithText("With pulse alone, XP-Sleep can overestimate sleep", substring = true).assertExists()
        ui.onNodeWithText("The app has no internet permission.", substring = true).assertExists()
        tap("Read Apache License 2.0")
        tap("Read font license")
        ui.activityRule.scenario.recreate()
        waitFor("Hide font license")
        ui.onNodeWithText("TERMS AND CONDITIONS FOR USE", substring = true).assertExists()
        ui.onAllNodesWithText("SIL OPEN FONT LICENSE", substring = true).onFirst().assertExists()
        tap("Hide license")
        tap("Hide font license")
        ui.onNodeWithText("TERMS AND CONDITIONS FOR USE", substring = true).assertDoesNotExist()
        assertEquals(Preferences(), settings)
    }

    @Test fun bedtimeRemindersAndAutomaticStartsStaySeparateFromWakeAlarms() {
        open()
        tap("Sleep schedule")
        val goal = hasProgressBarRangeInfo(ProgressBarRangeInfo(480f, 60f..960f, 59))
        ui.onNode(goal).performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(495f) }
        ui.waitUntil(5000) { settings.goalMin == 495 }
        choice("At bedtime")
        ui.waitUntil(5000) { clock.book.remindMin == 0 }
        assertTrue(clock.book.bedtimePrompt)
        tap("Start at bedtime")
        waitFor("Enable")
        ui.onNodeWithText("Cancel").performClick()
        assertFalse(settings.autoTrack)
        tap("Start at bedtime")
        ui.onNodeWithText("Enable").performClick()
        waitFor("Only while charging")
        ui.waitUntil(5000) { clock.book.autoTrack }
        assertFalse(clock.book.bedtimePrompt)
        choice("1 min")
        ui.waitUntil(5000) { settings.screenOffMin == 1 }
        waitFor("Unplugging during the wait cancels tonight’s start.")
        tap("Only while charging")
        tap("End tracking on dismissal")
        ui.waitUntil(5000) { !settings.chargeOnly && !settings.stopOnDismiss }
        tap("Start at bedtime")
        ui.waitUntil(5000) { !clock.book.autoTrack }
        ui.onAllNodes(hasText("Off") and isSelectable()).onFirst().performScrollTo().performClick()
        ui.waitUntil(5000) { clock.book.remindMin == -1 }
        tap("Set wake-up alarm")
        waitFor("Save alarm")
        back()
        waitFor("Evening routine")
        assertTrue(clock.book.alarms.isEmpty())
        assertNull(TrackingService.live.value.running)
    }

    @Test fun favoriteAndAutomaticTagsNeverAuthorizeNewSensors() {
        store.configure { it.copy(timerOnly = true, delayMin = 15) }
        open()
        tap("Sleep schedule")
        waitFor("Settling time and dream cues are off while you use Timer only.")
        ui.onNodeWithText("Time to settle in").assertDoesNotExist()
        tap("Automatic finish")
        ui.onNodeWithText("Finish when I’m up").assertIsNotEnabled()
        tap("Favorite tags")
        ui.onNodeWithText("Separate with commas").performTextReplacement("Walk, WALK, #Tea, Tea, 🌙")
        ui.activityRule.scenario.recreate()
        waitFor("Separate with commas")
        ui.onNodeWithText("Save").performClick()
        ui.waitUntil(5000) { settings.favoriteTags == listOf("Walk", "Tea", "🌙") }
        tap("Automatic tags")
        for (source in listOf("Room brightness", "Moon phase", "Sensor sources", "Detected sounds")) tap(source)
        ui.waitUntil(5000) { settings.autoTags == TagSource.entries.toSet() }
        tap("Detected sounds")
        ui.waitUntil(5000) { TagSource.SOUNDS !in settings.autoTags }
        assertEquals(15, settings.delayMin)
        assertTrue(settings.timerOnly)
        assertFalse(settings.noise || settings.sonar || settings.bluetoothSelected)
        assertNull(store.checkpoint())
    }

    @Test fun changingTheReportingDayAndScoreNeverRewritesTheJournal() {
        val initial = store.state.value
        open()
        tap("Score and trends")
        val weight = hasProgressBarRangeInfo(ProgressBarRangeInfo(70f, 0f..100f, 19))
        ui.onNode(weight).performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(45f) }
        waitFor("Efficiency accounts for the other 55 points. This changes scores across your journal.")
        choice("Noon")
        ui.waitUntil(5000) { settings.reports.sleepDay == SleepDay(720, true) }
        choice("Start date")
        ui.waitUntil(5000) { settings.reports.sleepDay == SleepDay(720, false) }
        ui.activityRule.scenario.recreate()
        waitFor("Start date")
        ui.onNodeWithText("Start date").assertIsSelected()
        for (day in listOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)) {
            choice(day.getDisplayName(TextStyle.SHORT, Locale.getDefault()))
            ui.waitUntil(5000) { settings.reports.freeDays and (1 shl day.ordinal) == 0 }
        }
        waitFor("No workweek comparison")
        assertEquals(ReportOptions(45, 0, SleepDay(720)), settings.reports)
        choice("End date")
        ui.waitUntil(5000) { settings.reports.sleepDay.endDate }
        choice("Midnight")
        ui.waitUntil(5000) { settings.reports.sleepDay == SleepDay() }
        ui.onNodeWithText("Label each sleep day by").assertDoesNotExist()
        assertEquals(initial.copy(prefs = initial.prefs.copy(reports = ReportOptions(45, 0))), store.state.value)
        assertTrue(clock.book.alarms.isEmpty())
    }

    @Test fun travelPlansUseLocalClockOffsetsWithoutChangingTheAlarmOrBedtime() {
        val alarm = Alarm(minute = (now() + 3 * HOUR).local().toLocalTime().minutes())
        clock.schedule(alarm)
        val first = clock.book.planned
        open()
        tap("Travel plan")
        val input = ui.onNodeWithText("Destination city or time zone")
        input.performTextReplacement("No Such Place")
        waitFor("Try a nearby city in the same time zone.")
        val date = LocalDate.now().plusDays(7)
        val candidates = listOf(ZoneId.systemDefault().id, "Asia/Tokyo", "America/Los_Angeles", "Europe/London")
        for (zone in candidates.distinct().filter { '/' in it && !it.startsWith("Etc/") }) {
            val text = zone.replace('_', ' ')
            input.performTextReplacement(text)
            ui.onNode(hasText(text) and hasClickAction() and !hasSetTextAction()).performScrollTo().performClick()
            val shift = Trends.travelShift(ZoneId.of(zone), date.at(720))
            when {
                shift == 0 -> waitFor("Same time zone offset")
                shift > 0 -> ui.onNodeWithText("Shift bedtime earlier", substring = true).assertExists()
                else -> ui.onNodeWithText("Shift bedtime later", substring = true).assertExists()
            }
            if (abs(shift) > 210) ui.onNodeWithText("will carry over to the trip.", substring = true).assertExists()
        }
        ui.activityRule.scenario.recreate()
        waitFor("Departure")
        assertEquals(first, clock.book.planned)
        assertEquals(Preferences(), settings)
    }

    @Test fun alarmCheckOpensTheExpectedAndroidPanelsWithoutChangingAccess() {
        open()
        tap("Alarm check")
        val app = Settings.ACTION_APPLICATION_DETAILS_SETTINGS
        val full = if (Build.VERSION.SDK_INT >= 34) Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT else app
        val notifications = if (context.notifications().areNotificationsEnabled()) Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS
            else Settings.ACTION_APP_NOTIFICATION_SETTINGS
        checkPanel("Exact alarms", app, true)
        checkPanel("Alarm notifications", notifications)
        checkPanel("Full-screen alarms", full, true)
        checkPanel("Alarm volume", Settings.ACTION_SOUND_SETTINGS)
        checkPanel("Do Not Disturb", Settings.ACTION_SOUND_SETTINGS)
        checkPanel("Battery limits", app, true)
        assertTrue(clock.exact)
        assertTrue(clock.book.alarms.isEmpty())
    }

    private fun checkPanel(label: String, action: String, app: Boolean = false) {
        val filter = IntentFilter(action).apply { if (app) addDataScheme("package") }
        val result = Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
        val monitor = instrument.addMonitor(filter, result, true)
        try {
            tap(label)
            ui.waitUntil("Android settings panel for $label", 5000) { monitor.hits == 1 }
        } finally { instrument.removeMonitor(monitor) }
    }
}
