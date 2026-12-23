/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import com.metrolist.music.db.entities.EpisodePosition
import com.metrolist.music.models.MediaMetadata

/**
 * FletchTunes: how far a podcast episode has been listened to, merging YouTube's own
 * playbackProgress (which covers listening in the YouTube / YouTube Music apps) with the position
 * FletchTunes saved locally. The furthest of the two wins.
 */
object EpisodeProgress {
    /** An episode at or past this percentage counts as played (YouTube marks "Played" near the end too). */
    const val PLAYED_PERCENT = 95

    /** Local positions within this much of the end also count as played (outros, ad tails). */
    private const val PLAYED_REMAINING_MS = 60_000L

    /**
     * Merged 0-100 progress, or null when neither source has anything.
     *
     * @param youtubePercent YouTube's playbackProgress percentage, if the browse response had one.
     * @param localPositionMs the saved local playback position in milliseconds.
     * @param durationSeconds the episode length in seconds (YouTube's or the local row's).
     */
    fun percent(
        youtubePercent: Int?,
        localPositionMs: Long?,
        durationSeconds: Int?,
    ): Int? {
        val local = localPercent(localPositionMs, durationSeconds)
        return listOfNotNull(youtubePercent?.coerceIn(0, 100), local).maxOrNull()
    }

    fun isPlayed(percent: Int?): Boolean = percent != null && percent >= PLAYED_PERCENT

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
     * save (the player starts at 0 and then seeks to the saved position) and for under 1%.
     */
    fun playing(
        metadata: MediaMetadata?,
        positionMs: Long,
        durationMs: Long,
    ): Playing? {
        if (metadata == null || !metadata.isEpisode || positionMs < MIN_SAVED_POSITION_MS) return null
        val durationSeconds = if (durationMs > 0) (durationMs / 1000).toInt() else metadata.duration
        return localPercent(positionMs, durationSeconds)?.takeIf { it > 0 }?.let { Playing(metadata.id, it) }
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
    ): Map<String, Int> {
        val byId = local.associateBy { it.id }
        return episodes
            .mapNotNull { episode ->
                val row = byId[episode.id]
                percent(
                    youtubePercent = episode.youtubePercent,
                    localPositionMs = row?.playbackPosition,
                    durationSeconds = episode.durationSeconds?.takeIf { it > 0 } ?: row?.duration,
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
        // Long episodes: a minute of outro left is "played", but never for a sub-two-minute clip.
        if (durationMs > 2 * PLAYED_REMAINING_MS && positionMs >= durationMs - PLAYED_REMAINING_MS) return 100
        return ((positionMs * 100) / durationMs).toInt().coerceIn(0, 100)
    }
}
