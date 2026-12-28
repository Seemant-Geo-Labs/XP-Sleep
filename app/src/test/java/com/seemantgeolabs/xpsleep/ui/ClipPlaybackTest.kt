package com.seemantgeolabs.xpsleep.ui

import org.junit.Assert.*
import org.junit.Test

class ClipPlaybackTest {
    @Test fun aLateCallbackCannotStartAnotherClipOrChangeTheProgressOfANewQueue() {
        val player = ClipPlayback()
        assertNull(player.current)
        player.play(listOf("first", "second"))
        player.update("first", 2, 8)
        assertEquals(0.25f, player.progress)
        player.update("first", 100, 0)
        assertEquals(0.25f, player.progress)
        player.complete("first")
        assertEquals("second", player.current)
        assertEquals(0f, player.progress)
        player.update("first", 6, 8)
        player.complete("first")
        assertEquals("second", player.current)
        assertEquals(0f, player.progress)
        player.update("second", 3200, 3000)
        assertEquals(1f, player.progress)
        player.update("second", -10, 3000)
        assertEquals(0f, player.progress)
        player.complete("second")
        assertNull(player.current)
        player.play(listOf("private", "later"))
        player.stop()
        player.complete("private")
        assertNull(player.current)
    }
}
