package com.seemantgeolabs.xpsleep

import android.Manifest
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.sensors.granted
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlarmScanFlowTest : TrackingFixture() {
    private val scanFirst = "Scan your code or tag first."

    private fun select(name: String) {
        ui.onNode(hasText(name) and isSelectable()).performScrollTo().performClick()
        ui.onNode(hasText(name) and isSelectable()).assertIsSelected()
    }

    private fun cameraPrompt(barcode: Boolean) {
        if (context.granted(Manifest.permission.CAMERA)) {
            waitFor(if (barcode) "Fit the entire barcode in the camera view." else "Center the QR code in the camera view.")
        } else waitFor("Allow camera")
    }

    @Test fun unsavedCodesCannotStartATestOrArmAnAlarmAndChangingToMathReleasesTheScanner() {
        val permitted = context.granted(Manifest.permission.CAMERA)
        shortcut("add_alarm")
        waitFor("Dismissal task")
        tap("Dismissal task")
        select("Barcode")
        cameraPrompt(true)
        ui.onNodeWithText("Choose an EAN", substring = true).assertExists()
        ui.onNodeWithText("Save alarm").performClick()
        waitFor(scanFirst)
        assertTrue(clock.book.alarms.isEmpty())
        assertTrue(clock.book.ringing.isEmpty())
        ui.activityRule.scenario.recreate()
        waitFor(scanFirst)
        cameraPrompt(true)
        select("QR code")
        cameraPrompt(false)
        tap("Test these settings")
        waitFor(scanFirst)
        assertTrue(clock.book.ringing.isEmpty())
        select("NFC tag")
        waitFor("Hold your phone against the NFC tag. Some phones require unlocking first.")
        select("Math")
        ui.onNodeWithText("Allow camera").assertDoesNotExist()
        ui.onNodeWithText("Hold your phone", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Save alarm").performClick()
        ui.waitUntil(5000) { clock.book.planned != null }
        val saved = clock.book.alarms.single()
        assertEquals(Challenge.MATH, saved.challenge)
        assertEquals("", saved.token)
        assertEquals(permitted, context.granted(Manifest.permission.CAMERA))
    }

    @Test fun aSavedBarcodeSurvivesRotationAndAnUnconfirmedRescanLeavesTheOriginalAlone() {
        val token = requireNotNull(ScanCode.tag("CODE_128:Lake".toByteArray()))
        val prior = store.open().prefs.alarmDefaults.copy(challenge = Challenge.BARCODE, token = token)
        store.configure { it.copy(alarmDefaults = prior) }
        ui.onNodeWithText("Alarms").performClick()
        ui.onNodeWithContentDescription("Alarm defaults").performClick()
        waitFor("Dismissal task")
        tap("Dismissal task")
        waitFor("Saved · Barcode")
        ui.activityRule.scenario.recreate()
        waitFor("Saved · Barcode")
        tap("Saved · Barcode")
        cameraPrompt(true)
        ui.onNodeWithText("Save defaults").performClick()
        waitFor(scanFirst)
        back()
        waitFor("Add alarm")
        assertEquals(prior, store.open().prefs.alarmDefaults)
        assertTrue(clock.book.alarms.isEmpty())
        ui.onNodeWithText("Add alarm").performClick()
        tap("Dismissal task")
        waitFor("Saved · Barcode")
        select("QR code")
        cameraPrompt(false)
        ui.onNodeWithText("Saved · QR code").assertDoesNotExist()
        back()
        assertEquals(prior, store.open().prefs.alarmDefaults)
    }
}
