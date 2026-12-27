/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queue

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.toMediaMetadata
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

/**
 * Row 277: a long saved queue loads whole, in a few queries. A list that came back short, or in
 * another order, would be saved over the queue and sent to the other devices.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class QueueLoadTest {
    private lateinit var database: InternalDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var board: QueueBoard
    private val songQueries = AtomicInteger()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(DB)
        // On disk, as in the app.
        database = Room.databaseBuilder(context, InternalDatabase::class.java, DB)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .setQueryCallback({ sql, _ -> if (sql.startsWith("SELECT * FROM song WHERE id")) songQueries.incrementAndGet() }, Runnable::run)
            .build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        board = QueueBoard(database.queueDao, database.dao, scope, context)
    }

    @After
    fun tearDown() {
        scope.cancel()
        database.close()
    }

    private fun song(n: Int) = MediaMetadata(
        id = "s$n",
        title = "Song $n",
        artists = List(1 + n % 3) { MediaMetadata.Artist("artist${(n * 7 + it) % 300}", "Artist ${(n * 7 + it) % 300}") },
        duration = 100 + n,
        album = MediaMetadata.Album("album${n % 90}", "Album ${n % 90}"),
    )

    /** [size] songs in no simple order, every tenth one a repeat of an earlier song. */
    private fun songs(size: Int) = List(size) { song(if (it % 10 == 9) it / 2 else (it * 37) % size) }

    /** How a queue was loaded before: one song at a time. */
    private suspend fun oneByOne(id: String) =
        database.queueDao.getSongMapsOnce(id).mapNotNull { database.dao.song(it.songId).first()?.toMediaMetadata() }

    private suspend fun removeFromLibrary(songId: String) = withContext(Dispatchers.IO) {
        database.dao.getSongById(songId)!!.let { database.dao.delete(it.song) }
    }

    @Test
    fun aLongQueueLoadsWholeInOrderWithItsRepeats() = runBlocking {
        // More songs than one query takes.
        val items = songs(2_000)
        val id = board.startQueue("playlist:LPlong", "Long", items, startIndex = 1_500)
        songQueries.set(0)
        val loaded = board.loadSongs(id)
        assertTrue("${songQueries.get()} song queries", songQueries.get() in 1..10)
        assertEquals(items.map { it.id }, loaded.map { it.id })
        assertEquals(oneByOne(id), loaded)
        val queue = board.queueFlow(id).first()!!
        assertEquals(queue.currentSongId, loaded[queue.currentIndex].id)
        // Starting up reads the same.
        assertEquals(loaded, board.mostRecentQueue()!!.second)
    }

    @Test
    fun aShuffledQueueStillFitsItsSavedOrder() = runBlocking {
        val items = songs(1_000)
        val id = board.startQueue("playlist:LPlong", "Long", items)
        val order = items.indices.shuffled(java.util.Random(1))
        board.recordQueueEdit(id, order.map { items[it] }, currentIndex = 700, positionMs = 5_000, shuffled = true, realPositions = order)
        val loaded = board.loadSongs(id)
        assertEquals(order.map { items[it].id }, loaded.map { it.id })
        assertArrayEquals(order.toIntArray(), board.savedShuffleOrder(id, loaded.size))
    }

    @Test
    fun loadingChangesNothingAndTheWholeQueueIsSent() = runBlocking {
        val items = songs(1_000)
        val id = board.startQueue("playlist:LPlong", "Long", items)
        val hash = board.localContentHash(id)
        val state = board.syncState(id)
        val queue = board.queueFlow(id).first()
        board.loadSongs(id)
        assertEquals(hash, board.localContentHash(id))
        assertEquals(state, board.syncState(id))
        assertEquals(queue, board.queueFlow(id).first())
        val (content, sentHash) = board.exportForSync(id)!!
        assertEquals(items.map { it.id }, content.songs.map { it.id })
        assertEquals(hash, sentHash)
    }

    @Test
    fun aSongTheLibraryLostIsLeftOutAndSuchAQueueIsNotSent() = runBlocking {
        val items = songs(1_000)
        val id = board.startQueue("playlist:LPlong", "Long", items)
        assertNotNull(board.exportForSync(id))
        val gone = items[4].id
        removeFromLibrary(gone)
        assertEquals(items.map { it.id }.filter { it != gone }, board.loadSongs(id).map { it.id })
        assertEquals(oneByOne(id), board.loadSongs(id))
        assertNull(board.exportForSync(id))
        // Its place in the saved queue is kept.
        assertEquals(items.map { it.id }, board.songIds(id))
    }

    @Test
    fun anEmptyOrUnknownQueueLoadsNothing() = runBlocking {
        assertTrue(board.loadSongs("none").isEmpty())
        assertTrue(board.loadSongs(board.startAdHocQueue("Empty", emptyList())).isEmpty())
    }

    /** Not a pass or fail on time: prints what a load costs each way, for the test report. */
    @Test
    fun whatALongQueueCostsToLoad() = runBlocking {
        val library = List(7_000) { song(it) }
        board.startAdHocQueue("Library", library)
        val id = board.startQueue("playlist:LPlong", "Long", songs(724))
        suspend fun ms(load: suspend () -> List<MediaMetadata>): Long {
            val start = System.nanoTime()
            assertEquals(724, load().size)
            return (System.nanoTime() - start) / 1_000_000
        }
        repeat(5) {
            val before = ms { oneByOne(id) }
            val now = ms { board.loadSongs(id) }
            println("QueueLoad: 724 songs, run ${it + 1}: one by one $before ms, together $now ms")
        }
    }

    private companion object {
        const val DB = "queue-load-test.db"
    }
}
