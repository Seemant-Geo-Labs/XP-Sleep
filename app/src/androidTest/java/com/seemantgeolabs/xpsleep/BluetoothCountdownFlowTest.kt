package com.seemantgeolabs.xpsleep

import android.bluetooth.BluetoothManager
import android.os.Build
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.sensors.canConnect
import com.seemantgeolabs.xpsleep.sensors.sensorAccess
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Toggle the emulator's adapter only when Android grants access and the radio starts on. */
@RunWith(AndroidJUnit4::class)
class BluetoothCountdownFlowTest : TrackingFixture() {
    private fun setRadio(enabled: Boolean, settings: Preferences) {
        val command = if (enabled) "enable" else "disable"
        val target = if (enabled) "STATE_ON" else "STATE_OFF"
        shell("cmd bluetooth_manager $command")
        shell("cmd bluetooth_manager wait-for-state:$target")
        ui.waitUntil(15_000) { context.sensorAccess(settings).bluetooth == enabled }
    }

    @Test fun disablingBluetoothWhileReviewingANapShowsTheFixedTimeAndReenablingKeepsTheArmedDeadline() {
        val choice = NapSettings(duration = 20, waitForRest = true, smartMin = 10)
        val settings = store.configure { it.copy(motion = false, bleAddress = "11:22:33:44:55:66", napDefaults = choice) }
        val allowed = context.canConnect()
        val radioOn = allowed && context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
        assertEquals(radioOn, context.sensorAccess(settings).bluetooth)
        tap("Take a nap")
        waitFor("Wait for rest")
        val hint = ui.onAllNodesWithText("Without sensor access", substring = true)
        val pulse = ui.onAllNodesWithText("With pulse alone, XP-Sleep may count time awake as rest.")
        hint.assertCountEquals(if (radioOn) 0 else 1)
        pulse.assertCountEquals(if (radioOn) 1 else 0)
        val toggle = radioOn && Build.HARDWARE == "ranchu" && Build.VERSION.SDK_INT >= 36
        var armed: Due? = null
        try {
            if (toggle) {
                setRadio(false, settings)
                ui.waitUntil(10_000) { hint.fetchSemanticsNodes().size == 1 }
                pulse.assertCountEquals(0)
            }
            assertNull(clock.book.armed)
            assertNull(store.open().active)
            if (allowed) {
                ui.onNodeWithText("Start nap").performClick()
                waitFor("Pause")
                val run = requireNotNull(store.checkpoint()).run
                val smart = radioOn && !toggle
                assertEquals(smart, run.powerNap)
                assertEquals(!smart, run.fixedWithoutSensor)
                armed = requireNotNull(clock.book.armed)
                assertEquals(if (smart) 10 else 0, armed.alarm.smartMin)
                assertEquals(run.start + (if (smart) 45 else 20) * MINUTE, armed.at)
            }
        } finally {
            if (toggle) setRadio(true, settings)
        }
        assertEquals(armed, clock.book.armed)
        assertEquals(settings, store.open().prefs)
    }
}
