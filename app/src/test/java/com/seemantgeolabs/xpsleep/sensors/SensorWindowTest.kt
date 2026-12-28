package com.seemantgeolabs.xpsleep.sensors

import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test

class SensorWindowTest {
    private var elapsed = 0L
    private val window = SensorWindow { elapsed }
    private val start = 1_800_000_000_000L
    private val pulse = HeartReading(63, listOf(910, 930, 910), 96)
    private val echo = Echo(6, 24, 14)

    private fun movement(x: Double = 0.0, z: Double = 9.8, at: Long = elapsed) {
        window.acceleration(x, 0.0, z, at)
    }

    private fun turn() {
        repeat(20) {
            elapsed += 50
            movement(z = if (it < 10) 9.8 else -9.8)
        }
    }

    @Test fun oldFutureAndReorderedMotionDoesNotAffectGravityOrAPendingGesture() {
        elapsed = 2500
        for (at in listOf(-1L, 0L, 500L, 2501L)) movement(1.0, at = at)
        assertNull(window.signals().movement)
        assertEquals(Sample(start, 1, Phase.UNKNOWN), window.sample(start, 1))
        elapsed += 2000
        movement(at = elapsed - 1999)
        assertEquals(0, window.signals().movement)
        movement(at = elapsed - 300)
        movement(1.0, at = elapsed - 301)
        assertEquals(0, window.signals().movement)
        movement(1.0, at = elapsed)
        assertEquals(100, window.signals().movement)
        turn()
        assertFalse(window.takeFlip())
        window.watchFlips()
        turn()
        elapsed += 2000
        movement(z = -9.8)
        assertFalse(window.takeFlip())
        turn()
        elapsed += 1999
        assertTrue(window.takeFlip())
        assertFalse(window.takeFlip())
    }

    @Test fun evenADenseBurstThatStoppedEarlyCannotTriggerASmartWakeUp() {
        repeat(400) {
            movement(if (it % 2 == 0) 0.0 else 2.0)
            if (it % 60 == 0) window.pulse(pulse)
            elapsed += 50
        }
        repeat(750) { window.echo(echo) }
        elapsed += 15_000
        window.echo(Echo(null, 3, null))
        val live = window.signals()
        assertNull(live.movement)
        assertNull(live.echo)
        assertNull(live.bpm)
        assertEquals(96, live.oxygen)
        val raw = window.sample(start, 35)
        assertEquals(100, raw.movement)
        assertEquals(63, raw.bpm)
        assertEquals(14, raw.echo)
        assertEquals(setOf(SignalMetric.MOVE, SignalMetric.SONAR, SignalMetric.HEART), raw.sparse)
        raw.checked()
        val rest = List(4) { Sample(start + (it - 4) * 30_000, 30, Phase.QUIET, movement = 2) }
        val observed = Analysis.classify(raw, rest, Preferences())
        assertEquals(Phase.UNKNOWN, observed.phase)
        val due = Due(Alarm(smartMin = 10), start + 5 * MINUTE)
        assertFalse(Analysis.smartWake(due, start + 35_000, rest + observed))
    }

    @Test fun liveMotionSoundAndEchoExpireAtFourSecondsEvenIfTheLastReadingWasZero() {
        movement()
        window.echo(echo)
        window.noise(0, false)
        window.pulse(pulse)
        elapsed = 3999
        val before = window.signals()
        assertEquals(0, before.movement)
        assertEquals(0, before.db)
        assertEquals(6, before.echo)
        assertEquals(24, before.snr)
        assertEquals(14, before.breaths)
        assertEquals(20, before.rmssd)
        elapsed = 4000
        assertEquals(before.copy(movement = null, echo = null, snr = null, breaths = null, db = null, echoStatus = ""),
            window.signals())
        elapsed = 4999
        assertEquals(20, window.signals().rmssd)
        elapsed = 5000
        assertNull(window.signals().rmssd)
        elapsed = 14_999
        assertEquals(63, window.signals().bpm)
        elapsed = 15_000
        assertNull(window.signals().bpm)
        elapsed = 59_999
        assertEquals(96, window.signals().oxygen)
        elapsed = 60_000
        assertNull(window.signals().oxygen)
        val summary = window.sample(start, 60)
        assertEquals(20, summary.rmssd)
        assertEquals(96, summary.oxygen)
        assertEquals(0, summary.snoreSec)
        assertTrue(summary.snoreMeasured)
    }

