package com.seemantgeolabs.xpsleep

import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.alarms.vibrator
import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlarmPlaybackFlowTest : TrackingFixture() {
    @Test fun anOlderEditorCannotOverwriteNewAlarmDefaults() {
        ui.onNodeWithText("Alarms").performClick()
        ui.onNodeWithContentDescription("Alarm defaults").performClick()
        waitFor("Save defaults")
        tap("Sound and light")
        tap("Harp")
        val current = store.configure { it.copy(alarmDefaults = it.alarmDefaults.copy(tone = Tone.BIRDS)) }
        ui.activityRule.scenario.recreate()
        waitFor("Save defaults")
        ui.onNodeWithText("Save defaults").performClick()
        waitFor("Alarm defaults changed. Reopen them and try again.")
        assertEquals(current, store.open().prefs)
        back()
        waitFor("Add alarm")
        ui.onNodeWithText("Add alarm").performClick()
        tap("Sound and light")
        ui.onNode(hasText("Birdsong") and isSelectable()).assertIsSelected()
        assertTrue(clock.book.alarms.isEmpty())
    }

    private fun addTask(name: String) {
        tap("Add another task")
        ui.onNode(hasText(name) and hasAnyAncestor(isPopup())).performScrollTo().performClick()
    }

    @Test fun taskSequenceCanBeReorderedByRemovingAndAddingAndClearedWithOff() {
        shortcut("add_alarm")
        waitFor("Dismissal task")
        tap("Dismissal task")
        tap("Math")
        addTask("Memory")
        waitFor("2. Memory")
        addTask("Number order")
        waitFor("3. Number order")
        ui.onNodeWithText("Add another task").assertDoesNotExist()
        ui.onNodeWithContentDescription("Remove task 2").performScrollTo().performClick()
        waitFor("2. Number order")
        tap("Offer lower volume")
        ui.activityRule.scenario.recreate()
        waitFor("2. Number order")
        ui.onNodeWithText("Offer lower volume").assertIsOn()
        ui.onNode(hasText("Off") and isSelectable()).performScrollTo().performClick()
        ui.onNodeWithText("Offer lower volume").assertDoesNotExist()
        ui.onNodeWithText("Task order").assertDoesNotExist()
        tap("Math")
        addTask("Number order")
        tap("Offer lower volume")
        ui.onNodeWithText("Save alarm").performClick()
        ui.waitUntil(5000) { clock.book.planned != null }
        val alarm = requireNotNull(clock.book.planned).alarm
        assertEquals(listOf(Challenge.MATH, Challenge.ORDER), alarm.tasks)
        assertTrue(alarm.options.lowerDuringTask)
    }

    @Test fun vibrationShuffleAndAutoStopSurviveRotationAndAlarmCreation() {
        ui.onNodeWithText("Alarms").performClick()
        ui.onNodeWithText("Add alarm").performClick()
        tap("Sound and light")
        tap("Shuffle")
        tap("Heartbeat")
        if (context.vibrator().hasVibrator()) tap("Try vibration")
        else ui.onNodeWithText("This device has no vibrator.", substring = true).assertExists()
        tap("Vibrate first")
        tap("3 min")
        ui.activityRule.scenario.recreate()
        waitFor("Vibration pattern")
        ui.onNodeWithText("Heartbeat").assertIsSelected()
        ui.onNodeWithText("Vibrate first").assertIsSelected()
        ui.onNodeWithText("3 min").assertIsSelected()
        ui.onNodeWithText("Save alarm").performClick()
        ui.waitUntil(5000) { clock.book.planned != null }
        val saved = requireNotNull(clock.book.planned).alarm
        assertEquals(Tone.SHUFFLE, saved.tone)
        assertEquals(VibrationPattern.HEARTBEAT, saved.options.vibration)
        assertEquals(10_000L, saved.delaySound)
        assertEquals(3 * MINUTE, saved.ringDuration)
        assertTrue(clock.book.ringing.isEmpty())
    }

    private fun chooseTime(label: String, minutes: Int) {
        tap(label)
        ui.onNode(hasText("$minutes min") and hasAnyAncestor(isPopup())).performScrollTo().performClick()
    }

    @Test fun longFadesAndDelaysShowTheActualTimingWhenTheAlarmWouldStopEarly() {
        shortcut("add_alarm")
        waitFor("Sound and light")
        tap("Sound and light")
        chooseTime("Fade in", 24)
        tap("Vibrate first")
        chooseTime("Add sound after", 12)
        waitFor("Sound starts after 12 min. It reaches the chosen volume after 29 min 55 s.")
        ui.activityRule.scenario.recreate()
        waitFor("Sound starts after 12 min. It reaches the chosen volume after 29 min 55 s.")
        tap("Vibrate first")
        ui.onNodeWithText("12 min").assertExists()
        ui.onNodeWithText("3 min").performScrollTo().performClick()
        waitFor("Sound starts after 2 min 50 s. It reaches the chosen volume after 2 min 55 s.")
        tap("Sound first")
        ui.onNodeWithText("Add sound after").assertDoesNotExist()
        chooseTime("Add vibration after", 24)
        waitFor("Vibration starts after 2 min 50 s.")
        waitFor("Sound reaches the chosen volume after 2 min 55 s.")
        ui.onNodeWithText("Save alarm").performClick()
        ui.waitUntil(5000) { clock.book.planned != null }
        val saved = requireNotNull(clock.book.planned).alarm
        assertEquals(1440, saved.fadeSec)
        assertEquals(1440, saved.options.vibrationDelaySec)
        assertEquals(0, saved.options.soundDelaySec)
        assertEquals(170_000L, saved.delayVibration)
        assertEquals(175_000L, saved.fadeMillis)
    }

    @Test fun aDelayedSoundIsVisibleInDefaultsAndWhenReviewingAGoalOrNap() {
        shortcut("alarms")
        waitFor("Add alarm")
        ui.onNodeWithContentDescription("Alarm defaults").performClick()
        tap("Sound and light")
        tap("Vibrate first")
        chooseTime("Add sound after", 24)
        waitFor("Sound starts after 24 min. It reaches the chosen volume after 24 min 30 s.")
        ui.onNodeWithText("Save defaults").performClick()
        ui.waitUntil(5000) { store.state.value.prefs.alarmDefaults.options.soundDelaySec == 1440 }
        waitFor("Sleep goal alarm")
        tap("Sleep goal alarm")
        waitFor("Sound starts after 24 min. It reaches the chosen volume after 24 min 30 s.")
        ui.onNodeWithText("Cancel").performClick()
        tap("Nap")
        waitFor("Use alarm defaults")
        ui.onNodeWithText("Sound starts after", substring = true).assertDoesNotExist()
        tap("Use alarm defaults")
        waitFor("Sound starts after 24 min. It reaches the chosen volume after 24 min 30 s.")
        ui.onNodeWithText("Cancel").performClick()
        assertTrue(clock.book.alarms.isEmpty())
    }

    @Test fun importedSecondsAreExactAndTheFirstSoundIsVisibleAtBedtime() {
        val delayed = Alarm(minute = (now() + 4 * HOUR).local().toLocalTime().minutes(), fadeSec = 71,
            options = WakeOptions(ringMin = 3, soundDelaySec = 179))
        clock.schedule(delayed)
        waitFor("Sound after 2 min 50 s")
        tap("Start sleep tracking")
        waitFor("Pause")
        waitFor("Sound after 2 min 50 s")
        shortcut("alarms")
        waitFor("Add alarm")
        tap("Sound after 2 min 50 s")
        waitFor("Morning bells · Sound after 2 min 50 s")
        tap("Sound and light")
        waitFor("1 min 11 s")
        waitFor("2 min 59 s")
        tap("Add sound after")
        ui.onNode(hasText("2 min 59 s") and hasAnyAncestor(isPopup())).assertIsSelected().performScrollTo().performClick()
        tap("Fade in")
        ui.onNode(hasText("Off") and hasAnyAncestor(isPopup())).performScrollTo().performClick()
        waitFor("Sound starts after 2 min 50 s.")
        ui.onNodeWithText("Save alarm").performClick()
        ui.waitUntil(5000) { clock.book.planned?.alarm?.fadeSec == 0 }
        assertEquals(179, clock.book.alarms.single().options.soundDelaySec)
        assertEquals(delayed.id, clock.book.planned?.alarm?.id)
    }

    @Test fun smartAndSnoozeRulesRetainOnlyCompatibleChoices() {
        shortcut("add_alarm")
        waitFor("Smart wake-up")
        tap("Smart wake-up")
        tap("Wait for sleep goal")
        tap("Track before the alarm")
        ui.onNodeWithText("Wait for sleep goal").assertIsOff()
        tap("Wait for sleep goal")
        ui.onNodeWithText("Track before the alarm").assertIsOff()
        ui.onNode(hasText("Off") and isSelectable()).performScrollTo().performClick()
        ui.onNodeWithText("Track before the alarm").assertDoesNotExist()
        tap("45 min")
        ui.onNodeWithText("Wait for sleep goal").assertIsOff()
        tap("Smart wake-up")
        tap("Snooze and wake-up check")
        val limit = hasProgressBarRangeInfo(ProgressBarRangeInfo(3f, 0f..10f, 9))
        ui.onNode(limit).performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(4f) }
        tap("7 min")
        tap("Subtract 1 min")
        tap("Halve")
        tap("45 min")
        tap("Adjust while ringing")
        tap("Snooze past alarm time")
        tap("Flip to snooze")
        tap("Volume keys snooze")
        ui.onAllNodes(hasText("10 min") and isSelectable()).onLast().performScrollTo().performClick()
        ui.activityRule.scenario.recreate()
        waitFor("Halve")
        ui.onNodeWithText("Halve").assertIsSelected()
        ui.onNodeWithText("Save alarm").performClick()
        ui.waitUntil(5000) { clock.book.planned != null }
        val saved = requireNotNull(clock.book.planned).alarm
        assertEquals(45, saved.smartMin)
        assertFalse(saved.options.smartStart || saved.options.goalFirst)
        assertEquals(4, saved.snoozes)
        assertEquals(7, saved.snoozeMin)
        assertFalse(saved.shorten)
        assertEquals(SnoozeRule(halve = true, budgetMin = 45, pastDeadline = false, editable = true), saved.options.snooze)
        assertTrue(saved.options.flip && saved.options.volumeKeys)
        assertEquals(10, saved.checkMin)
    }

    @Test fun defaultsCarryToNapsWhenRequestedAndBackupOverridesTheLength() {
        ui.onNodeWithText("Alarms").performClick()
        ui.onNodeWithContentDescription("Alarm defaults").performClick()
        tap("Sound and light")
        tap("Harp")
        tap("Quick")
        tap("3 min")
        tap("Sound and light")
        tap("Backup alarm")
        tap("1 min")
        tap("Backup alarm")
        tap("Sound and light")
        ui.onNodeWithText("Stop ringing after").assertDoesNotExist()
        ui.onNodeWithText("A backup takes over after 1 min.", substring = true).assertExists()
        ui.onNodeWithText("Save defaults").performClick()
        ui.waitUntil(5000) { store.state.value.prefs.alarmDefaults.tone == Tone.HARP }
        val prefs = store.state.value.prefs
        val nap = NapSettings(useDefaults = true).toAlarm(now(), prefs)
        assertEquals(Tone.HARP, nap.tone)
        assertEquals(VibrationPattern.QUICK, nap.options.vibration)
        assertEquals(3, nap.options.ringMin)
        assertEquals(MINUTE, nap.ringDuration)
        assertEquals(Tone.PULSE, nap.backup(now())?.tone)
        assertEquals(Tone.CHIME, NapSettings().toAlarm(now(), prefs).tone)
    }
}
