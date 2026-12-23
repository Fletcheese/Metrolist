/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queue

import androidx.media3.common.MediaItem
import com.metrolist.music.playback.queues.ListQueue

/**
 * FletchTunes: the one "Single songs" queue. A song played on its own (from the library, search, an
 * artist, history, a shared link, by voice or in the car) plays here instead of making a queue of
 * its own, and leaves the queue that was playing as it was. Pure rules, unit-tested on their own
 * (SingleSongsTest); QueueBoard and MusicService apply them.
 */
object SingleSongs {
    /** Fixed, so every device makes the same queue rather than one each. */
    const val ID = "fletchtunes-single-songs"
    const val SOURCE_KEY = "fletchtunes:single-songs"

    /** Songs still to come after the current one: the ones added by hand that have not played yet. */
    fun <T> waiting(songs: List<T>, currentIndex: Int): List<T> = songs.drop(currentIndex.coerceAtLeast(-1) + 1)

    /**
     * The queue's songs once [songId] starts: it takes the place of the song that was playing or
     * finished, and of everything before that; [waiting] songs stay after it.
     */
    fun start(songId: String, waiting: List<String>): List<String> = listOf(songId) + waiting.filter { it != songId }

    /**
     * The queue for songs added ("Play next", "Add to queue") while nothing is loaded, so that they
     * are saved like any others: one song plays in "Single songs" (an episode in Podcasts), several
     * get a queue of their own.
     */
    fun queueForAdded(items: List<MediaItem>) = ListQueue(items = items, songOnly = items.size == 1)

    /**
     * A sync conflict, settled without asking: the side edited last, then the songs still waiting on
     * the other side. The index of the current song on the [newer] side stays valid.
     */
    fun merge(newer: List<String>, olderWaiting: List<String>): List<String> {
        val have = newer.toHashSet()
        return newer + olderWaiting.filter { have.add(it) }
    }
}
