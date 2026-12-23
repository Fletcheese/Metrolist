/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import com.metrolist.music.db.entities.EpisodePosition
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.queue.PodcastQueue

/**
 * FletchTunes: how far a podcast episode has been listened to, merging YouTube's own
 * playbackProgress (which covers listening in the YouTube / YouTube Music apps) with the position
 * FletchTunes saved locally. The furthest of the two wins.
 *
 * "Played" (row 252) has one meaning everywhere: the label, the grey artwork, "Hide played",
 * Continue listening, the queues, voice and resuming. An episode is played when YouTube shows it
 * played (its progress is then 100), when it played to its end here, or when it was marked watched
 * ([EpisodeMarks]). However far along it is otherwise, it is part-played and stays.
 *
 * YouTube's "Played" counts for a video YouTube holds itself, however far it got here: the greater
 * progress wins. For a podcast-feed episode, or while it is not known which it is, it does not count
 * while the position saved here is part-way: older builds made YouTube show those as played after
 * half a minute, and an episode left part-way is one still to finish. Taking an episode out of the queues needs more still, see
 * QueueBoard.playedForRemoval.
 */
object EpisodeProgress {
    /** What YouTube reports for an episode it labels "Played", and what a finished one here reads as. */
    const val PLAYED_PERCENT = 100

    /** The most an episode that is not played can show. */
    private const val MAX_UNPLAYED = PLAYED_PERCENT - 1

    /**
     * Merged 0-100 progress, or null when neither source has anything.
     *
     * @param youtubePercent YouTube's playbackProgress percentage, if the browse response had one.
     * @param localPositionMs the saved local playback position in milliseconds.
     * @param durationSeconds the episode length in seconds (YouTube's or the local row's).
     * @param mark what was done with the episode here ([EpisodeMarks]), which settles played or not.
     * @param onYouTube the episode is known to be a video YouTube holds, so its "Played" is right.
     */
    fun percent(
        youtubePercent: Int?,
        localPositionMs: Long?,
        durationSeconds: Int?,
        mark: EpisodeMarks.State? = null,
        onYouTube: Boolean = false,
    ): Int? {
        if (mark == EpisodeMarks.State.FINISHED) return PLAYED_PERCENT
        val local = localPercent(localPositionMs, durationSeconds)
        val youtube =
            youtubePercent?.coerceIn(0, PLAYED_PERCENT)?.takeUnless { !onYouTube && isPlayed(it) && isPartWay(localPositionMs, durationSeconds) }
        if (mark == EpisodeMarks.State.KEPT) {
            // Being listened to again: YouTube's "Played" is from the last time.
            return listOfNotNull(youtube?.takeIf { it < PLAYED_PERCENT }, local?.coerceAtMost(MAX_UNPLAYED)).maxOrNull()
        }
        return listOfNotNull(youtube, local).maxOrNull()
    }

    fun isPlayed(percent: Int?): Boolean = percent != null && percent >= PLAYED_PERCENT

    /**
     * Whether the position saved here is part-way: started, and not in the last few
     * seconds. With no length to compare it to, any saved position does.
     */
    fun isPartWay(
        positionMs: Long?,
        durationSeconds: Int?,
    ): Boolean {
        if (positionMs == null || positionMs < MIN_SAVED_POSITION_MS) return false
        if (durationSeconds == null || durationSeconds <= 0) return true
        return positionMs < durationSeconds * 1000L - PodcastQueue.FINISHED_REMAINING_MS
    }

    /**
     * Whether starting an episode keeps the place saved here, though it counts as played: it is
     * part-way here and was not finished or marked watched in the app, so only YouTube says it was
     * finished. YouTube has been wrong about that, and a place once overwritten is gone.
     */
    fun keepsPlace(
        positionMs: Long?,
        durationSeconds: Int?,
        finishedInApp: Boolean,
    ): Boolean = !finishedInApp && isPartWay(positionMs, durationSeconds)

    /**
     * Where an episode starts, or null for the top: the furthest of the position saved here and
     * YouTube's progress, unless it was played ([percent]) and no place is to be kept ([keepsPlace]).
     */
    fun resumeAt(
        youtubePercent: Int?,
        savedPositionMs: Long?,
        durationMs: Long?,
        mark: EpisodeMarks.Mark?,
        onYouTube: Boolean,
    ): Long? {
        if (savedPositionMs != null && durationMs != null && savedPositionMs >= durationMs - PodcastQueue.FINISHED_REMAINING_MS) return null
        val seconds = durationMs?.let { (it / 1000).toInt() }
        val finishedInApp = mark?.state == EpisodeMarks.State.FINISHED && mark.video == null
        if (!keepsPlace(savedPositionMs, seconds, finishedInApp) &&
            isPlayed(percent(youtubePercent, savedPositionMs, seconds, mark?.state, onYouTube))
        ) {
            return null
        }
        val youtubeMs = if (youtubePercent != null && !isPlayed(youtubePercent) && durationMs != null) durationMs * youtubePercent / 100 else 0L
        return maxOf(savedPositionMs ?: 0L, youtubeMs).takeIf { it > 0 }
    }

