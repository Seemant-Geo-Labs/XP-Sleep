package com.seemantgeolabs.xpsleep

import android.os.Build
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Use an emulator above the system low-battery threshold. Restore the battery service on every exit. */
@RunWith(AndroidJUnit4::class)
class ReserveCountdownFlowTest : TrackingFixture() {
    @Test fun aNewNapStartsAtTheFixedDurationAndKeepsItWhenTheBatteryRecovers() {
        require(Build.HARDWARE == "ranchu" && "Updates stopped" !in shell("dumpsys battery"))
        val choice = NapSettings(20, waitForRest = true, smartMin = 10)
        val selected = store.configure { it.copy(batteryReserve = 30, napDefaults = choice) }
        tap("Take a nap")
        waitFor("Wait for rest")
        val hint = ui.onAllNodesWithText("Without sensor access", substring = true)
        assertTrue(hint.fetchSemanticsNodes().isEmpty())
        try {
            shell("dumpsys battery unplug")
            shell("dumpsys battery set level 30")
            ui.waitUntil(10_000) { hint.fetchSemanticsNodes().size == 1 }
            hint.onFirst().assertTextContains("Battery reserve is on.", substring = true)
            shell("dumpsys battery set level 31")
            ui.waitUntil(10_000) { hint.fetchSemanticsNodes().isEmpty() }
            shell("dumpsys battery set level 29")
            ui.waitUntil(10_000) { hint.fetchSemanticsNodes().size == 1 }
            ui.onNodeWithText("Start nap").performClick()
            waitFor("Pause")
            val before = requireNotNull(store.checkpoint()).run
            assertTrue(before.savingPower && before.fixedWithoutSensor)
            assertFalse(before.powerNap)
            val due = requireNotNull(clock.book.armed)
            assertEquals(0, due.alarm.smartMin)
            assertEquals(before.start + 20 * MINUTE, due.at)
            assertEquals(before.napAlarmId, due.alarm.id)
            shell("dumpsys battery set level 35")
            ui.waitUntil(10_000) { TrackingService.live.value.signals.movement != null }
            val resumed = requireNotNull(store.checkpoint()).run
            assertFalse(resumed.savingPower || resumed.powerNap)
            assertTrue(resumed.fixedWithoutSensor)
            assertEquals(due, clock.book.armed)
            assertEquals(selected, store.open().prefs)
        } finally {
            shell("dumpsys battery reset")
            assertFalse("Updates stopped" in shell("dumpsys battery"))
        }
    }
}
