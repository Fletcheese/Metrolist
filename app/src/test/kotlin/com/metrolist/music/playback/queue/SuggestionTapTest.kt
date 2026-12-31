/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queue

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SuggestionTapTest {
    @Test
    fun `a second quick tap does not start the suggestion that moved up`() {
        var now = 10_000L
        val started = mutableListOf<String>()
        val guard = TapGuard(quietMs = 500) { now }
        val tap = { id: String -> guard.tap { started.add(id) } }
        tap("first")
        now += 499
        tap("moved up")
        assertEquals(listOf("first"), started)
        now += 1
        tap("second")
        assertEquals(listOf("first", "second"), started)
    }

    @Test
    fun `a tap that started nothing does not hold up the next one`() {
        val started = mutableListOf<String>()
        val guard = TapGuard { 10_000L }
        guard.tap { false }
        guard.tap { started.add("first") }
        assertEquals(listOf("first"), started)
    }

    @Test
    fun `the copy after the song playing is the suggestion`() {
        assertEquals(3, suggestionIndex(listOf("a", "b", "c", "a", "a"), current = 1, id = "a"))
        assertEquals(1, suggestionIndex(listOf("a", "a"), current = 0, id = "a"))
    }

    @Test
    fun `a suggestion that is gone is not played`() {
        assertNull(suggestionIndex(listOf("a", "b"), current = 1, id = "a"))
        assertNull(suggestionIndex(listOf("a", "b"), current = 0, id = "c"))
        assertNull(suggestionIndex(emptyList(), current = 0, id = "a"))
    }
}
