package com.metrolist.music.utils

import android.content.Context
import android.widget.Toast
import androidx.media3.common.MediaItem
import com.metrolist.innertube.YouTube
import com.metrolist.music.R
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.playback.PlayerConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * FletchTunes (row 235): the songs an album's Play next / Add to queue should queue.
 *
 * Most album rows in the database are stubs: a song played, downloaded or added from elsewhere
 * leaves a row for its album with songCount 0 and no song_album_map entries (407 of 449 albums on
 * the 6T on 2026-12-22). The long-press menus read the album's songs from the database only, and
 * fetched the album from YouTube only when there was no row at all, so on a stub they queued an
 * empty list and nothing happened. The album page always refetches, which is why the same action
 * worked from there.
 */
object AlbumQueueSongs {
    /**
     * True when the database does not hold the album's full track list and it should be fetched.
     * [songCount] is the album row's count (0 on a stub, or null when there is no row) and
     * [linkedSongs] the songs mapped to it. Local (on-device) albums are never fetched.
     */
    fun needsFetch(songCount: Int?, linkedSongs: Int, isLocal: Boolean = false): Boolean {
        if (isLocal) return false
        if (songCount == null || songCount <= 0) return true
        return linkedSongs < songCount
    }

    /**
     * The album's songs as media items, in album order. Reads the database first; when that
     * holds a stub or nothing, fetches the album from YouTube, stores it (so the menu's other
     * actions and the album page see it too) and returns the fetched songs. Falls back to whatever
     * the database had if the fetch fails, which may be empty.
     */
    suspend fun mediaItems(database: MusicDatabase, albumId: String): List<MediaItem> {
        val local = withContext(Dispatchers.IO) { database.albumWithSongs(albumId).first() }
        val localSongs = local?.songs.orEmpty()
        if (!needsFetch(local?.album?.songCount, localSongs.size, local?.album?.isLocal == true)) {
            return localSongs.map { it.toMediaItem() }
        }
        val page = withContext(Dispatchers.IO) { YouTube.album(albumId) }
            .onFailure { reportException(it) }
            .getOrNull()
        if (page == null || page.songs.isEmpty()) {
            return localSongs.map { it.toMediaItem() }
        }
        database.transaction {
            val row = local?.album
            if (row == null) insert(page) else update(row, page, local?.artists)
        }
        return page.songs.map { it.toMediaItem() }
    }
}

/**
 * FletchTunes (row 235): Play next / Add to queue for an album from a long-press menu. Runs in the
 * player connection's scope because the menu is dismissed straight away, which would cancel its
 * own scope before a fetch finished. [enqueue] is `playerConnection::playNext` or `::addToQueue`.
 * Shows a toast when no songs could be found, rather than doing nothing silently.
 */
fun queueAlbum(
    context: Context,
    playerConnection: PlayerConnection,
    database: MusicDatabase,
    albumId: String,
    enqueue: (List<MediaItem>) -> Unit,
) {
    val appContext = context.applicationContext
    playerConnection.scope.launch {
        val items = AlbumQueueSongs.mediaItems(database, albumId)
        if (items.isEmpty()) {
            Toast.makeText(appContext, R.string.album_queue_failed, Toast.LENGTH_SHORT).show()
        } else {
            enqueue(items)
        }
    }
}
