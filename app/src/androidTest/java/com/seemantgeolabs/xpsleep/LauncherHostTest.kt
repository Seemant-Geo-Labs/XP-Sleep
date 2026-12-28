package com.seemantgeolabs.xpsleep

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.platform.*
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Repeat on an Android 16 emulator with both widgets and the Quick Settings tile installed. */
@RunWith(AndroidJUnit4::class)
class LauncherHostTest : TrackingFixture() {
    private val tile get() = ComponentName(context, SleepTile::class.java).flattenToShortString()
    private val widgets get() = AppWidgetManager.getInstance(context)
    private val providers = listOf(SleepWidget::class.java, BedtimeWidget::class.java)
    private fun hosted() = providers.map { widgets.getAppWidgetIds(ComponentName(context, it)).toSet() }

    @Test fun refreshingWidgetsAndCancelingLauncherRequestsPreserveTheSetOfWidgets() {
        val initial = hosted()
        for (type in providers) {
            val component = ComponentName(context, type)
            context.sendBroadcast(Intent(HomeWidget.REFRESH).setComponent(component))
            val ids = widgets.getAppWidgetIds(component)
            context.sendBroadcast(Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setComponent(component)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids))
        }
        clock.setBedtime(store.configure { it.copy(privacyScreen = true) })
        assertEquals("Open Sleep", widgetLabel())
        if (initial.all { it.isNotEmpty() }) {
            ui.onNodeWithContentDescription("Settings").performClick()
            tap("Home and mornings")
            for (label in listOf("Add alarms and tracking", "Add bedtime and timers")) {
                tap(label)
                try {
                    ui.waitUntil(8000) {
                        val root = instrument.uiAutomation.rootInActiveWindow
                        root != null && root.packageName != context.packageName &&
                            root.findAccessibilityNodeInfosByText("Add").isNotEmpty()
                    }
                } finally { shell("input keyevent KEYCODE_BACK") }
                waitFor("Home screen widgets")
            }
        }
        assertEquals(initial, hosted())
        assertNull(store.checkpoint())
        assertTrue(clock.book.alarms.isEmpty())
    }

    @Test fun quickSettingsShowsTheSelectedModeAndRespectsPrivacy() {
        val timer = store.configure { it.copy(timerOnly = true) }
        assertEquals(TrackingShortcut.TIMER, trackingShortcut(store.open(), TrackingService.live.value))
        val tiles = shell("settings get secure sysui_qs_tiles")
        if (Build.VERSION.SDK_INT >= 33 && "custom($tile)" in tiles) {
            ui.onNodeWithContentDescription("Settings").performClick()
            tap("Home and mornings")
            tap("Add Quick Settings tile")
            waitFor("XP-Sleep is already in Quick Settings.")
            try {
                showTile()
                awaitTile("Start sleep timer")
                clock.setBedtime(store.configure { timer.copy(privacyScreen = true) })
                awaitTile("Open Sleep")
                shell("cmd statusbar click-tile $tile")
                waitFor("Start sleep timer")
            } finally { shell("cmd statusbar collapse") }
        }
        assertEquals(tiles, shell("settings get secure sysui_qs_tiles"))
        assertNull(TrackingService.live.value.running)
        assertNull(store.checkpoint())
    }

    private fun systemShows(text: String): Boolean {
        val root = instrument.uiAutomation.rootInActiveWindow ?: return false
        return root.packageName == "com.android.systemui" && root.findAccessibilityNodeInfosByText(text).isNotEmpty()
    }

    private fun showTile() {
        // On a fresh boot expand-settings can stop at the four notification shortcuts.
        shell("cmd statusbar expand-notifications")
        ui.waitUntil("Notification shade is open", 8000) { systemShows("Internet") || systemShows("Bluetooth") }
        instrument.uiAutomation.waitForIdle(500, 5000)
        val display = context.resources.displayMetrics
        val middle = display.widthPixels / 2
        val bottom = display.heightPixels * 4 / 5
        shell("input swipe $middle 10 $middle $bottom 400")
        ui.waitUntil("Quick Settings is expanded", 8000) { systemShows("Airplane mode") || systemShows("XP-Sleep") }
        val y = display.heightPixels * 2 / 5
        val right = display.widthPixels * 9 / 10
        val left = display.widthPixels / 10
        repeat(4) {
            instrument.uiAutomation.waitForIdle(500, 5000)
            if (systemShows("XP-Sleep")) return
            shell("input swipe $right $y $left $y 350")
        }
        ui.waitUntil("XP-Sleep tile is visible", 5000) { systemShows("XP-Sleep") }
    }

    private fun awaitTile(label: String) {
        ui.waitUntil("Quick Settings shows $label", 10_000) {
            shell("dumpsys activity service com.android.systemui/.SystemUIService QSTileHost")
                .lineSequence().any { context.packageName in it && "secondaryLabel=$label," in it }
        }
    }
}
