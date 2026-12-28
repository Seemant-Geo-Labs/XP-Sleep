package com.seemantgeolabs.xpsleep

import android.media.AudioManager
import android.view.KeyEvent
import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.seemantgeolabs.xpsleep.alarms.AlarmActivity
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.RING_ID
import com.seemantgeolabs.xpsleep.platform.timebase
import com.seemantgeolabs.xpsleep.ui.timeText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the lock-screen activity, including the escape path when a task is unavailable. */
@RunWith(AndroidJUnit4::class)
class AlarmTaskFlowTest : TrackingFixture() {
    private fun test(task: Challenge, difficulty: Int = 2, hold: Boolean = false) {
        clock.test(Alarm(tone = Tone.SILENT, challenge = task, token = "fixture",
            options = WakeOptions(difficulty = difficulty, hold = hold)))
        waitFor("Test alarm")
        val alarm = clock.book.ringing.single().due.alarm
        assertEquals(AlarmKind.TEST, alarm.kind)
        assertEquals(task, alarm.challenge)
        assertFalse(alarm.canSnooze)
        assertTrue(clock.book.alarms.isEmpty())
    }

    private fun ring(alarm: Alarm) {
        val due = now() + 4 * MINUTE
        val wake = alarm.copy(kind = AlarmKind.NAP, fixed = due, smartMin = 10)
        clock.schedule(wake)
        assertTrue(clock.fire(wake.id, due, smart = true))
        ui.waitUntil(10_000) { AlarmService.active.value?.due?.alarm == wake }
        checkSmartScreen(due)
    }

