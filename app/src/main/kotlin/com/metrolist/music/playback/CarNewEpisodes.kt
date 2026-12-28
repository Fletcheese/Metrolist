/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.os.SystemClock
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.utils.EpisodeProgress
import com.metrolist.music.utils.episodeProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * FletchTunes: YouTube Music's New Episodes for the car's lists, with the same episodes as on the
 * phone. The car asks for a list a page at a time, and names only the id of what is tapped in it, so
 * the last answer is kept.
 */
internal class CarNewEpisodes(
    private val database: MusicDatabase,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
) {
    var fetch: suspend () -> Result<List<SongItem>> = { YouTube.newEpisodes() }
    var fillShows: suspend (List<SongItem>) -> List<SongItem> = { YouTube.fillEpisodeAuthors(it) }

    @Volatile
    private var last: List<SongItem> = emptyList()

    @Volatile
    private var lastAt: Long? = null

    /** The episodes to show; played ones are left out with [hidePlayed], but never the loaded one. */
    suspend fun list(hideVideos: Boolean, hidePlayed: Boolean, loadedId: String?): Result<List<SongItem>> =
        load(FRESH_MS).map { all ->
            val episodes = if (hideVideos) all.filterNot { it.isVideoSong } else all
            // Also tells the app how far YouTube says each one is, which is where it then starts.
            val progress =
                database.episodeProgress(episodes.map { EpisodeProgress.Ref(it.id, it.playbackProgressPercent, it.duration) }).first()
            if (hidePlayed) EpisodeProgress.unplayed(episodes, progress, loadedId) { it.id } else episodes
        }

    /** The episode tapped in the list. A car can keep showing a list from before the app was restarted. */
    suspend fun find(id: String): SongItem? =
        last.firstOrNull { it.id == id } ?: load(0).getOrNull()?.firstOrNull { it.id == id }

    private suspend fun load(maxAgeMs: Long): Result<List<SongItem>> {
        lastAt?.let { if (last.isNotEmpty() && clock() - it < maxAgeMs) return Result.success(last) }
        return fetch().map { found ->
            val episodes = found.distinctBy { it.id }
            // A name can take a lookup of its own; the list does not wait long for them.
            (withTimeoutOrNull(NAMES_WAIT_MS) { runCatching { fillShows(episodes) }.getOrNull() } ?: episodes).also {
                last = it
                lastAt = clock()
            }
        }
    }

    private companion object {
        const val FRESH_MS = 60_000L
        const val NAMES_WAIT_MS = 2_000L
    }
}
