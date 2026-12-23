/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queue

import androidx.media3.common.MediaItem
import com.metrolist.music.utils.EpisodeMarks
import kotlinx.serialization.Serializable
import java.io.File

/*
 * FletchTunes (row 252): a played podcast episode leaves every queue that is not archived. What
 * counts as played is EpisodeProgress; this file has the rules for taking an episode out and for
 * passing that on to the other devices. QueueBoard and MusicService apply them.
 */

/** A queue after some of its songs were taken out. [shuffleOrder] is null if there was no valid one. */
data class ReducedQueue(
    val songIds: List<String>,
    val shuffleOrder: List<Int>?,
    val index: Int,
    val currentStayed: Boolean,
)

/**
 * Takes [drop] out of a queue saved in play order, leaving the order and the shuffle order of
 * everything else. The index follows the current song; if that went, it is the next song that
 * stayed (the last one, if none came after). Null if there was nothing to take out.
 */
fun withoutEpisodes(
    songIds: List<String>,
    shuffleOrder: List<Int>?,
    currentIndex: Int,
    drop: Set<String>,
): ReducedQueue? {
    if (songIds.none { it in drop }) return null
    val placed = PodcastQueue.prune(songIds, currentIndex, drop)
    val order =
        shuffleOrder?.takeIf { it.size == songIds.size }?.let { order ->
            realPositionsOf(order.filterIndexed { i, _ -> songIds[i] !in drop })
        }
    return ReducedQueue(placed.songIds, order, placed.index, currentStayed = songIds.getOrNull(currentIndex).let { it != null && it !in drop })
}

/** An episode in a queue that counts as played, and why. */
data class PlayedInQueue(
    val queueId: String,
    val queueTitle: String,
    val episodeId: String,
    val episodeTitle: String,
    val reason: String,
    /** It is the one in the player now, so it stays until playback moves on. */
    val loaded: Boolean,
)

/**
 * Sent with a queue whose latest change only took played episodes out (QueueContent.playedDrops):
 * the content hashed [result] is any of the contents hashed [from] without [ids]. A device with
 * edits of its own on top of one of those can then take the same episodes out and keep its edits,
 * instead of asking which copy to keep.
 */
@Serializable
data class PlayedDrops(
    val ids: List<String>,
    val from: List<String>,
    val result: String,
) {
    companion object {
        private const val MAX_FROM = 20

        /** [previous] followed by taking [ids] out of the content hashed [before], giving [after]. */
        fun after(
            previous: PlayedDrops?,
            ids: Collection<String>,
            before: String,
            after: String,
        ): PlayedDrops =
            if (previous != null && previous.result == before) {
                PlayedDrops((previous.ids + ids).distinct(), (previous.from + before).distinct().takeLast(MAX_FROM), after)
            } else {
                PlayedDrops(ids.distinct(), listOf(before), after)
            }
    }
}

/** Where an episode was in a queue, so Undo of "Mark watched" can put it back. Songs are in play order. */
data class QueuePlace(
    val queueId: String,
    val songIds: List<String>,
    val shuffled: Boolean,
    val shuffleOrder: List<Int>?,
    val originalOrder: List<String>?,
    val currentIndex: Int,
    val currentSongId: String?,
    val positionMs: Long,
)

/** What Undo of "Mark watched" needs. */
data class WatchedUndo(
    val episodeId: String,
    val before: EpisodeMarks.Mark?,
    /** The saved position before, in the episode's own (feed) time. */
    val positionMs: Long?,
    val places: List<QueuePlace>,
    /** Its place in the player, if it was in the queue there. */
    val player: PlayerPlace?,
)

/** An episode's place in the queue in the player: [realOrder] and [playOrder] are all its media ids. */
data class PlayerPlace(
    val queueId: String?,
    val item: MediaItem,
    val realOrder: List<String>,
    val playOrder: List<String>,
    val wasCurrent: Boolean,
    val wasPlaying: Boolean,
)

/** Where [id] goes back into [now]: after the nearest song that came before it in [before], else first. */
fun placeAfterPredecessor(
    now: List<String>,
    before: List<String>,
    id: String,
): Int =
    before
        .take(before.indexOf(id).coerceAtLeast(0))
        .asReversed()
        .firstOrNull { it in now }
        ?.let { now.indexOf(it) + 1 } ?: 0

/** A queue with an episode put back. [exact] if the queue was otherwise unchanged, so it is as it was. */
data class RestoredQueue(
    val songIds: List<String>,
    val shuffleOrder: List<Int>?,
    val index: Int,
    val exact: Boolean,
)

/**
 * Puts [episodeId] back in a queue now holding [songIds]: exactly as in [place] if nothing else
 * changed since, else after the nearest song that came before it. If it was the current song it is
 * again; otherwise the index follows the current song. Null if the queue already has it.
 */
fun withEpisodeBack(
    songIds: List<String>,
    shuffled: Boolean,
    shuffleOrder: List<Int>?,
    currentIndex: Int,
    place: QueuePlace,
    episodeId: String,
): RestoredQueue? {
    if (episodeId in songIds || episodeId !in place.songIds) return null
    val wasCurrent = place.currentSongId == episodeId
    val before = withoutEpisodes(place.songIds, place.shuffleOrder.takeIf { place.shuffled }, place.currentIndex, setOf(episodeId))!!
    val exact = before.songIds == songIds && shuffled == place.shuffled && (!shuffled || before.shuffleOrder == shuffleOrder)

    fun index(restored: List<String>, insertedBefore: Int) =
        if (wasCurrent) restored.indexOf(episodeId) else (currentIndex + insertedBefore).coerceIn(0, restored.size - 1)

    if (exact) {
        var remaining = currentIndex
        val at = place.songIds.indices.firstOrNull { place.songIds[it] != episodeId && remaining-- == 0 } ?: 0
        return RestoredQueue(place.songIds, place.shuffleOrder.takeIf { shuffled }, index(place.songIds, at - currentIndex), true)
    }
    val at = placeAfterPredecessor(songIds, place.songIds, episodeId)
    val restored = songIds.toMutableList().apply { add(at, episodeId) }
    // On the end of the real order, as a song added to a shuffled queue is.
    val order = shuffleOrder?.takeIf { shuffled && it.size == songIds.size }?.toMutableList()?.apply { add(at, songIds.size) }
    return RestoredQueue(restored, order, index(restored, if (at <= currentIndex && songIds.isNotEmpty()) 1 else 0), false)
}

/**
 * Holds the first clear-out of the queues for [HOLD_MS] after this build first runs, so that what
 * it would remove can be read (logcat, or PlayedEpisodesDebugReceiver) before it does. Episodes
 * finished or marked watched from then on leave at once: this only holds the ones already played.
 */
class PlayedSweepGate(private val file: File, private val now: () -> Long = System::currentTimeMillis) {
    /** When the clear-out may start; the first call sets it. */
    @Synchronized
    fun opensAt(): Long {
        runCatching { file.readText().trim().toLong() }.getOrNull()?.let { return it }
        return write(now() + HOLD_MS)
    }

    fun isOpen(): Boolean = now() >= opensAt()

    /** Starts it now. */
    @Synchronized
    fun release() {
        write(now())
    }

    private fun write(at: Long): Long {
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(at.toString())
        }
        return at
    }

    companion object {
        const val HOLD_MS = 24 * 60 * 60_000L
    }
}
