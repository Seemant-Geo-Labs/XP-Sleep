package com.seemantgeolabs.xpsleep

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AwakeFlowTest : TrackingFixture() {
    @Test fun pulseOnlyTimeIsVisibleInTheReportUntilTheOwnerCorrectsIt() {
        val start = now() - 188 * DAY
        val samples = List(4) { i ->
            Sample(start + 30_000 * i, 30, Phase.QUIET, bpm = 68, movement = if (i == 3) 0 else null)
        }
        val settings = Preferences(bleAddress = "11:22:33:44:55:66")
        val session = Analysis.finish(Running(start, settings), start + 2 * MINUTE, samples, emptyList())
        store.save(session)
        ui.runOnUiThread { ui.activity.startActivity(Intent(ui.activity, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("page", "detail").putExtra("id", session.night.id)) }
        val warning = "XP-Sleep counted 1 min 30 s of sleep from pulse alone. This can include time awake. Use Edit timeline to correct it."
        waitFor(warning)
        ui.onNodeWithText(warning).performScrollTo().assertIsDisplayed()
        tap("Pulse")
        waitFor("Quiet · pulse only")
        tap("Edit timeline")
        tap("Save correction")
        waitFor("2 min adjusted by hand.")
        ui.onNodeWithText(warning).assertDoesNotExist()
        waitFor("Awake · adjusted by hand")
        tap("Use estimate")
        tap("Save correction")
        waitFor(warning)
        assertEquals(session, store.session(session.night.id))
    }

    @Test fun changeRulesWithoutEnablingOptionalSensorsAndReset() {
        tap("Tracking setup")
        tap("Awake detection")
        tap("High")
        ui.waitUntil(5000) { store.open().prefs.awake.motion == Sensitivity.HIGH }
        ui.onNodeWithContentDescription("Choose awake trigger").performScrollTo().performClick()
        ui.onNodeWithText("Sound increase · Off").performClick()
        tap("Low")
        tap("Mark snoozes as awake")
        tap("3 min")
        ui.waitUntil(5000) { store.open().prefs.awake.markerMin == 3 }
        ui.activityRule.scenario.recreate()
        waitFor("3 sensor rules on")
        val rules = AwakeSettings(motion = Sensitivity.HIGH, sound = Sensitivity.LOW, snooze = true, markerMin = 3)
        assertEquals(Preferences(awake = rules), store.open().prefs)
        tap("Reset awake detection")
        waitFor("2 sensor rules on")
        assertEquals(Preferences(), store.open().prefs)
        ui.onNodeWithText("Reset awake detection").assertDoesNotExist()
    }

    @Test fun reviewAReasonAndSelectJustTheSecondAwakePeriodForCorrection() {
        val start = now() - 180 * DAY
        val quiet = Sample(start, 60, Phase.QUIET, movement = 1)
        val motion = quiet.copy(phase = Phase.AWAKE, movement = 95, awakeCause = AwakeCause.MOTION)
        val light = motion.copy(movement = 28, lux = 80, awakeCause = AwakeCause.BRIGHTNESS)
        val samples = listOf(quiet, motion, quiet, light, light, quiet).mapIndexed { i, s -> s.copy(at = start + i * MINUTE) }
        val session = Analysis.finish(Running(start, Preferences()), start + 6 * MINUTE, samples, emptyList())
        store.save(session)
        ui.runOnUiThread { ui.activity.startActivity(Intent(ui.activity, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("page", "detail").putExtra("id", session.night.id)) }
        waitFor("Edit timeline")
        tap("Edit timeline")
        waitFor("Strong movement")
        ui.onNodeWithContentDescription("Previous awake period").assertIsNotEnabled()
        ui.onNodeWithContentDescription("Next awake period").performScrollTo().performClick()
        waitFor("Brighter room and activity")
        ui.onNodeWithContentDescription("Next awake period").assertIsNotEnabled()
        tap("Select this period")
        ui.activityRule.scenario.recreate()
        waitFor("2 of 2 · 2 min")
        ui.onNodeWithText("Asleep").assertIsSelected()
        tap("Save correction")
        waitFor("2 min adjusted by hand.")
        val corrected = Timeline.correct(session, 3..4, Correction.REST)
        assertEquals(corrected, store.session(session.night.id))
        assertEquals(300, corrected.night.sleepSec)
        tap("Use estimate")
        tap("Save correction")
        ui.waitUntil(5000) { store.session(session.night.id) == session }
        assertEquals(180, store.session(session.night.id)?.night?.sleepSec)
    }
}
