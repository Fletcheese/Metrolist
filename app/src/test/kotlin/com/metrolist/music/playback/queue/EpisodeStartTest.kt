/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queue

import com.metrolist.music.playback.adfree.AdFreeOffsetMap
import com.metrolist.music.playback.adfree.AdFreeSwap
import com.metrolist.music.utils.EpisodeMarks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeStartTest {
    private val hour = 3_600

    private fun start(
        savedMs: Long? = null,
        storedSeconds: Int? = hour,
        youtubePercent: Int? = null,
        mark: EpisodeMarks.State? = null,
        swap: AdFreeSwap? = null,
        otherLengthMs: Long? = null,
    ) = EpisodeStart.of(savedMs, storedSeconds, youtubePercent, mark?.let { EpisodeMarks.Mark(it, 1L) }, onYouTube = false, swap, otherLengthMs)

    @Test
    fun `an episode left part-way opens at its saved place`() {
        assertEquals(600_000L, start(savedMs = 600_000).place)
    }

    @Test
    fun `YouTube's place counts when it is further on`() {
        assertEquals(1_800_000L, start(savedMs = 600_000, youtubePercent = 50).place)
        assertEquals(1_800_000L, start(youtubePercent = 50).place)
        assertEquals(2_400_000L, start(savedMs = 2_400_000, youtubePercent = 50).place)
    }

    @Test
    fun `with no saved place it starts at the top`() {
        val fresh = start()
        assertFalse(fresh.hasPlace)
        assertNull(fresh.place)
        assertNull(start(savedMs = 0, youtubePercent = 0).place)
    }

    @Test
    fun `a finished episode starts at the top`() {
        // Saved at its full length, as an episode that played to its end is.
        assertNull(start(savedMs = hour * 1000L).place)
        assertNull(start(savedMs = 600_000, mark = EpisodeMarks.State.FINISHED).place)
        assertNull(start(youtubePercent = 100).place)
    }

    @Test
    fun `listening again ignores that YouTube has it as played`() {
        assertNull(start(youtubePercent = 100, mark = EpisodeMarks.State.KEPT).place)
        assertEquals(600_000L, start(savedMs = 600_000, youtubePercent = 100, mark = EpisodeMarks.State.KEPT).place)
    }

    @Test
    fun `without a length no place is given until there is one`() {
        val unknown = start(savedMs = 600_000, storedSeconds = -1)
        assertTrue(unknown.hasPlace)
        assertNull(unknown.place)
        assertEquals(600_000L, unknown.placeIn(3_600_000))
        // The saved place turns out to be the end.
        assertNull(unknown.placeIn(600_000))
    }

    @Test
    fun `a length from the list or the stream is used when none is stored`() {
        assertEquals(1_800_000L, start(storedSeconds = null, youtubePercent = 50, otherLengthMs = 3_600_000).place)
        assertEquals(1_800_000L, start(youtubePercent = 50, otherLengthMs = 9_000_000).place)
    }

    @Test
    fun `an ad-free upload opens at the matching place in it`() {
        val swap =
            AdFreeSwap(
                episodeId = "feed1",
                videoId = "upload1",
                showKey = "show",
                feedDurationMs = 3_600_000,
                uploadDurationMs = 3_500_000,
                map = AdFreeOffsetMap(cutFeedStartMs = 600_000, preDeltaMs = 0, postDeltaMs = 100_000),
                translate = false,
            )
        val start = start(storedSeconds = null, youtubePercent = 50, swap = swap)
        // Its positions are the upload's own, so its length is the upload's too.
        assertEquals(1_750_000L, start.place)
        assertEquals(1_750_000L, start.toPlayer(start.place!!))
        // Here places are the feed's, and the upload is 100 s of sponsors behind it.
        val translated = start(storedSeconds = null, youtubePercent = 50, swap = swap.copy(translate = true))
        assertEquals(1_800_000L, translated.place)
        assertEquals(1_700_000L, translated.toPlayer(translated.place!!))
    }

    @Test
    fun `an episode already at its place is not moved again`() {
        assertTrue(EpisodeStart.isAt(playerMs = 600_400, placeMs = 600_000))
        assertFalse(EpisodeStart.isAt(playerMs = 0, placeMs = 600_000))
        // The shortest place that is saved is still put back.
        assertFalse(EpisodeStart.isAt(playerMs = 300, placeMs = 3_000))
    }
}
