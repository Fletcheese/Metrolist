/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queue

import com.metrolist.music.db.entities.AlbumEntity
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.QueueEntity
import com.metrolist.music.models.MediaMetadata
import kotlin.math.abs

/*
 * FletchTunes (row 260): the link between a playlist and its queue. Play and Shuffle on a playlist
 * go back to its queue where it was, and a song added to the playlist goes on the end of its queue.
 * An album keeps its queue the same way, except that its songs are never added to or watched.
 *
 * Pure rules, unit-tested on their own (PlaylistLinkTest). QueueBoard and PlaylistQueues apply
 * them to the database, MusicService to the player.
 */

private const val LOCAL_PREFIX = "playlist:"
private const val ONLINE_PREFIX = "yt_playlist:"
private const val WATCH_PREFIX = "yt_watch:"
private const val TITLE_PREFIX = "list:"
private const val ALBUM_PREFIX = "album:"

const val UPLOADED_PLAYLIST_ID = "LP_UPLOADED"

/**
 * A playlist as the source of a queue. [localId] is its row in this device's library and [browseId]
 * its YouTube id, whichever are known. A playlist that is on YouTube is keyed by its YouTube id, so
 * its library page, its online page, the car and the other devices all find the same queue (a
 * library row's own id is random per device); any other is keyed by its library id. Never by title.
 *
 * An album ([albumId]) is keyed by its YouTube album id, which is also its id in the library. Its
 * [browseId] is the id of its song list ("OLAK5uy_"), if known.
 */
data class PlaylistLink(val localId: String?, val browseId: String?, val title: String?, val albumId: String? = null) {
    val key: String =
        when {
            albumId != null -> ALBUM_PREFIX + albumId
            browseId != null -> ONLINE_PREFIX + browseId
            else -> LOCAL_PREFIX + localId
        }

    /** Every key this playlist's queue may have been saved under, [key] included. */
    val keys: Set<String> =
        buildSet {
            add(key)
            if (localId != null) add(LOCAL_PREFIX + localId)
            if (browseId != null) {
                if (albumId == null) add(ONLINE_PREFIX + "VL" + browseId)
                add(WATCH_PREFIX + browseId)
            }
        }

    companion object {
        fun of(playlist: PlaylistEntity) = local(playlist.id, playlist.browseId, playlist.name)

        fun local(id: String, browseId: String?, title: String?) = PlaylistLink(id, linkableBrowseId(browseId), title)

        /** Null for what is not a fixed playlist (a mix or radio, a podcast feed): those start as they always have. */
        fun online(id: String?, title: String?): PlaylistLink? = linkableBrowseId(id)?.let { PlaylistLink(null, it, title) }

        /** A list in a shared link. An album's list is not a playlist: its album has to be looked up for [album]. */
        fun shared(id: String?): PlaylistLink? = online(id, null)?.takeUnless { isAlbumList(id) }

        fun of(row: AlbumEntity) = album(row.id, row.playlistId, row.title)

        /** Album [id], in the library or online. [listId]: its song list, if known. */
        fun album(id: String, listId: String?, title: String?) =
            PlaylistLink(null, listId?.takeIf { it.isNotBlank() }, title, albumId = id)

        /** The Liked, Downloaded and Uploaded lists, which have no playlist row. */
        fun auto(id: String, title: String?) = PlaylistLink(id, null, title)
    }
}

/**
 * [id] without YouTube's "VL" browse prefix, or null if it is a mix, a radio, a podcast or a feed.
 * YouTube Music's own curated playlists are "RDCLAK", the only "RD" ids that are fixed playlists.
 */
fun linkableBrowseId(id: String?): String? {
    val bare = id?.trim()?.removePrefix("VL").orEmpty()
    return bare.takeIf {
        it.isNotEmpty() && (!it.startsWith("RD") || it.startsWith("RDCLAK")) &&
            !it.startsWith("MPSP") && !PodcastQueue.isFeedPlaylist(it)
    }
}

/** True if [sourceKey] names a playlist by id. */
fun isPlaylistKey(sourceKey: String?): Boolean =
    sourceKey != null && (sourceKey.startsWith(LOCAL_PREFIX) || sourceKey.startsWith(ONLINE_PREFIX))

