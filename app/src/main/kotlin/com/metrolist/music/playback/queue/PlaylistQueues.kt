/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queue

import com.metrolist.music.db.DatabaseDao
import com.metrolist.music.db.entities.AlbumWithSongs
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.QueueEntity
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.utils.AlbumQueueSongs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * FletchTunes (row 260): finds a playlist's queue, and works out which songs added to a playlist
 * its queue has yet to receive. The rules are in PlaylistLink.kt.
 *
 * It compares the playlist with what the queue has already seen of it (a small file per queue, kept
 * by QueueBoard), rather than hooking each place that adds a song. So every route counts, YouTube
 * sync included, songs added while nothing was playing are caught up later, and a sync that clears
 * and rewrites a playlist is no change at all.
 */
@Singleton
class PlaylistQueues @Inject constructor(
    private val board: QueueBoard,
    private val database: DatabaseDao,
) {
    /**
     * Songs to go on the end of [queueId] (maybe none), and what it has then seen of its playlist.
     * [heldBack]: new ids of songs it has already seen under another one ([swappedSongs]).
     */
    data class Additions(
        val queueId: String,
        val songIds: List<String>,
        val seen: Set<String>,
        val heldBack: List<String> = emptyList(),
    )

    /** The link for library playlist [id], or for the Liked or Downloaded list. */
    suspend fun linkFor(id: String, title: String? = null): PlaylistLink = withContext(Dispatchers.IO) {
        val row = database.playlistNames().firstOrNull { it.id == id }
        if (row != null) PlaylistLink.local(row.id, row.browseId, row.name) else PlaylistLink.auto(id, title)
    }

    /**
     * The queue Play and Shuffle on [link] go back to, or null. [sourceSongs]: the playlist's songs,
     * if the caller has them.
     */
    suspend fun find(link: PlaylistLink, sourceSongs: List<String> = emptyList()): QueueEntity? = withContext(Dispatchers.IO) {
        if (link.albumId != null) return@withContext findAlbum(link, link.albumId)
        val others = database.playlistNames().filterNot {
            it.id == link.localId || (link.browseId != null && linkableBrowseId(it.browseId) == link.browseId)
        }
        board.linkedQueue(link, titleIsUnique = others.none { it.name == link.title }) {
            sourceSongs.ifEmpty { playlistSongs(link.key).orEmpty() }
        }
    }

    /**
     * An album's queue: by its key, else one made before albums had keys, if this device has the
     * whole album, nothing else in the library has its title and the queue has all its songs.
     */
    private suspend fun findAlbum(link: PlaylistLink, albumId: String): QueueEntity? {
        val stored = database.albumWithSongs(albumId).first()
        val songs = stored?.songs.orEmpty().map { it.id }
        val title = stored?.album?.title
        val complete = stored != null && isWhole(stored)
        val certain = complete && title != null &&
            database.albumTitleCount(title) == 1 && database.playlistNames().none { it.name == title }
        val known = link.copy(browseId = link.browseId ?: stored?.album?.playlistId?.takeIf { it.isNotBlank() }, title = title)
        return board.linkedQueue(known, titleIsUnique = certain) { songs }
    }

    private fun isWhole(stored: AlbumWithSongs) =
        !AlbumQueueSongs.needsFetch(stored.album.songCount, stored.songs.size, stored.album.isLocal)

    /**
     * The album's or playlist's own songs, to tell them from the suggestions in its queue (see
     * SuggestedSongs.kt). Empty if this device cannot be sure it has them all. [sourceSongs]: the
     * songs it is being played with, which for an online playlist may be its first page only.
     */
    suspend fun ownSongs(queueId: String, link: PlaylistLink, sourceSongs: List<String>): List<String> = withContext(Dispatchers.IO) {
        if (link.albumId != null) {
            val stored = database.albumWithSongs(link.albumId).first()?.takeIf { isWhole(it) }
            return@withContext stored?.songs.orEmpty().map { it.id }
        }
        val songs = playlistSongs(link.key).orEmpty().ifEmpty { if (link.browseId == null) sourceSongs else emptyList() }
        // What the queue has seen of the playlist covers pages the library lacks.
        songs + (board.seenPlaylistSongs(queueId).orEmpty() - songs.toSet())
    }

    /**
     * Links the queues from before row 260 to their playlists, where that is certain, so songs
     * added to those playlists reach them without waiting for a Play. [autoLists]: the Liked list
     * and its like, whose names could also clash with a playlist's.
     */
    suspend fun linkLegacyQueues(autoLists: List<PlaylistLink>) = withContext(Dispatchers.IO) {
        val queues = board.allQueues().filter { !isPlaylistKey(it.sourceKey) }
        if (queues.isEmpty()) return@withContext
        val links = database.playlistNames().map { PlaylistLink.local(it.id, it.browseId, it.name) } + autoLists
        val clashing = links.groupingBy { it.title }.eachCount().filterValues { it > 1 }.keys
        for (link in links) {
            if (link.title !in clashing && queues.any { hasLegacyTitle(it, link.title) }) find(link)
        }
    }

    /**
     * The songs of the playlist called [key], in the order they should join a queue, or null if this
     * device cannot tell (an online playlist not in the library, the Downloaded and Uploaded lists).
     */
    suspend fun playlistSongs(key: String): List<String>? = withContext(Dispatchers.IO) {
        val localId = localIdOf(key)
        when {
            localId == PlaylistEntity.LIKED_PLAYLIST_ID -> database.likedSongIdsOldestFirst()
            localId == PlaylistEntity.DOWNLOADED_PLAYLIST_ID || localId == UPLOADED_PLAYLIST_ID -> null
            localId != null -> database.playlistSongIds(localId)
            else -> browseIdOf(key)
                ?.let { database.playlistIdByBrowseId(listOf(it, "VL$it")) }
                ?.let { database.playlistSongIds(it) }
                ?.takeIf { it.isNotEmpty() }
        }
    }

    /**
     * For every linked queue whose playlist has changed: the songs it should receive. The caller
     * appends them and then calls [markSeen]. An archived queue receives nothing while archived; it
     * catches up once it is back in the list.
     */
    suspend fun additions(): List<Additions> = withContext(Dispatchers.IO) {
        board.allQueues().filter { isPlaylistKey(it.sourceKey) }.mapNotNull { queue ->
            val songs = playlistSongs(queue.sourceKey!!) ?: return@mapNotNull null
            val seen = board.seenPlaylistSongs(queue.id)
            if (queue.archived && seen != null) return@mapNotNull null
            val now = seenAfter(songs, seen) ?: return@mapNotNull null
            if (now == seen) return@mapNotNull null
            val new = songsToAppend(songs, seen, board.songIds(queue.id))
            withoutSwaps(Additions(queue.id, new, now), queue.sourceKey, songs, seen)
        }
    }

    /**
     * Leaves out the songs that YouTube only gave another id. [known]: songs whose details the
     * caller has, for those not in the database.
     */
    private suspend fun withoutSwaps(
        additions: Additions,
        key: String,
        songs: List<String>,
        seen: Set<String>?,
        known: List<MediaMetadata> = emptyList(),
    ): Additions {
        if (seen == null || additions.songIds.isEmpty() || browseIdOf(key) == null) return additions
        val gone = seen - songs.toSet()
        if (gone.isEmpty()) return additions
        val details = known.associateBy { it.id }
        val new = additions.songIds.mapNotNull { details[it] } + database.songsInOrder(additions.songIds.filter { it !in details })
        val swapped = swappedSongs(new, database.songsInOrder(gone.sorted()))
        val (held, added) = additions.songIds.partition { it in swapped }
        return additions.copy(songIds = added, heldBack = held)
    }

    /**
     * The same for one queue whose playlist this device cannot watch, given its [songs] as they are
     * now. Called when it is played. [link]: with a YouTube id, its queue may lack later pages.
     */
    suspend fun additionsFrom(queueId: String, link: PlaylistLink, playlist: List<MediaMetadata>): Additions? = withContext(Dispatchers.IO) {
        if (playlist.isEmpty()) return@withContext null
        val songs = playlist.map { it.id }
        val seen = board.seenPlaylistSongs(queueId)
        val inQueue = board.songIds(queueId)
        val new = if (seen == null && link.browseId != null) unloadedTail(songs, inQueue) else songsToAppend(songs, seen, inQueue)
        withoutSwaps(Additions(queueId, new, songs.toSet()), link.key, songs, seen, playlist)
    }

    suspend fun markSeen(additions: Additions) = board.setSeenPlaylistSongs(additions.queueId, additions.seen)

    /** More of an online playlist was loaded into its queue. */
    suspend fun addSeen(queueId: String, songs: List<String>) {
        board.setSeenPlaylistSongs(queueId, (board.seenPlaylistSongs(queueId) ?: return) + songs)
    }

    /**
     * A queue has just been made from playlist [key] with [songs]. Only those are seen: if it was
     * made from the first page of an online playlist, the rest of the playlist follows as additions.
     */
    suspend fun recordStart(queueId: String, key: String?, songs: List<String>) {
        if (isPlaylistKey(key)) board.setSeenPlaylistSongs(queueId, songs.toSet())
    }

    suspend fun load(songIds: List<String>): List<MediaMetadata> = withContext(Dispatchers.IO) {
        database.songsInOrder(songIds)
    }
}