    @Test fun anInterruptionClearsEveryReadingAndThePendingFlipWhileKeepingConnectionDetails() {
        window.watchFlips()
        window.battery(BleRole.PULSE, 15)
        window.battery(BleRole.OXYGEN, 4)
        window.btStatus = "Connected"
        window.motionStatus = "Motion sensor on"
        turn()
        window.echo(echo)
        window.brightness(800f)
        window.pulse(pulse)
        window.noise(-10, true)
        window.discardInterval()
        assertFalse(window.takeFlip())
        assertEquals(Signals(motionStatus = "Motion sensor on", btStatus = "Connected",
            sensorBattery = 15, oximeterBattery = 4), window.signals())
        assertEquals(Sample(start, 30, Phase.UNKNOWN), window.sample(start, 30))
        movement(12.0)
        assertEquals(0, window.signals().movement)
        window.pulse(HeartReading(68, listOf(810, 830)))
        val next = window.sample(start + 30_000, 30)
        assertEquals(setOf(SignalMetric.MOVE, SignalMetric.HEART), next.sparse)
        assertNull(next.rmssd)
        assertEquals(68, next.bpm)
        assertEquals(0, next.movement)
        turn()
        assertTrue(window.takeFlip())
    }

    @Test fun losingTheHeartLinkKeepsEarlierReadingsButOnlyFreshMotionCanClassifyTheInterval() {
        repeat(600) {
            movement()
            if (it % 80 == 0) window.pulse(pulse.copy(intervals = listOf(910, 930, 910, 930)))
            elapsed += 50
        }
        window.lost(BleRole.PULSE)
        assertNull(window.signals().bpm)
        val saved = window.sample(start, 30)
        assertEquals(setOf(SignalMetric.HEART), saved.sparse)
        assertEquals(63, saved.bpm)
        assertEquals(20, saved.rmssd)
        assertEquals(Phase.QUIET, Analysis.classify(saved, emptyList(), Preferences()).phase)
        assertNull(window.sample(start + 30_000, 30).bpm)
        window.discardInterval()
        turn()
        assertFalse(window.takeFlip())
    }

    @Test fun aRoutingChangeImmediatelyReplacesTheLastEchoAndItsStatus() {
        window.echoStatus = "Checking echo…"
        assertEquals("Checking echo…", window.signals().echoStatus)
        window.echo(Echo(null, 3, null))
        assertTrue(window.signals().echoStatus.startsWith("Weak echo"))
        repeat(25) {
            window.echo(echo)
            elapsed += 40
        }
        assertEquals("Echo detected", window.signals().echoStatus)
        window.echoStatus = "Sonar stopped · audio output changed"
        assertEquals(Signals(echoStatus = "Sonar stopped · audio output changed"), window.signals())
        val sample = window.sample(start, 1)
        assertEquals(14, sample.echo)
        assertEquals(setOf(SignalMetric.SONAR), sample.sparse)
        assertNull(sample.activity)
    }

    @Test fun aQueuedTurnFromBeforeAnInterruptionCannotPauseTheNewInterval() {
        window.watchFlips()
        elapsed = 62_000
        window.discardInterval()
        repeat(20) { movement(z = if (it < 10) 9.8 else -9.8, at = 61_000L + it * 50) }
        assertFalse(window.takeFlip())
        assertNull(window.signals().movement)
        assertNull(window.sample(start, 1).movement)
        turn()
        assertTrue(window.takeFlip())
    }

