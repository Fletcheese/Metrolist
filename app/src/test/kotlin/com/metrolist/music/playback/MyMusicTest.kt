/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MyMusicTest {
    private val his = "1.\uD83C\uDFC6 Songs I like"

    private fun choose(vararg names: String, chosen: String? = null) =
        MyMusic.choose(names.toList(), chosen, { "id of $it" }, { it })

    @Test
    fun `general requests mean My music`() {
        listOf(
            "my music", "some music", "music", "my songs", "songs I like", "Songs I Like", "my songs I like playlist",
            "some of my music", "all my music", "the songs that I like", "music I like", "my music please", "my music playlist",
        ).forEach { assertTrue(it, MyMusic.isRequest(it)) }
    }

    @Test
    fun `a request that names something does not`() {
        listOf(
            "", "some jazz", "music by Six60", "my driving playlist", "liked songs", "songs I liked in 2020",
            "Sound of Music", "my music mix", "play that funky music", "Songs in the Key of Life",
        ).forEach { assertFalse(it, MyMusic.isRequest(it)) }
    }

    @Test
    fun `the default is found past its number and emoji`() {
        assertEquals(his, choose("Chill", his, "Gym"))
        assertEquals("songs i like", choose("Chill", "songs i like"))
    }

    @Test
    fun `of two similar names the exact one wins, wherever it is`() {
        assertEquals(his, choose("0. Songs I like to run to", his))
        assertEquals(his, choose(his, "Songs I like to run to"))
        assertEquals("Old songs I like", choose("Old songs I like", "Songs I like to run to"))
        // Two exact names: the first in name order.
        assertEquals(his, choose(his, "2. Songs I like"))
    }

    @Test
    fun `no match is no playlist`() {
        assertNull(choose())
        assertNull(choose("Chill", "Songs I liked in 2020", "Liked songs"))
    }

    @Test
    fun `the chosen playlist wins, and a deleted one falls back to the default`() {
        assertEquals("Gym", choose(his, "Gym", chosen = "id of Gym"))
        assertEquals(his, choose(his, "Gym", chosen = "id of Gone"))
        assertEquals(his, choose(his, "Gym", chosen = ""))
    }
}
