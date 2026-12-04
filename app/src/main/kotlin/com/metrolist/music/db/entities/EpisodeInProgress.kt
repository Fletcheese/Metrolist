/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.db.entities

/**
 * FletchTunes Continue listening: an episode with a saved local position, and when FletchTunes
 * last logged a listen of it (the newest listen-history event, epoch ms), if it ever did.
 */
data class EpisodeInProgress(
    val id: String,
    val title: String,
    val thumbnailUrl: String?,
    val albumName: String?,
    val artistId: String?,
    val artistName: String?,
    val duration: Int,
    val playbackPosition: Long?,
    val lastPlayed: Long?,
)
