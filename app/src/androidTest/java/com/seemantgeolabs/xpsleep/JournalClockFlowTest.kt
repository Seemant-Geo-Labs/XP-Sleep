package com.seemantgeolabs.xpsleep

import androidx.compose.ui.test.*
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.ui.stamp
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone

@RunWith(AndroidJUnit4::class)
class JournalClockFlowTest : TrackingFixture() {
    private val zone = "America/New_York"
    private val first = instant("2022-11-06T05:30:00Z")
    private val second = first + HOUR
    private val early = "First (UTC-04:00)"
    private val late = "Second (UTC-05:00)"

    private fun instant(text: String) = Instant.parse(text).toEpochMilli()

    private fun report(saved: Session, use24: Boolean = true) {
        store.configure { it.copy(use24h = use24) }
        store.save(saved)
        ui.runOnUiThread { ViewModelProvider(ui.activity)[SleepModel::class.java].report(saved.night.id) }
        waitFor("Edit times, notes and tags")
    }

    private fun edit() {
        tap("Edit times, notes and tags")
        waitFor("Save changes")
    }

    @Test fun changingTheEndMinuteKeepsTheSecondHourUnlessTheOwnerChoosesTheFirst() {
        val run = Running(first, Preferences(), zone = zone)
        val samples = List(90) { Sample(first + it * MINUTE, 60, Phase.QUIET, movement = it) }
        val event = Event(first + 15 * MINUTE, EventType.NOTE, "Keep me")
        val saved = Analysis.finish(run, second + 30 * MINUTE, samples, listOf(event))
        report(saved)
        waitFor("01:30 (UTC-04:00) – 02:00 · $zone")
        edit()
        ui.onNodeWithContentDescription("Start: $early").assertIsSelected()
        tap("02:00")
        chooseTime(1, 35)
        waitFor("End time occurs twice on this date.")
        val earlier = ui.onNodeWithContentDescription("End: $early")
        val later = ui.onNodeWithContentDescription("End: $late")
        later.assertIsSelected()
        waitFor("1 h 5 min")
        earlier.performScrollTo().performClick()
        waitFor("5 min")
        earlier.assertIsSelected()
        later.performScrollTo().performClick()
        ui.activityRule.scenario.recreate()
        waitFor("1 h 5 min")
        later.assertIsSelected()
        tap("Save changes")
        waitFor("Trim this recording?")
        ui.onNodeWithText("Trim").performClick()
        waitFor("01:30 (UTC-04:00) – 01:35 (UTC-05:00) · $zone")
        assertEquals(Analysis.trim(saved, first, second + 5 * MINUTE), store.session(run.id))
        tap("Edit timeline")
        waitFor("01:30 (UTC-04:00) – 01:35 (UTC-05:00)")
    }

    @Test fun aManualEntryCanMoveBetweenOccurrencesWithoutLosingTheOriginalSeconds() {
        val start = second + 42_123
        val night = Night(start, second + HOUR, zone = zone)
        report(Session(night), use24 = false)
        edit()
        ui.onNodeWithText(late).assertIsSelected()
        tap("1:30 AM")
        chooseTime(1, 30)
        ui.onNodeWithText(late).assertIsSelected()
        tap(early)
        tap("Save changes")
        waitFor("1:30 AM (UTC-04:00) – 2:30 AM · $zone")
        val changed = night.copy(start = start - HOUR, sleepSec = night.sleepSec + 3600)
        assertEquals(Session(changed), store.session(night.id))
    }

    @Test fun aSkippedClockTimeRequiresConfirmationAndCancelLeavesTheOriginalEntryAlone() {
        val start = instant("2022-03-13T06:15:00Z")
        val night = Night(start, start + 2 * HOUR, zone = zone)
        report(Session(night))
        edit()
        tap("01:15")
        chooseTime(2, 30)
        waitFor("This time was skipped")
        ui.onNodeWithText("Cancel").performClick()
        waitFor("01:15")
        tap("01:15")
        chooseTime(2, 30)
        waitFor("Use adjusted time")
        ui.activityRule.scenario.recreate()
        waitFor("This time was skipped")
        ui.onNode(hasText("02:30", substring = true) and hasText("03:30", substring = true)).assertExists()
        ui.onNodeWithText("Use adjusted time").performClick()
        waitFor("03:30")
        assertEquals(Session(night), store.session(night.id))
        tap("Save changes")
        waitFor("03:30 – 04:15 · $zone")
        assertEquals(Session(night.copy(start = start + 75 * MINUTE, sleepSec = 45 * 60)), store.session(night.id))
    }

    @Test fun changingTheDateCanAlsoLandInsideAClockGap() {
        val day = LocalDate.of(2022, 3, 12)
        val start = instant("2022-03-12T07:30:00Z")
        val night = Night(start, start + 25 * HOUR, zone = zone)
        report(Session(night))
        edit()
        tap(day.format(stamp("MMM d, yyyy")))
        chooseDate(day.plusDays(1))
        waitFor("Use adjusted time")
        ui.onNodeWithText("Use adjusted time").performClick()
        waitFor("03:30")
        tap("Save changes")
        waitFor("03:30 – 04:30 · $zone")
        assertEquals(Session(night.copy(start = start + DAY, sleepSec = 3600)), store.session(night.id))
    }

