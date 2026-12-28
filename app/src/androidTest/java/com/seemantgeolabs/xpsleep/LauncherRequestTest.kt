package com.seemantgeolabs.xpsleep

import android.app.StatusBarManager
import android.content.ContextWrapper
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.seemantgeolabs.xpsleep.platform.*
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LauncherRequestTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val tileHelp = "Open Quick Settings and use Edit to add XP-Sleep."

    private fun unavailable(denied: Boolean) = object : ContextWrapper(context) {
        override fun getSystemService(name: String): Nothing? {
            if (denied) throw SecurityException("System service unavailable")
            return null
        }
    }

    @Test fun aMissingOrRestrictedLauncherGivesManualInstructionsOncePerAction() {
        val widgetHelp = "Touch and hold the home screen, choose Widgets and find XP-Sleep."
        for (denied in listOf(false, true)) {
            val messages = mutableListOf<String>()
            val device = unavailable(denied)
            device.pinWidget(SleepWidget::class.java) { messages += it }
            device.pinWidget(BedtimeWidget::class.java) { messages += it }
            assertEquals(listOf(widgetHelp, widgetHelp), messages)
            if (Build.VERSION.SDK_INT >= 33) {
                device.addSleepTile { messages += it }
                assertEquals(listOf(widgetHelp, widgetHelp, tileHelp), messages)
            }
        }
    }

    @Test fun quickSettingsDistinguishesTheUsersDecisionFromASystemFailure() {
        if (Build.VERSION.SDK_INT < 33) return
        assertEquals("Added XP-Sleep to Quick Settings.",
            tileRequestMessage(StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED))
        assertEquals("XP-Sleep is already in Quick Settings.",
            tileRequestMessage(StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED))
        assertEquals("Quick Settings stayed the same.",
            tileRequestMessage(StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED))
        assertEquals(tileHelp, tileRequestMessage(StatusBarManager.TILE_ADD_REQUEST_ERROR_APP_NOT_IN_FOREGROUND))
        assertEquals(tileHelp, tileRequestMessage(-1))
    }
}
