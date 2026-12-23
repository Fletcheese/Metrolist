package com.metrolist.music.playback.queue

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.queue.sync.ContentDecision
import com.metrolist.music.playback.queue.sync.RemoteQueue
import com.metrolist.music.playback.queue.sync.decideContent
import com.metrolist.music.playback.queue.sync.hash
import com.metrolist.music.utils.EpisodeMarks
import com.metrolist.music.utils.EpisodeProgress
import com.metrolist.music.utils.EpisodeResumeHints
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Row 252 against real (in-memory) databases and QueueBoards: the player's part is not covered here. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PlayedQueuesTest {
    /** One phone or tablet: its own database and files. Marks and YouTube's answers are the process's. */
    private inner class Device(name: String) {
        private val context =
            object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
                private val files = File(super.getFilesDir(), name).apply { mkdirs() }

                override fun getFilesDir() = files

                override fun getNoBackupFilesDir() = File(files, "no_backup").apply { mkdirs() }
            }
        val database = Room.inMemoryDatabaseBuilder(context, InternalDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val board = QueueBoard(database.queueDao, database.dao, scope, context)

        /** The app started again on the same device. */
        fun restarted() = QueueBoard(database.queueDao, database.dao, scope, context)

        /** Lets the check a sync starts finish: marks are shared here, so it would see later ones. */
        suspend fun settle() = scope.coroutineContext.job.children.forEach { it.join() }

        suspend fun queue(id: String) = database.queueDao.getQueueOnce(id)!!

        suspend fun savePosition(id: String, positionMs: Long) =
            withContext(Dispatchers.IO) { database.dao.updatePlaybackPosition(id, positionMs) }

        fun close() {
            scope.cancel()
            database.close()
        }
    }

    private lateinit var phone: Device
    private lateinit var tablet: Device
    private val board get() = phone.board

    @Before
    fun setUp() {
        EpisodeMarks.reset()
        phone = Device("phone")
        tablet = Device("tablet")
        phone.board.releaseSweep()
    }

    @After
    fun tearDown() {
        EpisodeMarks.reset()
        phone.close()
        tablet.close()
    }

    private fun episode(id: String) = MediaMetadata(id = id, title = id, artists = emptyList(), duration = 3600, isEpisode = true)

    private fun song(id: String) = episode(id).copy(isEpisode = false)

    private fun episodes(vararg ids: String) = ids.map(::episode)

    /** What YouTube says of videos it holds itself. */
    private fun youtube(vararg percent: Pair<String, Int>) {
        percent.forEach { (id, _) -> EpisodeResumeHints.rememberHosting(id, byPublisher = false) }
        youtubeSays(*percent)
    }

    private fun youtubeSays(vararg percent: Pair<String, Int>) =
        EpisodeResumeHints.remember(percent.map { (id, p) -> EpisodeProgress.Ref(id, p, 3600) })

    private fun finish(id: String) = EpisodeMarks.set(id, EpisodeMarks.State.FINISHED)

    // --- what goes ---

    @Test
    fun `an episode YouTube shows as played leaves every queue but an archived one`() = runBlocking {
        val one = board.startQueue(null, "One", episodes("w1a", "w1b", "w1c"))
        val two = board.startQueue(null, "Two", episodes("w1b", "w1d"))
        val old = board.startQueue(null, "Old", episodes("w1b"))
        board.archive(old)
        youtube("w1b" to 100)
        board.sweepPlayed("test")
        assertEquals(listOf("w1a", "w1c"), board.songIds(one))
        assertEquals(listOf("w1d"), board.songIds(two))
        assertEquals(listOf("w1b"), board.songIds(old))
    }

    @Test
    fun `a part-played episode stays however far along it is`() = runBlocking {
        val id = board.startQueue(null, "One", episodes("w2a", "w2b"))
        youtube("w2a" to 99)
        phone.savePosition("w2b", 3_590_000L)
        board.sweepPlayed("test")
        assertEquals(listOf("w2a", "w2b"), board.songIds(id))
    }

    /** Lex #507: 16:27 in, no stored length, and YouTube shows it as played. */
    @Test
    fun `an episode part-way here stays, and keeps its place, though YouTube says played`() = runBlocking {
        val lex = episode("lex507").copy(duration = -1)
        val id = board.startQueue(null, "One", listOf(lex) + episodes("p1b", "p1c"))
        EpisodeResumeHints.rememberHosting("lex507", byPublisher = true)
        // p1b: not known who holds it. The mark on Lex's ad-free upload says nothing of the episode.
        youtubeSays("lex507" to 100, "p1b" to 100)
        youtube("lexUpload" to 100)
        phone.savePosition("lex507", 987_000L)
        phone.savePosition("p1b", 1_800_000L)
        board.sweepPlayed("test")
        assertEquals(listOf("lex507", "p1b", "p1c"), board.songIds(id))
        // Starting it is not starting a played one again, which would lose the place.
        assertTrue(board.keepPlayed(listOf("lex507")).isEmpty())
        assertEquals(987_000L, withContext(Dispatchers.IO) { phone.database.dao.getPlaybackPosition("lex507") })
        assertTrue(board.playedInQueues().isEmpty())
        assertEquals(listOf("lex507", "p1b"), board.keptInQueues().map { it.episodeId })
        assertEquals(listOf("p1b"), board.hostUnknown())
        // Finished or marked here, it goes.
        finish("lex507")
        board.sweepPlayed("test")
        assertEquals(listOf("p1b", "p1c"), board.songIds(id))
    }

    @Test
    fun `one YouTube holds goes when it was finished there, though it was started here`() = runBlocking {
        val id = board.startQueue(null, "One", episodes("p5a", "p5b", "p5c"))
        phone.savePosition("p5a", 987_000L)
        phone.savePosition("p5b", 987_000L)
        youtube("p5a" to 100, "p5b" to 60)
        board.sweepPlayed("test")
        assertEquals(listOf("p5b", "p5c"), board.songIds(id))
        // Started again here, it stays, from the top.
        val again = board.startQueue(null, "Two", episodes("p5a"))
        assertEquals(setOf("p5a"), board.keepPlayed(listOf("p5a")))
        phone.savePosition("p5a", 60_000L)
        board.sweepPlayed("test")
        assertEquals(listOf("p5a"), board.songIds(again))
    }

    @Test
    fun `who holds a part-way episode is asked for even if it is in no queue`() = runBlocking {
        board.archive(board.startQueue(null, "Old", episodes("p6a", "p6b")))
        youtubeSays("p6a" to 100, "p6b" to 100)
        phone.savePosition("p6a", 987_000L)
        assertEquals(listOf("p6a"), board.hostUnknown())
    }

    /** The tablet has no position for what he is part-way through on the phone. */
    @Test
    fun `with no position here a podcast-feed episode stays, and so does one not yet known to be`() = runBlocking {
        val id = shared("p2feed", "p2unknown", "p2video")
        tablet.board.releaseSweep()
        phone.savePosition("p2feed", 987_000L)
        youtubeSays("p2feed" to 100, "p2unknown" to 100, "p2video" to 100)
        EpisodeResumeHints.rememberHosting("p2feed", byPublisher = true)
        EpisodeResumeHints.rememberHosting("p2video", byPublisher = false)
        assertEquals(listOf("p2unknown"), tablet.board.hostUnknown())
        tablet.board.sweepPlayed("test")
        assertEquals(listOf("p2feed", "p2unknown"), tablet.board.songIds(id))
        EpisodeResumeHints.rememberHosting("p2unknown", byPublisher = false)
        tablet.board.sweepPlayed("test")
        assertEquals(listOf("p2feed"), tablet.board.songIds(id))
        // Its end reached here as well: gone, whoever holds it.
        tablet.savePosition("p2feed", 3_597_000L)
        tablet.board.sweepPlayed("test")
        assertTrue(tablet.board.songIds(id).isEmpty())
    }

    @Test
    fun `another device's removal does not take out what is part-way here, with an edit of its own`() = runBlocking {
        val id = shared("p3a", "p3b")
        board.appendSongs(id, episodes("p3new"))
        phone.savePosition("p3a", 987_000L)
        tablet.savePosition("p3a", 3_600_000L)
        tablet.board.releaseSweep()
        tablet.board.sweepPlayed("test")
        assertEquals(listOf("p3b"), tablet.board.songIds(id))
        assertEquals(QueueBoard.DropsOutcome.TAKEN, board.takePlayedDrops(sent(tablet, id, 2)))
        assertEquals(listOf("p3a", "p3b", "p3new"), board.songIds(id))
    }

    @Test
    fun `a length is saved once, for an episode stored without one`() = runBlocking {
        board.startQueue(null, "One", listOf(episode("p4a").copy(duration = -1), episode("p4b"), song("p4s").copy(duration = -1)))
        withContext(Dispatchers.IO) {
            val dao = phone.database.dao
            assertEquals(1, dao.fillEpisodeDuration("p4a", 9626))
            assertEquals(0, dao.fillEpisodeDuration("p4a", 100))
            assertEquals(0, dao.fillEpisodeDuration("p4b", 100))
            assertEquals(0, dao.fillEpisodeDuration("p4s", 100))
            assertEquals(9626, dao.getDuration("p4a"))
        }
        // So its progress shows without it being loaded.
        phone.savePosition("p4a", 987_000L)
        val rows = phone.database.dao.episodePositions(listOf("p4a")).first()
        assertEquals(mapOf("p4a" to 10), EpisodeProgress.merge(listOf(EpisodeProgress.Ref("p4a", 100, null)), rows))
    }

    @Test
    fun `no answer from YouTube, or zero, removes nothing`() = runBlocking {
        val id = board.startQueue(null, "One", episodes("w3a", "w3b"))
        EpisodeResumeHints.remember(listOf(EpisodeProgress.Ref("w3a", null, 3600), EpisodeProgress.Ref("w3b", 0, 3600)))
        board.sweepPlayed("test")
        assertEquals(listOf("w3a", "w3b"), board.songIds(id))
    }

    @Test
    fun `a song never goes, even with the same signs`() = runBlocking {
        val id = board.startQueue(null, "Mix", listOf(song("w4s"), episode("w4e")))
        youtube("w4s" to 100, "w4e" to 100)
        finish("w4s")
        phone.savePosition("w4s", 3_600_000L)
        board.sweepPlayed("test")
        assertEquals(listOf("w4s"), board.songIds(id))
    }

    @Test
    fun `the loaded episode stays until playback moves on`() = runBlocking {
        val id = board.startQueue(null, "One", episodes("w5a", "w5b"))
        finish("w5a")
        board.loadedSongId = "w5a"
        board.sweepPlayed("test")
        assertEquals(listOf("w5a", "w5b"), board.songIds(id))
        board.loadedSongId = "w5b"
        board.sweepPlayed("test")
        assertEquals(listOf("w5b"), board.songIds(id))
    }

    @Test
    fun `the queue in the player is left to the player`() = runBlocking {
        val id = board.startQueue(null, "One", episodes("w6a", "w6b"))
        board.playerAttached = true
        board.loadedSongId = "w6a"
        finish("w6a")
        finish("w6b")
        val asked = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(10_000) { board.loadedDrops.first() } }
        board.sweepPlayed("test")
        assertEquals(setOf("w6b"), asked.await().keys)
        assertEquals(listOf("w6a", "w6b"), board.songIds(id))
    }

    @Test
    fun `the first clear-out only lists until it is released`() = runBlocking {
        val held = Device("new")
        val id = held.board.startQueue(null, "One", episodes("w7a", "w7b", "w7c", "w7d"))
        youtube("w7a" to 100)
        held.savePosition("w7b", 3_600_000L)
        // Again and again, and after a restart or an update of the app.
        repeat(3) { held.board.sweepPlayed("test") }
        held.restarted().sweepPlayed("test")
        assertFalse(held.restarted().sweepReleased())
        assertEquals(listOf("w7a", "w7b", "w7c", "w7d"), held.board.songIds(id))
        val listed = held.board.playedInQueues()
        assertEquals(listOf("w7a", "w7b"), listed.map { it.episodeId })
        assertEquals(listOf("One", false), listOf(listed.first().queueTitle, listed.first().loaded))
        // One finished meanwhile goes at once, also where it was missed at first.
        held.board.dropEpisodes(mapOf("w7c" to "finished"), "test")
        finish("w7d")
        held.board.sweepPlayed("test")
        assertEquals(listOf("w7a", "w7b"), held.board.songIds(id))
        assertTrue(held.board.releaseSweep())
        held.restarted().sweepPlayed("test")
        assertTrue(held.board.songIds(id).isEmpty())
        held.close()
    }

    @Test
    fun `while held, the queue in the player is not asked to drop them either`() = runBlocking {
        val held = Device("new2")
        held.board.startQueue(null, "One", episodes("h1a", "h1b", "h1c"))
        held.board.playerAttached = true
        held.board.loadedSongId = "h1c"
        youtube("h1a" to 100)
        finish("h1b")
        val asked = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(10_000) { held.board.loadedDrops.first() } }
        held.board.sweepPlayed("test")
        assertEquals(setOf("h1b"), asked.await().keys)
        held.close()
    }

    @Test
    fun `while held, putting an episode in Podcasts takes out only what was finished in the app`() = runBlocking {
        val held = Device("new3")
        listOf("h2a", "h2b", "h2c").forEach { held.board.putInPodcastQueue(episode(it), "Podcasts") }
        youtube("h2a" to 100)
        finish("h2b")
        val songs = held.board.putInPodcastQueue(episode("h2d"), "Podcasts").first.map { it.id }
        assertEquals(setOf("h2a", "h2c", "h2d"), songs.toSet())
        held.board.releaseSweep()
        assertEquals(setOf("h2c", "h2d"), held.board.putInPodcastQueue(episode("h2d"), "Podcasts").first.map { it.id }.toSet())
        held.close()
    }

    @Test
    fun `a held device sends no removal, by a check, a merge or an edit`() = runBlocking {
        val id = shared("h3a", "h3b", "h3c")
        youtube("h3a" to 100)
        val before = tablet.board.localContentHash(id)
        tablet.board.sweepPlayed("sync")
        assertEquals(before, tablet.board.localContentHash(id))
        val content = sent(tablet, id, 1).content!!
        assertEquals(listOf("h3a", "h3b", "h3c"), content.songs.map { it.id })
        assertNull(content.playedDrops)
        // He takes one out himself: an ordinary edit, not a played episode for others to drop.
        tablet.board.recordQueueEdit(id, episodes("h3b", "h3c"), 0, 0L)
        assertNull(sent(tablet, id, 2).content!!.playedDrops)

        // The Podcasts queue, changed on both.
        board.putInPodcastQueue(episode("h3p"), "Podcasts")
        assertTrue(tablet.board.applyRemote(sent(phone, PodcastQueue.ID, 1)))
        tablet.settle()
        board.putInPodcastQueue(episode("h3q"), "Podcasts")
        val remote = sent(phone, PodcastQueue.ID, 2)
        tablet.board.putInPodcastQueue(episode("h3r"), "Podcasts")
        youtube("h3p" to 100, "h3q" to 100)
        assertTrue(tablet.board.applyPodcastMerge(remote))
        tablet.settle()
        assertEquals(setOf("h3p", "h3q", "h3r"), tablet.board.songIds(PodcastQueue.ID).toSet())
    }

    // --- what stays as it was ---

    @Test
    fun `the queue keeps its song, position, shuffle order and last-played time`() = runBlocking {
        val id = board.startQueue(null, "One", episodes("w8a", "w8b", "w8c", "w8d"))
        board.recordQueueEdit(id, episodes("w8c", "w8a", "w8d", "w8b"), 2, 42_000L, shuffled = true, realPositions = listOf(2, 0, 3, 1))
        val before = phone.queue(id)
        finish("w8a")
        board.sweepPlayed("test")
        assertEquals(listOf("w8c", "w8d", "w8b"), board.songIds(id))
        assertEquals(listOf(1, 2, 0), board.savedShuffleOrder(id, 3)!!.toList())
        assertEquals(listOf("w8b", "w8c", "w8d"), board.originalOrderFor(id, listOf("w8b", "w8c", "w8d")))
        val after = phone.queue(id)
        assertEquals(listOf(1, "w8d", 42_000L), listOf(after.currentIndex, after.currentSongId, after.positionMs))
        assertEquals(before.lastPlayedAt, after.lastPlayedAt)
    }

    @Test
    fun `an episode started or queued again stays until it finishes again`() = runBlocking {
        val id = board.startQueue(null, "One", episodes("w9a", "w9b"))
        youtube("w9a" to 100)
        phone.savePosition("w9a", 3_600_000L)
        assertEquals(setOf("w9a"), board.keepPlayed(listOf("w9a", "w9b")))
        // It starts from the top.
        assertNull(withContext(Dispatchers.IO) { phone.database.dao.getPlaybackPosition("w9a") })
        board.sweepPlayed("test")
        assertEquals(listOf("w9a", "w9b"), board.songIds(id))
        finish("w9a")
        board.sweepPlayed("test")
        assertEquals(listOf("w9b"), board.songIds(id))
    }

    // --- Mark watched and Undo ---

    @Test
    fun `undo puts an episode back in the same queues and places`() = runBlocking {
        val one = board.startQueue(null, "One", episodes("x1a", "x1b", "x1c"))
        board.recordPlaybackState(one, 1, "x1b", 42_000L)
        val two = board.startQueue(null, "Two", episodes("x1b"))
        val places = board.placesOf("x1b")
        assertEquals(setOf(one, two), places.map { it.queueId }.toSet())

        finish("x1b")
        board.dropEpisodes(mapOf("x1b" to "marked watched"), "test")
        assertEquals(listOf("x1a", "x1c"), board.songIds(one))
        assertEquals("x1c", phone.queue(one).currentSongId)
        assertTrue(board.songIds(two).isEmpty())

        EpisodeMarks.set("x1b", EpisodeMarks.State.OPEN)
        places.forEach { assertTrue(board.putBack(it, "x1b")) }
        assertEquals(listOf("x1a", "x1b", "x1c"), board.songIds(one))
        assertEquals(listOf(1, "x1b", 42_000L), phone.queue(one).let { listOf(it.currentIndex, it.currentSongId, it.positionMs) })
        assertEquals(listOf("x1b"), board.songIds(two))
        // And it is not taken out again.
        board.sweepPlayed("test")
        assertEquals(listOf("x1b"), board.songIds(two))
    }

    // --- the other device ---

    /** Queue [id] as [from] would send it. */
    private suspend fun sent(from: Device, id: String, rev: Long): RemoteQueue {
        val (content, hash, playback) = from.board.exportForSync(id)!!
        val state = from.board.syncState(id)!!
        from.board.updateSyncState(id) { it.copy(baseRev = rev, syncedHash = hash) }
        return RemoteQueue(id = id, rev = rev, content = content, editedAt = 1L, editedBy = "x", playback = playback, playbackAt = state.playbackAt)
    }

    /** A queue both devices have, in step. */
    private suspend fun shared(vararg ids: String): String {
        val id = board.startQueue(null, "Shared", episodes(*ids))
        assertTrue(tablet.board.applyRemote(sent(phone, id, 1)))
        tablet.settle()
        return id
    }

    @Test
    fun `a removal reaches the other device, which keeps its own place`() = runBlocking {
        val id = shared("y1a", "y1b", "y1c")
        tablet.board.recordPlaybackState(id, 2, "y1c", 42_000L)
        finish("y1a")
        board.sweepPlayed("test")
        val remote = sent(phone, id, 2)
        assertEquals(EpisodeMarks.State.FINISHED, remote.content!!.episodeMarks!!["y1a"]!!.state)
        assertTrue(tablet.board.applyRemote(remote.copy(playbackAt = 0L)))
        assertEquals(listOf("y1b", "y1c"), tablet.board.songIds(id))
        assertEquals(listOf(1, "y1c", 42_000L), tablet.queue(id).let { listOf(it.currentIndex, it.currentSongId, it.positionMs) })
    }

    @Test
    fun `both devices removing it by themselves end up with the same queue`() = runBlocking {
        val id = shared("y8a", "y8b")
        finish("y8a")
        board.sweepPlayed("test")
        tablet.board.releaseSweep()
        tablet.board.sweepPlayed("test")
        assertEquals(listOf("y8b"), tablet.board.songIds(id))
        // So the sync adopts the other's revision, with nothing to settle.
        val remote = sent(phone, id, 2)
        assertEquals(remote.content!!.hash(), tablet.board.localContentHash(id))
        val decision = decideContent(tablet.board.localContentHash(id), tablet.board.syncState(id), remote)
        assertTrue(decision is ContentDecision.Adopt)
    }

    @Test
    fun `a device with its own edit takes the removal and keeps the edit`() = runBlocking {
        val id = shared("y2a", "y2b")
        tablet.board.appendSongs(id, episodes("y2new"))
        finish("y2a")
        board.sweepPlayed("test")
        val remote = sent(phone, id, 2)
        assertEquals(QueueBoard.DropsOutcome.TAKEN, tablet.board.takePlayedDrops(remote))
        assertEquals(listOf("y2b", "y2new"), tablet.board.songIds(id))
        // Its edit now stands on the server's revision, to be pushed.
        val state = tablet.board.syncState(id)!!
        assertEquals(2L, state.baseRev)
        assertEquals(remote.content!!.hash(), state.syncedHash)
    }

    @Test
    fun `the device that removed takes the other's edit without the episode`() = runBlocking {
        val id = shared("y3a", "y3b")
        tablet.board.appendSongs(id, episodes("y3new"))
        val remote = sent(tablet, id, 2)
        finish("y3a")
        board.sweepPlayed("test")
        val (ids, hash) = board.onlyPlayedDrops(id)!!
        assertEquals(setOf("y3a"), ids)
        assertTrue(board.applyRemote(remote, replacing = hash, dropAgain = ids))
        assertEquals(listOf("y3b", "y3new"), board.songIds(id))
    }

    @Test
    fun `any other edit is still a conflict`() = runBlocking {
        val id = shared("y4a", "y4b")
        tablet.board.appendSongs(id, episodes("y4new"))
        finish("y4a")
        board.sweepPlayed("test")
        board.appendSongs(id, episodes("y4mine"))
        assertNull(board.onlyPlayedDrops(id))
        assertEquals(QueueBoard.DropsOutcome.NOT_DROPS, tablet.board.takePlayedDrops(sent(phone, id, 2)))
    }

    @Test
    fun `the player's own removal of a played episode is described too`() = runBlocking {
        val id = shared("y5a", "y5b")
        finish("y5a")
        board.recordQueueEdit(id, episodes("y5b"), 0, 0L)
        assertNotNull(sent(phone, id, 2).content!!.playedDrops)
        // Taking out one that is not played is an ordinary edit.
        val other = shared("y5c", "y5d")
        board.recordQueueEdit(other, episodes("y5d"), 0, 0L)
        assertNull(sent(phone, other, 2).content!!.playedDrops)
    }

    @Test
    fun `an episode an older build sends back goes again`() = runBlocking {
        val id = shared("y6a", "y6b")
        val stale = sent(tablet, id, 1)
        finish("y6a")
        board.sweepPlayed("test")
        // The old build edited its copy, which still has the episode, and won.
        sent(phone, id, 2)
        assertTrue(board.applyRemote(stale.copy(rev = 3, content = stale.content!!.copy(title = "Renamed", episodeMarks = null)), force = true))
        board.sweepPlayed("sync")
        assertEquals(listOf("y6b"), board.songIds(id))
    }

    @Test
    fun `marks and drops do not count as an edit`() = runBlocking {
        val id = shared("y7a", "y7b")
        val content = sent(phone, id, 1).content!!
        val marked = content.copy(episodeMarks = mapOf("y7a" to EpisodeMarks.Mark(EpisodeMarks.State.KEPT, 1L)), playedDrops = PlayedDrops(listOf("z"), listOf("h"), "r"))
        assertEquals(content.hash(), marked.hash())
    }
}