    @Test fun oldCallbacksCannotEnterTheNextSampleOrUndoAReconnectedSensor() {
        elapsed = 1000
        window.discardInterval()
        for (at in listOf(999L, 1001L)) {
            window.pulse(pulse, at)
            window.brightness(30f, at)
            window.echo(echo, at)
        }
        assertEquals(Signals(), window.signals())
        assertEquals(Sample(start, 1, Phase.UNKNOWN), window.sample(start, 1))
        elapsed = 2000
        window.pulse(pulse, 1800)
        window.pulse(HeartReading(104, listOf(400, 500, 400), 72), 1799)
        window.invalidBeats(1799)
        repeat(2) { window.noContact(1799) }
        assertEquals(Signals(bpm = 63, oxygen = 96, rmssd = 20), window.signals())
        val saved = window.sample(start + 1000, 1)
        assertEquals(63, saved.bpm)
        assertEquals(96, saved.oxygen)
        assertEquals(20, saved.rmssd)
        window.pulse(pulse, 1999)
        assertEquals(Sample(start + 2000, 1, Phase.UNKNOWN), window.sample(start + 2000, 1))
    }

    @Test fun delayedBluetoothValuesExpireFromReceiptAndIndependentChannelsKeepTheirOwnOrder() {
        elapsed = 16_000
        window.pulse(HeartReading(null, oxygen = 94), 15_000)
        window.pulse(pulse, 1000)
        assertEquals(Signals(oxygen = 94), window.signals())
        val saved = window.sample(start, 2)
        assertEquals(94, saved.oxygen)
        assertEquals(63, saved.bpm)
        assertEquals(setOf(SignalMetric.HEART), saved.sparse)
        window.pulse(HeartReading(99))
        assertEquals(99, window.signals().bpm)
        assertEquals(94, window.signals().oxygen)
        window.invalidBeats()
        window.noContact()
        assertEquals(99, window.signals().bpm)
        window.noContact()
        assertNull(window.signals().bpm)
        window.pulse(pulse)
        assertEquals(63, window.signals().bpm)
    }

    @Test fun outOfOrderPacketsCannotRestoreALostPulseOrInvalidateNewBeats() {
        elapsed = 5000
        window.pulse(pulse, 1000)
        window.noContact(5001)
        window.invalidBeats(5001)
        assertEquals(20, window.signals().rmssd)
        window.noContact(2000)
        assertEquals(63, window.signals().bpm)
        window.noContact(3000)
        window.pulse(pulse.copy(oxygen = 95), 2999)
        val lost = window.signals()
        assertNull(lost.bpm)
        assertEquals(95, lost.oxygen)
        assertTrue(lost.btStatus.startsWith("No skin contact"))
        window.pulse(pulse, 3000)
        assertEquals(20, window.signals().rmssd)
        window.lost(BleRole.PULSE)
        window.pulse(HeartReading(140), 4999)
        assertNull(window.signals().bpm)
        window.pulse(HeartReading(53), 5000)
        assertEquals(53, window.signals().bpm)
    }

    @Test fun delayedOxygenLightAndEchoCannotOverwriteLaterEvents() {
        elapsed = 1000
        window.pulse(pulse, 500)
        window.lost(BleRole.OXYGEN)
        window.pulse(HeartReading(null, oxygen = 55), 999)
        assertEquals(63, window.signals().bpm)
        assertNull(window.signals().oxygen)
        window.brightness(7f)
        window.brightness(900f, 999)
        window.echo(echo)
        window.echo(Echo(95, 20, 18), 999)
        val live = window.signals()
        assertEquals(7, live.lux)
        assertEquals(6, live.echo)
        val saved = window.sample(start, 1)
        assertEquals(96, saved.oxygen)
        assertEquals(7, saved.lux)
        assertEquals(14, saved.echo)
        window.pulse(HeartReading(null, oxygen = 91))
        assertEquals(91, window.signals().oxygen)
    }
}
