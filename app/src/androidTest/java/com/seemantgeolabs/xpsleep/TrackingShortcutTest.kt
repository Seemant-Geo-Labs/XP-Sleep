package com.seemantgeolabs.xpsleep

import android.Manifest
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.service.quicksettings.TileService
import androidx.compose.ui.test.*
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.Library
import com.seemantgeolabs.xpsleep.data.SleepStore
import com.seemantgeolabs.xpsleep.platform.*
import com.seemantgeolabs.xpsleep.tracking.Live
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackingShortcutTest : TrackingFixture() {
    private val model get() = ViewModelProvider(ui.activity)[SleepModel::class.java]

    @Test fun androidCanBindOnlyThroughTheSystemTilePermission() {
        val query = Intent(TileService.ACTION_QS_TILE).setPackage(context.packageName)
        val info = context.packageManager.queryIntentServices(query, 0).single().serviceInfo
        assertEquals(ComponentName(context, SleepTile::class.java).className, info.name)
        assertEquals(Manifest.permission.BIND_QUICK_SETTINGS_TILE, info.permission)
        assertTrue(info.exported)
        assertFalse(info.directBootAware)
        ui.onNodeWithContentDescription("Settings").performClick()
        tap("Home and mornings")
        ui.onNodeWithText("Quick Settings").performScrollTo().assertIsDisplayed()
        assertNull(store.state.value.active)
    }

    @Test fun onlyExplicitIdleActionsUseThePrivateStartAlias() {
        val settings = Preferences()
        val timer = settings.copy(timerOnly = true)
        val run = Running(now(), settings, tags = listOf("Never on the tile"))
        val actions = linkedMapOf(
            Live() to TrackingShortcut.TRACK,
            Live(starting = true) to TrackingShortcut.STARTING,
            Live(waiting = BedtimeWindow(1, 5)) to TrackingShortcut.WAITING,
            Live(run) to TrackingShortcut.VIEW,
            Live(run.copy(paused = true)) to TrackingShortcut.PAUSED,
            Live(run.copy(prefs = timer)) to TrackingShortcut.VIEW_TIMER,
            Live(run.copy(prefs = timer, paused = true)) to TrackingShortcut.TIMER_PAUSED,
        )
        val hidden = Library(prefs = settings.copy(privacyScreen = true))
        for ((live, action) in actions) {
            assertEquals(action, trackingShortcut(Library(), live))
            assertEquals(TrackingShortcut.OPEN, trackingShortcut(hidden, live))
            assertEquals(live.starting || live.running != null, action.active)
        }
        assertEquals(TrackingShortcut.TIMER, trackingShortcut(Library(prefs = timer), Live()))
        assertEquals(TrackingShortcut.RECOVER, trackingShortcut(Library(active = run), Live()))
        for (action in TrackingShortcut.entries) {
            val intent = action.intent(context)
            assertFalse(context.getString(action.label).contains(run.tags.single()))
            if (action == TrackingShortcut.TRACK || action == TrackingShortcut.TIMER) {
                assertEquals(SleepWidget.START_ALIAS, intent.component?.className)
                assertEquals(setOf("timerOnly"), intent.extras?.keySet())
                assertEquals(action == TrackingShortcut.TIMER, intent.getBooleanExtra("timerOnly", false))
            } else {
                assertEquals(MainActivity::class.java.name, intent.component?.className)
                assertEquals(setOf("page"), intent.extras?.keySet())
                assertEquals("sleep", intent.getStringExtra("page"))
            }
        }
    }

    @Test fun aColdTileReadsTheCurrentModeAndRecoveryStateWithoutLoadingHistory() {
        val timer = store.configure { it.copy(timerOnly = true) }
        val active = Running(now(), timer)
        store.begin(active)
        SleepStore(context).use { cold ->
            val snapshot = cold.trackingState()
            assertFalse(snapshot.ready)
            assertFalse(cold.state.value.ready)
            assertTrue(snapshot.history.isEmpty())
            assertEquals(active, snapshot.active)
            assertEquals(timer, snapshot.prefs)
            assertEquals(TrackingShortcut.RECOVER, trackingShortcut(snapshot, Live()))
            assertEquals(TrackingShortcut.TIMER_PAUSED, trackingShortcut(snapshot, Live(active.copy(paused = true))))
        }
        assertSame(store.state.value, store.trackingState())
        store.end(active.id, null)
    }

    @Test fun invokingAnOldTimerShortcutCannotStartPhoneSensors() {
        val timer = TrackingShortcut.TIMER.intent(context)
        ui.runOnIdle { model.open(timer) }
        ui.waitForIdle()
        assertNull(store.state.value.active)
        assertNull(TrackingService.live.value.running)
        store.configure { it.copy(timerOnly = true) }
        waitFor("Start sleep timer")
        ui.runOnIdle { model.open(TrackingShortcut.TRACK.intent(context)) }
        ui.waitForIdle()
        assertNull(store.state.value.active)
        ui.runOnIdle { model.open(timer) }
        waitFor("Pause")
        val active = requireNotNull(TrackingService.live.value.running)
        assertTrue(active.prefs.timerOnly)
        ui.runOnIdle { model.open(timer) }
        ui.activityRule.scenario.recreate()
        waitFor("Pause")
        assertEquals(active.id, TrackingService.live.value.running?.id)
        assertTrue(clock.book.alarms.isEmpty())
    }

    @Test fun androidKeepsTheTimerAndSensorStartButtonsDistinct() {
        val first = TrackingShortcut.TIMER.intent(context)
        val second = TrackingShortcut.TRACK.intent(context)
        assertFalse(first.filterEquals(second))
        fun pending(action: TrackingShortcut, code: Int) =
            PendingIntent.getActivity(context, code, action.intent(context), PI_FLAGS)
        for (code in listOf(612, 613)) {
            val timer = pending(TrackingShortcut.TIMER, code)
            val sensors = pending(TrackingShortcut.TRACK, code)
            assertNotEquals(timer, sensors)
            assertEquals(timer, pending(TrackingShortcut.TIMER, code))
        }
        ui.runOnIdle {
            model.requestStart(shortcut = TrackingShortcut.OPEN)
            assertNull(model.startRequest)
            model.requestingPermissions = true
            model.requestStart(shortcut = TrackingShortcut.TRACK)
            assertNull(model.startRequest)
            model.requestingPermissions = false
        }
        assertNull(store.state.value.active)
    }

    @Test fun genericOpenAndStaleStartsRespectThePrivacySetting() {
        store.configure { it.copy(privacyScreen = true) }
        ui.runOnIdle { model.open(TrackingShortcut.TRACK.intent(context)) }
        ui.waitForIdle()
        assertNull(TrackingService.live.value.running)
        assertEquals("Open Sleep", widgetLabel())
        ui.runOnIdle { model.open(TrackingShortcut.OPEN.intent(context)) }
        ui.waitForIdle()
        assertNull(store.state.value.active)
        assertEquals(Page.SLEEP, ui.runOnIdle { model.route.page })
        val legacy = Intent().setClassName(context, SleepWidget.START_ALIAS)
        ui.runOnIdle { model.open(legacy); assertNull(model.shortcutStart) }
    }
}
