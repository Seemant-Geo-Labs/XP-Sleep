package com.seemantgeolabs.xpsleep.core

import com.seemantgeolabs.xpsleep.sensors.SensorWindow
import java.io.File
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

/** Optional JVM experiment. See quality/pulse-replay.md for the data source, license and limitations. */
class PulseReplayTest {
    private val root = File(requireNotNull(System.getenv("XP_SLEEP_ACCEL")) { "Set XP_SLEEP_ACCEL to sleep-accel 1.0.0." })
    private val start = 1_790_000_000_000L
    private val prefs = Preferences(motion = false, light = false, bleAddress = "02:00:00:00:00:01").checked()
    private val manifest = "a227a4b611b044fe1d2a3498fdff560f4071ce5895d744d5b1f60a3ad784fa71"
    private val duration = 30_000L
    private data class Pulse(val at: Long, val bpm: Int)

    private fun lines(name: String, sha256: String): List<String> {
        val file = root.resolve(name)
        require(file.isFile && file.length() in 1..1_000_000) { "Missing or invalid reference file." }
        val bytes = file.readBytes()
        val actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        require(actual == sha256) { "Unexpected reference file. Use the original PhysioNet bytes." }
        return bytes.toString(Charsets.US_ASCII).trimEnd().lines()
    }

    private fun labels(lines: List<String>) = lines.mapIndexed { i, line ->
        val (time, code) = line.trim().split(Regex("\\s+"))
        require(time.toLong() * 1000 == i * duration)
        code.toInt().also { require(it in -1..5) }
    }

    private fun pulses(lines: List<String>, end: Long) = lines.mapNotNull { line ->
        val (seconds, bpm) = line.trim().split(',')
        val at = seconds.toBigDecimal().movePointRight(3)
        if (at.signum() < 0 || at >= end.toBigDecimal()) return@mapNotNull null
        Pulse(at.toLong(), requireNotNull(Vital.HR.reading(bpm.toDouble())))
    }.sortedBy { it.at }

    private fun replay(count: Int, readings: List<Pulse>): Session {
        var elapsed = 0L
        val window = SensorWindow { elapsed }
        val samples = mutableListOf<Sample>()
        var next = 0
        repeat(count) { i ->
            val end = (i + 1) * duration
            while (next < readings.size && readings[next].at < end) {
                val pulse = readings[next++]
                elapsed = pulse.at
                window.pulse(HeartReading(pulse.bpm))
            }
            elapsed = end
            val raw = window.sample(start + i * duration, 30)
            samples += Analysis.classify(raw, samples, prefs)
        }
        assertEquals(readings.size, next)
        val run = Running(start, prefs, zone = "UTC")
        return Analysis.finish(run, start + count * duration, samples, emptyList())
    }

    private class Counts {
        var rest = 0
        var other = 0
        var missing = 0
        val compared get() = rest + other
        val total get() = compared + missing
        fun record(sample: Sample, resting: Boolean) {
            when {
                resting -> rest++
                sample.measured -> other++
                else -> missing++
            }
        }
    }

    private class Result(val observations: Int) {
        val wake = Counts()
        val sleep = Counts()
        val unused = Counts()
        val code4 = Counts()
        val compared get() = wake.compared + sleep.compared
        val labeled get() = wake.total + sleep.total
        val difference get() = (wake.rest - sleep.other) / 2.0
        val recordedDifference get() = difference - sleep.missing / 2.0

        fun row(code: Int) = when (code) {
            -1 -> unused
            0 -> wake
            4 -> code4
            else -> sleep
        }
    }

    private fun compare(reference: List<Int>, readings: List<Pulse>): Result {
        val session = replay(reference.size, readings)
        assertEquals(reference.size, session.samples.size)
        val result = Result(readings.size)
        var resting = false
        var seconds = 0
        session.samples.forEachIndexed { index, sample ->
            resting = sample.quiet || sample.phase == Phase.MOVING && resting
            if (resting) seconds += sample.seconds
            result.row(reference[index]).record(sample, resting)
        }
        assertEquals(seconds, session.night.sleepSec)
        assertEquals(seconds, session.pulseOnlyRestSeconds())
        assertEquals(session.samples.count { !it.measured } * 30, session.night.unknownSec)
        return result
    }

    private fun report(label: String, values: List<Double>) {
        val ordered = values.sorted()
        val meanAbsolute = values.map { abs(it) }.average()
        println("$label: min=${ordered.first()} median=${ordered[ordered.size / 2]} max=${ordered.last()} " +
            "mean=${values.average()} meanAbsolute=$meanAbsolute")
    }

    @Test fun compareWristPulseWithLabLabels() {
        val files = lines("SHA256SUMS.txt", manifest).associate { line ->
            val (digest, name) = line.split(Regex("\\s+"))
            name to digest
        }
        val labelFiles = files.keys.filter { it.matches(Regex("labels/\\d+_labeled_sleep\\.txt")) }
        assertEquals(31, labelFiles.size)
        val results = labelFiles.sorted().map { name ->
            val pulse = "heart_rate/" + name.substringAfter('/').substringBefore('_') + "_heartrate.txt"
            val reference = labels(lines(name, files.getValue(name)))
            compare(reference, pulses(lines(pulse, files.getValue(pulse)), reference.size * duration))
        }
        assertEquals(180_960, results.sumOf { it.observations })
        assertEquals(27_211, results.sumOf { it.labeled + it.unused.total + it.code4.total })
        val table = mapOf("Wake" to Result::wake, "Sleep" to Result::sleep, "-1" to Result::unused, "4" to Result::code4)
        for ((name, read) in table) {
            val rows = results.map(read)
            println("$name: rest=${rows.sumOf { it.rest }} other=${rows.sumOf { it.other }} missing=${rows.sumOf { it.missing }}")
        }
        val compared = results.sumOf { it.compared }
        println("Paired: $compared of ${results.sumOf { it.labeled }}, longer rest in ${results.count { it.difference > 0 }} recordings")
        report("Rest minus sleep on paired intervals (min)", results.map { it.difference })
        report("Counted rest minus sleep on all labeled intervals (min)", results.map { it.recordedDifference })
        report("Paired fraction", results.map { it.compared.toDouble() / it.labeled })
    }
}
