/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.models.MediaMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update

/**
 * FletchTunes listened marker: live merged progress for a list of episodes. One local query for
 * the whole list, re-run when a saved position changes; no network call.
 */
fun MusicDatabase.episodeProgress(episodes: List<EpisodeProgress.Ref>): Flow<Map<String, Int>> {
    EpisodeResumeHints.remember(episodes)
    return if (episodes.isEmpty()) {
        flowOf(emptyMap())
    } else {
        combine(episodePositions(episodes.map { it.id }), EpisodeMarks.version, EpisodeResumeHints.version) { rows, _, _ ->
            EpisodeProgress.merge(episodes, rows)
        }.distinctUntilChanged()
    }
}

/** SQLite on older Android takes at most 999 values in one query. */
private const val QUERY_IDS = 900

/**
 * FletchTunes (row 261): the same for the episodes in a queue. Queue items carry no YouTube
 * progress, so it comes from [EpisodeResumeHints], and a list loaded later updates the queue too.
 */
fun MusicDatabase.queueEpisodeProgress(items: List<MediaMetadata>): Flow<Map<String, Int>> {
    val ids = EpisodeProgress.queueRefs(items) { null }.map { it.id }
    if (ids.isEmpty()) return flowOf(emptyMap())
    val positions = combine(ids.chunked(QUERY_IDS).map { episodePositions(it) }) { it.toList().flatten() }
    return combine(positions, EpisodeResumeHints.version, EpisodeMarks.version) { rows, _, _ ->
        EpisodeProgress.merge(EpisodeProgress.queueRefs(items, EpisodeResumeHints::youtubePercent), rows)
    }.distinctUntilChanged().flowOn(Dispatchers.Default)
}

/** FletchTunes (row 261): merged progress of a stored episode, or null for a song. */
fun SongEntity.episodeProgressPercent(): Int? =
    if (isEpisode) {
        EpisodeProgress.percent(EpisodeResumeHints.youtubePercent(id), playbackPosition, duration, EpisodeMarks.state(id), EpisodeResumeHints.isOnYouTube(id))
    } else {
        null
    }

/**
 * FletchTunes: YouTube's playbackProgress for the episodes the lists have shown, kept in memory so
 * playback can resume from the same merged position the marker shows, with no network call at
 * play time. MusicService runs in the app process, so it reads this directly.
 */
object EpisodeResumeHints {
    private val youtubePercent = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private val _version = MutableStateFlow(0)

    /** Goes up when any episode's progress changes. */
    val version: StateFlow<Int> = _version.asStateFlow()

    fun remember(episodes: List<EpisodeProgress.Ref>) {
        var changed = false
        episodes.forEach { episode ->
            episode.youtubePercent?.let {
                if (youtubePercent.put(episode.id, it) != it) changed = true
                EpisodeMarks.settle(episode.id, it)
            }
        }
        if (changed) _version.update { it + 1 }
    }

    fun youtubePercent(episodeId: String): Int? = youtubePercent[episodeId]

    /** The episodes YouTube shows as played, of those seen. */
    fun playedOnYouTube(): List<String> = youtubePercent.filterValues { EpisodeProgress.isPlayed(it) }.keys.toList()

    private val publisherHosted = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** Whether [episodeId] is a podcast-feed episode, or null if YouTube has not been asked (row 252). */
    fun isPublisherHosted(episodeId: String): Boolean? = publisherHosted[episodeId]

    /** Whether [episodeId] is known to be a video YouTube holds itself. */
    fun isOnYouTube(episodeId: String): Boolean = publisherHosted[episodeId] == false

    fun rememberHosting(
        episodeId: String,
        byPublisher: Boolean,
    ) {
        if (publisherHosted.put(episodeId, byPublisher) != byPublisher) _version.update { it + 1 }
    }
}
