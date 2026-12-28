package com.seemantgeolabs.xpsleep

import android.Manifest
import android.content.Intent
import android.os.Build
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.alarms.AlarmReceiver
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.SleepStore
import com.seemantgeolabs.xpsleep.platform.*
import com.seemantgeolabs.xpsleep.tracking.Live
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/** Queue UI work on the test clock. An unconfined collector can run layout on a service worker. */
internal fun appRule() = createAndroidComposeRule<MainActivity>(effectContext = StandardTestDispatcher())

abstract class TrackingFixture {
    @get:Rule val ui = appRule()
    protected val instrument get() = InstrumentationRegistry.getInstrumentation()
    protected val context get() = instrument.targetContext
    protected val store get() = SleepStore.get(context)
    protected val clock get() = AlarmClock.get(context)
    protected lateinit var previous: Set<String>
    protected lateinit var prefs: Preferences

    @Before fun setup() {
        if (Build.VERSION.SDK_INT >= 33) {
            instrument.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val initial = store.open()
        require(initial.active == null && clock.book.alarms.isEmpty() && clock.book.ringing.isEmpty())
        prefs = initial.prefs
        previous = initial.history.map { it.id }.toSet()
        // The optional document playback test needs its persisted grants during activity startup.
        val selected = prefs.windDown.takeIf { it.playlist.files.isNotEmpty() } ?: WindDown()
        store.configure { Preferences(windDown = selected) }
        clock.setBedtime(Preferences())
        waitFor("Start sleep tracking")
    }

    @After fun reset() {
        if (!::previous.isInitialized) return
        clock.book.ringing.forEach { AlarmService.respond(context, it, false) }
        TrackingService.live.value.waiting?.let { TrackingService.skipWait(context, it.id) }
        if (TrackingService.live.value.running != null) TrackingService.command(context, TrackingService.DISCARD)
        ui.waitUntil(15_000) {
            val value = TrackingService.live.value
            value.running == null && value.waiting == null && AlarmService.active.value == null
        }
        store.state.value.active?.let { store.end(it.id, null) }
        store.state.value.history.filter { it.id !in previous }.forEach { store.delete(it.id) }
        clock.book.alarms.forEach { clock.remove(it.id) }
        store.configure { prefs }
        clock.setBedtime(prefs)
    }

    protected fun waitFor(text: String) {
        // During a task switch Android may pause one Compose root before the next one is resumed.
        ui.waitUntil("Screen containing $text", 15_000) {
            ui.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
    }

    protected fun tap(text: String) = ui.onNodeWithText(text).performScrollTo().performClick()
    protected fun back() = ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
    protected fun shortcut(page: String) {
        ui.runOnUiThread { ui.activity.startActivity(Intent(ui.activity, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("page", page)) }
    }

    protected fun widgetLabel() = ui.runOnIdle {
        val view = SleepWidget.views(context).apply(context, FrameLayout(context))
        view.findViewById<TextView>(R.id.widget_tracking).text.toString()
    }
}

@RunWith(AndroidJUnit4::class)
class TrackingFlowTest : TrackingFixture() {
    @Test fun shortcutOpensANapWithAnAlarmAndDiscardCancelsIt() {
        shortcut("nap")
        waitFor("Nap timer")
        tap("90 min")
        tap("Wait for rest")
        ui.onNodeWithText("Start nap").performClick()
        waitFor("Pause")
        val active = requireNotNull(store.state.value.active)
        val planned = requireNotNull(clock.book.planned)
        assertEquals(AlarmKind.NAP, planned.alarm.kind)
        assertEquals(90, active.napMin)
        assertTrue(active.powerNap)
        assertEquals(active.napAlarmId, planned.alarm.id)
        assertEquals(active.start + 105 * MINUTE, planned.at)
        assertEquals("View tracking", widgetLabel())
        tap("Pause")
        waitFor("Resume")
        assertEquals("Tracking paused", widgetLabel())
        tap("Discard session")
        ui.onNodeWithText("Discard").performClick()
        waitFor("Start sleep tracking")
        assertNull(store.state.value.active)
        assertNull(clock.book.planned)
        assertEquals(previous, store.state.value.history.map { it.id }.toSet())
    }

    @Test fun pendingReportDoesNotOpenAfterTheEntryWasRemoved() {
        val end = now() - 180 * DAY
        val session = Session(Night(end - HOUR, end))
        store.save(session)
        store.delete(session.night.id)
        TrackingService.live.value = Live(finishedId = session.night.id)
        ui.waitUntil(5000) { TrackingService.live.value.finishedId == null }
        ui.onNodeWithText("Start sleep tracking").assertExists()
        ui.onNodeWithText("Sleep report").assertDoesNotExist()
    }

    @Test fun alarmAndJournalDraftsSurviveRecreationAndResetOnBack() {
        shortcut("add_alarm")
        waitFor("New alarm")
        ui.onNodeWithText("Alarm name").performTextInput("Synthetic work")
        tap("Shift cycle")
        tap("Smart wake-up")
        ui.activityRule.scenario.recreate()
        waitFor("New alarm")
        ui.onNodeWithText("Synthetic work").assertExists()
        ui.onNodeWithText("Days off").assertExists()
        back()
        ui.onNodeWithText("Add alarm").performClick()
        ui.onNodeWithText("Synthetic work").assertDoesNotExist()
        back()
        shortcut("journal")
        waitFor("Add sleep")
        ui.onNodeWithText("Add sleep").performClick()
        ui.onNodeWithText("Notes").performScrollTo().performTextInput("Synthetic dream")
        ui.activityRule.scenario.recreate()
        waitFor("Save entry")
        ui.onNodeWithText("Synthetic dream").assertExists()
        back()
        ui.onNodeWithText("Add sleep").performClick()
        ui.onNodeWithText("Synthetic dream").assertDoesNotExist()
        assertTrue(clock.book.alarms.isEmpty())
    }

    @Test fun testSensorsIsTransientAndRecordingUsesSeparateConsent() {
        tap("Tracking setup")
        tap("Sonar")
        waitFor("Use sonar?")
        ui.onNodeWithText("Cancel").performClick()
        assertFalse(store.state.value.prefs.sonar)
        tap("Analyze sounds")
        waitFor("Analyze room audio?")
        ui.onNodeWithText("Cancel").performClick()
        assertFalse(store.state.value.prefs.usesMic)
        tap("Test sensors")
        ui.waitUntil(15_000) { ui.onAllNodesWithText(" / 100", substring = true).fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(5000) { ui.onAllNodesWithText("Stop test · 60 s").fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("Stop test", substring = true).performClick()
        waitFor("Test sensors")
        waitFor("Test results")
        waitFor("Received a signal for sleep estimates.")
        ui.onNodeWithText("Motion · ", substring = true).assertExists()
        tap("Test sensors")
        ui.onNodeWithText("Test results").assertDoesNotExist()
        ui.activityRule.scenario.recreate()
        waitFor("Test sensors")
        ui.onNodeWithText("Test results").assertDoesNotExist()
        assertNull(store.checkpoint())
        assertEquals(previous, store.state.value.history.map { it.id }.toSet())
    }

    @Test fun notificationCommandsAndAlarmDismissalPersistEvents() {
        tap("Start sleep tracking")
        waitFor("Pause")
        send("Pause")
        waitFor("Resume")
        send("Resume")
        waitFor("Pause")
        send("I’m awake")
        ui.waitUntil(10_000) { store.checkpoint()?.events?.any { it.type == EventType.WAKE } == true }
        val nap = Alarm(kind = AlarmKind.NAP, fixed = now() + 6000, tone = Tone.SILENT, smartMin = 0)
        clock.schedule(nap)
        ui.waitUntil(20_000) { AlarmService.active.value?.due?.alarm == nap }
        ui.waitUntil(10_000) { store.checkpoint()?.events?.any { it.type == EventType.ALARM } == true }
        AlarmService.respond(context, clock.book.ringing.single(), false)
        ui.waitUntil(15_000) { store.state.value.active == null }
        val night = store.state.value.history.single { it.id !in previous }
        val events = requireNotNull(store.session(night.id)).events.map { it.type }
        assertTrue(events.containsAll(listOf(EventType.START, EventType.PAUSE, EventType.RESUME,
            EventType.WAKE, EventType.ALARM, EventType.STOP)))
        assertNull(clock.book.planned)
    }

    private fun send(label: String) = context.awaitAction(TRACK_ID, label).send()

    @Test fun bedtimeChoicesUpdateTheScheduledDaysAndFinishRule() {
        ui.onNodeWithContentDescription("Settings").performClick()
        tap("Sleep schedule")
        tap("Bedtime schedule")
        tap("Weekends")
        ui.waitUntil(5000) { clock.book.schedule.days == 96 }
        tap("Second bedtime")
        ui.waitUntil(5000) { clock.book.schedule.alternateDays == 96 }
        ui.onNode(hasText("Skip ", substring = true) and hasClickAction()).performScrollTo().performClick()
        ui.waitUntil(5000) { clock.book.schedule.skipDay != null }
        tap("Undo skip")
        ui.waitUntil(5000) { clock.book.schedule.skipDay == null }
        tap("Start at bedtime")
        waitFor("Enable")
        ui.onNodeWithText("Enable").performClick()
        ui.waitUntil(5000) { clock.book.autoTrack }
        tap("Automatic finish")
        tap("9 h")
        tap("Finish when I’m up")
        ui.waitUntil(5000) { store.state.value.prefs.endRule == EndRule(540, true) }
        ui.activityRule.scenario.recreate()
        waitFor("Only while charging")
        ui.onNodeWithText("Finish when I’m up").assertIsOn()
        assertTrue(clock.book.autoTrack)
    }

    @Test fun scheduledTrackingNeverReopensOptionalSensorsAndIgnoresDuplicateStarts() {
        val scheduled = now() / MINUTE * MINUTE
        val before = store.configure {
            it.copy(bedtime = scheduled.local().toLocalTime().minutes(), motion = false,
                autoTrack = true, chargeOnly = false, noise = true, clips = true, nudge = true,
                sonar = true, autoSound = true, bleAddress = "01:23:45:67:89:AB", delayMin = 15,
                oximeter = BleSensor("Test", "01:23:45:67:89:AC"))
        }
        clock.setBedtime(before)
        val intent = Intent(context, AlarmReceiver::class.java).setAction(AlarmClock.AUTO).putExtra("at", scheduled)
        context.sendBroadcast(intent)
        waitFor("End settling period")
        val run = requireNotNull(TrackingService.live.value.running)
        assertTrue(run.auto && run.prefs.motion)
        assertFalse(run.prefs.usesMic || run.prefs.clips || run.prefs.nudge)
        assertTrue(run.prefs.bleAddress.isEmpty())
        assertNull(run.prefs.oximeter)
        assertNull(com.seemantgeolabs.xpsleep.audio.SoundService.current.value)
        assertEquals(before, store.state.value.prefs)
        context.sendBroadcast(intent)
        tap("End settling period")
        ui.waitUntil(5000) { requireNotNull(store.state.value.active).delayUntil <= now() }
        assertEquals(run.id, store.state.value.active?.id)
        assertEquals(1, store.checkpoint()?.events?.count { it.type == EventType.START })
        send("End & save")
        waitFor("Sleep report")
        assertNull(store.state.value.active)
    }

    @Test fun durationLimitFinishesAResumedSessionAndPreservesTheWakeAlarm() {
        val at = now() - 61 * MINUTE
        val alarm = Alarm(kind = AlarmKind.NAP, fixed = now() + HOUR, tone = Tone.SILENT)
        clock.schedule(alarm)
        val run = Running(at, Preferences(endRule = EndRule(60)), auto = true)
        store.begin(run)
        store.append(run, Sample(at, 60, Phase.QUIET), listOf(Event(at, EventType.START)))
        waitFor("Resume tracking")
        tap("Resume tracking")
        waitFor("Sleep report")
        val record = requireNotNull(store.session(run.id))
        assertNull(store.checkpoint())
        assertEquals(60, record.night.sleepSec)
        assertEquals(at + HOUR, record.night.end)
        assertEquals(59 * 60, record.night.unknownSec)
        assertTrue(record.samples.drop(1).all { it.phase == Phase.UNKNOWN && it.movement == null })
        assertEquals(listOf(EventType.START, EventType.GAP, EventType.STOP), record.events.map { it.type })
        assertEquals(alarm, clock.book.planned?.alarm)
    }

    @Test fun resumedSessionRetainsReadingsWhenThePhoneClockHasMovedBack() {
        val at = now() + 15 * MINUTE
        val base = context.timebase()
        val run = Running(at, Preferences(), clock = base.copy(origin = base.origin + 20 * MINUTE))
        val saved = Sample(at, 300, Phase.QUIET, movement = 2)
        val marker = Event(at + 2 * MINUTE, EventType.NOTE, "Before clock change")
        store.begin(run)
        store.append(run, saved, listOf(marker))
        waitFor("Resume tracking")
        tap("Resume tracking")
        waitFor("Pause")
        assertTrue(requireNotNull(store.state.value.active).clockShift in -20 * MINUTE - 1000..-20 * MINUTE + 1000)
        tap("I’m awake")
        ui.waitUntil(5000) { store.checkpoint()?.events?.any { it.type == EventType.WAKE } == true }
        send("End & save")
        waitFor("Sleep report")
        val session = requireNotNull(store.session(run.id))
        assertTrue(session.night.totalSec in 300..360)
        assertEquals(300, session.night.sleepSec)
        assertEquals(saved, session.samples.first())
        assertEquals(marker, session.events.first())
        assertEquals(1, session.events.count { it.type == EventType.CLOCK })
        assertTrue(session.events.single { it.type == EventType.WAKE }.at >= at + 5 * MINUTE)
        assertEquals(EventType.STOP, session.events.last().type)
        assertNull(store.checkpoint())
    }

    @Test fun trendSelectionAndDateNavigationOpenTheRightReportAndReturnToTheChart() {
        val date = LocalDate.now().minusDays(50)
        val night = Night(date.at(60), date.at(510), avgBreaths = 16, note = "Synthetic breath estimate")
        store.save(Session(night))
        shortcut("trends")
        waitFor("30 days")
        tap("30 days")
        ui.onNodeWithContentDescription("Earlier").performClick()
        waitFor("Back to today")
        tap("Sleep duration")
        waitFor("Breath estimate")
        ui.onNodeWithText("Breath estimate").performClick()
        waitFor("16 / min")
        tap("Open sleep report")
        waitFor(night.note)
        back()
        waitFor("16 / min")
        tap("Back to today")
        ui.onNodeWithContentDescription("Later").assertIsNotEnabled()
    }

    @Test fun correctSplitAndRejoinATrackedNightThroughTheReport() {
        val at = now() - 90 * DAY
        val readings = (0..9).map { Sample(at + it * MINUTE, 60, Phase.QUIET, movement = it) }
        val session = Analysis.finish(Running(at, prefs), at + 10 * MINUTE, readings, emptyList())
        store.save(session)
        ui.runOnUiThread { ui.activity.startActivity(Intent(ui.activity, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("page", "detail").putExtra("id", session.night.id)) }
        waitFor("Edit timeline")
        tap("Edit timeline")
        ui.onNodeWithContentDescription("End earlier").performScrollTo().performClick()
        tap("Save correction")
        waitFor("9 min adjusted by hand.")
        assertEquals(60, store.session(session.night.id)?.night?.sleepSec)
        tap("Use estimate")
        tap("Save correction")
        ui.waitUntil(10_000) { store.session(session.night.id) == session }
        tap("Split here")
        ui.onNode(hasText("Split") and hasClickAction()).performClick()
        ui.waitUntil(10_000) { store.state.value.history.size == previous.size + 2 }
        waitFor("Saved as two journal entries. You can join them again below.")
        waitFor("Join recordings")
        val other = store.state.value.history.single { it.id !in previous && it.id != session.night.id }
        tap(other.date.format(com.seemantgeolabs.xpsleep.ui.stamp("EEE, MMM d")))
        waitFor("Join these recordings?")
        ui.onNodeWithText("Join").performClick()
        ui.waitUntil(10_000) { store.state.value.history.size == previous.size + 1 }
        assertEquals(session, store.session(session.night.id))
    }

    @Test fun preselectedTagsCanChangeDuringTrackingAndSurviveAResume() {
        tap("Add tags")
        ui.onNodeWithText("Exercise").performClick()
        ui.onNodeWithText("Done").performClick()
        waitFor("1 tag")
        tap("Start sleep tracking")
        waitFor("Session tags")
        assertEquals(listOf("Exercise"), store.checkpoint()?.run?.tags)
        tap("Pause")
        waitFor("Resume")
        tap("Session tags")
        ui.onNodeWithText("Reading").performClick()
        ui.onNodeWithText("Done").performClick()
        ui.waitUntil(5000) { store.checkpoint()?.run?.tags == listOf("Exercise", "Reading") }
        tap("Resume")
        waitFor("Pause")
        tap("End sleep")
        ui.onNodeWithText("End & save").performClick()
        waitFor("Sleep report")
        assertEquals(listOf("Exercise", "Reading"), store.state.value.history.single { it.id !in previous }.tags)
    }

    @Test fun reportChangesAndExclusionsSurviveReopeningTheJournal() {
        ui.onNodeWithContentDescription("Settings").performClick()
        tap("Score and trends")
        tap("Sat")
        ui.waitUntil(5000) { store.state.value.prefs.reports.freeDays == 64 }
        tap("Sleep schedule")
        tap("Automatic tags")
        tap("Sensor sources")
        ui.waitUntil(5000) { store.state.value.prefs.autoTags == setOf(TagSource.SENSORS) }
        shortcut("journal")
        waitFor("Add sleep")
        ui.onNodeWithText("Add sleep").performClick()
        tap("Include in trends")
        ui.onNodeWithText("Notes").performScrollTo().performTextInput("Late night #Travel")
        tap("Save entry")
        waitFor("Sleep report")
        waitFor("Travel")
        waitFor("Excluded from trends. You can change this when editing the entry.")
        val item = store.state.value.history.single { it.id !in previous }
        assertTrue(item.excluded)
        assertEquals(listOf("Travel"), item.tags)
        back()
        waitFor("Excluded")
        ui.onNodeWithText("Excluded").performClick()
        ui.onNodeWithText("Excluded from trends").assertExists()
    }

    @Test fun soundControlsCanDisableSnoreCuesAndKeepLoudSoundsSeparate() {
        store.configure { it.copy(noise = true, nudge = true) }
        tap("Tracking setup")
        waitFor("Sound sensitivity")
        tap("Sound sensitivity")
        tap("Off")
        ui.waitUntil(5000) { !store.state.value.prefs.soundDetection.snoreEnabled }
        assertFalse(store.state.value.prefs.nudge)
        ui.onNodeWithText("Snore vibration").assertDoesNotExist()
        ui.onNodeWithText("Snore cue").assertDoesNotExist()
        tap("Loud sounds")
        ui.waitUntil(5000) { !store.state.value.prefs.soundDetection.loudEvents }
        tap("Snoring")
        ui.onNodeWithText("Speech · Normal").performClick()
        tap("High")
        ui.waitUntil(5000) { store.state.value.prefs.soundDetection.level(SoundCategory.TALK) == Sensitivity.HIGH }
        assertFalse(store.state.value.prefs.clips)
    }

    @Test fun challengeIsIndependentOfTheScheduleAndCanBeChangedOrRemoved() {
        shortcut("trends")
        waitFor("Sleep challenge")
        tap("Sleep challenge")
        waitFor("Start challenge")
        tap("Bedtime")
        tap("7 days")
        ui.onNodeWithText("Why this matters to me (optional)").performScrollTo().performTextInput("Start earlier")
        ui.activityRule.scenario.recreate()
        waitFor("Start earlier")
        tap("Start challenge")
        waitFor("Edit challenge")
        val goal = requireNotNull(store.state.value.prefs.personalGoal)
        assertEquals(GoalMetric.BEDTIME, goal.metric)
        assertEquals(7, goal.days)
        assertEquals("Start earlier", goal.reason)
        assertEquals(Preferences(personalGoal = goal), store.state.value.prefs)
        shortcut("sleep")
        waitFor("Sleep challenge")
        tap("Sleep challenge")
        tap("Edit challenge")
        tap("Sleep duration")
        tap("30 days")
        tap("Save changes")
        waitFor("Remove challenge")
        val next = requireNotNull(store.state.value.prefs.personalGoal)
        assertEquals(30, next.days)
        assertEquals(GoalMetric.DURATION, next.metric)
        tap("Remove challenge")
        ui.onNodeWithText("Remove").performClick()
        waitFor("Start sleep tracking")
        assertEquals(Preferences(), store.state.value.prefs)
        assertTrue(clock.book.alarms.isEmpty())
    }

    @Test fun starredClipCanBeFilteredAndRemovedWithoutDeletingEvents() {
        val file = newId()
        val start = now() - 42 * DAY
        val n = Night(start, start + HOUR, source = Source.TRACKED, clipCount = 1)
        val recordings = listOf(Event(start, EventType.SNORE, clip = file, confidence = 86)) +
            (1..15).map { Event(start + it * MINUTE, EventType.TALK) }
        Wav.save(store.clip(file), ShortArray(48_000))
        val record = Session(n, events = recordings)
        store.save(record)
        ui.runOnUiThread { ui.activity.startActivity(Intent(ui.activity, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("page", "detail").putExtra("id", n.id)) }
        waitFor("Events · 16")
        fun action(text: String) = ui.onNodeWithContentDescription(text).performScrollTo().performClick()
        action("Next events")
        waitFor("13–16 of 16")
        action("Previous events")
        waitFor("1–12 of 16")
        action("Star clip")
        waitFor("Starred")
        tap("Starred")
        assertEquals(1, store.session(n.id)?.night?.starredCount)
        ui.onNodeWithText("Possible speech").assertDoesNotExist()
        action("Play clip")
        action("Stop playback")
        action("Delete clip")
        ui.onNodeWithText("Delete").performClick()
        ui.waitUntil(5000) { store.session(n.id) == record.withoutClips() }
        assertFalse(store.clip(file).exists())
        // The old filtered list also says "Events · 16" while the report is reloading.
        waitFor("1–12 of 16")
        ui.onNodeWithText("Starred").assertDoesNotExist()
        ui.onNodeWithContentDescription("Play clip").assertDoesNotExist()
        waitFor("Events · 16")
        tap("By event type")
        ui.onNodeWithText("Speech · 15").performClick()
        waitFor("1–12 of 15")
        ui.onNodeWithText("Possible snoring · 86%").assertDoesNotExist()
    }
}
