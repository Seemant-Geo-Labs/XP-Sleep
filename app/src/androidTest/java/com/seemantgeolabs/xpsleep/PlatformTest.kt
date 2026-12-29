package com.seemantgeolabs.xpsleep

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ShortcutManager
import android.net.Uri
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.audio.SoundClassifier
import com.seemantgeolabs.xpsleep.audio.SoundWindow
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.SleepStore
import com.seemantgeolabs.xpsleep.platform.*
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.PI
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class PlatformTest {
    private val instrument get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrument.targetContext

    @Test fun filesAreLocalAndOnlySuccessfulOpenableDocumentsAreAccepted() {
        val load = OpenLocalDocument()
        val save = SaveLocalDocument("application/zip")
        val input = load.createIntent(context, arrayOf("audio/*"))
        val output = save.createIntent(context, "test.zip")
        for (intent in listOf(input, output)) {
            assertTrue(intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false))
            assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
        }
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, input.action)
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, output.action)
        assertEquals("application/zip", output.type)
        assertEquals("test.zip", output.getStringExtra(Intent.EXTRA_TITLE))
        val content = Uri.parse("content://com.android.externalstorage.documents/document/example")
        val result = Intent().setData(content)
        assertEquals(content, load.parseResult(Activity.RESULT_OK, result))
        assertEquals(content, save.parseResult(Activity.RESULT_OK, result))
        assertNull(load.parseResult(Activity.RESULT_CANCELED, result))
        assertNull(save.parseResult(Activity.RESULT_OK, null))
        for (uri in listOf("file:///test", "content:///test", "https://example.org", "content:")) {
            assertNull(load.parseResult(Activity.RESULT_OK, Intent().setData(Uri.parse(uri))))
        }
    }

    @Test fun widgetRendersOnlyAlarmAndCurrentTrackingState() {
        val clock = AlarmClock.get(context)
        val store = SleepStore.get(context)
        val prefs = store.open().prefs
        require(clock.book.alarms.isEmpty() && store.open().active == null)
        val provider = ComponentName(context, SleepWidget::class.java)
        assertTrue(AppWidgetManager.getInstance(context).installedProviders.any { it.provider == provider })
        val alias = context.packageManager.getActivityInfo(ComponentName(context, SleepWidget.START_ALIAS), 0)
        assertFalse(alias.exported)
        val alarm = Alarm(days = 127, title = "Sensitive label", minute = 420)
        val run = Running(now(), prefs)
        try {
            assertEquals("Set alarm" to "Start sleep tracking", labels())
            clock.setBedtime(prefs.copy(use24h = true, privacyScreen = false))
            clock.schedule(alarm)
            assertTrue(labels().first.endsWith("07:00"))
            assertFalse(labels().first.contains(alarm.title))
            clock.setBedtime(prefs.copy(privacyScreen = true))
            assertEquals("XP-Sleep" to "Open Sleep", labels())
            store.begin(run)
            assertEquals("XP-Sleep" to "Open Sleep", labels())
            clock.setBedtime(prefs)
            assertEquals("Review session", labels().second)
        } finally {
            if (store.state.value.active?.id == run.id) store.end(run.id, null)
            clock.remove(alarm.id)
            clock.setBedtime(prefs)
            HomeWidget.refresh(context)
        }
    }

    private fun labels(): Pair<String, String> {
        var text = "" to ""
        instrument.runOnMainSync {
            val view = SleepWidget.views(context).apply(context, FrameLayout(context))
            text = view.findViewById<TextView>(R.id.widget_when).text.toString() to
                view.findViewById<TextView>(R.id.widget_tracking).text.toString()
        }
        return text
    }

    @Test fun shortcutsOnlyRequestPages() {
        val items = context.getSystemService(ShortcutManager::class.java).manifestShortcuts
        assertEquals(setOf("add_alarm", "nap", "wind_down", "journal"), items.map { it.id }.toSet())
        val pages = items.map { shortcut ->
            val intent = requireNotNull(shortcut.intent)
            assertEquals(MainActivity::class.java.name, intent.component?.className)
            intent.getStringExtra("page")
        }
        assertEquals(setOf("add_alarm", "nap", "sounds", "journal"), pages.toSet())
        assertNull(TrackingService.live.value.running)
    }

    @Test fun soundEventsRetainPcmOnlyWithSeparateRecordingConsent() {
        val audio = ShortArray(16_000 * 8) { (sin(it * PI * 2 * 460 / 16_000) * 14_000).toInt().toShort() }
        for (record in listOf(false, true)) {
            val detections = mutableListOf<Pair<Event, ShortArray?>>()
            val levels = mutableListOf<Int>()
            SoundWindow({ SoundClassifier(context) }, record, { event, pcm -> detections += event to pcm },
                { value, _, status ->
                    assertEquals("Listening", status)
                    levels += requireNotNull(value)
                }).use { it.feed(audio) }
            assertTrue(levels.isNotEmpty())
            assertTrue(levels.all { it in -12..-9 })
            assertTrue(detections.isNotEmpty())
            assertTrue(detections.all { it.first.clip == null })
            if (record) {
                val pcm = requireNotNull(detections.first().second)
                assertTrue(pcm.size in 64_001..96_000)
                assertArrayEquals(audio.copyOf(pcm.size), pcm)
            } else assertTrue(detections.all { it.second == null })
        }
    }

    @Test fun emptyOrDisabledMicrophoneWindowsNeverClaimMeasuredSnoring() {
        val off = SoundSettings(levels = SoundCategory.entries.associateWith { Sensitivity.OFF }, clipDb = -10)
        val events = mutableListOf<Event>()
        val levels = mutableListOf<Int>()
        val messages = mutableListOf<String>()
        SoundWindow({ SoundClassifier(context) }, true, { event, clip -> events += event; assertNull(clip) },
            { level, snoring, status ->
                level?.let(levels::add)
                assertNull(snoring)
                messages += status
            }, off).use {
            it.feed(ShortArray(4 * SoundClassifier.SIZE))
            assertTrue(levels.isEmpty())
            assertTrue(events.isEmpty())
            assertTrue(messages.single().contains("No microphone signal"))
            val signal = ShortArray(7 * SoundClassifier.SIZE) { i -> (sin(i * PI / 12) * 8_000).toInt().toShort() }
            it.feed(signal)
            assertEquals(7, levels.size)
            assertEquals(List(7) { "Listening" }, messages.drop(1))
        }
        assertEquals(EventType.NOISE, events.single().type)
    }
}
