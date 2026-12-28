/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import android.content.res.Resources
import com.metrolist.music.R
import com.metrolist.music.extensions.matchesNormalizedQuery
import com.metrolist.music.extensions.normalizeForSearch
import com.metrolist.music.playback.MyMusic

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

/** One of an album's own artists. [songCount] is 0 if its track list was never read. */
data class AlbumArtistRow(
    val albumId: String,
    val title: String,
    val liked: Boolean,
    val songCount: Int,
    val artistId: String,
    val artistName: String,
)

data class AlbumTrack(val albumId: String, val songId: String, val title: String)

enum class AlertState { ON, NOT_CHECKABLE, MUTED, OFF }

/** FletchTunes (row 280): whether an artist's new releases raise an alert, and the counts that decide it. */
data class ArtistAlert(
    val artist: AlertArtistRow,
    val songs: Int = 0,
    val choice: Choice = Choice.AUTO,
    /** How many songs are enough. He sets it, for all devices. */
    val minSongs: Int = MIN_SONGS,
    val albums: ArtistAlbums = ArtistAlbums(),
) {
    val id get() = artist.id
    val muted get() = choice == Choice.MUTED
    val added get() = choice == Choice.ALWAYS

    /** Only a YouTube Music artist page lists releases. Local and uploaded artists have none. */
    val checkable get() = id.startsWith("UC") && !artist.isLocal && !artist.isPodcastChannel

    /** On the list without him having to say so. */
    val hasReasons get() = artist.followed || albums.any || songs >= minSongs

    val qualifies get() = added || hasReasons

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
            if (albums.liked > 0) {
                add(texts.plural(R.plurals.release_alert_albums_liked, albums.liked, albums.liked, named(texts, albums.liked, albums.likedNames)))
            }
            if (albums.whole > 0) {
                val names = named(texts, albums.whole, albums.wholeNames)
                add(texts.plural(R.plurals.release_alert_albums_whole, albums.whole, albums.whole, names, playlist ?: MyMusic.DEFAULT_NAME))
            }
            if (playlist != null) {
                val needed = !artist.followed && !added && !albums.any
                add(
                    when {
                        songs == 0 && needed -> texts.string(R.string.release_alert_no_songs_needed, playlist, minSongs)
                        songs == 0 -> texts.string(R.string.release_alert_no_songs, playlist)
                        needed -> texts.plural(R.plurals.release_alert_songs_needed, songs, songs, playlist, minSongs)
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

    private fun named(texts: Texts, count: Int, names: List<String>): String {
        val more = count - names.size
        val shown = names.joinToString()
        return if (more > 0) texts.string(R.string.release_alert_albums_more, shown, more) else shown
    }

    companion object {
        /** Until he sets another number. */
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
        /**
         * This device's library with the shared [list] over it. The list already has the highest
         * count of all devices, so a library that is empty or behind changes nothing here.
         */
        fun of(library: AlertLibrary, list: ReleaseList): AlertArtists {
            val counts = library.songCounts
            val rows = library.rows.associateByTo(LinkedHashMap()) { it.id }
            (list.names.keys - rows.keys).forEach { id ->
                val artist = list.artists[id]
                rows[id] =
                    AlertArtistRow(
                        id,
                        list.names.getValue(id),
                        library.photos[id],
                        followed = false,
                        isLocal = false,
                        isPodcastChannel = artist?.podcast == true,
                    )
            }
            return AlertArtists(
                library.playlist ?: list.devices.filter { it.playlist != null }.maxByOrNull { it.reportedAt }?.playlist,
                rows.values.map { row ->
                    val shared = list.artists[row.id]
                    ArtistAlert(
                        row.copy(followed = row.followed || shared?.followed == true, thumbnailUrl = row.thumbnailUrl ?: shared?.thumbnail),
                        maxOf(counts[row.id] ?: 0, shared?.songs ?: 0),
                        list.choices[row.id] ?: Choice.AUTO,
                        list.minSongs,
                        (library.albums[row.id] ?: ArtistAlbums()).or(shared?.albums ?: ArtistAlbums()),
                    )
                },
            )
        }
    }
}

/** What this device's own library says: its artists, and the songs of the playlist that counts. */
data class AlertLibrary(
    val rows: List<AlertArtistRow>,
    val playlist: String?,
    val songs: List<PlaylistArtistSong>,
    val albumArtists: List<AlbumArtistRow> = emptyList(),
    val albumTracks: List<AlbumTrack> = emptyList(),
    /** Albums that two or more songs of the playlist are from. */
    val albumsInPlaylist: List<String> = emptyList(),
    /** Photos the release check came across, by artist. */
    val photos: Map<String, String> = emptyMap(),
) {
    val songCounts: Map<String, Int> by lazy { songs.groupBy { it.artistId }.mapValues { (_, songs) -> distinctSongs(songs) } }

    /** Whole albums he likes, by the albums' own artists. */
    val albums: Map<String, ArtistAlbums> by lazy {
        val whole = albumArtists.groupBy { it.albumId }.filterValues { !it.first().liked && isAllInPlaylist(it) }.keys
        albumArtists
            .filter { (it.liked || it.albumId in whole) && !it.isCompilation }
            .groupBy { it.artistId }
            .mapValues { (_, rows) ->
                val (liked, rest) = rows.distinctBy { it.albumId }.partition { it.liked }
                ArtistAlbums(
                    liked.size,
                    rest.size,
                    liked.map { it.title }.take(ArtistAlbums.MAX_NAMES),
                    rest.map { it.title }.take(ArtistAlbums.MAX_NAMES),
                )
            }
    }

    /** Of [albumsInPlaylist], those whose track list decides something and is not in the library. */
    val unread: List<String> by lazy {
        val settled = albumArtists.filter { it.liked || isComplete(it) }.mapTo(HashSet()) { it.albumId }
        albumsInPlaylist.filter { it !in settled && ReleaseListSync.ID.matches(it) }
    }

    /** With the check's [photos] for the artists that have none. They go to the other devices in the [report]. */
    fun withPhotos(photos: Map<String, String>): AlertLibrary =
        copy(rows = rows.map { if (it.thumbnailUrl == null) it.copy(thumbnailUrl = photos[it.id]) else it }, photos = photos)

    /** With the track lists read for it where the library has none. */
    fun with(lists: AlbumLists): AlertLibrary {
        val read = unread.mapNotNull { id -> lists.albums[id]?.takeIf { it.tracks.isNotEmpty() }?.let { id to it } }.toMap()
        if (read.isEmpty()) return this
        val known = rows.mapTo(HashSet()) { it.id }
        return copy(
            rows =
                rows +
                    read.values.flatMap { it.artists }.distinctBy { it.id }.filter { it.id !in known }.map {
                        AlertArtistRow(it.id, it.name, null, followed = false, isLocal = false, isPodcastChannel = false)
                    },
            albumArtists =
                albumArtists.filter { it.albumId !in read } +
                    read.flatMap { (id, album) ->
                        album.artists.map { AlbumArtistRow(id, album.title, liked = false, album.tracks.size, it.id, it.name) }
                    },
            albumTracks =
                albumTracks.filter { it.albumId !in read } +
                    read.flatMap { (id, album) -> album.tracks.map { AlbumTrack(id, it.id, it.title) } },
        )
    }

    private fun isComplete(album: AlbumArtistRow) = album.songCount > 0 && tracks[album.albumId].orEmpty().size >= album.songCount

    private val tracks by lazy { albumTracks.groupBy { it.albumId } }
    private val songIds by lazy { songs.mapTo(HashSet()) { it.songId } }
    private val titlesBy by lazy { songs.groupBy({ it.artistId }, { it.title.trim().lowercase() }).mapValues { it.value.toSet() } }

    /** Every song of the album. The playlist may hold one as its video, which has another id but the same title and artist. */
    private fun isAllInPlaylist(album: List<AlbumArtistRow>): Boolean {
        val songCount = album.first().songCount
        val listed = tracks[album.first().albumId].orEmpty()
        // Until the album has been opened once, only some of its songs may be known.
        if (songCount < 2 || listed.size < songCount) return false
        return listed.all { track ->
            track.songId in songIds || album.any { track.title.trim().lowercase() in titlesBy[it.artistId].orEmpty() }
        }
    }

    /** "Various Artists" is nobody, and those on its tracks are not the album's artists. */
    private val AlbumArtistRow.isCompilation get() = artistName.trim().lowercase() in setOf("various artists", "various")

    /** For the other devices. Local files have no artist they could know. */
    fun report(): LibraryReport =
        LibraryReport(
            playlist,
            rows
                .filter { !it.isLocal && !it.id.startsWith("LA") && ReleaseListSync.ID.matches(it.id) }
                .map { ReportedArtist(it.id, it.name, it.thumbnailUrl, it.isPodcastChannel, it.followed, songCounts[it.id] ?: 0, albums[it.id] ?: ArtistAlbums()) }
                .filter { it.followed || it.songs > 0 || it.albums.any }
                .take(MAX_REPORTED),
        )

    private companion object {
        /** What the server takes in one report. */
        const val MAX_REPORTED = 3000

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
