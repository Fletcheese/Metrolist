package com.metrolist.music.playback.queue

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Row 252: the rules for taking a played episode out of a queue, and for putting one back. */
class PlayedEpisodesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun place(
        songIds: List<String>,
        currentIndex: Int,
        shuffleOrder: List<Int>? = null,
        positionMs: Long = 0L,
    ) = QueuePlace("q", songIds, shuffleOrder != null, shuffleOrder, null, currentIndex, songIds[currentIndex], positionMs)

    // --- taking out ---

    @Test
    fun `nothing to take out changes nothing`() {
        assertNull(withoutEpisodes(listOf("a", "b"), null, 0, setOf("x")))
    }

    @Test
    fun `the current song and the order of the rest stay`() {
        val left = withoutEpisodes(listOf("a", "b", "c", "d"), null, 2, setOf("a", "d"))!!
        assertEquals(listOf("b", "c"), left.songIds)
        assertEquals(1, left.index)
        assertTrue(left.currentStayed)
    }

    @Test
    fun `the shuffle order of the rest stays`() {
        // Real order a b c d, played as c a d b.
        val left = withoutEpisodes(listOf("c", "a", "d", "b"), listOf(2, 0, 3, 1), 2, setOf("a"))!!
        assertEquals(listOf("c", "d", "b"), left.songIds)
        // Real order is now b c d.
        assertEquals(listOf(1, 2, 0), left.shuffleOrder)
        assertEquals(1, left.index)
    }

    @Test
    fun `a current song that goes is followed by the next one, or the last`() {
        val middle = withoutEpisodes(listOf("a", "b", "c"), null, 1, setOf("b"))!!
        assertEquals("c", middle.songIds[middle.index])
        assertFalse(middle.currentStayed)
        val last = withoutEpisodes(listOf("a", "b", "c"), null, 2, setOf("c"))!!
        assertEquals("b", last.songIds[last.index])
    }

    @Test
    fun `the only episode leaves an empty queue`() {
        val left = withoutEpisodes(listOf("a"), null, 0, setOf("a"))!!
        assertTrue(left.songIds.isEmpty())
        assertEquals(0, left.index)
    }

    // --- putting back (Undo) ---

    @Test
    fun `an episode goes back exactly where it was`() {
        val back = withEpisodeBack(listOf("a", "c"), false, null, 1, place(listOf("a", "b", "c"), 2), "b")!!
        assertEquals(listOf("a", "b", "c"), back.songIds)
        assertEquals(2, back.index)
        assertTrue(back.exact)
    }

    @Test
    fun `the index before the episode does not move`() {
        val back = withEpisodeBack(listOf("a", "c"), false, null, 0, place(listOf("a", "b", "c"), 0), "b")!!
        assertEquals(0, back.index)
    }

    @Test
    fun `it is the current song again if it was`() {
        val back = withEpisodeBack(listOf("a", "c"), false, null, 1, place(listOf("a", "b", "c"), 1), "b")!!
        assertEquals(1, back.index)
    }

    @Test
    fun `a shuffled queue gets its shuffle order back`() {
        val before = place(listOf("c", "a", "d", "b"), 0, listOf(2, 0, 3, 1))
        val back = withEpisodeBack(listOf("c", "d", "b"), true, listOf(1, 2, 0), 0, before, "a")!!
        assertEquals(listOf("c", "a", "d", "b"), back.songIds)
        assertEquals(listOf(2, 0, 3, 1), back.shuffleOrder)
        assertTrue(back.exact)
    }

    @Test
    fun `a queue changed since gets it after the song that came before it`() {
        val back = withEpisodeBack(listOf("a", "x", "c"), false, null, 2, place(listOf("a", "b", "c"), 0), "b")!!
        assertEquals(listOf("a", "b", "x", "c"), back.songIds)
        assertEquals(3, back.index)
        assertFalse(back.exact)
    }

    @Test
    fun `an emptied queue gets it back, and one that has it again does not`() {
        val back = withEpisodeBack(emptyList(), false, null, 0, place(listOf("b"), 0), "b")!!
        assertEquals(listOf("b"), back.songIds)
        assertEquals(0, back.index)
        assertNull(withEpisodeBack(listOf("b"), false, null, 0, place(listOf("b"), 0), "b"))
    }

    @Test
    fun `a song goes back after its nearest remaining predecessor`() {
        assertEquals(2, placeAfterPredecessor(listOf("a", "b", "d"), listOf("a", "b", "gone", "x", "d"), "x"))
        assertEquals(0, placeAfterPredecessor(listOf("b"), listOf("x", "b"), "x"))
    }

    // --- telling other devices ---

    @Test
    fun `drops in a row describe every content they started from`() {
        val first = PlayedDrops.after(null, listOf("a"), before = "h1", after = "h2")
        val second = PlayedDrops.after(first, listOf("b"), before = "h2", after = "h3")
        assertEquals(PlayedDrops(listOf("a", "b"), listOf("h1", "h2"), "h3"), second)
        // Another edit came between: only the last drop is described.
        assertEquals(PlayedDrops(listOf("c"), listOf("h9"), "h10"), PlayedDrops.after(second, listOf("c"), before = "h9", after = "h10"))
    }

    // --- the first clear-out ---

    @Test
    fun `the first clear-out waits until released, over restarts, however long that takes`() {
        val file = folder.root.resolve("dir/gate")
        // Asking is not releasing, and leaves nothing behind that could count as it.
        repeat(3) { assertFalse(PlayedSweepGate(file).isOpen()) }
        assertFalse(file.exists())
        assertTrue(PlayedSweepGate(file).release())
        assertTrue(PlayedSweepGate(file).isOpen())
    }

    @Test
    fun `a release that could not be saved does not count`() {
        // A file where the folder should be.
        val gate = PlayedSweepGate(folder.newFile("blocked").resolve("gate"))
        assertFalse(gate.release())
        assertFalse(gate.isOpen())
    }
}