    @Test fun importedTimestampsIdentifyBothHoursAndCannotBeChanged() {
        val night = Night(first, second, zone = zone, source = Source.SLEEP_AS_ANDROID)
        report(Session(night))
        waitFor("01:30 (UTC-04:00) – 01:30 (UTC-05:00) · $zone")
        edit()
        val date = night.date.format(stamp("MMM d, yyyy"))
        waitFor("$date · 01:30 (UTC-04:00)")
        waitFor("$date · 01:30 (UTC-05:00)")
        ui.onNodeWithText(early).assertDoesNotExist()
        ui.onNodeWithText(late).assertDoesNotExist()
        tap("Save changes")
        waitFor("Sleep report")
        assertEquals(Session(night), store.session(night.id))
    }

    @Test fun changingTheDurationOrMarkersClosesTheTimerDraft() {
        val night = Night(first, second, zone = zone, source = Source.TIMER, sleepSec = 0, unknownSec = 3600)
        val saved = Session(night, events = listOf(Event(first, EventType.PAUSE), Event(first + 20 * MINUTE, EventType.RESUME)))
        report(saved)
        tap("Confirm sleep time")
        waitFor("20 min")
        ui.onNodeWithContentDescription("One minute more awake").performClick()
        ui.activityRule.scenario.recreate()
        waitFor("21 min")
        val shorter = Session(night.copy(end = first + 5 * MINUTE, unknownSec = 300))
        store.save(shorter, saved)
        ui.activityRule.scenario.recreate()
        waitFor("Confirm sleep time")
        ui.onNodeWithText("How long were you awake?").assertDoesNotExist()
        tap("Confirm sleep time")
        waitFor("0 min")
        ui.onNodeWithText("Confirm").performClick()
        waitFor("Sleep time confirmed by you")
        val confirmed = shorter.withTimerEstimate(0)
        assertEquals(confirmed, store.session(night.id))
        tap("Adjust sleep time")
        waitFor("Remove sleep time")
        val updated = confirmed.copy(events = listOf(Event(first, EventType.NOTE, "New marker")))
        store.save(updated, confirmed)
        ui.waitUntil(5000) { ui.onAllNodesWithText("Remove sleep time").fetchSemanticsNodes().isEmpty() }
        tap("Adjust sleep time")
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(updated, store.session(night.id))
    }

    @Test fun anUnrelatedJournalUpdateKeepsAnOpenDraftEvenWhenZeroMinutesWereChosen() {
        val night = Night(first, second, zone = zone, source = Source.TIMER, sleepSec = 3540)
        val saved = Session(night)
        report(saved)
        tap("Adjust sleep time")
        waitFor("How long were you awake?")
        ui.onNodeWithContentDescription("One minute less awake").performClick()
        val other = Session(Night(first - DAY, second - DAY, zone = zone, note = "Other entry"))
        store.save(other)
        ui.activityRule.scenario.recreate()
        waitFor("How long were you awake?")
        ui.onNodeWithContentDescription("One minute less awake").assertIsNotEnabled()
        ui.onNodeWithText("Confirm").performClick()
        ui.waitUntil(5000) { store.session(night.id) == saved.withTimerEstimate(0) }
        assertEquals(other, store.session(other.night.id))
    }

    @Test fun twoIdenticalTimesHaveSeparateDateAndTimePickersAndIndependentSelections() {
        val night = Night(first, second, zone = zone)
        val saved = Session(night)
        report(saved)
        edit()
        val date = night.date.format(stamp("MMM d, yyyy"))
        ui.onNodeWithContentDescription("End date: $date").performScrollTo().performClick()
        chooseDate(night.date)
        ui.onNodeWithContentDescription("Start time: 01:30").performScrollTo().performClick()
        chooseTime(1, 35)
        ui.onNodeWithContentDescription("Start: $early").assertIsSelected()
        ui.onNodeWithContentDescription("End: $late").assertIsSelected()
        ui.onNodeWithContentDescription("Start: $late").performScrollTo().performClick()
        tap("Save changes")
        waitFor("End must come after start. Check the dates.")
        assertEquals(saved, store.session(night.id))
        ui.onNodeWithContentDescription("Start: $early").performScrollTo().performClick()
        tap("Save changes")
        waitFor("01:35 (UTC-04:00) – 01:30 (UTC-05:00) · $zone")
        assertEquals(Session(night.copy(start = first + 5 * MINUTE, sleepSec = 55 * 60)), store.session(night.id))
    }

