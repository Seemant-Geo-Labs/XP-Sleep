package com.seemantgeolabs.xpsleep

import android.os.Looper
import android.view.ViewGroup
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ComposeView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seemantgeolabs.xpsleep.tracking.Live
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import kotlinx.coroutines.flow.onEach
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/** Service emissions must reach the same UI thread in Compose tests as on a phone. */
@RunWith(AndroidJUnit4::class)
class ServiceUpdatesTest : TrackingFixture() {
    @Test fun aWorkerPublishingAnUpdatedSessionCannotRunTheUiCollectorInline() {
        val collectors = CopyOnWriteArrayList<Thread>()
        val frames = CopyOnWriteArrayList<Int>()
        ui.runOnIdle {
            val observer = ComposeView(ui.activity)
            observer.setContent {
                val updates = remember { TrackingService.live.onEach { collectors.add(Thread.currentThread()) } }
                val value = updates.collectAsStateWithLifecycle(Live()).value
                val revision = value.running?.pauseRevision
                SideEffect { if (revision != null) frames.add(revision) }
            }
            ui.activity.addContentView(observer, ViewGroup.LayoutParams(1, 1))
        }
        ui.waitUntil(5000) { collectors.isNotEmpty() }
        TrackingService.start(context)
        waitFor("Pause")
        ui.waitUntil(5000) { 0 in frames }
        repeat(4) { step ->
            TrackingService.command(context, TrackingService.PAUSE)
            ui.waitUntil(5000) { step + 1 in frames }
            waitFor(if (step % 2 == 0) "Resume" else "Pause")
        }
        assertEquals((0..4).toList(), frames.distinct())
        assertTrue("UI collectors ran on ${collectors.map { it.name }.distinct()}",
            collectors.all { it == Looper.getMainLooper().thread })
    }
}
