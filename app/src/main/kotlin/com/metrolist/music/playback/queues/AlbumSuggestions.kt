/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queues

import androidx.media3.common.MediaItem
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.innertube.pages.NextResult
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.queue.albumIdOf
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext

/**
 * FletchTunes: what YouTube follows album [albumId] with, for an album queue whose songs were loaded
 * from somewhere else: its saved queue, or the library in the car. LocalAlbumRadio and
 * YouTubeAlbumRadio carry their own suggestions, but a saved queue is loaded as a plain list, which
 * has none. Only ever feeds the Autoplay list; nothing is fetched until that asks for a page.
 */
class AlbumSuggestions(
    private val albumId: String,
    private val findSongList: suspend (String) -> String = { YouTube.album(it).getOrThrow().album.playlistId },
    private val loadPage: suspend (WatchEndpoint, String?) -> NextResult = { endpoint, continuation ->
        YouTube.next(endpoint, continuation).getOrThrow()
    },
) : Queue {
    override val preloadItem: MediaMetadata? = null

    private var endpoint: WatchEndpoint? = null
    private var continuation: String? = null
    private var started = false

    override suspend fun getInitialStatus() = Queue.Status(title = null, items = emptyList(), mediaItemIndex = 0)

    override fun nextPagesAreSuggestions(): Boolean = true

    override fun hasNextPage(): Boolean = !started || continuation != null

    /** Without the album's own songs, so one taken out of the queue by hand does not come back. */
    override suspend fun nextPage(): List<MediaItem> = withContext(IO) {
        repeat(MAX_ALBUM_PAGES) {
            if (!hasNextPage()) return@withContext emptyList()
            val from = endpoint ?: WatchEndpoint(playlistId = findSongList(albumId)).also { endpoint = it }
            // A failed first page (offline) leaves everything as it was, to be asked for again.
            val page = loadPage(from, continuation)
            endpoint = page.endpoint
            continuation = page.continuation
            started = true
            val suggestions = page.items.drop(page.automixStartIndex ?: 0).filter { it.album?.id != albumId }
            if (suggestions.isNotEmpty()) return@withContext suggestions.map { it.toMediaItem() }
        }
        emptyList()
    }

    private companion object {
        /** A long album can fill whole pages before its suggestions begin. */
        const val MAX_ALBUM_PAGES = 5
    }
}

/**
 * Where Autoplay gets its songs once [queue], the queue saved under [sourceKey], has played out:
 * [queue] itself if its further pages are suggestions, else what follows the album it was made
 * from. Null for anything else, a playlist included: nothing follows those on a first play either.
 */
fun suggestionsAfter(queue: Queue, sourceKey: String?): Queue? =
    if (queue.nextPagesAreSuggestions()) queue else sourceKey?.let(::albumIdOf)?.let { AlbumSuggestions(it) }
