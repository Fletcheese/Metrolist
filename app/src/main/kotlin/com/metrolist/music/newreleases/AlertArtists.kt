/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import android.content.res.Resources
import com.metrolist.music.R
import com.metrolist.music.extensions.matchesNormalizedQuery
import com.metrolist.music.extensions.normalizeForSearch

/** What the rules need of an artist's row, without the artist page stored in it. */
data class AlertArtistRow(
    val id: String,
    val name: String,
    val thumbnailUrl: String?,
    val followed: Boolean,
    val isLocal: Boolean,
    val isPodcastChannel: Boolean,
)

/** One artist of one song in the playlist, once per place the song has in it. */
data class PlaylistArtistSong(val artistId: String, val songId: String, val title: String)

enum class AlertState { ON, NOT_CHECKABLE, MUTED, OFF }

/** FletchTunes (row 280): whether an artist's new releases raise an alert, and the counts that decide it. */
data class ArtistAlert(
    val artist: AlertArtistRow,
    val songs: Int = 0,
    val added: Boolean = false,
    val muted: Boolean = false,
) {
    val id get() = artist.id

    /** Only a YouTube Music artist page lists releases. Local and uploaded artists have none. */
    val checkable get() = id.startsWith("UC") && !artist.isLocal && !artist.isPodcastChannel

    val qualifies get() = artist.followed || added || songs >= MIN_SONGS

    val state
        get() =
            when {
                muted -> AlertState.MUTED
                !qualifies -> AlertState.OFF
                checkable -> AlertState.ON
                else -> AlertState.NOT_CHECKABLE
            }

    /** Why, in plain words with the counts: "Not followed. 4 songs in Songs I like (3 needed)." */
    fun reason(texts: Texts, playlist: String?): String =
        buildList {
            if (muted) add(texts.string(R.string.release_alert_muted))
            if (artist.followed) add(texts.string(R.string.release_alert_followed))
            if (added) add(texts.string(R.string.release_alert_added))
            if (!artist.followed && !added) add(texts.string(R.string.release_alert_not_followed))
            if (playlist != null) {
                val needed = !artist.followed && !added
                add(
                    when {
                        songs == 0 && needed -> texts.string(R.string.release_alert_no_songs_needed, playlist, MIN_SONGS)
                        songs == 0 -> texts.string(R.string.release_alert_no_songs, playlist)
                        needed -> texts.plural(R.plurals.release_alert_songs_needed, songs, songs, playlist, MIN_SONGS)
                        else -> texts.plural(R.plurals.release_alert_songs, songs, songs, playlist)
                    },
                )
            }
            if (artist.isPodcastChannel) {
                add(texts.string(R.string.release_alert_podcast_channel))
            } else if (!checkable) {
                add(texts.string(R.string.release_alert_no_page))
            }
        }.joinToString(" ")

    companion object {
        const val MIN_SONGS = 3
    }
}

/** Every artist the app knows. [playlist] is the name of the one counted, or null if there is none. */
data class AlertArtists(val playlist: String?, val artists: List<ArtistAlert>) {
    private val byId by lazy { artists.associateBy { it.id } }

    operator fun get(id: String): ArtistAlert? = byId[id]

    /**
     * The artists by state, those that alert first, most songs first. With a [search] all artists
     * that match; without one, those not on the list show only if they have a song in the playlist.
     */
    fun sections(search: String = ""): List<Pair<AlertState, List<ArtistAlert>>> {
        val query = search.normalizeForSearch()
        return artists
            .filter {
                if (query.isBlank()) it.state != AlertState.OFF || it.songs > 0 else matchesNormalizedQuery(query, it.artist.name)
            }.sortedWith(compareByDescending<ArtistAlert> { it.songs }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.artist.name })
            .groupBy { it.state }
            .toSortedMap()
            .toList()
    }

    companion object {
        /** [muted] and [added] are his own choices, artist id to name: an artist without a row is still listed. */
        fun of(
            rows: List<AlertArtistRow>,
            playlist: String?,
            songs: List<PlaylistArtistSong>,
            muted: Map<String, String>,
            added: Map<String, String>,
        ): AlertArtists {
            val counts = songs.groupBy { it.artistId }.mapValues { (_, songs) -> distinctSongs(songs) }
            val known = rows.mapTo(HashSet()) { it.id }
            val withoutRow =
                (added + muted).filterKeys { it !in known }.map { (id, name) ->
                    AlertArtistRow(id, name, null, followed = false, isLocal = false, isPodcastChannel = false)
                }
            return AlertArtists(
                playlist,
                (rows + withoutRow).map {
                    ArtistAlert(it, counts[it.id] ?: 0, added = it.id in added, muted = it.id in muted)
                },
            )
        }

        /** The playlist holds repeats, and the same song as both audio and video: each counts once. */
        private fun distinctSongs(songs: List<PlaylistArtistSong>): Int =
            songs.distinctBy { it.songId }.distinctBy { it.title.trim().lowercase() }.size
    }
}

/** The app's strings, behind an interface so that tests can read the real ones. */
interface Texts {
    fun string(id: Int, vararg args: Any): String

    fun plural(id: Int, count: Int, vararg args: Any): String
}

class ResourceTexts(private val resources: Resources) : Texts {
    override fun string(id: Int, vararg args: Any): String = resources.getString(id, *args)

    override fun plural(id: Int, count: Int, vararg args: Any): String = resources.getQuantityString(id, count, *args)
}
