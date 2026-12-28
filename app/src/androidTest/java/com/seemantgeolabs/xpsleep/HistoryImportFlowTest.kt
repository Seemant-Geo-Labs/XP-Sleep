package com.seemantgeolabs.xpsleep

import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class HistoryImportFlowTest : TransferFixture() {
    @Test fun aShortTrialAndItsFollowingRecordingSurviveReviewStorageAndRepeatImport() {
        val minute = Instant.parse("2021-06-12T05:30:00Z").toEpochMilli()
        val start = minute + 10_452
        val change = minute + 37_729
        val end = minute + 6 * MINUTE + 28_000
        val gapEnd = change + MINUTE
        val rem = end - 2 * MINUTE
        val wall = "12. 06. 2021 5:30"
        val header = "Id,Tz,From,To,Sched,Hours,Rating,Comment,Framerate,Snore,Noise,Cycles,DeepSleep,LenAdjust,Geo"
        val file = File(folder, "sleep-export.csv")
        file.writeText("$header,5:30,5:30,5:30,Event\n" +
            "$start,UTC,$wall,$wall,,0.010,0,,10007,-1,-1,-1,-2,0,,0,1,0,TRACKING_STOPPED_BY_USER-$change\n" +
            "$header,5:31,5:32,5:33,5:34,5:35,5:36,Event\n" +
            "$change,UTC,$wall,12. 06. 2021 5:36,,0.100,4,,10000,-1,1.7,1,0.5,-2,,1,2,3,4,5,6," +
            "BROKEN_START-$change,LIGHT_START-${change + 1000},LIGHT_END-$gapEnd,DEEP_START-$gapEnd," +
            "BROKEN_END-$gapEnd,REM_START-$rem,DEEP_END-$end,TRACKING_STOPPED_BY_USER-${end - 7},REM_END-$end\n" +
            ",".repeat(13) + "4.5,2,0\n")
        perform { prepare(Uri.fromFile(file)) }
        waitFor("2 new entries · 0 duplicates")
        assertEquals(previous, store.open().history.map { it.id }.toSet())
        perform { applyImport() }
        val trial = requireNotNull(store.session("saa-$start"))
        val next = requireNotNull(store.session("saa-$change"))
        assertEquals(change, trial.night.end)
        assertEquals(27, trial.night.sleepSec)
        assertFalse(trial.night.eligible)
        assertFalse(trial.night.overlaps(next.night))
        assertEquals(end, next.night.end)
        assertEquals(240, next.night.sleepSec)
        assertEquals(listOf(4.5, 2.0, 0.0, null, null, null), next.samples.map { it.importedNoise })
        assertEquals(9, next.events.size)
        assertEquals(listOf(StageInterval(ImportedStage.DEEP, gapEnd, rem), StageInterval(ImportedStage.REM, rem, end)),
            next.events.importedStages())
        assertNull(SensorTimeline(next).activityAt(gapEnd - 1))
        perform { prepare(Uri.fromFile(file)) }
        waitFor("0 new entries · 2 duplicates")
        ui.onNodeWithText("Import").assertIsNotEnabled()
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(trial, store.session(trial.night.id))
        assertEquals(next, store.session(next.night.id))
        perform { report(next.night.id) }
        waitFor("Imported stages")
        ui.onNodeWithContentDescription("Deep: 2 min, REM: 2 min").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Light ·", substring = true).assertDoesNotExist()
        ui.onNodeWithText("These estimates come from Sleep as Android.", substring = true).assertExists()
        ui.onNodeWithText("Edit timeline").assertDoesNotExist()
    }

    @Test fun reviewAndReportExplainTheSourceAdjustmentBeforeAndAfterImport() {
        val at = morning - HOUR
        val id = "saa-$at"
        val csv = File(folder, "sleep-export.csv")
        csv.writeText("Id,Tz,From,To,Hours,LenAdjust,Comment\n$at,UTC,,$morning,1.000,-12,Private fixture")
        perform { prepare(Uri.fromFile(csv)) }
        waitFor("Review import")
        ui.onNodeWithText("Sleep time excludes settling, pauses and awake time in 1 entry " +
            "based on the Sleep as Android adjustment.").assertExists()
        assertNull(store.session(id))
        perform { applyImport() }
        val saved = requireNotNull(store.session(id))
        assertEquals(48 * 60, saved.night.sleepSec)
        assertEquals(60 * 60, saved.night.totalSec)
        perform { report(id) }
        waitFor("Time deducted from sleep")
        ui.onNodeWithText("12 min").assertExists()
        ui.onNodeWithText("Original LenAdjust value").assertDoesNotExist()
    }

    @Test fun zippedHistoryUsesTheRepeatedHourAndPreservesSharedStageBoundariesOnAndroid() {
        val at = Instant.parse("2022-11-06T06:30:00Z").toEpochMilli()
        val id = "saa-$at"
        val middle = at + 30 * MINUTE
        val end = at + HOUR
        val file = File(folder, "sleep-export.zip")
        val header = "Id,Tz,From,To,Sched,Hours,Rating,Comment,Framerate,Snore,Noise,Cycles,DeepSleep,LenAdjust,Geo"
        val rows = "$header,01:30,02:00,Event,Event\n" +
            ",America/New_York,06. 11. 2022 01:30,06. 11. 2022 02:30,,1,4.25,HR-$at-125,0,-1,-1,1,0.5,-3,,3,2," +
            "DEEP_START-$at,HR-$at-63,LIGHT_START-$middle,DEEP_END-$middle,SPO2:$middle:98,LIGHT_END-$end\n" +
            ",".repeat(13) + "9.5,8.5\n"
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("export/sleep-export.csv"))
            zip.write(rows.toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("alarms.xml"))
            zip.write("ignored".toByteArray())
        }
        perform { prepare(Uri.fromFile(file)) }
        waitFor("Review import")
        ui.onNodeWithText("Sleep as Android ZIP · history only").assertExists()
        ui.onNodeWithText("Restore settings").assertDoesNotExist()
        ui.onNodeWithText("Replace alarm schedule").assertDoesNotExist()
        assertNull(store.session(id))
        perform { applyImport() }
        val saved = requireNotNull(store.session(id))
        assertEquals(at, saved.night.start)
        assertEquals(end, saved.night.end)
        assertEquals(3420, saved.night.sleepSec)
        assertEquals(63, saved.night.avgBpm)
        assertEquals(98, saved.night.avgOxygen)
        assertEquals(listOf(9.5, 8.5), saved.samples.map { it.importedNoise })
        assertEquals(listOf(3.0, 2.0), saved.samples.map { it.importedMotion })
        assertEquals(listOf(StageInterval(ImportedStage.DEEP, at, middle), StageInterval(ImportedStage.LIGHT, middle, end)),
            saved.events.importedStages())
        assertEquals("HR-$at-125", saved.night.note)
        assertEquals(6, saved.events.size)
        assertTrue(clock.book.alarms.isEmpty())
        assertEquals(previous + id, store.state.value.history.map { it.id }.toSet())
        perform { prepare(Uri.fromFile(file)) }
        waitFor("Review import")
        ui.onNodeWithText("0 new entries · 1 duplicate").assertExists()
        ui.onNodeWithText("Import").assertIsNotEnabled()
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(saved, store.session(id))
        perform { report(id) }
        waitFor("Imported stages")
        ui.onNodeWithContentDescription("Deep: 30 min, Light: 30 min").performScrollTo().assertIsDisplayed()
        tap("Imported motion")
        waitFor("3.0")
        ui.onNodeWithContentDescription("Imported motion: 2.0 to 3.0")
            .performScrollTo().performTouchInput { click(Offset(width * 0.75f, height * 0.5f)) }
        waitFor("2.0")
        ui.activityRule.scenario.recreate()
        waitFor("2.0")
        ui.onNodeWithText("Imported motion").assertIsSelected()
        assertEquals(saved, store.session(id))
    }
}
