package com.seemantgeolabs.xpsleep

import android.content.Intent
import android.content.pm.PackageManager
import android.provider.AlarmClock
import androidx.compose.ui.test.*
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.CLOCK_ALIAS
import com.seemantgeolabs.xpsleep.platform.alarmRequest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClockRequestFlowTest : TrackingFixture() {
    private fun request(action: String = AlarmClock.ACTION_SET_ALARM) =
        Intent(action).setClassName(context, CLOCK_ALIAS)

    private fun open(intent: Intent) = ui.runOnIdle {
        ViewModelProvider(ui.activity)[SleepModel::class.java].open(intent)
    }

    @Test fun androidFindsOnlyThePermissionProtectedClockEntryForBothActions() {
        for (action in listOf(AlarmClock.ACTION_SET_ALARM, AlarmClock.ACTION_SHOW_ALARMS)) {
            val implicit = Intent(action).setPackage(context.packageName)
            val info = implicit.resolveActivityInfo(context.packageManager, PackageManager.MATCH_DEFAULT_ONLY)
            assertEquals(CLOCK_ALIAS, info?.name)
            assertTrue(requireNotNull(info).exported)
            assertEquals("com.android.alarm.permission.SET_ALARM", info.permission)
        }
        open(request(AlarmClock.ACTION_SHOW_ALARMS))
        waitFor("Add alarm")
        assertTrue(clock.book.alarms.isEmpty())
    }

    @Test fun requestsRequireReviewAndCannotOverrideTheOwnersAudioOrStartTracking() {
        val defaults = Alarm(tone = Tone.HARP, challenge = Challenge.ORDER, options = WakeOptions(smartStart = true))
        store.configure { it.copy(alarmDefaults = defaults) }
        val minute = (now() + 4 * HOUR).local().toLocalTime().minutes()
        val intent = request()
            .putExtra(AlarmClock.EXTRA_HOUR, minute / 60)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute % 60)
            .putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, arrayListOf(1, 7))
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .putExtra(AlarmClock.EXTRA_RINGTONE, "content://example/other-sound")
            .putExtra(AlarmClock.EXTRA_VIBRATE, false)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "Weekend train")
        open(intent)
        waitFor("New alarm")
        ui.onNodeWithText("Weekend train").assertExists()
        ui.onNodeWithText("Weekends").assertExists()
        ui.onNodeWithText("Alarm name").performTextReplacement("Train at noon")
        open(request().putExtra(AlarmClock.EXTRA_MESSAGE, "Different request"))
        ui.activityRule.scenario.recreate()
        waitFor("Train at noon")
        ui.onNodeWithText("Different request").assertDoesNotExist()
        assertTrue(clock.book.alarms.isEmpty())
        ui.onNodeWithText("Save alarm").performClick()
        ui.waitUntil(5000) { clock.book.alarms.size == 1 }
        val alarm = clock.book.alarms.single()
        assertEquals("Train at noon", alarm.title)
        assertEquals(minute, alarm.minute)
        assertEquals(96, alarm.days)
        assertEquals(0, alarm.smartMin)
        assertFalse(alarm.options.smartStart)
        assertEquals(Tone.HARP, alarm.tone)
        assertEquals("", alarm.audioUri)
        assertTrue(alarm.vibrate)
        assertEquals(Challenge.ORDER, alarm.challenge)
    }

    @Test fun missingOrMalformedFieldsDoNotProduceAnUnintendedAlarm() {
        assertNull(request(AlarmClock.ACTION_DISMISS_ALARM).alarmRequest())
        assertNull(request().putExtra(AlarmClock.EXTRA_MINUTES, 11).alarmRequest())
        assertNull(request().putExtra(AlarmClock.EXTRA_HOUR, "9").alarmRequest())
        assertNull(request().putExtra(AlarmClock.EXTRA_DAYS, "Sunday").alarmRequest())
        assertNull(request().putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, arrayListOf(0)).alarmRequest())
        assertNull(request().putStringArrayListExtra(AlarmClock.EXTRA_DAYS, arrayListOf("Mon")).alarmRequest())
        assertEquals(6 * 60, request().putExtra(AlarmClock.EXTRA_HOUR, 6).alarmRequest()?.minute)
        open(request().putExtra(AlarmClock.EXTRA_HOUR, 24))
        waitFor("Add alarm")
        ui.onNodeWithText("New alarm").assertDoesNotExist()
        open(request())
        waitFor("New alarm")
        back()
        waitFor("Add alarm")
        assertTrue(clock.book.alarms.isEmpty())
    }
}
