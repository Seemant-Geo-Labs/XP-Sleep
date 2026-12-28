package com.seemantgeolabs.xpsleep

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresApi
import androidx.compose.ui.test.*
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.writePdf
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDate
import java.time.ZoneId

// JUnit inspects every method signature. Keep Android 15's text type out of the test class.
@RequiresApi(35)
private fun pageText(page: PdfRenderer.Page): String = buildString {
    for (section in page.textContents) {
        if (isNotEmpty()) append(' ')
        append(section.text)
    }
}

@RunWith(AndroidJUnit4::class)
class DiaryFlowTest : TrackingFixture() {
    private val date = LocalDate.of(2026, 9, 30)
    private val end = date.at(455, ZoneId.of("UTC"))
    private val night = Night(end - 11 * HOUR, end, zone = "UTC", id = "privateRecord", source = Source.TRACKED,
        sleepSec = 10 * 3600, unknownSec = 40, rating = 4.5, note = "privateNote", dream = "privateDream",
        tags = listOf("privateTag"), avgBpm = 61, avgBreaths = 13, avgRmssd = 52, avgOxygen = 97, snoreSec = 0)

    private fun read(diary: SleepDiary): String {
        val file = File.createTempFile("diary", ".pdf", context.cacheDir)
        try {
            file.outputStream().use { diary.writePdf(it) }
            assertTrue(file.length() > 1000)
            val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            return PdfRenderer(fd).use { renderer ->
                assertEquals(diary.pages.size, renderer.pageCount)
                (0 until renderer.pageCount).joinToString("\n") { index ->
                    renderer.openPage(index).use { page ->
                        assertEquals(595, page.width)
                        assertEquals(842, page.height)
                        if (Build.VERSION.SDK_INT >= 35) pageText(page) else ""
                    }
                }
            }
        } finally { file.delete() }
    }

    @Test fun multiPagePdfKeepsExcludedAndPrivateDetailsOutAndHonorsConsent() {
        val readings = listOf(
            night, night.copy(id = newId(), start = night.start - DAY, end = end - DAY, source = Source.SLEEP_AS_ANDROID),
            Night(end - 2 * DAY - HOUR, end - 2 * DAY, zone = "UTC", nap = true),
            Night(end - 3 * DAY - HOUR, end - 3 * DAY, zone = "UTC", source = Source.TIMER),
            Night(end - 4 * DAY - HOUR, end - 4 * DAY, zone = "UTC"),
            Night(end - 5 * DAY - HOUR, end - 5 * DAY, zone = "UTC", avgBpm = 213, excluded = true),
            Night(end - 6 * DAY - HOUR, end - 6 * DAY, zone = "UTC"),
            Night(end - 6 * DAY - 2 * HOUR, end - 6 * DAY, zone = "UTC"),
        )
        val data = Trends(readings, 480, 30, date)
        val simple = read(data.diary())
        val full = read(data.diary(true, true))
        if (Build.VERSION.SDK_INT < 35) return
        val shared = listOf("Tracked", "Timer", "Manual", "Imported", "Naps only", "overlapping", "10h 00m")
        for (pdf in listOf(simple, full)) {
            assertFalse(pdf.contains("private"))
            assertFalse(pdf.contains("213 bpm"))
            for (label in shared) assertTrue("$label missing: $pdf", pdf.contains(label))
        }
        for (term in listOf("Rating 4.5/5", "Pulse 61 bpm", "Oxygen 97%", "HRV 52 ms", "Breaths 13/min", "snoring 0 s")) {
            assertFalse(simple.contains(term))
            assertTrue("$term missing: $full", full.contains(term))
        }
    }

    @Test fun outputFailureIsReportedAndANewExportCanStillSucceed() {
        val diary = Trends(listOf(night), 480, 1, date).diary()
        val failed = object : OutputStream() {
            override fun write(value: Int) = throw IOException("No space available")
        }
        assertThrows(IOException::class.java) { diary.writePdf(failed) }
        read(diary)
    }

    @Test fun optionalDataIsOffByDefaultAndCancelingResetsConsent() {
        val at = LocalDate.now().minusDays(43).at(15)
        store.save(Session(night.copy(start = at, end = at + 11 * HOUR, zone = ZoneId.systemDefault().id)))
        ui.onNodeWithText("Trends").performClick()
        tap("90 days")
        ui.onNodeWithContentDescription("Filter trends by tag").performClick()
        ui.onNodeWithText("Find a tag").performTextInput("privateTag")
        ui.onNode(hasText("privateTag") and hasClickAction() and !hasSetTextAction()).performClick()
        tap("Export sleep diary (PDF)")
        ui.onNodeWithText("Only matching sleep days", substring = true).assertExists()
        val sensors = ui.onNodeWithText("Include readings")
        val ratings = ui.onNodeWithText("Include morning ratings")
        sensors.assertIsOff()
        ratings.assertIsOff()
        tap("Include readings")
        ui.activityRule.scenario.recreate()
        waitFor("Save PDF")
        sensors.assertIsOn()
        ratings.assertIsOff()
        tap("Include morning ratings")
        ratings.assertIsOn()
        ui.onNodeWithText("Cancel").performClick()
        tap("Export sleep diary (PDF)")
        sensors.assertIsOff()
        ratings.assertIsOff()
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(previous + night.id, store.state.value.history.map { it.id }.toSet())
    }

    @Test fun cancelingTheAndroidFilePickerDiscardsThePreparedDiaryAndItsConsent() {
        val at = LocalDate.now().minusDays(45).at(37)
        store.save(Session(night.copy(start = at, end = at + 11 * HOUR, zone = ZoneId.systemDefault().id)))
        ui.onNodeWithText("Trends").performClick()
        tap("90 days")
        val vm = ui.runOnIdle { ViewModelProvider(ui.activity)[SleepModel::class.java] }
        val request = IntentFilter(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            addDataType("application/pdf")
        }
        val monitor = instrument.addMonitor(request, Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true)
        try {
            for ((index, choice) in listOf("Include readings", "Include morning ratings", null).withIndex()) {
                tap("Export sleep diary (PDF)")
                ui.onNodeWithText("Include readings").assertIsOff()
                ui.onNodeWithText("Include morning ratings").assertIsOff()
                if (choice != null) tap(choice)
                ui.onNodeWithText("Save PDF").performClick()
                ui.waitUntil(8000) { monitor.hits == index + 1 && vm.pendingDiary == null }
                ui.onNodeWithText("Save PDF").assertDoesNotExist()
                assertNull(vm.operation)
            }
        } finally { instrument.removeMonitor(monitor) }
        assertEquals(previous + night.id, store.open().history.map { it.id }.toSet())
    }
}