    @Test fun aNewEntryKeepsItsOriginalTimeZoneAndGoalAcrossRecreation() {
        val before = TimeZone.getDefault()
        val original = ZoneId.systemDefault().id
        val goal = store.open().prefs.goalMin
        shortcut("journal")
        waitFor("Add sleep")
        ui.onNodeWithText("Add sleep").performClick()
        waitFor("Save entry")
        val notes = ui.onNodeWithText("Notes")
        notes.performScrollTo().performTextInput("Travel day")
        notes.assertTextContains("Travel day")
        try {
            TimeZone.setDefault(TimeZone.getTimeZone(if (original == zone) "UTC" else zone))
            store.configure { it.copy(goalMin = goal - 60) }
            ui.activityRule.scenario.recreate()
            waitFor("Times in ${original.replace('_', ' ')}")
            notes.assertTextContains("Travel day")
            tap("Save entry")
            waitFor("How do you feel?")
            val saved = store.open().history.single { it.id !in previous }
            assertEquals(original, saved.zone)
            assertEquals("Travel day", saved.note)
            assertEquals(goal, saved.goalMin)
            assertEquals(goal * MINUTE, saved.end - saved.start)
            assertEquals(goal - 60, store.open().prefs.goalMin)
        } finally {
            TimeZone.setDefault(before)
        }
    }

    @Test fun subMinuteBoundariesRemainDistinctWhenSelectingARepeatedClockTime() {
        val samples = List(4) { Sample(second + it * 30_000, 30, Phase.QUIET) }
        report(Analysis.finish(Running(second, Preferences(), zone = zone), second + 2 * MINUTE, samples, emptyList()))
        tap("Edit timeline")
        waitFor("Second entry starts at 01:31 (UTC-05:00)")
        ui.onNodeWithContentDescription("Start later").performScrollTo().performClick()
        ui.onNodeWithContentDescription("End earlier").performScrollTo().performClick()
        waitFor("01:30:30 (UTC-05:00) – 01:31:30 (UTC-05:00)")
        ui.onNodeWithContentDescription("Split earlier").performScrollTo().performClick()
        waitFor("Second entry starts at 01:30:30 (UTC-05:00)")
        tap("Split here")
        waitFor("Split at 01:30:30 (UTC-05:00)?")
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(previous.size + 1, store.open().history.size)
    }

    @Test fun correctionAndSplitSelectionsStayWithTheReviewedRecording() {
        val start = second + HOUR
        val samples = List(8) { Sample(start + it * MINUTE, 60, Phase.QUIET, movement = it) }
        val saved = Analysis.finish(Running(start, Preferences(), zone = zone), start + 8 * MINUTE, samples, emptyList())
        report(saved)
        tap("Edit timeline")
        ui.onNodeWithContentDescription("Start later").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Split earlier").performScrollTo().performClick()
        waitFor("02:31 – 02:38")
        waitFor("Second entry starts at 02:33")
        tap("Asleep")
        tap("Split here")
        waitFor("Split at 02:33?")
        val other = Session(Night(first - DAY, second - DAY, zone = zone))
        store.save(other)
        ui.activityRule.scenario.recreate()
        waitFor("Split at 02:33?")
        ui.onNodeWithText("Cancel").performClick()
        waitFor("02:31 – 02:38")
        ui.onNodeWithText("Asleep").assertIsSelected()

        val shorter = Analysis.trim(saved, start + MINUTE, start + 7 * MINUTE)
        store.save(shorter, saved)
        waitFor("Review timeline")
        ui.onNodeWithText("Save correction").assertDoesNotExist()
        waitFor("Second entry starts at 02:34")
        ui.activityRule.scenario.recreate()
        waitFor("Review timeline")
        ui.onNodeWithText("Save correction").assertDoesNotExist()
        tap("Review timeline")
        waitFor("02:31 – 02:37")
        ui.onNodeWithText("Awake").assertIsSelected()
        ui.onNodeWithContentDescription("End earlier").performScrollTo().performClick()
        tap("Save correction")
        waitFor("5 min adjusted by hand.")
        waitFor("02:31 – 02:36")
        assertEquals(Timeline.correct(shorter, 0..4, Correction.AWAKE), store.session(saved.night.id))
        assertEquals(other, store.session(other.night.id))
    }

    @Test fun changingOnlyTheReadingsInvalidatesAnOpenSplitAndCorrectionAcrossRecreation() {
        val start = second + HOUR
        val readings = List(8) { Sample(start + it * MINUTE, 60, Phase.QUIET, movement = it) }
        val saved = Analysis.finish(Running(start, Preferences(), zone = zone), start + 8 * MINUTE, readings, emptyList())
        report(saved)
        tap("Edit timeline")
        ui.onNodeWithContentDescription("Split later").performScrollTo().performClick()
        ui.onNodeWithContentDescription("End earlier").performScrollTo().performClick()
        waitFor("02:30 – 02:37")
        tap("Split here")
        waitFor("Split at 02:35?")
        val changed = saved.copy(samples = readings.reversed().mapIndexed { index, sample -> sample.copy(at = readings[index].at) })
        store.save(changed, saved)
        ui.activityRule.scenario.recreate()
        waitFor("Second entry starts at 02:34")
        waitFor("Review timeline")
        ui.onNode(isDialog()).assertDoesNotExist()
        ui.onNodeWithText("Save correction").assertDoesNotExist()
        assertEquals(changed, store.session(saved.night.id))
    }
}
