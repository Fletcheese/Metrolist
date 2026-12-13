package com.metrolist.music.playback.queue

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastQueueTest {
    // --- place: where a started episode goes ---

    @Test
    fun newEpisodeGoesInAtTheCurrentPlaceSoTheInterruptedOneIsNext() {
        val placed = PodcastQueue.place(listOf("a", "b", "c"), currentIndex = 1, episodeId = "x")
        assertEquals(listOf("a", "x", "b", "c"), placed.songIds)
        assertEquals(1, placed.index)
    }

    @Test
    fun episodeAlreadyQueuedIsJumpedToNotDuplicated() {
        val placed = PodcastQueue.place(listOf("a", "b", "c"), currentIndex = 0, episodeId = "c")
        assertEquals(listOf("a", "b", "c"), placed.songIds)
        assertEquals(2, placed.index)
    }

    @Test
    fun emptyOrNewQueueGetsTheEpisodeAlone() {
        val placed = PodcastQueue.place(emptyList(), currentIndex = 0, episodeId = "x")
        assertEquals(listOf("x"), placed.songIds)
        assertEquals(0, placed.index)
    }

    @Test
    fun outOfRangeIndexIsClamped() {
        assertEquals(listOf("a", "x"), PodcastQueue.place(listOf("a"), currentIndex = 9, episodeId = "x").songIds)
        assertEquals(listOf("x", "a"), PodcastQueue.place(listOf("a"), currentIndex = -3, episodeId = "x").songIds)
    }

    // --- prune: finished episodes leave ---

    @Test
    fun pruneDropsFinishedAndFollowsTheCurrentEpisode() {
        val pruned = PodcastQueue.prune(listOf("a", "b", "c", "d"), currentIndex = 2, finished = setOf("a", "d"))
        assertEquals(listOf("b", "c"), pruned.songIds)
        assertEquals(1, pruned.index) // still on "c"
    }

    @Test
    fun pruningTheCurrentEpisodeMovesToTheNextThatStayed() {
        val pruned = PodcastQueue.prune(listOf("a", "b", "c"), currentIndex = 1, finished = setOf("b"))
        assertEquals(listOf("a", "c"), pruned.songIds)
        assertEquals(1, pruned.index) // "c"
    }

    @Test
    fun pruneNeverDropsTheEpisodeBeingStarted() {
        val pruned = PodcastQueue.prune(listOf("a", "b"), currentIndex = 0, finished = setOf("a", "b"), keepId = "b")
        assertEquals(listOf("b"), pruned.songIds)
        assertEquals(0, pruned.index)
    }

    @Test
    fun pruneWithNothingFinishedChangesNothing() {
        val pruned = PodcastQueue.prune(listOf("a", "b"), currentIndex = 1, finished = emptySet())
        assertEquals(listOf("a", "b"), pruned.songIds)
        assertEquals(1, pruned.index)
    }

    @Test
    fun pruneEverythingLeavesAnEmptyQueue() {
        val pruned = PodcastQueue.prune(listOf("a"), currentIndex = 0, finished = setOf("a"))
        assertEquals(emptyList<String>(), pruned.songIds)
        assertEquals(0, pruned.index)
    }

    // --- finishedOnLeave: the listened marker's rule ---

    @Test
    fun playedThroughIsFinished() {
        assertTrue(PodcastQueue.finishedOnLeave(playedThrough = true, positionMs = 0L, durationMs = 0L))
    }

    @Test
    fun skippedNearTheEndIsFinishedButMidwayIsNot() {
        val hour = 60 * 60 * 1000L
        assertTrue(PodcastQueue.finishedOnLeave(false, positionMs = hour - 30_000L, durationMs = hour)) // within a minute
        assertTrue(PodcastQueue.finishedOnLeave(false, positionMs = (hour * 0.96).toLong(), durationMs = hour)) // past 95%
        assertFalse(PodcastQueue.finishedOnLeave(false, positionMs = hour / 2, durationMs = hour))
    }

    @Test
    fun unknownLengthIsNotFinishedUnlessPlayedThrough() {
        assertFalse(PodcastQueue.finishedOnLeave(false, positionMs = 50_000L, durationMs = 0L))
    }

    // --- merge: a sync conflict settled without a prompt ---

    @Test
    fun mergeTakesTheServersEpisodesWithLocalOnlyOnesFirstMinusFinished() {
        val merged = PodcastQueue.merge(
            localIds = listOf("new", "a", "b"),
            remoteIds = listOf("a", "b", "other"),
            finished = setOf("b"),
        )
        assertEquals(listOf("new", "a", "other"), merged)
    }

    @Test
    fun mergeOfIdenticalQueuesIsUnchanged() {
        assertEquals(listOf("a", "b"), PodcastQueue.merge(listOf("a", "b"), listOf("a", "b"), emptySet()))
    }

    // --- kind: row 187's icon ---

    @Test
    fun podcastKindIsThePodcastsQueueOrMostlyEpisodes() {
        assertTrue(PodcastQueue.isPodcastKind(PodcastQueue.ID, null, 0, 0))
        assertTrue(PodcastQueue.isPodcastKind("q", PodcastQueue.SOURCE_KEY, 0, 3))
        assertTrue(PodcastQueue.isPodcastKind("q", "list:Show", episodeCount = 3, songCount = 5))
        assertFalse(PodcastQueue.isPodcastKind("q", "list:Mix", episodeCount = 2, songCount = 4)) // half is not more than half
        assertFalse(PodcastQueue.isPodcastKind("q", null, 0, 0))
    }

    // --- feeds ---

    @Test
    fun feedPlaylistsAreNewEpisodesAndEpisodesForLater() {
        assertTrue(PodcastQueue.isFeedPlaylist("RDPN"))
        assertTrue(PodcastQueue.isFeedPlaylist("VLSE"))
        assertFalse(PodcastQueue.isFeedPlaylist("PLabc"))
        assertFalse(PodcastQueue.isFeedPlaylist(null))
    }
}
