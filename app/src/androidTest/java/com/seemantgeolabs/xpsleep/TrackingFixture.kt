package com.seemantgeolabs.xpsleep

import android.Manifest
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.core.Preferences
import com.seemantgeolabs.xpsleep.core.WindDown
import com.seemantgeolabs.xpsleep.data.SleepStore
import com.seemantgeolabs.xpsleep.platform.SleepWidget
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Rule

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

    protected fun shell(command: String): String {
        val output = instrument.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().use { it.readText() }
    }

    protected fun setVolume(stream: Int, level: Int) {
        val audio = context.getSystemService(AudioManager::class.java)
        val options = "volume --stream $stream --set $level"
        for (cmd in listOf("cmd audio set-volume $stream $level", "cmd media_session $options", "media $options")) {
            shell(cmd)
            if (audio.getStreamVolume(stream) == level) return
        }
        error("Android refused to set test stream $stream to volume $level.")
    }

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
