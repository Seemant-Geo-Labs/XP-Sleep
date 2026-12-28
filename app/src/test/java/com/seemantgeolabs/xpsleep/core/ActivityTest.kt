package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class ActivityTest {
    private val at = 1_790_000_000_000L
    private val quiet = (6 downTo 1).map { Sample(at - it * 30_000, 30, Phase.QUIET, movement = 2, bpm = 60) }
    private fun sample(motion: Int?, echo: Int? = null, heart: Int? = null, time: Long = at) =
        Sample(time, 30, Phase.UNKNOWN, movement = motion, echo = echo, bpm = heart)
    private fun label(raw: Sample, history: List<Sample> = quiet) = Analysis.classify(raw, history, Preferences()).phase

    @Test fun movementThresholdsRespectSensitivityAndBothSensors() {
        assertEquals(Phase.AWAKE, Analysis.classify(sample(null), emptyList(), Preferences(sensitivity = 1), AwakeCause.MARKER).phase)
        assertEquals(Phase.UNKNOWN, label(sample(null)))
        assertEquals(Phase.QUIET, label(sample(null, heart = 60)))
        assertEquals(Phase.QUIET, label(sample(null, heart = 65), emptyList()))
        assertEquals(Phase.STILL, label(sample(5)))
        assertEquals(Phase.QUIET, label(sample(6)))
        assertEquals(Phase.QUIET, label(sample(17)))
        assertEquals(Phase.MOVING, label(sample(18)))
        assertEquals(Phase.MOVING, label(sample(81)))
        assertEquals(Phase.AWAKE, label(sample(82)))
        assertEquals(Phase.AWAKE, label(sample(5, echo = 82)))
        assertEquals(Phase.AWAKE, label(sample(82, echo = 1)))
        assertEquals(Phase.MOVING, label(sample(null, echo = 18)))
        assertEquals(Phase.MOVING, Analysis.classify(sample(100), quiet, Preferences(sensitivity = 1)).phase)
        assertEquals(Phase.AWAKE, Analysis.classify(sample(57), quiet, Preferences(sensitivity = 100)).phase)
        assertEquals(Phase.STILL, Analysis.classify(sample(10), quiet, Preferences(sensitivity = 1)).phase)
        assertEquals(Phase.QUIET, Analysis.classify(sample(5), quiet, Preferences(sensitivity = 100)).phase)
    }

    @Test fun stillnessAndPulseCompareOnlyToContiguousSamples() {
        assertEquals(Phase.QUIET, label(sample(0), quiet.drop(1)))
        assertEquals(Phase.QUIET, label(sample(0), quiet.map { it.copy(movement = 10) }))
        assertEquals(Phase.STILL, label(sample(0), quiet.map { it.copy(movement = 9) }))
        assertEquals(Phase.QUIET, label(sample(0), quiet.map { it.copy(movement = null) }))
        assertEquals(Phase.QUIET, label(sample(0), quiet.map { it.copy(phase = Phase.AWAKE) }))
        assertEquals(Phase.QUIET, label(sample(0, time = at + 5001)))
        assertEquals(Phase.STILL, label(sample(0, time = at + 5000)))
        assertEquals(Phase.QUIET, label(sample(null, heart = 71)))
        assertEquals(Phase.MOVING, label(sample(null, heart = 72)))
        assertEquals(Phase.MOVING, label(sample(45, heart = 69)))
        assertEquals(Phase.AWAKE, label(sample(45, heart = 70)))
        assertEquals(Phase.MOVING, label(sample(44, heart = 70)))
        assertEquals(Phase.AWAKE, label(sample(45), quiet.map { it.copy(movement = 45) }))
        assertEquals(Phase.MOVING, label(sample(45), quiet.map { it.copy(movement = 44) }))
        assertEquals(Phase.MOVING, label(sample(45, heart = 80), quiet.map { it.copy(bpm = null) }))
        assertEquals(Phase.QUIET, label(sample(null, heart = 73), quiet.map { it.copy(phase = Phase.PAUSED) }))
        assertEquals(emptyList<Sample>(), Analysis.contiguous(quiet, at + 8 * MINUTE))
    }

    @Test fun eightMinutesOfMeasurementsAreUsableUntilTheyAgeOutOrMeetAnInterruption() {
        val eight = (8 downTo 1).map { Sample(at - it * MINUTE, 60, Phase.QUIET, movement = 3) }
        val nine = listOf(eight.first().copy(at = at - 9 * MINUTE)) + eight
        assertEquals(eight, Analysis.contiguous(nine, at))
        assertEquals(eight.drop(1), Analysis.contiguous(nine, at + 1))
        assertEquals(eight, Analysis.quietPeriod(nine, at))
        val broken = nine.mapIndexed { i, sample -> if (i == 4) sample.copy(phase = Phase.UNKNOWN) else sample }
        assertEquals(eight.takeLast(4), Analysis.contiguous(broken, at))
        assertEquals(eight.takeLast(4), Analysis.quietPeriod(broken, at))
        assertEquals(eight.takeLast(4), Analysis.quietPeriod(broken.map {
            if (it.phase == Phase.UNKNOWN) it.copy(phase = Phase.MOVING) else it
        }, at))
    }

    @Test fun activityCanTriggerAtTheFirstMillisecondOfTheWindowButNeverAtTheDeadline() {
        val history = quiet + sample(95).copy(phase = Phase.AWAKE)
        val end = at + 30_000
        val alarm = Alarm(smartMin = 15)
        for ((interval, valid) in listOf(15 * MINUTE + 1 to false, 15 * MINUTE to true, 1L to true, 0L to false)) {
            assertEquals(valid, Analysis.smartWake(Due(alarm, end + interval), end, history))
        }
    }
}
