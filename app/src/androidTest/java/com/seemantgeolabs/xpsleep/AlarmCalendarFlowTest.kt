package com.seemantgeolabs.xpsleep

import android.app.AlarmManager
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.ui.stamp
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class AlarmCalendarFlowTest : TrackingFixture() {
    private val system get() = context.getSystemService(AlarmManager::class.java)

    private fun awaitSchedule(expected: Alarm, deadline: Long) {
        // Android registers the alarm before the app publishes the committed schedule.
        ui.waitUntil(5000) {
            clock.book.planned?.at == deadline && system.nextAlarmClock?.triggerTime == deadline
        }
        val book = clock.book
        assertEquals(expected, book.alarms.single())
        assertEquals(Due(expected, deadline), book.planned)
        assertEquals(mapOf(expected.id to deadline), book.deadlines)
    }

    private fun selectOddWeeks() {
        tap("Which weeks")
        waitFor("Odd weeks")
        tap("Odd weeks")
        ui.onNode(hasText("Odd weeks") and isSelectable()).assertIsSelected()
        ui.onNode(hasText("This is ISO week", substring = true)).assertExists()
    }

    @Test fun confirmingOnceKeepsTheChosenDateInsteadOfMovingTheAlarmToTomorrow() {
        val day = LocalDate.now().plusDays(9)
        val alarm = Alarm(title = "Train", date = day.toEpochDay(), minute = 485, smartMin = 0)
        val row = "Train · ${day.format(stamp("EEE, MMM d"))}"
        clock.schedule(alarm)
        shortcut("alarms")
        waitFor(row)
        tap(row)
        waitFor("Use next occurrence")
        tap("Once")
        ui.onNodeWithText("Use next occurrence").assertExists()
        ui.activityRule.scenario.recreate()
        waitFor("Use next occurrence")
        ui.onNodeWithText("Save alarm").performClick()
        waitFor(row)
        awaitSchedule(alarm, day.at(alarm.minute))
    }

    @Test fun reviewingTheSameClockAndRepeatKeepsTheDismissedDayAndBothSkippedDates() {
        val today = LocalDate.now()
        val key = today.toEpochDay()
        val alarm = Alarm(title = "No repeat", days = 127, minute = 485, smartMin = 0,
            consumedDay = key, adjacentConsumedDay = key - 1, skipDay = key + 1, pairedSkipDay = key + 2)
        val deadline = today.plusDays(3).at(alarm.minute)
        clock.schedule(alarm)
        shortcut("alarms")
        val row = "No repeat · Every day"
        waitFor(row)
        tap(row)
        ui.onNodeWithContentDescription("Change time").performScrollTo().performClick()
        chooseTime(8, 5)
        tap("Every day")
        tap("Which weeks")
        ui.onNode(hasText("Every week") and isSelectable()).performScrollTo().performClick()
        ui.activityRule.scenario.recreate()
        waitFor("Save alarm")
        ui.onNodeWithText("Save alarm").performClick()
        waitFor(row)
        awaitSchedule(alarm, deadline)
        waitFor("Undo skip")
        tap("Undo skip")
        awaitSchedule(alarm.undoSkip(), today.plusDays(1).at(alarm.minute))
    }

    @Test fun rotatingWeeksAreSavedAndSwitchingToShiftWorkClearsTheWeeklyRule() {
        val today = LocalDate.now()
        shortcut("add_alarm")
        waitFor("New alarm")
        val name = ui.onNodeWithText("Alarm name")
        name.performTextInput("Studio")
        name.performImeAction()
        name.assertIsNotFocused()
        tap("Weekdays")
        selectOddWeeks()
        tap("Even weeks")
        tap("Every other week")
        waitFor("First active week")
        ui.activityRule.scenario.recreate()
        waitFor("First active week")
        ui.onNodeWithText("Save alarm").performClick()
        val label = "Studio · Weekdays · Every other week"
        waitFor(label)
        val saved = clock.book.alarms.single()
        assertEquals(AlarmWeeks.ALTERNATE, saved.repeat.weeks)
        assertEquals(today.toEpochDay(), saved.repeat.firstWeek)
        assertEquals(saved.next(now()), system.nextAlarmClock?.triggerTime)
        ui.onNodeWithText(label).performScrollTo().performClick()
        tap("Shift cycle")
        waitFor("First workday")
        ui.onNodeWithText("Which weeks").assertDoesNotExist()
        ui.onNodeWithText("Save alarm").performClick()
        waitFor("Studio · 2 on, 2 off")
        val shift = clock.book.alarms.single()
        assertEquals(RepeatRule(firstShift = today.toEpochDay()), shift.repeat)
        assertEquals(shift.next(now()), system.nextAlarmClock?.triggerTime)
        ui.onNodeWithText("Studio · 2 on, 2 off").performScrollTo().performClick()
        tap("Weekends")
        selectOddWeeks()
        tap("Once")
        ui.onNodeWithText("Which weeks").assertDoesNotExist()
        ui.onNodeWithText("Save alarm").performClick()
        ui.waitUntil(5000) { clock.book.alarms.single().days == 0 }
        assertEquals(RepeatRule(), clock.book.alarms.single().repeat)
    }

    @Test fun skippingOneDayReschedulesAndroidAndResetRestoresTheOriginalTime() {
        val first = LocalDate.now().plusDays(1)
        val second = first.plusDays(1)
        val alarm = Alarm(days = 127, title = "Early shift", smartMin = 0,
            repeat = RepeatRule(resumeDay = first.toEpochDay()))
        clock.schedule(alarm)
        shortcut("alarms")
        waitFor("Next 7 days")
        ui.onNodeWithText("Next 7 days").performClick()
        waitFor("No alarm")
        awaitSchedule(alarm, first.at(420))
        val slot = hasText(" · Early shift", substring = true) and hasClickAction()
        ui.onAllNodes(slot).onFirst().performScrollTo().performClick()
        waitFor("Skip this date")
        ui.activityRule.scenario.recreate()
        waitFor("Skip this date")
        ui.onNodeWithText("Skip this date").performClick()
        waitFor("Skipped")
        val skipped = alarm.copy(repeat = alarm.repeat.copy(exceptions = mapOf(first.toEpochDay() to null)))
        awaitSchedule(skipped, second.at(420))
        ui.onNodeWithText("Skipped").performScrollTo().performClick()
        waitFor("Use usual schedule")
        ui.onNodeWithText("Use usual schedule").performClick()
        awaitSchedule(alarm, first.at(420))
        ui.onNodeWithText("Skipped").assertDoesNotExist()
    }

    @Test fun anOpenDateChangeCannotApplyToAReplacementWithTheSameId() {
        val first = LocalDate.now().plusDays(1)
        val original = Alarm(days = 127, title = "On call", repeat = RepeatRule(resumeDay = first.toEpochDay()))
        clock.schedule(original)
        shortcut("alarms")
        waitFor("Next 7 days")
        ui.onNodeWithText("Next 7 days").performClick()
        val row = hasText(" · On call", substring = true) and hasClickAction()
        ui.onAllNodes(row).onFirst().performScrollTo().performClick()
        waitFor("Skip this date")
        ui.activityRule.scenario.recreate()
        waitFor("Skip this date")
        val updated = original.copy(minute = 545)
        clock.schedule(updated, original)
        waitFor("This alarm changed. Reopen it to see the current schedule.")
        ui.onNodeWithText("Skip this date").assertDoesNotExist()
        ui.onNodeWithText("Change time").assertDoesNotExist()
        ui.activityRule.scenario.recreate()
        waitFor("This alarm changed. Reopen it to see the current schedule.")
        ui.onNodeWithText("Close").performClick()
        assertEquals(updated, clock.book.alarms.single())
        assertEquals(first.at(545), system.nextAlarmClock?.triggerTime)
        ui.onAllNodes(row).onFirst().performScrollTo().performClick()
        waitFor("Skip this date")
        ui.onNodeWithText("Skip this date").performClick()
        waitFor("Skipped")
        assertEquals(first.plusDays(1).at(545), system.nextAlarmClock?.triggerTime)
    }

    @Test fun changesInTheEditorWaitForSaveAndSurviveRotation() {
        val first = LocalDate.now().plusDays(1)
        val alarm = Alarm(title = "Studio day", days = 127, repeat = RepeatRule(resumeDay = first.toEpochDay()))
        val edited = alarm.changeDate(first, 510, now())
        clock.schedule(edited)
        shortcut("alarms")
        waitFor("Studio day · Every day")
        ui.onNodeWithText("Studio day · Every day").performClick()
        tap("Date exceptions")
        waitFor("Choose a date")
        val label = "Remove change for ${first.format(stamp("MMM d"))}"
        ui.onNodeWithContentDescription(label).performScrollTo().performClick()
        ui.activityRule.scenario.recreate()
        waitFor("Choose a date")
        ui.onNodeWithContentDescription(label).assertDoesNotExist()
        assertEquals(edited, clock.book.alarms.single())
        assertEquals(first.at(510), system.nextAlarmClock?.triggerTime)
        ui.onNodeWithText("Save alarm").performClick()
        waitFor("Studio day · Every day")
        assertEquals(alarm, clock.book.alarms.single())
        assertEquals(first.at(420), system.nextAlarmClock?.triggerTime)
    }

    @Test fun anOpenDraftCannotRearmAConsumedAlarmOrReviveARemovedOne() {
        val original = Alarm(days = 127, title = "Harbor", minute = (now() + 3 * HOUR).local().toLocalTime().minutes())
        clock.schedule(original)
        shortcut("alarms")
        val label = "Harbor · Every day"
        waitFor(label)
        ui.onNodeWithText(label).performClick()
        ui.onNodeWithText("Alarm name").performTextReplacement("Draft")
        ui.activityRule.scenario.recreate()
        val first = requireNotNull(clock.book.planned).at
        val changed = requireNotNull(original.consumed(first))
        clock.schedule(changed)
        waitFor("Go back")
        ui.onNodeWithText("Save alarm").assertDoesNotExist()
        ui.activityRule.scenario.recreate()
        waitFor("Go back")
        ui.onNodeWithText("Go back").performClick()
        waitFor(label)
        assertEquals(changed, clock.book.alarms.single())
        assertTrue(requireNotNull(system.nextAlarmClock).triggerTime > first)
        ui.onNodeWithText(label).performClick()
        tap("Delete alarm")
        waitFor("Delete")
        clock.remove(original.id)
        waitFor("Go back")
        ui.onNodeWithText("Delete").assertDoesNotExist()
        ui.onNodeWithText("Save alarm").assertDoesNotExist()
        assertTrue(clock.book.alarms.isEmpty())
        assertNull(system.nextAlarmClock)
    }
}
