package com.seemantgeolabs.xpsleep

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.seemantgeolabs.xpsleep.audio.Downsample
import com.seemantgeolabs.xpsleep.audio.SoundClassifier
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.SleepStore
import com.seemantgeolabs.xpsleep.sensors.SensorWindow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class DeviceTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun shippedManifestHasNoInternetOrBackup() {
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        assertFalse(info.requestedPermissions.orEmpty().contains("android.permission.INTERNET"))
        assertEquals(0, context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_ALLOW_BACKUP)
    }

    @Test fun offlineModelAcceptsPcmAndRejectsSilence() {
        SoundClassifier(context).use { model ->
            assertNull(model.classify(ShortArray(SoundClassifier.SIZE)))
            assertNull(model.classify(ShortArray(SoundClassifier.SIZE)))
        }
    }

    @Test fun decimationRemovesTheProbeBeforeSoundDetection() {
        val down = Downsample()
        val speech = ShortArray(640)
        for (frequency in listOf(18_000, 19_000, 20_000)) {
            val signal = Sonar(frequency).probe()
            repeat(3) { down.apply(signal, speech) }
            assertTrue(speech.maxOf { abs(it.toInt()) } < 15)
        }
    }

    @Test fun accumulatorResetsAndKeepsMissingSamplesNull() {
        val window = SensorWindow()
        window.acceleration(0.0, 0.0, 9.8)
        window.acceleration(1.0, 0.0, 9.8)
        window.brightness(40f)
        window.pulse(HeartReading(61, listOf(1000, 980, 1000), 98))
        window.echo(Echo(12, 22, 15))
        window.noise(-60, true)
        val sample = window.sample(now(), 30)
        assertEquals(61, sample.bpm)
        assertEquals(98, sample.oxygen)
        assertEquals(20, sample.rmssd)
        assertEquals(1, sample.snoreSec)
        assertTrue(sample.movement!! > 0)
        assertEquals(setOf(SignalMetric.MOVE, SignalMetric.SONAR, SignalMetric.HEART), sample.sparse)
        assertEquals(Phase.UNKNOWN, Analysis.classify(sample, emptyList(), Preferences()).phase)
        val empty = window.sample(now(), 30)
        assertTrue(empty.sparse.isEmpty())
        assertNull(empty.bpm)
        assertNull(empty.oxygen)
        assertNull(empty.echo)
        assertNull(empty.db)
        assertFalse(empty.snoreMeasured)
        assertTrue(sample.snoreMeasured)
        window.noise(-30, null)
        window.brightness(Float.NaN)
        window.brightness(-0.1f)
        window.acceleration(Double.NaN, 0.0, 0.0)
        window.acceleration(0.0, Double.POSITIVE_INFINITY, 0.0)
        window.acceleration(0.0, 0.0, Double.NEGATIVE_INFINITY)
        val levelOnly = window.sample(now(), 30)
        assertEquals(-30, levelOnly.db)
        assertFalse(levelOnly.snoreMeasured)
        assertEquals(40, levelOnly.lux)
        assertNull(levelOnly.movement)
        window.noise(-55, false)
        assertTrue(window.sample(now(), 30).snoreMeasured)
    }

    @Test fun disconnectClearsOnlyTheAffectedLiveReadingsAndPreservesObservedIntervals() {
        for (role in BleRole.entries) {
            val window = SensorWindow()
            window.pulse(HeartReading(60, listOf(1000, 980, 1000), 97))
            window.lost(role)
            val live = window.signals()
            assertEquals(60.takeIf { role == BleRole.OXYGEN }, live.bpm)
            assertEquals(20.takeIf { role == BleRole.OXYGEN }, live.rmssd)
            assertEquals(97.takeIf { role == BleRole.PULSE }, live.oxygen)
            val recorded = window.sample(now(), 1)
            assertEquals(60, recorded.bpm)
            assertEquals(20, recorded.rmssd)
            assertEquals(97, recorded.oxygen)
            val next = window.sample(now() + 1000, 1)
            assertNull(next.bpm)
            assertNull(next.oxygen)
            assertNull(next.rmssd)
        }
    }

    @Test fun motionAndEchoUseTheirOwnCoverageBeforeClassification() {
        var elapsed = 1000L
        val window = SensorWindow { elapsed }
        val now = now()
        repeat(600) {
            window.acceleration(0.0, 0.0, 9.8)
            elapsed += 50
        }
        repeat(750) { window.echo(Echo(if (it < 599) 100 else null, 25, null)) }
        val all = Preferences(sonar = true)
        val motion = window.sample(now, 30)
        assertEquals(setOf(SignalMetric.SONAR), motion.sparse)
        assertEquals(100, motion.echo)
        assertEquals(0, motion.movement)
        assertEquals(Phase.QUIET, Analysis.classify(motion, emptyList(), all).phase)
        repeat(750) { window.echo(Echo(if (it < 600) 100 else null, 25, null)) }
        val echo = window.sample(now + 30_000, 30)
        assertTrue(echo.sparse.isEmpty())
        assertEquals(Phase.AWAKE, Analysis.classify(echo, emptyList(), all).phase)
    }

    @Test fun shortSensorChecksAggregateBeatIntervalsWithoutRepeatingOlderReadings() {
        val counter = EchoCounter()
        val window = SensorWindow(counter)
        window.echo(Echo(null, 3, null))
        window.echo(Echo(0, 35, null))
        assertEquals(EchoCheck(19_000, 2, 1, 35), counter.result(19_000))
        for (i in listOf(1000, 980)) {
            window.pulse(HeartReading(60, listOf(i)))
            assertNull(window.sample(now(), 1, rollingHrv = true).rmssd)
        }
        window.pulse(HeartReading(60, listOf(1000)))
        assertEquals(20, window.sample(now(), 1, rollingHrv = true).rmssd)
        assertEquals(20, window.signals().rmssd)
        window.pulse(HeartReading(60))
        assertNull(window.sample(now(), 1, rollingHrv = true).rmssd)
        window.pulse(HeartReading(59, List(103) { 1000 }))
        assertEquals(0, window.sample(now(), 30).rmssd)
        assertNull(window.signals().rmssd)
    }

    @Test fun transactionBackupRestoresAudioAndDeduplicates() {
        val store = SleepStore.get(context)
        val initial = store.open()
        require(initial.active == null)
        val at = now() - 25 * DAY
        val clipId = newId()
        val n = Night(at, at + HOUR, clipCount = 1, note = "Synthetic device test")
        val record = Session(n, listOf(Sample(at, 30, Phase.QUIET)),
            listOf(Event(at, EventType.TALK, clip = clipId)))
        val wave = ShortArray(1000) { it.toShort() }
        Wav.save(store.clip(clipId), wave)
        try {
            store.save(record)
            assertEquals(record, store.session(n.id))
            val out = ByteArrayOutputStream()
            store.backup(out, emptyList(), audio = true)
            store.delete(n.id)
            assertFalse(store.clip(clipId).exists())
            Archive.prepare(out.toByteArray().inputStream(), context.cacheDir).use { batch ->
                assertEquals(1, store.applyBatch(batch, RestoreOptions()))
                assertEquals(0, store.applyBatch(batch, RestoreOptions()))
                val restored = requireNotNull(store.session(n.id))
                assertEquals(n, restored.night)
                val restoredId = restored.events.single().clip!!
                assertNotEquals(clipId, restoredId)
                assertTrue(Wav.valid(store.clip(restoredId).readBytes()))
            }
        } finally {
            store.delete(n.id)
            store.clip(clipId).delete()
        }
        assertEquals(initial.history, store.state.value.history)
    }

    @Test fun liveCheckpointBecomesOneCompleteRecord() {
        val store = SleepStore.get(context)
        require(store.open().active == null)
        val at = now() - 6 * HOUR
        val run = Running(at, Preferences())
        store.begin(run)
        try {
            store.append(run, Sample(at, 30, Phase.STILL), listOf(Event(at, EventType.START)))
            val cp = requireNotNull(store.checkpoint())
            assertEquals(run, cp.run)
            assertEquals(at + 30_000, cp.lastTime)
            val record = Analysis.finish(run, cp.lastTime, cp.samples, cp.events)
            store.end(run.id, record)
            assertNull(store.checkpoint())
            assertEquals(record, store.session(run.id))
        } finally {
            if (store.state.value.active?.id == run.id) store.end(run.id, null)
            store.delete(run.id)
        }
    }
}