    /** How much of the artwork reads as played, 0 to 1; a played episode is wholly marked. */
    fun fraction(percent: Int?): Float =
        when {
            percent == null || percent <= 0 -> 0f
            isPlayed(percent) -> 1f
            else -> percent / 100f
        }

    /** The playing episode's progress, straight from the player. */
    data class Playing(
        val id: String,
        val percent: Int,
    )

    /**
     * Live progress of the playing [metadata], or null for a song, for a position too short to
     * save (the player starts at 0 and then seeks to the saved position) and for under 1%. Never
     * "played": that is settled when it ends.
     */
    fun playing(
        metadata: MediaMetadata?,
        positionMs: Long,
        durationMs: Long,
    ): Playing? {
        if (metadata == null || !metadata.isEpisode || positionMs < MIN_SAVED_POSITION_MS) return null
        val durationSeconds = if (durationMs > 0) (durationMs / 1000).toInt() else metadata.duration
        return localPercent(positionMs, durationSeconds)?.coerceAtMost(MAX_UNPLAYED)?.takeIf { it > 0 }?.let { Playing(metadata.id, it) }
    }

    /** What a queue row shows: the player's own position for the playing episode, else the merged progress. */
    fun shown(
        id: String,
        progress: Map<String, Int>,
        playing: Playing?,
    ): Int? = playing?.takeIf { it.id == id }?.percent ?: progress[id]

    /** The episodes in a queue, once each; songs never have progress. */
    fun queueRefs(
        items: List<MediaMetadata>,
        youtubePercent: (String) -> Int?,
    ): List<Ref> =
        items
            .filter { it.isEpisode }
            .distinctBy { it.id }
            .map { Ref(it.id, youtubePercent(it.id), it.duration) }

    /** Positions under this are not saved (matches MusicService.saveEpisodePosition). */
    const val MIN_SAVED_POSITION_MS = 3_000L

    /**
     * Row 252: queue sync brought another device's position for an episode (the synced queue's
     * current song). Returns the position to save locally, or null to keep the local one: the
     * furthest wins, as everywhere else in the listened marker, so a finished episode (saved at its
     * full length) is never pulled back, and a position too short to save is ignored.
     */
    fun syncedPositionToSave(localPositionMs: Long?, syncedPositionMs: Long?): Long? {
        if (syncedPositionMs == null || syncedPositionMs < MIN_SAVED_POSITION_MS) return null
        if (localPositionMs != null && localPositionMs >= syncedPositionMs) return null
        return syncedPositionMs
    }

    /** One episode as a list knows it: its id, YouTube's playbackProgress, and its length. */
    data class Ref(
        val id: String,
        val youtubePercent: Int?,
        val durationSeconds: Int?,
    )

    /**
     * Episode id to merged 0-100 progress for a list of episodes, given the local saved positions
     * for them. Episodes with no progress from either source are left out.
     */
    fun merge(
        episodes: List<Ref>,
        local: List<EpisodePosition>,
        mark: (String) -> EpisodeMarks.State? = EpisodeMarks::state,
        onYouTube: (String) -> Boolean = EpisodeResumeHints::isOnYouTube,
    ): Map<String, Int> {
        val byId = local.associateBy { it.id }
        return episodes
            .mapNotNull { episode ->
                val row = byId[episode.id]
                percent(
                    youtubePercent = episode.youtubePercent,
                    localPositionMs = row?.playbackPosition,
                    // The stored length first: a finished episode is saved at exactly that length.
                    durationSeconds = row?.duration?.takeIf { it > 0 } ?: episode.durationSeconds,
                    mark = mark(episode.id),
                    onYouTube = onYouTube(episode.id),
                )?.let { episode.id to it }
            }.toMap()
    }

    /** The "Hide played" filter: drops played episodes, but never the one playing now. */
    fun <T> unplayed(
        items: List<T>,
        progress: Map<String, Int>,
        playingId: String?,
        id: (T) -> String,
    ): List<T> = items.filter { id(it) == playingId || !isPlayed(progress[id(it)]) }

    private fun localPercent(
        positionMs: Long?,
        durationSeconds: Int?,
    ): Int? {
        if (positionMs == null || positionMs <= 0) return null
        if (durationSeconds == null || durationSeconds <= 0) return null
        val durationMs = durationSeconds * 1000L
        // Exactly the stored length is what DatabaseDao.markEpisodeFinished saves (so episodes
        // finished before there were marks still count). A position past it is not: stored lengths
        // are whole seconds and can fall short of the audio.
        if (positionMs == durationMs) return PLAYED_PERCENT
        return ((positionMs * 100) / durationMs).toInt().coerceIn(0, MAX_UNPLAYED)
    }
}
