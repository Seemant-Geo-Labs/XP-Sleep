package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable

/** Saved mixes use stable keys. Only the audio renderer uses the layer order. */
internal enum class SoundLayer(val key: String, val label: String) {
    RAIN("rain", "Rain"), SURF("surf", "Ocean"), FIRE("fire", "Campfire"), FOREST("forest", "Crickets"),
    FAN("fan", "Fan"), BROWN("brown", "Brown noise"), PINK("pink", "Pink noise"), WHITE("white", "White noise"),
    CHIMES("chimes", "Wind chimes"), BEAT4("beat", "Binaural tones · 4 Hz"), BEAT2("beat2", "Binaural tones · 2 Hz"),
}

val SOUNDS = SoundLayer.entries.associate { it.key to it.label }

val soundPresets = mapOf(
    "Rainy cabin" to mapOf("rain" to 55, "fire" to 29, "brown" to 20),
    "Night beach" to mapOf("surf" to 62, "forest" to 18),
    "Soft air" to mapOf("pink" to 32, "fan" to 48),
    "Distant bells" to mapOf("chimes" to 38, "brown" to 36, "forest" to 18),
)

fun Map<String, Int>.checkedMix() {
    require(all { (name, level) -> name in SOUNDS && level in 0..100 })
}

@Serializable
data class WindDown(
    val saved: Map<String, Map<String, Int>> = emptyMap(),
    val fadeOnRest: Boolean = false,
    val minimumMin: Int = 5,
    val volume: Int = 100,
    val fileVolume: Int = 40,
    val useFiles: Boolean = false,
    val playlist: Playlist = Playlist(),
) {
    val level get() = if (useFiles) fileVolume else volume

    fun checked() {
        require(volume in 1..100 && fileVolume in 1..100 && minimumMin in minimums)
        playlist.checked()
        checkMixes()
    }

    private fun checkMixes() {
        require(saved.size <= MAX_MIXES)
        require(saved.keys.distinctBy(String::lowercase).size == saved.size)
        for ((name, mix) in saved) {
            require(name == name.trim() && name.length in 1..NAME_LIMIT && name.none(Char::isISOControl))
            require(soundPresets.keys.none { it.equals(name, true) })
            require(mix.isNotEmpty() && mix.values.none { it == 0 })
            mix.checkedMix()
        }
    }

    fun save(name: String, levels: Map<String, Int>): WindDown {
        val label = name.trim()
        require(saved.keys.none { it.equals(label, true) }) { "Choose a different name for this mix." }
        val updated = copy(saved = saved + (label to levels.filterValues { it != 0 }))
        updated.checked()
        return updated
    }

    fun remove(name: String, expected: Map<String, Int>): WindDown {
        val current = saved[name] ?: return this
        require(current == expected) { "This mix changed. Check the saved sounds before removing it." }
        return copy(saved = saved - name)
    }

    companion object {
        const val MAX_MIXES = 12
        const val NAME_LIMIT = 40
        val minimums = listOf(5, 10, 15, 20, 30, 45, 60)
    }
}

/** All times here use Android's elapsed clock, so the timer survives wall-clock changes. */
data class PlaybackTimer(
    val start: Long, val end: Long, val fadeOnRest: Boolean, val fading: Boolean = false,
    val minimumMin: Int = 5, val level: Int = 100, val playlist: Playlist? = null, val index: Int = 0,
) {
    fun fade(at: Long, sessionAt: Long, history: List<Sample>): PlaybackTimer? {
        if (!fadeOnRest || fading || at - start < minimumMin * MINUTE) return null
        if (end != 0L && at + FADE_MS >= end) return null
        val quiet = Analysis.quietPeriod(history, sessionAt)
        if (quiet.sumOf { it.seconds } < 300) return null
        return copy(end = at + FADE_MS, fading = true)
    }

    fun volume(at: Long): Float {
        val envelope = if (end == 0L) 1f else ((end - at).toFloat() / FADE_MS).coerceIn(0f, 1f)
        return level / 100f * envelope
    }

    fun advance(at: Long): PlaybackTimer? {
        if (end != 0L && at >= end) return null
        val next = playlist?.following(index) ?: return null
        return copy(index = next)
    }

    companion object {
        const val FADE_MS = 30_000L
        fun start(at: Long, minutes: Int, fadeOnRest: Boolean): PlaybackTimer {
            require(minutes in 0..720)
            return PlaybackTimer(at, if (minutes == 0) 0 else at + minutes * MINUTE, fadeOnRest)
        }
    }
}
