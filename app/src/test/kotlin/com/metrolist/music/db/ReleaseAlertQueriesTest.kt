/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.db.entities.AlbumArtistMap
import com.metrolist.music.db.entities.AlbumEntity
import com.metrolist.music.db.entities.ArtistEntity
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.PlaylistSongMap
import com.metrolist.music.db.entities.SongAlbumMap
import com.metrolist.music.db.entities.SongArtistMap
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.newreleases.AlbumArtistRow
import com.metrolist.music.newreleases.AlertArtistRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDateTime

/** The two queries behind the release alerts. All names are made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ReleaseAlertQueriesTest {
    private lateinit var database: InternalDatabase

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), InternalDatabase::class.java).build()
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun `artists come with whether they are followed`() =
        runBlocking(Dispatchers.IO) {
            database.dao.insert(ArtistEntity("UCb", "tin comet", cachedPageJson = "{}"))
            database.dao.insert(ArtistEntity("UCa", "Paper Harbour", thumbnailUrl = "t", bookmarkedAt = LocalDateTime.now()))
            database.dao.insert(ArtistEntity("LAc", "Zinc", isLocal = true))
            assertEquals(
                listOf(
                    AlertArtistRow("UCa", "Paper Harbour", "t", followed = true, isLocal = false, isPodcastChannel = false),
                    AlertArtistRow("UCb", "tin comet", null, followed = false, isLocal = false, isPodcastChannel = false),
                    AlertArtistRow("LAc", "Zinc", null, followed = false, isLocal = true, isPodcastChannel = false),
                ),
                database.dao.alertArtistRows().first(),
            )
        }

    @Test
    fun `songs come once per credited artist, from this playlist only, without episodes`() =
        runBlocking(Dispatchers.IO) {
            listOf("UCa", "UCb").forEach { database.dao.insert(ArtistEntity(it, it)) }
            listOf("LP1", "LP2").forEach { database.dao.insert(PlaylistEntity(id = it, name = it)) }
            fun song(id: String, playlist: String, position: Int, vararg artists: String, episode: Boolean = false) {
                database.dao.insert(SongEntity(id = id, title = "Song $id", isEpisode = episode))
                artists.forEachIndexed { index, artist -> database.dao.insert(SongArtistMap(id, artist, index)) }
                database.dao.insert(PlaylistSongMap(playlistId = playlist, songId = id, position = position))
            }
            song("both", "LP1", 0, "UCa", "UCb")
            song("episode", "LP1", 1, "UCa", episode = true)
            song("elsewhere", "LP2", 0, "UCa")
            assertEquals(
                setOf("UCa" to "Song both", "UCb" to "Song both"),
                database.dao.playlistArtistSongs("LP1").first().map { it.artistId to it.title }.toSet(),
            )
        }

    @Test
    fun `albums with two songs in the playlist, and an artist's songs with a year where there is one`() =
        runBlocking(Dispatchers.IO) {
            database.dao.insert(ArtistEntity("UCa", "UCa"))
            database.dao.insert(PlaylistEntity(id = "LP1", name = "LP1"))
            database.dao.insert(AlbumEntity("two", title = "two", year = 1998, songCount = 0, duration = 0))
            listOf("two", "two", "one", "file", "file", null).forEachIndexed { index, album ->
                database.dao.insert(SongEntity(id = "$index", title = "Song $index", albumId = album, isLocal = album == "file"))
                database.dao.insert(SongArtistMap("$index", "UCa", 0))
                database.dao.insert(PlaylistSongMap(playlistId = "LP1", songId = "$index", position = index))
            }
            database.dao.insert(PlaylistSongMap(playlistId = "LP1", songId = "2", position = 9))
            assertEquals(listOf("two"), database.dao.albumsInPlaylist("LP1", 2).first())
            assertEquals(setOf("two" to 1998, "one" to null, "file" to null, null to null), database.dao.librarySongsBy("UCa").map { it.albumId to it.year }.toSet())
        }

    @Test
    fun `albums come with their own artists and the heart, and tracks only where the playlist has one`() =
        runBlocking(Dispatchers.IO) {
            listOf("UCa", "UCguest").forEach { database.dao.insert(ArtistEntity(it, it)) }
            fun album(id: String, songCount: Int, liked: Boolean = false, isLocal: Boolean = false) {
                database.dao.insert(
                    AlbumEntity(id, title = id, songCount = songCount, duration = 0, isLocal = isLocal, bookmarkedAt = if (liked) LocalDateTime.now() else null),
                )
                database.dao.insert(AlbumArtistMap(id, "UCa", 0))
                repeat(songCount) {
                    database.dao.insert(SongEntity(id = "$id-$it", title = "Song $it"))
                    database.dao.insert(SongArtistMap("$id-$it", "UCguest", 0))
                    database.dao.upsert(SongAlbumMap("$id-$it", id, it))
                }
            }
            album("whole", 2)
            album("single", 1)
            album("placeholder", 0)
            album("liked", 0, liked = true)
            album("file", 2, liked = true, isLocal = true)
            database.dao.insert(PlaylistEntity(id = "LP1", name = "LP1"))
            database.dao.insert(PlaylistSongMap(playlistId = "LP1", songId = "whole-0", position = 0))
            assertEquals(
                listOf(AlbumArtistRow("liked", "liked", true, 0, "UCa", "UCa"), AlbumArtistRow("whole", "whole", false, 2, "UCa", "UCa")),
                database.dao.alertAlbumArtists().first(),
            )
            assertEquals(setOf("whole-0", "whole-1"), database.dao.albumTracksInPlaylist("LP1").first().map { it.songId }.toSet())
        }
}
