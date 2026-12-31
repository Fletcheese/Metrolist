/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.logging

import com.metrolist.music.logging.StallTracker.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StallTrackerTest {
    private val events = mutableListOf<Pair<String, Map<String, Any?>>>()
    private val timers = mutableListOf<() -> Unit>()
    private var clock = 1_000L
    private var net = "cell"
    private val stalls =
        StallTracker(
            log = { name, fields -> events += name to fields.toMap().filterValues { it != null } },
            enabled = { true },
            clock = { clock },
            later = { _, action -> timers += action },
            network = { net },
        )

    private fun playing(song: String = "song1") = stalls.changed(State.READY, playWhenReady = true, isPlaying = true, song, 60_000)

    private fun waiting(song: String = "song1", at: Long = 90_000) =
        stalls.changed(State.BUFFERING, playWhenReady = true, isPlaying = false, song, at)

    @Test
    fun `a silence while playing is logged when the sound is back`() {
        playing()
        waiting()
        assertTrue(events.isEmpty())
        clock += 2_500
        net = "wifi"
        playing()
        assertEquals(
            "play.stall" to mapOf("stall" to 1, "song" to "song1", "at_ms" to 90_000L, "ms" to 2_500L, "net" to "cell", "net_now" to "wifi", "result" to "resumed"),
            events.single(),
        )
        // The timer for a long one finds it over.
        timers.single()()
        assertEquals(1, events.size)
    }

    @Test
    fun `a long one is logged while it lasts`() {
        playing()
        waiting()
        clock += StallTracker.LONG_MS
        timers.single()()
        assertEquals("play.stall_long", events.single().first)
        assertEquals(StallTracker.LONG_MS, events.single().second["ms"])
        clock += 5_000
        stalls.changed(State.BUFFERING, playWhenReady = false, isPlaying = false, "song1", 90_000)
        assertEquals("paused", events.last().second["result"])
        assertEquals(15_000L, events.last().second["ms"])
        assertEquals(1, events.last().second["stall"])
        assertTrue("n is the number of the line", events.none { "n" in it.second })
    }

    @Test
    fun `a start and a jump are not stalls`() {
        waiting(at = 0)
        playing()
        stalls.jumped()
        waiting(at = 500_000)
        playing()
        // Play pressed again after a pause.
        stalls.changed(State.READY, playWhenReady = false, isPlaying = false, "song1", 510_000)
        waiting(at = 510_000)
        playing()
        assertTrue(events.isEmpty())
    }

    @Test
    fun `the gap before the queue's next song is one`() {
        playing()
        waiting("song2", at = 0)
        clock += 700
        playing("song2")
        assertEquals("song2", events.single().second["song"])
        assertEquals(700L, events.single().second["ms"])
    }

    @Test
    fun `a jump, a failure and the end each close it`() {
        for ((result, close) in listOf<Pair<String, () -> Unit>>(
            "jumped" to { stalls.jumped() },
            "stopped" to { stalls.changed(State.IDLE, playWhenReady = true, isPlaying = false, "song1", 90_000) },
            "ended" to { stalls.changed(State.ENDED, playWhenReady = true, isPlaying = false, "song1", 90_000) },
        )) {
            playing()
            waiting()
            close()
            assertEquals(result, events.last().second["result"])
        }
        assertEquals(3, events.size)
    }
}
