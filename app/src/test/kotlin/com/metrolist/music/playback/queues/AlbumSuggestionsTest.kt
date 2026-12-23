package com.metrolist.music.playback.queues

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.innertube.models.Album
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.innertube.pages.NextResult
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.entities.AlbumEntity
import com.metrolist.music.db.entities.AlbumWithSongs
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.queue.PlaylistLink
import com.metrolist.music.playback.queue.PlaylistQueues
import com.metrolist.music.playback.queue.QueueBoard
import com.metrolist.music.playback.queue.SingleSongs
import com.metrolist.music.playback.queue.albumIdOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/** A saved album queue is still followed by Autoplay suggestions, however it was opened. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AlbumSuggestionsTest {
    private val album = AlbumEntity(id = "MPREb_1", playlistId = "OLAK5uy_1", title = "Night Drive", songCount = 2, duration = 200)
    private val link = PlaylistLink.of(album)

    private fun song(id: String, albumId: String? = null) =
        SongItem(id = id, title = id, artists = emptyList(), album = albumId?.let { Album(name = it, id = it) }, thumbnail = "")

    private fun metadata(vararg ids: String) =
        ids.map { MediaMetadata(id = it, title = it, artists = emptyList(), duration = 100) }

    /** YouTube, answering with [pages] in turn and keeping what it was asked. */
    private inner class Pages(vararg pages: NextResult) {
        val asked = mutableListOf<Pair<String?, String?>>()
        private val left = pages.toMutableList()
        var offline = false

        fun source() =
            AlbumSuggestions(album.id, findSongList = { "OLAK5uy_of_$it" }) { endpoint, continuation ->
                if (offline) throw IOException("offline")
                asked += endpoint.playlistId to continuation
                left.removeAt(0)
            }
    }

    private fun page(vararg items: SongItem, automixAt: Int? = null, next: String? = null, list: String = "RDAMPL") =
        NextResult(
            items = items.toList(),
            continuation = next,
            endpoint = WatchEndpoint(playlistId = list),
            automixStartIndex = automixAt,
        )

    @Test
    fun `only what follows the album is suggested, and its later pages follow that`() = runBlocking {
        val youTube =
            Pages(
                page(song("a", album.id), song("b", album.id), song("s1", "MPREb_2"), song("s2"), automixAt = 2, next = "more"),
                page(song("s3"), song("a", album.id)),
            )
        val source = youTube.source()
        assertTrue(source.nextPagesAreSuggestions())
        assertTrue(source.getInitialStatus().items.isEmpty())
        assertTrue(youTube.asked.isEmpty())

        assertEquals(listOf("s1", "s2"), source.nextPage().map { it.mediaId })
        assertTrue(source.hasNextPage())
        // The album's own song is not suggested after the album, even deep in the radio.
        assertEquals(listOf("s3"), source.nextPage().map { it.mediaId })
        assertFalse(source.hasNextPage())
        assertEquals(listOf("OLAK5uy_of_MPREb_1" to null, "RDAMPL" to "more"), youTube.asked)
    }

    @Test
    fun `songs before the automix are the album's, whatever album they name`() = runBlocking {
        val source = Pages(page(song("a"), song("b", "MPREb_single"), song("s1"), automixAt = 2)).source()
        assertEquals(listOf("s1"), source.nextPage().map { it.mediaId })
    }

    @Test
    fun `a page that is all album is passed over`() = runBlocking {
        val youTube = Pages(page(song("a", album.id), next = "2"), page(song("b", album.id), next = "3"), page(song("s1")))
        assertEquals(listOf("s1"), youTube.source().nextPage().map { it.mediaId })
        assertEquals(3, youTube.asked.size)
    }

    @Test
    fun `an album nothing follows ends`() = runBlocking {
        val source = Pages(page(song("a", album.id))).source()
        assertTrue(source.nextPage().isEmpty())
        assertFalse(source.hasNextPage())
    }

    @Test
    fun `a first page that failed offline is asked for again`() = runBlocking {
        val youTube = Pages(page(song("s1")))
        val source = youTube.source()
        youTube.offline = true
        assertTrue(runCatching { source.nextPage() }.isFailure)
        assertTrue(source.hasNextPage())
        youTube.offline = false
        assertEquals(listOf("s1"), source.nextPage().map { it.mediaId })
    }

    @Test
    fun `every way of opening a saved album queue finds what follows it`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, InternalDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val board = QueueBoard(database.queueDao, database.dao, scope, context)
            val id = board.startQueue(link.key, album.title, metadata("a", "b"))
            board.recordPlaybackState(id, 1, "b", 42_000L)
            val keys =
                listOf(
                    // A tile, a page, a link, the car.
                    PlaylistQueues(board, database.dao).find(link)!!.sourceKey,
                    // The Queues tab, Play from beginning, a synced copy.
                    board.queueFlow(id).first()!!.sourceKey,
                    // Reopening the app.
                    board.mostRecentQueue()!!.first.sourceKey,
                )
            for (key in keys) {
                val saved = ListQueue(title = album.title, items = metadata("a", "b").map { it.toMediaItem() }, startIndex = 1, sourceKey = key)
                assertFalse(saved.nextPagesAreSuggestions())
                // They stay out of the queue itself: its songs are the album's.
                assertTrue(saved.getInitialStatus().suggestions.isEmpty())
                assertTrue(suggestionsAfter(saved, saved.queueSourceKey) is AlbumSuggestions)
            }
        } finally {
            scope.cancel()
            database.close()
        }
    }

    @Test
    fun `a source with its own suggestions keeps them`() {
        val radio = LocalAlbumRadio(AlbumWithSongs(album = album, artists = emptyList(), songs = emptyList()))
        assertSame(radio, suggestionsAfter(radio, link.key))
    }

    @Test
    fun `playlists, single songs and made-up queues are followed by nothing, as on a first play`() {
        val list = ListQueue(title = "Mix", items = emptyList())
        for (key in listOf("playlist:LP1", "yt_playlist:PL1", "list:Mix", "yt_watch:abc", "album:", SingleSongs.ID, null)) {
            assertNull(suggestionsAfter(list, key))
        }
        assertNull(albumIdOf("playlist:LP1"))
        assertEquals("MPREb_1", albumIdOf(link.key))
    }
}