/** True if [sourceKey] names an album by id. */
fun isAlbumKey(sourceKey: String?): Boolean = sourceKey != null && sourceKey.startsWith(ALBUM_PREFIX)

/** The YouTube album id in an "album:" key. */
fun albumIdOf(sourceKey: String): String? =
    sourceKey.takeIf { it.startsWith(ALBUM_PREFIX) }?.removePrefix(ALBUM_PREFIX)?.takeIf { it.isNotBlank() }

/** True if the playlist [id] of a link is an album's song list. */
fun isAlbumList(id: String?): Boolean = id?.trim()?.removePrefix("VL")?.startsWith("OLAK5uy_") == true

/** The library id in a "playlist:" key. */
fun localIdOf(sourceKey: String): String? =
    sourceKey.takeIf { it.startsWith(LOCAL_PREFIX) }?.removePrefix(LOCAL_PREFIX)

/** The YouTube id in a "yt_playlist:" key. */
fun browseIdOf(sourceKey: String): String? =
    sourceKey.takeIf { it.startsWith(ONLINE_PREFIX) }?.removePrefix(ONLINE_PREFIX)?.removePrefix("VL")

/** True if [queue] was made before row 260 from a list called [title]: Play kept the title as its key, Shuffle no key. */
fun hasLegacyTitle(queue: QueueEntity, title: String?): Boolean =
    !title.isNullOrBlank() && queue.id != PodcastQueue.ID &&
        (queue.sourceKey == TITLE_PREFIX + title || (queue.sourceKey == null && queue.title == title))

/**
 * The queue linked to [link], or null if there is none. A queue archived by hand never counts; one
 * the weekly sweep archived does. Failing one with the playlist's own key, a queue from before row
 * 260 is taken by its title, only when [titleIsUnique] (no other playlist has the name) and
 * [isFromPlaylist] confirms its songs are the playlist's. Among several, a queue still in the list
 * beats an archived one, then the most recently played wins.
 */
suspend fun chooseLinkedQueue(
    queues: List<QueueEntity>,
    link: PlaylistLink,
    handArchived: Set<String>,
    titleIsUnique: Boolean,
    isFromPlaylist: suspend (QueueEntity) -> Boolean,
): QueueEntity? {
    val best = queues
        .filter { it.id !in handArchived && it.id != PodcastQueue.ID }
        .sortedWith(compareBy<QueueEntity> { it.archived }.thenByDescending { it.lastPlayedAt })
    best.firstOrNull { it.sourceKey in link.keys }?.let { return it }
    if (!titleIsUnique) return null
    for (queue in best) if (hasLegacyTitle(queue, link.title) && isFromPlaylist(queue)) return queue
    return null
}

/** True if at least half of a queue's songs are the playlist's: enough to say the queue came from it. */
fun songsAreFromPlaylist(queueSongs: List<String>, playlistSongs: Collection<String>): Boolean {
    if (queueSongs.isEmpty() || playlistSongs.isEmpty()) return false
    val inPlaylist = playlistSongs.toHashSet()
    return queueSongs.count { it in inPlaylist } * 2 >= queueSongs.size
}

/**
 * True if a queue was certainly made from an album: it starts with every one of the album's songs,
 * in any order. Only suggestions that played after the album may follow. [albumSongs] must be the
 * whole album.
 */
fun songsAreTheAlbums(queueSongs: List<String>, albumSongs: Collection<String>): Boolean {
    val album = albumSongs.toSet()
    return album.isNotEmpty() && queueSongs.take(album.size).toSet() == album
}

/**
 * The songs added to a playlist since its queue last looked: in [playlistSongs], not in [seen] and
 * not in the queue already. Null [seen] (first look, or the playlist's first full sync) adds
 * nothing. A re-sync that clears and rewrites the playlist adds nothing either, and a song taken
 * out of the queue by hand is not put back, because both were seen before.
 */
fun songsToAppend(playlistSongs: List<String>, seen: Set<String>?, queueSongs: Collection<String>): List<String> {
    if (seen == null) return emptyList()
    val inQueue = queueSongs.toHashSet()
    return playlistSongs.distinct().filter { it !in seen && it !in inQueue }
}