    private fun checkSmartScreen(due: Long) {
        val hidden = clock.book.privacyScreen
        waitFor(if (hidden) "XP-Sleep alarm" else "Nap")
        val use24 = clock.book.use24h ?: android.text.format.DateFormat.is24HourFormat(context)
        if (hidden) {
            ui.onNodeWithText("Smart wake-up · activity detected").assertExists()
            ui.onNodeWithText("scheduled for", substring = true, ignoreCase = true).assertDoesNotExist()
        } else ui.onNodeWithText("Smart wake-up · scheduled for ${due.local().timeText(use24)}").assertExists()
        val flags = ui.runOnIdle { alarmScreen().window.attributes.flags }
        assertEquals(hidden, flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
    }

    private fun stop() {
        ui.waitUntil(10_000) { AlarmService.active.value == null && clock.book.ringing.isEmpty() }
        waitFor("Start sleep tracking")
        assertEquals(previous, store.state.value.history.map { it.id }.toSet())
    }

    private fun text(matcher: SemanticsMatcher): String {
        val node = ui.onNode(matcher).fetchSemanticsNode()
        return node.config[SemanticsProperties.Text].single().text
    }

    private fun dismiss() {
        waitFor("Dismiss alarm")
        tap("Dismiss alarm")
        stop()
    }

    @Test fun theLockScreenCountsWaitingAlarmsAndKeepsTheirLabelsPrivate() {
        clock.setBedtime(Preferences(privacyScreen = true))
        ring(Alarm(tone = Tone.SILENT))
        val original = clock.book.ringing.single()
        clock.setBedtime(Preferences(use24h = true))
        checkSmartScreen(original.due.at)
        clock.setBedtime(Preferences(privacyScreen = true))
        checkSmartScreen(original.due.at)
        assertEquals(original, clock.book.ringing.single())
        val deadline = now() + 5000
        val goal = Alarm(kind = AlarmKind.GOAL, fixed = deadline, tone = Tone.SILENT, title = "Private label")
        val next = goal.copy(id = newId(), kind = AlarmKind.NAP)
        clock.schedule(goal)
        clock.schedule(next)
        waitFor("2 more alarms waiting")
        ui.onNodeWithText(goal.title).assertDoesNotExist()
        assertEquals(listOf(goal, next), clock.book.ringing.drop(1).map { it.due.alarm })
        tap("Dismiss alarm")
        waitFor("1 more alarm waiting")
        ui.waitUntil(10_000) { AlarmService.active.value?.due?.alarm == goal }
        ui.onNodeWithText("XP-Sleep alarm").assertExists()
        ui.onNodeWithText(goal.title).assertDoesNotExist()
        ui.onNodeWithText("scheduled for", substring = true, ignoreCase = true).assertDoesNotExist()
        tap("Dismiss alarm")
        ui.waitUntil(10_000) { AlarmService.active.value?.due?.alarm == next }
        ui.onNodeWithText("alarm waiting", substring = true).assertDoesNotExist()
        dismiss()
    }

    @Test fun hardMathRequiresTheRightSumAndHoldRequiresALongPress() {
        test(Challenge.MATH, difficulty = 3, hold = true)
        val question = text(hasText(" = ?", substring = true))
        val numbers = question.substringBefore(" =").split(" + ").map(String::toInt)
        assertEquals(2, numbers.size)
        assertTrue(numbers.all { it in 2..399 })
        val answer = ui.onNodeWithText("Your answer")
        answer.performScrollTo().performTextInput("a0")
        ui.onNodeWithText("Hold to dismiss").assertDoesNotExist()
        answer.performTextReplacement(numbers.sum().toString())
        waitFor("Hold to dismiss")
        tap("Hold to dismiss")
        waitFor("Keep your finger on the button until the alarm stops.")
        assertNotNull(AlarmService.active.value)
        ui.onNodeWithText("Hold to dismiss").performTouchInput { longClick() }
        stop()
    }

    @Test fun phraseUsesTheSelectedLengthAndAcceptsAMixedCaseAnswer() {
        test(Challenge.TYPE, difficulty = 3)
        waitFor("Type these words")
        val words = listOf("lake", "morning", "moon", "stars", "light", "path")
        val phrase = text(SemanticsMatcher("Five words") { node ->
            node.config.getOrElseNullable(SemanticsProperties.Text) { null }?.singleOrNull()?.text
                ?.split(' ')?.let { it.size == 5 && words.containsAll(it) } == true
        })
        assertEquals(5, phrase.split(' ').distinct().size)
        val input = ui.onNodeWithText("Words")
        input.performScrollTo().performTextInput("not yet")
        ui.onNodeWithText("Dismiss alarm").assertDoesNotExist()
        input.performTextReplacement("  ${phrase.uppercase()}  ")
        dismiss()
    }

    @Test fun numberGridRestartsAfterAnIncorrectChoice() {
        test(Challenge.ORDER, difficulty = 3)
        waitFor("Next number: 1")
        tap("1")
        waitFor("Next number: 2")
        tap("3")
        waitFor("Next number: 1")
        for (digit in 1..9) tap("$digit")
        dismiss()
    }

    @Test fun repeatedTasksStartFreshAndProgressSurvivesRotation() {
        val options = WakeOptions(difficulty = 1, extraTasks = listOf(Challenge.ORDER, Challenge.MATH))
        clock.test(Alarm(tone = Tone.SILENT, options = options, challenge = Challenge.ORDER))
        waitFor("Task 1 of 3 · Number order")
        for (digit in 1..3) tap("$digit")
        waitFor("Task 2 of 3 · Number order")
        waitFor("Next number: 1")
        tap("1")
        waitFor("Next number: 2")
        val old = ui.runOnUiThread { alarmScreen().also { it.recreate() } }
        ui.waitUntil(10_000) {
            ui.runOnUiThread {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .any { it is AlarmActivity && it !== old }
            }
        }
        waitFor("Task 2 of 3 · Number order")
        waitFor("Next number: 2")
        for (digit in 2..3) tap("$digit")
        waitFor("Task 3 of 3 · Math")
        ui.onNodeWithText("Dismiss alarm").assertDoesNotExist()
        val question = text(hasText(" = ?", substring = true))
        val sum = question.substringBefore(" =").split(" + ").sumOf { it.toInt() }
        ui.onNodeWithText("Your answer").performScrollTo().performTextInput("$sum")
        dismiss()
    }

    private fun alarmScreen() = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
        .filterIsInstance<AlarmActivity>().single()

    @Test fun theTaskCanLowerSoundOnceWithoutChangingTheAlarmVolumeOrItsDeadline() {
        val audio = context.getSystemService(AudioManager::class.java)
        val original = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        val options = WakeOptions(difficulty = 1, lowerDuringTask = true)
        val alarm = Alarm(tone = Tone.HARP, volume = 5, challenge = Challenge.ORDER, options = options)
        ring(alarm)
        waitFor("Lower sound")
        val first = requireNotNull(AlarmService.active.value)
        ui.runOnUiThread { AlarmService.lowerSound(first.copy(occurrence = newId()), context.timebase()) }
        assertNull(AlarmService.taskVolume.value)
        tap("Lower sound")
        ui.waitUntil(5000) { AlarmService.taskVolume.value?.occurrence == first.occurrence }
        val reduction = requireNotNull(AlarmService.taskVolume.value)
        ui.onNodeWithText("Lower sound").assertDoesNotExist()
        ui.onNodeWithText("Sound lower for ", substring = true).assertExists()
        ui.runOnUiThread { AlarmService.lowerSound(first, context.timebase()) }
        assertSame(reduction, AlarmService.taskVolume.value)
        assertEquals(original, audio.getStreamVolume(AudioManager.STREAM_ALARM))
        assertEquals(first, clock.book.ringing.single())
        for (digit in 1..3) tap("$digit")
        dismiss()
        assertNull(AlarmService.taskVolume.value)
        ring(alarm)
        waitFor("Lower sound")
        ui.runOnUiThread { AlarmService.lowerSound(first, context.timebase()) }
        assertNull(AlarmService.taskVolume.value)
        for (digit in 1..3) tap("$digit")
        dismiss()
        assertEquals(original, audio.getStreamVolume(AudioManager.STREAM_ALARM))
    }

    @Test fun memoryHidesItsPatternAndWaitsForTheWholeSequence() {
        test(Challenge.MEMORY, difficulty = 1)
        val prompt = text(hasText("Remember ", substring = true))
        val sequence = prompt.removePrefix("Remember ").split("  ")
        assertEquals(3, sequence.distinct().size)
        ui.onNodeWithText(sequence.first()).assertIsNotEnabled()
        waitFor("Repeat the order · 0 / 3")
        for ((index, digit) in sequence.withIndex()) {
            waitFor("Repeat the order · $index / 3")
            tap(digit)
        }
        dismiss()
    }

    @Test fun motionRandomAndScanTestsCanAlwaysBeStoppedWithoutChangingTheSchedule() {
        for (task in listOf(Challenge.SHAKE, Challenge.RANDOM, Challenge.QR, Challenge.BARCODE, Challenge.NFC)) {
            test(task)
            if (task == Challenge.SHAKE) waitFor("Shake gently · 0 / 8")
            if (task == Challenge.NFC) waitFor("Hold your phone against the NFC tag. Some phones require unlocking first.")
            ui.onNodeWithText("Dismiss alarm").assertDoesNotExist()
            tap("End test")
            stop()
            assertNull(clock.book.planned)
        }
    }

    @Test fun emergencyStopIsDelayedAndCanBeCanceledWithoutDismissingTheAlarm() {
        clock.setBedtime(Preferences(privacyScreen = true))
        ring(Alarm(title = "Sensitive", tone = Tone.SILENT, challenge = Challenge.NFC, token = "fixture"))
        val notice = runBlocking { context.awaitNotice(RING_ID, clock.book.ringing.single().started) }
        assertEquals("XP-Sleep alarm", notice.extras.getString(android.app.Notification.EXTRA_TITLE))
        assertEquals("Smart wake-up · activity detected", notice.extras.getString(android.app.Notification.EXTRA_TEXT))
        assertEquals(listOf("Snooze 5 min", "Open task"), notice.actions.map { it.title })
        ui.onNodeWithText("Dismiss alarm").assertDoesNotExist()
        tap("Emergency stop")
        ui.onNodeWithText("Stop in ", substring = true).assertIsNotEnabled()
        ui.onNodeWithText("Cancel").performClick()
        assertNotNull(AlarmService.active.value)
        tap("Emergency stop")
        waitFor("Stop now")
        ui.onNodeWithText("Stop now").performClick()
        stop()
        assertNull(clock.book.planned)
    }

    @Test fun editableSnoozeHonorsRemainingBudgetAndKeepsTheParent() {
        val options = WakeOptions(flip = true, volumeKeys = true, snooze = SnoozeRule(budgetMin = 6, editable = true))
        val alarm = Alarm(tone = Tone.SILENT, snoozes = 1, snoozeMin = 5, options = options)
        ring(alarm)
        waitFor("1 snooze left")
        ui.onNodeWithText("Turn the phone over to snooze for 5 min.").assertExists()
        ui.onNodeWithText("Either volume key snoozes for 5 min.").assertExists()
        ui.onNodeWithContentDescription("Shorten snooze").performScrollTo().performClick()
        waitFor("Snooze 4 min")
        val longer = ui.onNodeWithContentDescription("Extend snooze")
        repeat(2) { longer.performScrollTo().performClick() }
        longer.assertIsNotEnabled()
        val before = now()
        tap("Snooze 6 min")
        stop()
        val planned = requireNotNull(clock.book.planned)
        assertEquals(alarm.id, planned.alarm.parent)
        assertEquals(AlarmKind.SNOOZE, planned.alarm.kind)
        assertTrue(planned.at in before + 6 * MINUTE..now() + 6 * MINUTE)
        assertEquals(6, planned.alarm.snoozedMin)
        assertFalse(planned.alarm.canSnooze)
    }

    @Test fun volumeKeyUsesTheDefaultDuringAnEarlyWindowAndRespectsTheDeadline() {
        val options = WakeOptions(volumeKeys = true, snooze = SnoozeRule(pastDeadline = false))
        val alarm = Alarm(tone = Tone.SILENT, snoozes = 2, snoozeMin = 5, options = options)
        ring(alarm)
        waitFor("Snooze 3 min")
        val deadline = clock.book.ringing.single().due.at
        instrument.sendKeyDownUpSync(KeyEvent.KEYCODE_VOLUME_DOWN)
        stop()
        val planned = requireNotNull(clock.book.planned)
        assertEquals(3, planned.alarm.snoozedMin)
        assertEquals(deadline, planned.alarm.stopSnoozeAt)
        assertTrue(planned.at <= deadline)
        assertTrue(planned.alarm.countdownDeadline)
    }
}
