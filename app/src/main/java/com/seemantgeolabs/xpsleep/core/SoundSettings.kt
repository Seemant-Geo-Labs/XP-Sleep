package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/** Indices in the label list bundled inside the YAMNet model in assets. */
@Serializable
enum class SoundCategory(val type: EventType, val label: String, vararg val indices: Int) {
    SNORE(EventType.SNORE, "Snoring", 38),
    TALK(EventType.TALK, "Speech", 0, 1, 2, 12),
    COUGH(EventType.COUGH, "Coughing", 42, 43),
    SNEEZE(EventType.SNEEZE, "Sneezing", 44),
    BABY(EventType.BABY, "Baby crying", 20),
    LAUGH(EventType.LAUGH, "Laughter", 13),
    BARK(EventType.DOG, "Barking", 70),
    MEOW(EventType.CAT, "Meowing", 78),
    STEPS(EventType.STEPS, "Footsteps", 48),
    DOOR(EventType.DOOR, "Door", 348),
}

@Serializable
enum class Sensitivity(val label: String, val snore: Float, val other: Float) {
    OFF("Off", 2f, 2f), LOW("Low", 0.40f, 0.60f), NORMAL("Normal", 0.24f, 0.38f), HIGH("High", 0.12f, 0.24f)
}

@Serializable
data class SoundSettings(
    val levels: Map<SoundCategory, Sensitivity> = emptyMap(),
    val loudEvents: Boolean = true,
    val loudDb: Int = -35,
    val clipDb: Int = -75,
) {
    val hasRecognition get() = SoundCategory.entries.any { level(it) != Sensitivity.OFF }
    val snoreEnabled get() = level(SoundCategory.SNORE) != Sensitivity.OFF

    fun checked() {
        require(loudDb in -60..-10 && clipDb in -75..-10)
    }

    fun level(category: SoundCategory) = levels[category] ?: Sensitivity.NORMAL

    fun adjust(category: SoundCategory, level: Sensitivity) = copy(
        levels = if (level == Sensitivity.NORMAL) levels - category else levels + (category to level)
    )

    fun burst(db: Int, floor: Double) = loudEvents && db >= loudDb && db > floor + 12

    /** Choose the strongest enabled class that clears both its threshold and the silence score. */
    fun recognize(score: (Int) -> Float): Pair<EventType, Int>? {
        var best = score(494)
        if (best !in 0f..1f) return null
        var result: EventType? = null
        for (category in SoundCategory.entries) {
            val level = level(category)
            val minimum = if (category == SoundCategory.SNORE) level.snore else level.other
            for (index in category.indices) {
                val value = score(index)
                if (value in minimum..1f && value > best) {
                    best = value
                    result = category.type
                }
            }
        }
        return result?.let { it to (best * 100).roundToInt() }
    }
}
