package com.metrolist.music.playback.queue

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.entities.AlbumEntity
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.QueueEntity
import com.metrolist.music.db.entities.SongAlbumMap
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.queue.sync.RemoteQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An album keeps its queue, against a real (in-memory) database and QueueBoard. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AlbumQueuesTest {
    /** One device. */
    private class Device(context: Context) {
        val database = Room.inMemoryDatabaseBuilder(context, InternalDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val board = QueueBoard(database.queueDao, database.dao, scope, context)
        val links = PlaylistQueues(board, database.dao)

        fun close() {
            scope.cancel()
            database.close()
        }
    }

    private lateinit var here: Device
    private lateinit var there: Device

    private val album = AlbumEntity(id = "MPREb_1", playlistId = "OLAK5uy_1", title = "Night Drive", songCount = 3, duration = 300)
    private val link = PlaylistLink.of(album)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        here = Device(context)
        there = Device(context)
    }

    @After
    fun tearDown() {
        here.close()
        there.close()
    }

    private fun songs(vararg ids: String) =
        ids.map { MediaMetadata(id = it, title = it, artists = emptyList(), duration = 100) }

    private suspend fun add(album: AlbumEntity, vararg ids: String) = withContext(Dispatchers.IO) {
        here.database.dao.insert(album)
        ids.forEachIndexed { index, id ->
            here.database.dao.insert(SongEntity(id = id, title = id))
            here.database.dao.insert(SongAlbumMap(songId = id, albumId = album.id, index = index))
        }
    }

    private suspend fun queue(id: String): QueueEntity = here.database.queueDao.getQueueOnce(id)!!

    // --- One key per album ---

    @Test
    fun `the library, the online page, the car and a shared link share a key`() {
        assertEquals("album:MPREb_1", link.key)
        assertEquals(link.key, PlaylistLink.album("MPREb_1", "OLAK5uy_1", "Night Drive (Deluxe)").key)
        // A tile built from a library row may not know the album's song list.
        assertEquals(link.key, PlaylistLink.album("MPREb_1", "", "Night Drive").key)
        assertEquals(link.key, PlaylistLink.album("MPREb_1", null, null).key)
        assertNotEquals(link.key, PlaylistLink.album("MPREb_2", null, "Night Drive").key)
        assertTrue(isAlbumList("OLAK5uy_1"))
        assertFalse(isAlbumList("PL1"))
        assertFalse(isAlbumList(null))
    }

    @Test
    fun `a half-played album is found again with its song and position`() = runBlocking {
        val id = here.board.startQueue(link.key, "Night Drive", songs("a", "b", "c"))
        here.board.recordPlaybackState(id, 1, "b", 42_000L)
        // Not in the library at all: the key is enough.
        val found = here.links.find(PlaylistLink.album("MPREb_1", null, "Renamed"))!!
        assertEquals(id, found.id)
        val start = planLinkedStart(here.board.songIds(id), found.currentIndex, found.positionMs, null)!!
        assertEquals(1 to 42_000L, start.index to start.positionMs)
        // A tapped song starts from its beginning in the same queue.
        val tapped = planLinkedStart(here.board.songIds(id), found.currentIndex, found.positionMs, null, tappedSongId = "c")!!
        assertEquals(2 to 0L, tapped.index to tapped.positionMs)
    }

    @Test
    fun `a finished album starts from its first song`() = runBlocking {
        val id = here.board.startQueue(link.key, "Night Drive", songs("a", "b", "c"))
        here.board.recordPlaybackState(id, 2, "c", 99_000L)
        // What restartQueueAtEnd leaves behind when a queue plays out (QueueEndTest).
        here.board.recordPlaybackState(id, 0, "a", 0L)
        val found = here.links.find(link)!!
        val start = planLinkedStart(here.board.songIds(id), found.currentIndex, found.positionMs, null)!!
        assertEquals(0 to 0L, start.index to start.positionMs)
    }

    @Test
    fun `a queue made from a shared link of the album becomes the album's`() = runBlocking {
        val id = here.board.startQueue("yt_watch:OLAK5uy_1", "Night Drive", songs("a", "b", "c"))
        assertEquals(id, here.links.find(link)?.id)
        assertEquals(link.key, queue(id).sourceKey)
    }

    @Test
    fun `an album queue archived by hand is left alone`() = runBlocking {
        val id = here.board.startQueue(link.key, "Night Drive", songs("a"))
        here.board.archive(id)
        assertNull(here.links.find(link))
    }

    // --- Queues from before albums had keys ---

    @Test
    fun `an old queue with the album's title and all its songs is linked, once`() = runBlocking {
        add(album, "a", "b", "c")
        // Play kept no key; the album menu's Play kept the title. Radio may have played on after the album.
        val played = here.board.startQueue(null, "Night Drive", songs("a", "b", "c", "radio1", "radio2"))
        assertEquals(played, here.links.find(link)?.id)
        assertEquals(link.key, queue(played).sourceKey)
        Thread.sleep(5)
        val menu = here.board.startQueue("list:Night Drive", "Night Drive", songs("c", "a", "b"))
        assertEquals(played, here.links.find(link)?.id)
        assertEquals("list:Night Drive", queue(menu).sourceKey)
    }

    @Test
    fun `an old shuffled queue of the album is linked`() = runBlocking {
        add(album, "a", "b", "c")
        val id = here.board.startQueue(null, "Night Drive", songs("c", "a", "b"), shuffled = true)
        assertEquals(id, here.links.find(link)?.id)
    }

    @Test
    fun `the title alone never links an old queue`() = runBlocking {
        add(album, "a", "b", "c")
        val other = here.board.startQueue(null, "Night Drive", songs("x", "y", "z"))
        val part = here.board.startQueue(null, "Night Drive", songs("a", "b"))
        val mixed = here.board.startQueue(null, "Night Drive", songs("a", "x", "b", "c"))
        assertNull(here.links.find(link))
        for (id in listOf(other, part, mixed)) assertNull(queue(id).sourceKey)
    }

    @Test
    fun `an old queue is not linked when another album or a playlist has the title`() = runBlocking {
        add(album, "a", "b", "c")
        val id = here.board.startQueue(null, "Night Drive", songs("a", "b", "c"))
        val playlist = PlaylistEntity(id = "LPnight", name = "Night Drive")
        withContext(Dispatchers.IO) { here.database.dao.insert(playlist) }
        assertNull(here.links.find(link))
        withContext(Dispatchers.IO) {
            here.database.dao.delete(playlist)
            here.database.dao.insert(album.copy(id = "MPREb_2"))
        }
        assertNull(here.links.find(link))
        assertNull(queue(id).sourceKey)
    }

    @Test
    fun `an old queue is not linked while this device lacks some of the album's songs`() = runBlocking {
        add(album.copy(songCount = 4), "a", "b", "c")
        here.board.startQueue(null, "Night Drive", songs("a", "b", "c"))
        assertNull(here.links.find(link))
    }

    // --- No song syncing, and queue sync ---

    @Test
    fun `an album's queue is not watched for new songs`() = runBlocking {
        add(album, "a", "b", "c")
        val id = here.board.startQueue(link.key, "Night Drive", songs("a", "b"))
        here.links.recordStart(id, link.key, listOf("a", "b"))
        assertTrue(here.links.additions().isEmpty())
        assertFalse(isPlaylistKey(link.key))
        assertTrue(isAlbumKey(link.key))
    }

    @Test
    fun `the key reaches another device, which finds the same queue`() = runBlocking {
        val id = here.board.startQueue(link.key, "Night Drive", songs("a", "b", "c"))
        here.board.recordPlaybackState(id, 1, "b", 42_000L)
        val (content, hash, playback) = here.board.exportForSync(id)!!
        assertTrue(
            there.board.applyRemote(RemoteQueue(id = id, rev = 1L, content = content, editedAt = 1L, playback = playback, playbackAt = 1L)),
        )
        val found = there.links.find(PlaylistLink.album("MPREb_1", null, null))!!
        assertEquals(id, found.id)
        assertEquals(1 to 42_000L, found.currentIndex to found.positionMs)
        assertEquals(hash, there.board.localContentHash(id))
        // Editing it there keeps the key in what goes back.
        there.board.recordQueueEdit(id, songs("a", "b"), 0, 0L)
        assertEquals(link.key, there.board.exportForSync(id)!!.first.sourceKey)
    }

    @Test
    fun `a keyless copy made by an older build stays apart from the album's queue`() = runBlocking {
        add(album, "a", "b", "c")
        val id = here.board.startQueue(link.key, "Night Drive", songs("a", "b", "c"))
        Thread.sleep(5)
        val older = here.board.startQueue(null, "Night Drive", songs("a", "b", "c"))
        assertEquals(id, here.links.find(link)?.id)
        assertNull(queue(older).sourceKey)
        assertEquals(listOf("a", "b", "c"), here.board.songIds(older))
    }
}
