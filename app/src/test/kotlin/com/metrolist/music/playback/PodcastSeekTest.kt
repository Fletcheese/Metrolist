package com.metrolist.music.playback

import com.metrolist.music.models.MediaMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastSeekTest {
    private fun item(isEpisode: Boolean) = MediaMetadata(id = "919XuYNqyjw", title = "t", artists = emptyList(), duration = 100, isEpisode = isEpisode)

    @Test
    fun forwardIsThirtyAndBackIsFifteenSeconds() {
        assertEquals(130_000L, PodcastSeek.target(100_000, 6_000_000, forward = true))
        assertEquals(85_000L, PodcastSeek.target(100_000, 6_000_000, forward = false))
    }

    @Test
    fun seeksStayInsideTheEpisode() {
        assertEquals(0L, PodcastSeek.target(10_000, 6_000_000, forward = false))
        assertEquals(6_000_000L, PodcastSeek.target(5_990_000, 6_000_000, forward = true))
        // Unknown duration: no upper bound.
        assertEquals(30_000L, PodcastSeek.target(0, 0, forward = true))
    }

    @Test
    fun onlyEpisodesSeek() {
        assertTrue(PodcastSeek.canSeek(item(isEpisode = true)))
        assertFalse(PodcastSeek.canSeek(item(isEpisode = true), enabled = false))
        assertFalse(PodcastSeek.canSeek(item(isEpisode = false)))
        assertFalse(PodcastSeek.canSeek(null))
    }

    @Test
    fun theThirdQuickPressChangesEpisode() {
        val presses = PodcastSkipPresses(nowMs = { 0L })
        assertTrue(presses.shouldSeek("a", forward = true, pressedAtMs = 1_000))
        assertTrue(presses.shouldSeek("a", forward = true, pressedAtMs = 1_500))
        assertFalse(presses.shouldSeek("a", forward = true, pressedAtMs = 2_000))
        // Counting starts over after a change.
        assertTrue(presses.shouldSeek("a", forward = true, pressedAtMs = 2_100))
    }

    @Test
    fun slowPressesAlwaysSeek() {
        val presses = PodcastSkipPresses(nowMs = { 0L })
        var t = 0L
        repeat(5) {
            t += PodcastSkipPresses.WINDOW_MS + 1
            assertTrue(presses.shouldSeek("a", forward = true, pressedAtMs = t))
        }
    }

    @Test
    fun changingDirectionOrEpisodeRestartsTheCount() {
        val presses = PodcastSkipPresses(nowMs = { 0L })
        assertTrue(presses.shouldSeek("a", forward = true, pressedAtMs = 0))
        assertTrue(presses.shouldSeek("a", forward = true, pressedAtMs = 100))
        assertTrue(presses.shouldSeek("a", forward = false, pressedAtMs = 200))
        assertTrue(presses.shouldSeek("b", forward = false, pressedAtMs = 300))
        assertTrue(presses.shouldSeek("b", forward = false, pressedAtMs = 400))
        assertFalse(presses.shouldSeek("b", forward = false, pressedAtMs = 500))
    }
}
