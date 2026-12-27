/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queue

import com.metrolist.music.db.DatabaseDao
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.toMediaMetadata

/** SQLite on older Android takes at most 999 values in one query. */
private const val SONGS_PER_QUERY = 900

/**
 * FletchTunes (row 277): the songs [ids], in that order. One listed twice comes back twice, and one
 * the database no longer has is left out.
 *
 * Asks for them together, not one by one, so a queue of hundreds loads whole before it plays. A
 * queue is never handed on part-loaded: everything that saves or syncs one takes the player's
 * songs for all of them.
 */
internal suspend fun DatabaseDao.songsInOrder(ids: List<String>): List<MediaMetadata> {
    val found = HashMap<String, MediaMetadata>()
    ids.distinct().chunked(SONGS_PER_QUERY).forEach { some ->
        getSongsByIds(some).forEach { found[it.id] = it.toMediaMetadata() }
    }
    return ids.mapNotNull(found::get)
}
