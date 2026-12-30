package com.metrolist.music.playback.queue

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.entities.Playlist
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.models.MediaMetadata
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Row 260 against a real (in-memory) database and QueueBoard: the player's part is not covered here. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PlaylistQueuesTest {
    private lateinit var database: InternalDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var board: QueueBoard
    private lateinit var links: PlaylistQueues

    private val road = PlaylistEntity(id = "LProad", name = "Road")
    private val roadLink = PlaylistLink.of(road)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, InternalDatabase::class.java).build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        board = QueueBoard(database.queueDao, database.dao, scope, context)
        links = PlaylistQueues(board, database.dao)
    }

    @After
    fun tearDown() {
        scope.cancel()
        database.close()
    }

    private fun songs(vararg ids: String) =
        ids.map { MediaMetadata(id = it, title = it, artists = emptyList(), duration = 100) }

    private suspend fun add(playlist: PlaylistEntity, vararg ids: String, prepend: Boolean = false) {
        withContext(Dispatchers.IO) {
            if (database.dao.playlistNames().none { it.id == playlist.id }) database.dao.insert(playlist)
            ids.forEach { database.dao.insert(SongEntity(id = it, title = it)) }
        }
        database.dao.addSongsToPlaylist(Playlist(playlist, 0, emptyList()), ids.map { it to null }, prepend)
    }

    private suspend fun start(link: PlaylistLink, vararg ids: String): String =
        board.startQueue(link.key, link.title!!, songs(*ids)).also { links.recordStart(it, link.key, ids.toList()) }

    /** What MusicService does for a queue that is not the one playing. */
    private suspend fun passOn() {
        for (additions in links.additions()) {
            board.appendFromPlaylist(additions.queueId, links.load(additions.songIds))
            links.markSeen(additions)
        }
    }

    @Test
    fun `a shared link finds the queue made from the library page`() = runBlocking {
        val online = PlaylistEntity(id = "LPonline", name = "Online", browseId = "PL1")
        add(online, "a", "b")
        val id = start(PlaylistLink.of(online), "a", "b")
        assertEquals(id, links.find(PlaylistLink.shared("PL1")!!)?.id)
        assertNull(links.find(PlaylistLink.shared("PL2")!!))
    }

    @Test
    fun `the alarm finds its playlist's queue`() = runBlocking {
        add(road, "a", "b", "c")
        val id = start(roadLink, "a", "b", "c")
        board.recordPlaybackState(id, 1, "b", 42_000L)
        val queue = links.find(links.linkFor(road.id, road.name))!!
        assertEquals(id, queue.id)
        assertEquals(AlarmStart.RESUME, planAlarmStart(queue.songCount, queue.currentIndex, randomSong = false))
    }

    @Test
    fun `songs added to a playlist join the end of its queue once`() = runBlocking {
        add(road, "a", "b")
        val id = start(roadLink, "a", "b")
        board.recordPlaybackState(id, 1, "b", 42_000L)
        val before = database.queueDao.getQueueOnce(id)!!

        add(road, "c", "d")
        // A batch put at the top of the playlist still goes on the end of the queue.
        add(road, "e", prepend = true)
        passOn()
        passOn()

        assertEquals(listOf("a", "b", "e", "c", "d"), board.songIds(id))
        val after = database.queueDao.getQueueOnce(id)!!
        assertEquals(1, after.currentIndex)
        assertEquals("b", after.currentSongId)
        assertEquals(42_000L, after.positionMs)
        assertEquals(before.lastPlayedAt, after.lastPlayedAt)
    }

    @Test
    fun `a song already in the queue is not added again`() = runBlocking {
        add(road, "a")
        val id = start(roadLink, "a")
        board.appendSongs(id, songs("b"))
        add(road, "b")
        passOn()
        assertEquals(listOf("a", "b"), board.songIds(id))
    }

    @Test
    fun `a shuffled queue gets the song at the end of both its orders`() = runBlocking {
        add(road, "a", "b", "c")
        val id = start(roadLink, "a", "b", "c")
        board.recordQueueEdit(id, songs("c", "a", "b"), 0, 0L, shuffled = true, realPositions = listOf(2, 0, 1))
        add(road, "d")
        passOn()
        assertEquals(listOf("c", "a", "b", "d"), board.songIds(id))
        assertEquals(listOf(2, 0, 1, 3), board.savedShuffleOrder(id, 4)!!.toList())
        assertEquals(listOf("a", "b", "c", "d"), board.originalOrderFor(id, listOf("a", "b", "c", "d")))
    }

    @Test
    fun `clearing and refilling a playlist neither floods nor restores`() = runBlocking {
        add(road, "a", "b", "c")
        val id = start(roadLink, "a", "b", "c")
        // Taken out of the queue by hand.
        board.recordQueueEdit(id, songs("a", "c"), 0, 0L)
        withContext(Dispatchers.IO) { database.dao.clearPlaylist(road.id) }
        passOn()
        add(road, "a", "b", "c")
        passOn()
        assertEquals(listOf("a", "c"), board.songIds(id))
    }

    @Test
    fun `taking a song out of the playlist leaves the queue alone`() = runBlocking {
        add(road, "a", "b")
        val id = start(roadLink, "a", "b")
        withContext(Dispatchers.IO) { database.dao.clearPlaylist(road.id) }
        add(road, "a")
        passOn()
        assertEquals(listOf("a", "b"), board.songIds(id))
    }

    @Test
    fun `a queue from before the link starts from the playlist as it is`() = runBlocking {
        add(road, "a", "b", "c")
        val id = board.startQueue("list:Road", "Road", songs("a", "b"))
        links.linkLegacyQueues(emptyList())
        assertEquals(roadLink.key, database.queueDao.getQueueOnce(id)!!.sourceKey)
        passOn()
        assertEquals(listOf("a", "b"), board.songIds(id))
        add(road, "d")
        passOn()
        assertEquals(listOf("a", "b", "d"), board.songIds(id))
    }

    @Test
    fun `an old queue is not linked when two playlists share its name`() = runBlocking {
        add(road, "a", "b")
        add(PlaylistEntity(id = "LPother", name = "Road"), "a", "b")
        val id = board.startQueue("list:Road", "Road", songs("a", "b"))
        links.linkLegacyQueues(emptyList())
        assertEquals("list:Road", database.queueDao.getQueueOnce(id)!!.sourceKey)
        assertNull(links.find(roadLink))
    }

    @Test
    fun `an archived queue gets nothing, and catches up once it is back`() = runBlocking {
        add(road, "a")
        val id = start(roadLink, "a")
        withContext(Dispatchers.IO) { database.queueDao.archiveQueue(id) }
        add(road, "b")
        passOn()
        assertEquals(listOf("a"), board.songIds(id))
        // Archived by the weekly sweep: Play still finds it.
        assertEquals(id, links.find(roadLink)?.id)
        board.unarchive(id)
        passOn()
        assertEquals(listOf("a", "b"), board.songIds(id))
    }

    @Test
    fun `a queue archived by hand is not found, and Play makes a new one`() = runBlocking {
        add(road, "a")
        val id = start(roadLink, "a")
        board.archive(id)
        assertNull(links.find(roadLink))
        assertNotEquals(id, start(roadLink, "a"))
    }

    @Test
    fun `the library copy of an online playlist feeds the queue made from its online page`() = runBlocking {
        val online = PlaylistLink.online("PL1", "Mix")!!
        val id = start(online, "a", "b")
        assertNull(links.playlistSongs(online.key))
        // Saved to the library: its later pages follow, the ones it has do not.
        val saved = PlaylistEntity(id = "LPmix", name = "Mix", browseId = "PL1")
        add(saved, "a", "b", "c")
        passOn()
        assertEquals(listOf("a", "b", "c"), board.songIds(id))
        assertEquals(id, links.find(PlaylistLink.of(saved))?.id)
    }

    @Test
    fun `liking a song adds it to the Liked queue`() = runBlocking {
        withContext(Dispatchers.IO) {
            database.dao.insert(SongEntity(id = "a", title = "a", liked = true))
            database.dao.insert(SongEntity(id = "b", title = "b"))
        }
        val id = start(PlaylistLink.auto(PlaylistEntity.LIKED_PLAYLIST_ID, "Liked"), "a")
        withContext(Dispatchers.IO) { database.dao.update(SongEntity(id = "b", title = "b", liked = true)) }
        passOn()
        assertEquals(listOf("a", "b"), board.songIds(id))
    }

    private val online = PlaylistEntity(id = "LPonline", name = "Online", browseId = "PL1")

    private fun song(id: String, title: String, artist: String = "The Examples", seconds: Int = 200) =
        MediaMetadata(id = id, title = title, artists = listOf(MediaMetadata.Artist("UC$artist", artist)), duration = seconds)

    /** What a sync does: the playlist's rows are replaced by YouTube's in one go. */
    private suspend fun syncTo(vararg songs: MediaMetadata) {
        withContext(Dispatchers.IO) {
            if (database.dao.playlistNames().none { it.id == online.id }) database.dao.insert(online)
            database.dao.clearPlaylist(online.id)
            songs.forEach { database.dao.insert(it) }
        }
        database.dao.addSongsToPlaylist(Playlist(online, 0, emptyList()), songs.map { it.id to null }, false)
    }

    private suspend fun startOnline(vararg songs: MediaMetadata): String {
        val link = PlaylistLink.of(online)
        return board.startQueue(link.key, link.title!!, songs.toList()).also { links.recordStart(it, link.key, songs.map { it.id }) }
    }

    @Test
    fun `a song that YouTube lists under another id is not added a second time`() = runBlocking {
        val first = song("a", "First")
        syncTo(first, song("old", "Second Song", seconds = 149))
        val id = startOnline(first, song("old", "Second Song", seconds = 149))
        syncTo(first, song("new", "second  song ", seconds = 146), song("c", "Third"))
        val additions = links.additions().single()
        assertEquals(listOf("c"), additions.songIds)
        passOn()
        assertEquals(listOf("a", "old", "c"), board.songIds(id))
        // It has been seen: a later look does not bring it back.
        assertEquals(setOf("a", "new", "c"), board.seenPlaylistSongs(id))
        syncTo(first, song("new", "Second Song", seconds = 146), song("c", "Third"), song("d", "Fourth"))
        passOn()
        assertEquals(listOf("a", "old", "c", "d"), board.songIds(id))
    }

    @Test
    fun `another recording with the same title and artist is added`() = runBlocking {
        val studio = song("old", "Second Song", seconds = 200)
        syncTo(studio)
        val id = startOnline(studio)
        syncTo(song("live", "Second Song", seconds = 263))
        passOn()
        assertEquals(listOf("old", "live"), board.songIds(id))
    }

    @Test
    fun `the same song twice in the playlist is added`() = runBlocking {
        val old = song("old", "Second Song")
        syncTo(old)
        val id = startOnline(old)
        syncTo(old, song("new", "Second Song"))
        passOn()
        assertEquals(listOf("old", "new"), board.songIds(id))
    }

    @Test
    fun `two devices that see the same additions end with the same content`() = runBlocking {
        add(road, "a", "b")
        val id = start(roadLink, "a", "b")
        add(road, "c", "d")
        passOn()
        val here = board.localContentHash(id)
        val there = com.metrolist.music.playback.queue.sync.contentHash(
            "Road", roadLink.key, false, listOf("a", "b", "c", "d"), null,
        )
        assertEquals(there, here)
    }

    @Test
    fun `an added song does not count as playing the queue`() = runBlocking {
        add(road, "a")
        val id = start(roadLink, "a")
        val before = board.syncState(id)!!.playbackAt
        Thread.sleep(5)
        add(road, "b")
        passOn()
        assertEquals(before, board.syncState(id)!!.playbackAt)
        board.recordQueueEdit(id, songs("a", "b", "c"), 0, 0L, played = false)
        assertEquals(before, board.syncState(id)!!.playbackAt)
        board.recordQueueEdit(id, songs("a", "b", "c", "d"), 0, 0L)
        assertTrue(board.syncState(id)!!.playbackAt > before)
    }
}
