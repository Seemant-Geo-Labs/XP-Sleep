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
}
