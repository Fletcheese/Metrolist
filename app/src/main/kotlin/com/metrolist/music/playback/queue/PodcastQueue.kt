/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queue

import com.metrolist.music.utils.EpisodeProgress

/**
 * FletchTunes: the one pinned "Podcasts" queue. Starting a single episode puts it here instead of
 * minting a queue per show, list or search result; a finished episode drops out. Pure rules, so
 * they are unit-tested on their own (PodcastQueueTest); QueueBoard and MusicService apply them.
 *
 * Design notes: fletcheese-dev `apps/fletchtunes/podcast-queue/2026-12-13/design.md`.
 */
object PodcastQueue {
    /** Fixed, so every device makes the same queue rather than one each. */
    const val ID = "fletchtunes-podcasts"
    const val SOURCE_KEY = "fletchtunes:podcasts"

    /** YouTube's podcast feeds (New Episodes, Episodes for later): a tap there is a podcast start, not a playlist play. */
    private val FEED_PLAYLISTS = setOf("RDPN", "SE")

    fun isFeedPlaylist(playlistId: String?): Boolean = playlistId != null && playlistId.removePrefix("VL") in FEED_PLAYLISTS

    /** The queue's songs in play order and the index of the one to play. */
    data class Placement(val songIds: List<String>, val index: Int)

    /**
     * Where a started episode goes: if the queue has it, playback jumps to it; otherwise it goes in
     * at the current episode's place, so it plays now and the episode it interrupted comes next.
     */
    fun place(songIds: List<String>, currentIndex: Int, episodeId: String): Placement {
        val at = songIds.indexOf(episodeId)
        if (at >= 0) return Placement(songIds, at)
        val insertAt = currentIndex.coerceIn(0, songIds.size)
        return Placement(songIds.toMutableList().apply { add(insertAt, episodeId) }, insertAt)
    }

    /**
     * Takes [finished] episodes out, never [keepId] (the one about to play or playing). The index
     * follows the song that was current; if that song went, the next one that stayed.
     */
    fun prune(songIds: List<String>, currentIndex: Int, finished: Set<String>, keepId: String? = null): Placement {
        val kept = songIds.filter { it == keepId || it !in finished }
        if (kept.size == songIds.size) return Placement(songIds, currentIndex.coerceIn(0, (songIds.size - 1).coerceAtLeast(0)))
        val current = currentIndex.coerceIn(0, songIds.size)
        val index = songIds.take(current).count { it == keepId || it !in finished }
        return Placement(kept, index.coerceIn(0, (kept.size - 1).coerceAtLeast(0)))
    }

    /**
     * Whether an episode counts as finished when playback leaves it: it played through to the next
     * item or the end ([playedThrough]), or it was left in its last few seconds. Skipping on from
     * anywhere earlier leaves it part-played (row 252).
     */
    fun finishedOnLeave(playedThrough: Boolean, positionMs: Long, durationMs: Long): Boolean {
        if (playedThrough) return true
        return durationMs > 0 && positionMs >= durationMs - FINISHED_REMAINING_MS
    }

    /** Leaving an episode with no more than this left counts as finishing it. */
    const val FINISHED_REMAINING_MS = 5_000L

    /**
     * A sync conflict on the Podcasts queue, settled without asking: the server's episodes, with
     * this device's episodes the server lacks put first (they are the newer starts), minus any
     * this device knows is finished.
     */
    fun merge(localIds: List<String>, remoteIds: List<String>, finished: Set<String>): List<String> {
        val remoteSet = remoteIds.toSet()
        return (localIds.filter { it !in remoteSet } + remoteIds).distinct().filter { it !in finished }
    }

    /**
     * Android Auto and voice (2026-12-13, design question 5): the item a car tap or a resolved
     * search picked, when it is an episode. The caller then starts it in the Podcasts queue, by
     * the same rules as an in-app tap; anything else (music, a Shuffle tile, an id that was not
     * found, so [index] is -1) keeps the old path.
     */
    fun <T> tappedEpisode(items: List<T>, index: Int, isEpisode: (T) -> Boolean): T? =
        items.getOrNull(index)?.takeIf(isEpisode)

    /**
     * A voice request that names a show rather than an episode: the newest episode not yet
     * played (EpisodeProgress, merged with YouTube's progress).
     * [episodeIds] is the show's list as YouTube gives it, newest first. If every episode is
     * finished, the newest plays, so the request still does something.
     */
    fun showEpisodeToPlay(episodeIds: List<String>, progress: Map<String, Int>): String? =
        episodeIds.firstOrNull { !EpisodeProgress.isPlayed(progress[it]) } ?: episodeIds.firstOrNull()

    /**
     * Kind, for the Queues list icon: the Podcasts queue, or any queue whose songs are more than
     * half episodes, is a podcast queue.
     */
    fun isPodcastKind(id: String, sourceKey: String?, episodeCount: Int, songCount: Int): Boolean =
        id == ID || sourceKey == SOURCE_KEY || (songCount > 0 && episodeCount * 2 > songCount)
}
