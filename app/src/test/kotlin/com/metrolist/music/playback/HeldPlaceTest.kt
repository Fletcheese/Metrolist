/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import com.metrolist.music.playback.queue.PodcastQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The episodes and places are made up. */
class HeldPlaceTest {
    private val held = HeldPlace(keepForMs = 60_000).apply { hold("episode1", 900_000) }

    @Test
    fun `the held place is saved instead of the start`() {
        assertEquals(900_000L, held.toSave("episode1", 4_000))
        assertEquals(900_000L, held.of("episode1"))
        assertEquals("another song has its own place", 4_000L, held.toSave("song2", 4_000))
        assertEquals(4_000L, held.toSave(null, 4_000))
        assertEquals(4_000L, HeldPlace().toSave("episode1", 4_000))
    }

    @Test
    fun `a second error does not replace the place with the start`() {
        held.hold("episode1", 2_000)
        assertEquals(900_000L, held.of("episode1"))
        held.hold("episode2", 2_000)
        assertEquals(2_000L, held.of("episode2"))
        assertNull(held.of("episode1"))
    }

    @Test
    fun `it ends when he listens on`() {
        held.listened(50_000)
        assertEquals(900_000L, held.toSave("episode1", 50_000))
        held.listened(10_000)
        assertEquals(60_000L, held.toSave("episode1", 60_000))
    }

    @Test
    fun `it ends when he moves, but not by a small correction`() {
        held.moved(4_000, 4_500)
        assertEquals(900_000L, held.of("episode1"))
        held.moved(4_000, 300_000)
        assertEquals(300_000L, held.toSave("episode1", 300_000))
    }

    @Test
    fun `a reload with a newer place from another device saves neither place`() {
        held.outdate()
        assertNull(held.toSave("episode1", 4_000))
        assertNull(held.of("episode1"))
        assertEquals(4_000L, held.toSave("song2", 4_000))
        held.end()
        assertEquals("the reloaded episode saves its own", 1_200_000L, held.toSave("episode1", 1_200_000))
    }

    @Test
    fun `with nothing held a reload changes nothing`() {
        val none = HeldPlace()
        none.outdate()
        none.end()
        none.hold("episode1", 900_000)
        assertEquals(900_000L, none.of("episode1"))
    }

    @Test
    fun `a held place near the end does not finish the episode`() {
        val length = 1_800_000L
        val near = HeldPlace().apply { hold("episode1", length - 2_000) }
        val real = 4_000L
        assertFalse(PodcastQueue.finishedOnLeave(false, real, length))
        assertEquals(length - 2_000, near.toSave("episode1", real))
    }

    @Test
    fun `a move during the wait wins, also one to the start`() {
        assertFalse(movedSince(900_000, 900_000))
        assertTrue(movedSince(900_000, 300_000))
        assertTrue(movedSince(900_000, 0))
    }

    @Test
    fun `the same place is tried once, until the song played well or another came`() {
        val rangeErrors = Tries(1)
        assertTrue(rangeErrors.again("episode1"))
        assertFalse(rangeErrors.again("episode1"))
        rangeErrors.reset("episode1")
        assertTrue(rangeErrors.again("episode1"))
        rangeErrors.clear()
        assertTrue(rangeErrors.again("episode1"))
    }
}
