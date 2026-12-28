package com.seemantgeolabs.xpsleep.audio

/** Request focus for both uses. A refusal stops wind-down playback but leaves the wake signal available. */
internal fun playbackAllowed(alarm: Boolean, requestFocus: () -> Boolean): Boolean {
    val granted = try { requestFocus() } catch (_: RuntimeException) { false }
    return granted || alarm
}

/** A blocking write can accept only part of a buffer. Finish that buffer before advancing the synthesizer. */
internal fun Synthesis.stream(active: () -> Boolean, write: (ShortArray, Int, Int) -> Int) {
    val buffer = ShortArray(2400)
    while (active()) {
        render(buffer)
        var offset = 0
        while (offset < buffer.size && active()) {
            val remaining = buffer.size - offset
            val count = write(buffer, offset, remaining)
            check(count in 1..remaining) { "Audio output interrupted" }
            offset += count
        }
    }
}
