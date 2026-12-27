/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import kotlinx.serialization.Serializable
import java.io.File

@Serializable
data class ListedTrack(val id: String, val title: String)

/** An album's own artists and its tracks. No tracks means it could not be read, and is not asked for again. */
@Serializable
data class AlbumList(
    val title: String,
    val artists: List<ReleaseArtist>,
    val tracks: List<ListedTrack>,
    val readAt: Long,
)

/**
 * FletchTunes (row 280): the track lists of albums he likes at least two songs of, to see which he
 * likes every song of. The library only has those of albums he opened. Each is read once.
 */
@Serializable
data class AlbumLists(val albums: Map<String, AlbumList> = emptyMap()) {
    /** Those still to read in the round that began at [roundStartedAt], a few a day. */
    fun due(wanted: List<String>, roundStartedAt: Long): List<String> {
        val today = albums.values.count { it.readAt >= roundStartedAt }
        return wanted.filter { it !in albums }.take((MAX_PER_ROUND - today).coerceAtLeast(0))
    }

    companion object {
        /** Two requests each. */
        const val MAX_PER_ROUND = 10
    }
}

class AlbumListStore(file: File) : JsonFile<AlbumLists>(file, AlbumLists.serializer(), AlbumLists())

/** Reads what is due. Anything other than one album that cannot be read ends it until the next round. */
class AlbumListReader(
    private val store: AlbumListStore,
    private val fetch: suspend (albumId: String) -> Result<AlbumList>,
    private val pause: suspend () -> Unit,
    private val clock: () -> Long,
) {
    /** How many were read. */
    suspend fun run(wanted: List<String>, roundStartedAt: Long): Int {
        var read = 0
        for (albumId in store.load().due(wanted, roundStartedAt)) {
            pause()
            val result = fetch(albumId)
            val error = result.exceptionOrNull()
            if (error != null && !isAboutOnePage(error)) break
            val list = result.getOrNull() ?: AlbumList("", emptyList(), emptyList(), 0)
            if (!store.update { it.copy(albums = it.albums + (albumId to list.copy(readAt = clock()))) }) break
            read++
        }
        return read
    }
}
