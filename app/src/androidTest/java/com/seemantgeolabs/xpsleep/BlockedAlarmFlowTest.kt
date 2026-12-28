package com.seemantgeolabs.xpsleep

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.core.Alarm
import com.seemantgeolabs.xpsleep.core.Tone
import com.seemantgeolabs.xpsleep.platform.BLOCKED_ID
import com.seemantgeolabs.xpsleep.platform.RING_ID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BlockedAlarmFlowTest : TrackingFixture() {
    @Test fun tappingTheBlockedNotificationRestoresPlaybackAndTheSameDismissalControls() {
        clock.test(Alarm(tone = Tone.SILENT))
        waitFor("Test alarm")
        val ring = clock.book.ringing.single()
        assertEquals(ring, AlarmService.active.value)
        assertTrue(context.stopService(Intent(context, AlarmService::class.java)))
        ui.waitUntil(10_000) { AlarmService.active.value == null }
        runBlocking { context.awaitRemoval(RING_ID) }
        clock.playbackBlocked(ring, ring.occurrence)
        val notice = runBlocking { context.awaitNotice(BLOCKED_ID) }
        ui.runOnUiThread { notice.contentIntent.send() }
        ui.waitUntil(10_000) { AlarmService.active.value == ring }
        runBlocking { context.awaitRemoval(BLOCKED_ID) }
        assertEquals(ring, clock.book.ringing.single())
        waitFor("Dismiss alarm")
        tap("Dismiss alarm")
        waitFor("Start sleep tracking")
        assertTrue(clock.book.ringing.isEmpty())
        assertNull(AlarmService.active.value)
    }
}