/**
 * Of the songs to append ([added]), those that only stand in for one that has gone from the playlist
 * ([gone]): YouTube now lists the same recording under another id. The queue has it already, or it
 * was taken out by hand, so adding it would be a repeat. Same title, same artists and nearly the
 * same length, all known on both sides, and both explicit or both not; a live version or a remaster
 * is another song. Each song that has gone accounts for one new one.
 */
fun swappedSongs(added: List<MediaMetadata>, gone: List<MediaMetadata>): Set<String> {
    val left = gone.toMutableList()
    return added.filterTo(ArrayList()) { new ->
        val match = left.filter { it.isSameRecording(new) }.minByOrNull { abs(it.duration - new.duration) }
        match != null && left.remove(match)
    }.mapTo(HashSet()) { it.id }
}

private fun MediaMetadata.isSameRecording(other: MediaMetadata): Boolean =
    duration > 0 && other.duration > 0 && abs(duration - other.duration) <= SAME_RECORDING_SECONDS &&
        explicit == other.explicit && artists.isNotEmpty() && artistNames() == other.artistNames() &&
        title.isNotBlank() && title.plain() == other.title.plain()

private fun MediaMetadata.artistNames() = artists.mapTo(HashSet()) { it.name.plain() }

private fun String.plain() = trim().lowercase().replace(SPACES, " ")

private val SPACES = Regex("\\s+")

/** Two releases of one recording differ by a few seconds of silence. */
private const val SAME_RECORDING_SECONDS = 5

/**
 * What the queue has seen of the playlist from now on. A song taken out of the playlist is
 * forgotten, so adding it again counts as an addition; a playlist found empty (cleared before a
 * sign-out or a re-sync) forgets nothing, so filling it again does not flood the queue. Null while
 * the playlist has never had a song.
 */
fun seenAfter(playlistSongs: List<String>, seen: Set<String>?): Set<String>? =
    if (playlistSongs.isEmpty()) seen else playlistSongs.toSet()

/**
 * For an online playlist's queue from before row 260, which may hold only the pages played so far:
 * the playlist's songs after the last one the queue has. Songs missing from the middle were taken
 * out by hand and stay out.
 */
fun unloadedTail(playlistSongs: List<String>, queueSongs: Collection<String>): List<String> {
    val inQueue = queueSongs.toHashSet()
    val last = playlistSongs.indexOfLast { it in inQueue }
    return if (last < 0) emptyList() else playlistSongs.drop(last + 1).distinct()
}

/** How to load a linked queue: see [planLinkedStart]. */
data class LinkedStart(
    /** Positions in the saved (play order) song list, in the order to load them. */
    val order: List<Int>,
    val index: Int,
    val positionMs: Long,
    /** The queue leaves shuffle, its real order being the loaded one. */
    val unshuffled: Boolean = false,
)

/**
 * Where a linked queue starts. Play and Shuffle ([tappedSongId] null) keep its saved song and
 * position. A tapped song starts from its beginning with shuffle off, as a tap always has, in the
 * queue's real order ([shuffleOrder], see QueueBoard.savedShuffleOrder), unless [keepShuffle]
 * ("persistent shuffle" is on). Null if the queue is empty or the tapped song is not in it.
 */
fun planLinkedStart(
    songs: List<String>,
    currentIndex: Int,
    positionMs: Long,
    shuffleOrder: List<Int>?,
    tappedSongId: String? = null,
    keepShuffle: Boolean = false,
): LinkedStart? {
    if (songs.isEmpty()) return null
    val saved = songs.indices.toList()
    if (tappedSongId == null) return LinkedStart(saved, currentIndex.coerceIn(songs.indices), positionMs)
    val unshuffle = shuffleOrder != null && !keepShuffle
    val order = if (shuffleOrder != null && unshuffle) saved.sortedBy { shuffleOrder[it] } else saved
    val index = order.indexOfFirst { songs[it] == tappedSongId }
    return if (index < 0) null else LinkedStart(order, index, 0L, unshuffled = unshuffle)
}
