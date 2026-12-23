package com.metrolist.music.playback.queue

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.entities.AlbumEntity
import com.metrolist.music.db.entities.QueueEntity
import com.metrolist.music.db.entities.SongAlbumMap
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.queue.sync.QueueContent
import com.metrolist.music.playback.queue.sync.RemoteQueue
import com.metrolist.music.playback.queue.sync.SyncJson
import com.metrolist.music.playback.queue.sync.SyncSong
import com.metrolist.music.playback.queue.sync.hash
import com.metrolist.music.utils.EpisodeMarks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** A finished album or playlist starts again, against a real (in-memory) database and QueueBoard. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FinishedQueueTest {
    /** One device, with its own files. */
    private class Device(context: Context, name: String) {
        private val files = object : ContextWrapper(context) {
            override fun getFilesDir() = File(super.getFilesDir(), name).apply { mkdirs() }
        }
        val database = Room.inMemoryDatabaseBuilder(context, InternalDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val board = QueueBoard(database.queueDao, database.dao, scope, files)
        val links = PlaylistQueues(board, database.dao)

        fun close() {
            scope.cancel()
            database.close()
        }

        /** What MusicService.loadLinkedQueue does before it loads the queue. */
        suspend fun play(link: PlaylistLink): QueueEntity {
            val queue = links.find(link)!!
            planRestart(
                board.songIds(queue.id), queue.currentIndex, queue.positionMs,
                board.suggestedSongs(queue.id), links.ownSongs(queue.id, link, emptyList()),
            )?.let { board.restartWith(queue.id, it) }
            return database.queueDao.getQueueOnce(queue.id)!!
        }
    }

    private lateinit var here: Device
    private lateinit var there: Device

    private val album = AlbumEntity(id = "MPREb_1", playlistId = "OLAK5uy_1", title = "Night Drive", songCount = 3, duration = 300)
    private val link = PlaylistLink.of(album)

    @Before
    fun setUp() {
        EpisodeMarks.reset()
        val context = ApplicationProvider.getApplicationContext<Context>()
        here = Device(context, "here")
        there = Device(context, "there")
    }

    @After
    fun tearDown() {
        EpisodeMarks.reset()
        here.close()
        there.close()
    }

    private fun songs(vararg ids: String) =
        ids.map { MediaMetadata(id = it, title = it, artists = emptyList(), duration = 100) }

    private suspend fun addAlbum(device: Device) = withContext(Dispatchers.IO) {
        device.database.dao.insert(album)
        listOf("a", "b", "c").forEachIndexed { index, id ->
            device.database.dao.insert(SongEntity(id = id, title = id))
            device.database.dao.insert(SongAlbumMap(songId = id, albumId = album.id, index = index))
        }
    }

    /** The album played through and [s1] and [s2], suggestions, after it. */
    private suspend fun playedThrough(device: Device, key: String = link.key): String {
        val id = device.board.startQueue(key, "Night Drive", songs("a", "b", "c"))
        device.board.recordQueueEdit(id, songs("a", "b", "c", "s1"), 3, 0L, shuffled = false, startedSuggestions = listOf("s1"))
        device.board.recordQueueEdit(id, songs("a", "b", "c", "s1", "s2"), 4, 5_000L, shuffled = false, startedSuggestions = listOf("s2"))
        return id
    }

    private fun QueueEntity.place() = Triple(currentIndex, currentSongId, positionMs)

    @Test
    fun `a finished album starts again in the same queue without its suggestions`() = runBlocking {
        val id = playedThrough(here)
        val queue = here.play(link)
        assertEquals(id, queue.id)
        assertEquals(Triple(0, "a", 0L), queue.place())
        assertEquals(listOf("a", "b", "c"), here.board.songIds(id))
        assertEquals(3, queue.songCount)
        assertEquals(SuggestedSongs(complete = true), here.board.suggestedSongs(id))
        // The same suggestion after the next run is one copy, and goes again.
        here.board.recordQueueEdit(id, songs("a", "b", "c", "s1"), 3, 0L, shuffled = false, startedSuggestions = listOf("s1"))
        here.play(link)
        assertEquals(listOf("a", "b", "c"), here.board.songIds(id))
    }

    @Test
    fun `a half-played album carries on, its later songs untouched`() = runBlocking {
        val id = playedThrough(here)
        here.board.recordPlaybackState(id, 1, "b", 42_000L)
        assertEquals(Triple(1, "b", 42_000L), here.play(link).place())
        assertEquals(listOf("a", "b", "c", "s1", "s2"), here.board.songIds(id))
    }

    @Test
    fun `the Queues tab, the car and a restart still find it in the suggestions`() = runBlocking {
        val id = playedThrough(here)
        val (queue, songs) = here.board.mostRecentQueue()!!
        assertEquals(id, queue.id)
        assertEquals(Triple(4, "s2", 5_000L), queue.place())
        assertEquals(listOf("a", "b", "c", "s1", "s2"), songs.map { it.id })
    }

    @Test
    fun `a finished shuffled album starts its shuffle order again`() = runBlocking {
        val id = here.board.startQueue(link.key, "Night Drive", songs("a", "b", "c"), shuffled = true)
        // Played c, a, b and then s1, which the player put after b in the real order.
        here.board.recordQueueEdit(
            id, songs("c", "a", "b", "s1"), 3, 7L, shuffled = true, realPositions = listOf(3, 0, 1, 2), startedSuggestions = listOf("s1"),
        )
        assertEquals(Triple(0, "c", 0L), here.play(link).place())
        assertEquals(listOf("c", "a", "b"), here.board.songIds(id))
        assertEquals(listOf(2, 0, 1), here.board.savedShuffleOrder(id, 3)?.toList())
    }

    @Test
    fun `a finished playlist starts again, keeping a suggestion since added to it`() = runBlocking {
        val playlist = PlaylistLink.auto("LPmix", "Mix")
        val id = playedThrough(here, playlist.key)
        here.links.markSeen(PlaylistQueues.Additions(id, emptyList(), setOf("a", "b", "c", "s1")))
        assertEquals(Triple(0, "a", 0L), here.play(playlist).place())
        assertEquals(listOf("a", "b", "c", "s1"), here.board.songIds(id))
    }

    @Test
    fun `an album queue from an older build goes by the album's songs and keeps the rest`() = runBlocking {
        // What an older client sends: no note of which songs were suggestions.
        val id = playedThrough(there)
        val old = there.board.exportForSync(id)!!.let { (content, _, playback) ->
            RemoteQueue(id = id, rev = 1L, content = content.copy(suggestedSongs = null), editedAt = 1L, playback = playback, playbackAt = 1L)
        }
        assertTrue(here.board.applyRemote(old))
        assertNull(here.board.suggestedSongs(id))
        // The album is not in this library: nothing to go by, so it carries on.
        assertEquals(4, here.play(link).currentIndex)
        addAlbum(here)
        assertEquals(Triple(0, "a", 0L), here.play(link).place())
        assertEquals(listOf("a", "b", "c", "s1", "s2"), here.board.songIds(id))
    }

    @Test
    fun `another device knows the suggestions too, and it is no edit`() = runBlocking {
        val id = playedThrough(here)
        val (content, hash, playback) = here.board.exportForSync(id)!!
        assertEquals(hash, content.copy(suggestedSongs = null).hash())
        assertTrue(there.board.applyRemote(RemoteQueue(id = id, rev = 1L, content = content, editedAt = 1L, playback = playback, playbackAt = 1L)))
        assertEquals(hash, there.board.localContentHash(id))
        assertEquals(Triple(0, "a", 0L), there.play(link).place())
        assertEquals(listOf("a", "b", "c"), there.board.songIds(id))
        // An older client then saves the queue: the notes may lack its suggestions.
        val back: QueueContent = there.board.exportForSync(id)!!.first.copy(suggestedSongs = null)
        assertTrue(there.board.applyRemote(RemoteQueue(id = id, rev = 2L, content = back, editedAt = 2L), force = true))
        assertEquals(false, there.board.suggestedSongs(id)?.complete)
    }

    /** What a build from before [SuggestedSongs] and [EpisodeMarks.Mark.video] reads. */
    @Serializable
    private data class OlderContent(
        val title: String,
        val songs: List<SyncSong>,
        val episodeMarks: Map<String, OlderMark>? = null,
        val playedDrops: PlayedDrops? = null,
    )

    @Serializable
    private data class OlderMark(val state: EpisodeMarks.State, val at: Long)

    @Test
    fun `a played episode leaving a finished playlist and its suggestions go together`() = runBlocking {
        val playlist = PlaylistLink.auto("LPmix", "Mix")
        val songs = songs("a", "e", "b", "s1").map { if (it.id == "e") it.copy(isEpisode = true) else it }
        val id = here.board.startQueue(playlist.key, "Mix", songs.take(3))
        here.links.markSeen(PlaylistQueues.Additions(id, emptyList(), setOf("a", "e", "b")))
        here.board.recordQueueEdit(id, songs, 3, 5_000L, shuffled = false, startedSuggestions = listOf("s1"))
        here.board.releaseSweep()
        EpisodeMarks.set("e", EpisodeMarks.State.FINISHED, video = "e")
        here.board.sweepPlayed("test")
        assertEquals(Triple(2, "s1", 5_000L), here.database.queueDao.getQueueOnce(id)!!.place())

        val (content, hash, _) = here.board.exportForSync(id)!!
        val text = SyncJson.encodeToString(QueueContent.serializer(), content)
        val read = SyncJson.decodeFromString(QueueContent.serializer(), text)
        assertEquals(content, read)
        assertEquals(hash, read.hash())
        assertEquals(SuggestedSongs(mapOf("s1" to 1), complete = true), read.suggestedSongs)
        val older = SyncJson.decodeFromString(OlderContent.serializer(), text)
        assertEquals(listOf("a", "b", "s1"), older.songs.map { it.id })
        assertEquals(EpisodeMarks.State.FINISHED, older.episodeMarks!!["e"]!!.state)
        assertEquals(content.playedDrops, older.playedDrops)

        assertEquals(Triple(0, "a", 0L), here.play(playlist).place())
        assertEquals(listOf("a", "b"), here.board.songIds(id))
    }

    @Test
    fun `the notes go with the queue, and starting it anew clears them`() = runBlocking {
        val id = playedThrough(here)
        assertEquals(id, here.board.startQueue(link.key, "Night Drive", songs("a", "b", "c")))
        assertEquals(SuggestedSongs(complete = true), here.board.suggestedSongs(id))
        here.board.delete(id)
        assertNull(here.board.suggestedSongs(id))
    }
}
