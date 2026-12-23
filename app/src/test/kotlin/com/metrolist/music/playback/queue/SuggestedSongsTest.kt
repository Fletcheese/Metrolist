package com.metrolist.music.playback.queue

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** When Play on an album or playlist starts its queue again, and which songs are suggestions. */
class SuggestedSongsTest {
    private val album = listOf("a", "b", "c")

    private fun marked(vararg ids: String) = SuggestedSongs(ids.toList().groupingBy { it }.eachCount(), complete = true)

    private fun plan(songs: List<String>, index: Int, suggested: SuggestedSongs?, listed: List<String> = emptyList(), positionMs: Long = 9L) =
        planRestart(songs, index, positionMs, suggested, listed)

    @Test
    fun `it carries on until its own songs are over, then starts again without the suggestions`() {
        val songs = album + listOf("s1", "s2")
        for (index in 0..2) assertNull(plan(songs, index, marked("s1", "s2")))
        for (index in 3..4) assertEquals(listOf(0, 1, 2), plan(songs, index, marked("s1", "s2")))
        // A suggestion whose save has not landed yet: the index is past the saved songs.
        assertEquals(listOf(0, 1, 2), plan(album, 3, marked()))
    }

    @Test
    fun `a queue back at its start sheds the last run's suggestions, but not once it is playing`() {
        val songs = album + "s1"
        assertEquals(listOf(0, 1, 2), plan(songs, 0, marked("s1"), positionMs = 0L))
        assertNull(plan(songs, 0, marked("s1"), positionMs = 1L))
        assertNull(plan(album, 0, marked(), positionMs = 0L))
    }

    @Test
    fun `a suggestion that is also an album song is the later copy`() {
        val songs = album + listOf("s1", "b")
        assertEquals(listOf(0, 1, 2), plan(songs, 4, marked("s1", "b")))
        assertNull(plan(songs, 1, marked("s1", "b")))
        // The playlist lists b once, so its further copy is still a suggestion.
        assertEquals(listOf(0, 1, 2), plan(songs, 4, marked("s1", "b"), listed = album))
    }

    @Test
    fun `songs added by hand are the queue's own`() {
        // He added x while s1 played.
        val songs = album + listOf("s1", "x", "s2")
        assertNull(plan(songs, 3, marked("s1", "s2")))
        assertNull(plan(songs, 4, marked("s1", "s2")))
        assertEquals(listOf(0, 1, 2, 4), plan(songs, 5, marked("s1", "s2")))
    }

    @Test
    fun `a suggestion he then added to the playlist belongs to it`() {
        val songs = album + listOf("s1", "s2")
        assertNull(plan(songs, 3, marked("s1", "s2"), listed = album + "s1"))
        assertEquals(listOf(0, 1, 2, 3), plan(songs, 4, marked("s1", "s2"), listed = album + "s1"))
    }

    @Test
    fun `shuffled, it is over when every own song in shuffle order is`() {
        // Shuffled again while s1 was in the queue, so s1 sits among its songs.
        val songs = listOf("c", "s1", "a", "b", "s2")
        assertNull(plan(songs, 1, marked("s1", "s2")))
        assertNull(plan(songs, 3, marked("s1", "s2")))
        assertEquals(listOf(0, 2, 3), plan(songs, 4, marked("s1", "s2")))
    }

    @Test
    fun `an older queue goes by the album's songs and loses nothing`() {
        val songs = album + listOf("s1", "b", "s2")
        assertNull(plan(songs, 2, null, listed = album))
        assertEquals(songs.indices.toList(), plan(songs, 3, null, listed = album))
        // Suggestions noted since are shed; the ones from before stay.
        assertEquals(listOf(0, 1, 2, 3, 4), plan(songs, 5, SuggestedSongs(mapOf("s2" to 1)), listed = album))
        // Nothing to go by: it carries on, as it always has.
        assertNull(plan(songs, 5, null))
        assertNull(plan(songs, 5, null, listed = listOf("z")))
    }

    @Test
    fun `an edit keeps the notes right`() {
        val none = SuggestedSongs(complete = true)
        val one = none.afterEdit(album, album + "s1", started = listOf("s1"))
        assertEquals(marked("s1"), one)
        // A duplicate of an album song, then taken out again: the album's own copy stays its own.
        val dup = one.afterEdit(album + "s1", album + listOf("s1", "b"), started = listOf("b"))
        assertEquals(marked("s1", "b"), dup)
        assertEquals(marked("s1"), dup.afterEdit(album + listOf("s1", "b"), listOf("a", "c", "s1", "b")))
        // Reordered: nothing changes. Taken out: forgotten.
        assertEquals(one, one.afterEdit(album + "s1", listOf("s1", "c", "b", "a")))
        assertEquals(none, one.afterEdit(album + "s1", album))
        // Added by hand as well, whether or not the first copy was moved rather than doubled.
        assertEquals(none, one.afterEdit(album + "s1", album + "s1", chosen = setOf("s1")))
        assertEquals(none, one.afterEdit(album + "s1", album + listOf("s1", "s1"), chosen = setOf("s1")))
    }
}
