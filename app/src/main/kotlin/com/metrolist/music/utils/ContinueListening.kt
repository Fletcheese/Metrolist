/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import com.metrolist.innertube.models.Artist
import com.metrolist.innertube.models.SongItem
import com.metrolist.music.db.entities.EpisodeInProgress

/**
 * FletchTunes: the "Continue listening" strip on Library > Podcasts, the episodes started but not
 * finished. Progress is the same merge as the listened marker ([EpisodeProgress]): the furthest of
 * FletchTunes' saved position and YouTube's playbackProgress. Only a played episode drops out, not
 * one that is nearly done.
 */
object ContinueListening {
    const val LIMIT = 3

    /** How many local rows to read: played ones are dropped afterwards, so read more than [LIMIT]. */
    const val LOCAL_CANDIDATES = 50

    data class Entry(
        val item: SongItem,
        val percent: Int,
    )

    /**
     * Up to [limit] episodes in progress, most recent first.
     *
     * Order: episodes FletchTunes has a listen time for (newest first), then episodes only YouTube
     * shows as started (in the feed's order, since YouTube gives no time for them), then episodes
     * with a saved position but no logged listen.
     *
     * @param local saved local positions, newest listen first, as [com.metrolist.music.db.DatabaseDao.episodesInProgress] returns them.
     * @param youtube episodes from a YouTube feed already loaded (New Episodes), with their playbackProgress.
     * @param youtubeHint YouTube's progress for an episode seen in any list this process, else null.
     */
    fun pick(
        local: List<EpisodeInProgress>,
        youtube: List<SongItem>,
        youtubeHint: (String) -> Int? = { null },
        mark: (String) -> EpisodeMarks.State? = EpisodeMarks::state,
        onYouTube: (String) -> Boolean = EpisodeResumeHints::isOnYouTube,
        limit: Int = LIMIT,
    ): List<Entry> {
        val youtubeById = youtube.associateBy { it.id }
        val localIds = local.mapTo(HashSet()) { it.id }

        val (withTime, withoutTime) =
            local
                .mapNotNull { row ->
                    val feedItem = youtubeById[row.id]
                    val percent =
                        EpisodeProgress.percent(
                            youtubePercent = feedItem?.playbackProgressPercent ?: youtubeHint(row.id),
                            localPositionMs = row.playbackPosition,
                            durationSeconds = row.duration.takeIf { it > 0 } ?: feedItem?.duration,
                            mark = mark(row.id),
                            onYouTube = onYouTube(row.id),
                        ) ?: 0
                    if (EpisodeProgress.isPlayed(percent)) null else row to Entry(row.toSongItem(feedItem), percent)
                }.partition { (row, _) -> row.lastPlayed != null }

        val youtubeOnly =
            youtube
                .filter { it.id !in localIds }
                .mapNotNull { item ->
                    val percent =
                        EpisodeProgress.percent(item.playbackProgressPercent, null, item.duration, mark(item.id))
                            ?: return@mapNotNull null
                    if (percent <= 0 || EpisodeProgress.isPlayed(percent)) null else Entry(item, percent)
                }

        return (withTime.map { it.second } + youtubeOnly + withoutTime.map { it.second })
            .distinctBy { it.item.id }
            .take(limit)
    }

    private fun EpisodeInProgress.toSongItem(feedItem: SongItem?): SongItem {
        val show =
            when {
                artistName != null -> listOf(Artist(artistName, artistId))
                feedItem != null && feedItem.artists.isNotEmpty() -> feedItem.artists
                !albumName.isNullOrBlank() -> listOf(Artist(albumName, null))
                else -> emptyList()
            }
        return SongItem(
            id = id,
            title = title,
            artists = show,
            duration = duration.takeIf { it > 0 } ?: feedItem?.duration,
            thumbnail = thumbnailUrl ?: feedItem?.thumbnail.orEmpty(),
            isEpisode = true,
        )
    }
}
