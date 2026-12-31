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
