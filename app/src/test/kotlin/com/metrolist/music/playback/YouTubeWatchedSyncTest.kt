package com.metrolist.music.playback

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.Album
import com.metrolist.innertube.models.SongItem
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.adfree.AdFreeShows
import com.metrolist.music.playback.queue.QueueBoard
import com.metrolist.music.utils.EpisodeMarks
import com.metrolist.music.utils.EpisodeProgress
import com.metrolist.music.utils.EpisodeResumeHints
import com.metrolist.music.utils.YouTubeMarks
import com.metrolist.music.utils.episodeProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Row 252: from YouTube's answers to the lists and the queues. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class YouTubeWatchedSyncTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val internal = Room.inMemoryDatabaseBuilder(context, InternalDatabase::class.java).build()
    private val database = MusicDatabase(internal)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val board = QueueBoard(internal.queueDao, internal.dao, scope, context)

    /** Never runs anything, so no test asks YouTube for the watch history. */
    private val noScope = CoroutineScope(SupervisorJob()).apply { cancel() }

    /** What the clock says when YouTube answers. */
    private var now = System.currentTimeMillis() - 100 * HOUR

    @Before
    fun setUp() {
        EpisodeMarks.reset()
        YouTubeMarks.reset()
        YouTube.cookie = "test"
        YouTubeWatchedSync(context, noScope, { database }, { board }).also { it.clock = { now } }.start()
    }

    @After
    fun tearDown() {
        YouTube.episodesListener = null
        YouTube.cookie = null
        EpisodeMarks.reset()
        YouTubeMarks.reset()
        scope.cancel()
        internal.close()
    }

    /** A show's page, two hours after the last answer: sooner, one answer proves nothing against another. */
    private fun answer(show: String, vararg rows: Pair<String, Int>, signedIn: Boolean = true) {
        val items = rows.map { (id, p) -> SongItem(id, "Title $id", emptyList(), Album("Show", show), thumbnail = "", isEpisode = true, playbackProgressPercent = p) }
        now += 2 * HOUR
        YouTube.episodesListener!!.run { onEpisodes(account(), show, signedIn, items) }
        EpisodeResumeHints.remember(items.map { EpisodeProgress.Ref(it.id, it.playbackProgressPercent, it.duration) })
    }

    private fun episode(id: String, title: String = "Title $id", show: String = "MPSPrss") =
        MediaMetadata(id = id, title = title, artists = emptyList(), duration = 3600, album = MediaMetadata.Album(show, "Show"), isEpisode = true)

    private suspend fun shown(vararg ids: String) = database.episodeProgress(ids.map { EpisodeProgress.Ref(it, EpisodeResumeHints.youtubePercent(it), 3600) }).first()

    private suspend fun savePosition(id: String, ms: Long) = withContext(Dispatchers.IO) { internal.dao.updatePlaybackPosition(id, ms) }

    @Test
    fun `only the mark that appears later hides a part-way feed episode and takes it out of the queues`() = runBlocking {
        val id = board.startQueue(null, "One", listOf(episode("s1old"), episode("s1new"), episode("s1c")))
        listOf("s1old", "s1new").forEach {
            EpisodeResumeHints.rememberHosting(it, byPublisher = true)
            savePosition(it, 900_000L)
        }
        board.releaseSweep()
        answer("MPSPrss", "s1old" to 100, "s1new" to 0, "s1c" to 0)
        assertEquals(mapOf("s1old" to 25, "s1new" to 25), shown("s1old", "s1new", "s1c").filterValues { it > 0 })
        answer("MPSPrss", "s1old" to 100, "s1new" to 100, "s1c" to 0)
        assertEquals(mapOf("s1old" to 25, "s1new" to 100), shown("s1old", "s1new", "s1c").filterValues { it > 0 })
        board.sweepPlayed("test")
        assertEquals(listOf("s1old", "s1c"), board.songIds(id))
        // The other devices are told, and that it was YouTube that said so.
        assertEquals("s1new", EpisodeMarks.get("s1new")!!.video)
        val sent = board.exportForSync(id)!!.first
        assertEquals("s1new", sent.episodeMarks!!["s1new"]!!.video)
        assertEquals(listOf("s1new"), sent.playedDrops!!.ids.toList())
    }

    @Test
    fun `while the first clear-out is held a new mark only hides it from the lists`() = runBlocking {
        val id = board.startQueue(null, "One", listOf(episode("s2a"), episode("s2b")))
        java.io.File(context.noBackupFilesDir, "played_sweep_released").delete()
        answer("MPSPrss", "s2a" to 0, "s2b" to 1)
        answer("MPSPrss", "s2a" to 100, "s2b" to 1)
        assertEquals(100, shown("s2a")["s2a"])
        board.sweepPlayed("test")
        assertFalse(board.sweepReleased())
        assertEquals(listOf("s2a", "s2b"), board.songIds(id))
        assertEquals(listOf("s2a" to "watched on YouTube since"), board.playedInQueues().map { it.episodeId to it.reason })
        // Nor is another device told, which could take it out and send that back.
        assertNull(board.exportForSync(id)!!.first.episodeMarks!!["s2a"])
        // Finished here as well: that was never held.
        EpisodeMarks.set("s2a", EpisodeMarks.State.FINISHED)
        assertEquals(EpisodeMarks.State.FINISHED, board.exportForSync(id)!!.first.episodeMarks!!["s2a"]!!.state)
        board.sweepPlayed("test")
        assertEquals(listOf("s2b"), board.songIds(id))
    }

    @Test
    fun `started again here it stays, until it is finished in YouTube again`() = runBlocking {
        board.startQueue(null, "One", listOf(episode("s3a"), episode("s3b")))
        answer("MPSPrss", "s3a" to 0, "s3b" to 1)
        answer("MPSPrss", "s3a" to 100, "s3b" to 1)
        assertEquals(setOf("s3a"), board.keepPlayed(listOf("s3a")))
        answer("MPSPrss", "s3a" to 100, "s3b" to 1)
        assertEquals(EpisodeMarks.State.KEPT, EpisodeMarks.state("s3a"))
    }

    @Test
    fun `the one playing here is left alone, and a signed-out answer changes nothing`() = runBlocking {
        answer("MPSPrss", "s4a" to 0, "s4b" to 1)
        board.loadedSongId = "s4a"
        board.playerPlaying = true
        answer("MPSPrss", "s4a" to 100, "s4b" to 1)
        assertNull(EpisodeMarks.get("s4a"))
        board.playerPlaying = false
        answer("MPSPrss", "s4a" to 100, "s4b" to 100, signedIn = false)
        assertNull(EpisodeMarks.get("s4a"))
        answer("MPSPrss", "s4a" to 100, "s4b" to 1)
        assertEquals(EpisodeMarks.State.FINISHED, EpisodeMarks.state("s4a"))
    }

    @Test
    fun `finishing the video version finishes the feed episode, unless FletchTunes played it`() = runBlocking {
        val show = AdFreeShows.HARDCORE_HISTORY
        val account = youTubeAccountKey()!!
        fun history(at: Long, vararg rows: Pair<String, Int>) =
            YouTubeMarks.observeHistory(
                account,
                rows.map { (n, p) -> YouTubeMarks.HistoryRow("video$n", p, YouTubeMarks.Upload("Show $n - Something", show.key, 3600)) },
                signedIn = true,
                now = at,
            )
        val now = System.currentTimeMillis()
        history(now - 9 * HOUR, "902" to 100, "903" to 20, "904" to 20)
        YouTubeMarks.told(account, "video903", now - 8 * HOUR)
        history(now - 5 * HOUR, "902" to 100, "903" to 100, "904" to 100)
        val rows = listOf("904", "903", "902").map { SongItem("feed$it", "Show $it - Something", emptyList(), thumbnail = "", isEpisode = true, playbackProgressPercent = 0) }
        YouTube.episodesListener!!.run { onEpisodes(account(), show.podcastIds.first(), true, rows) }
        assertEquals("video904", EpisodeMarks.get("feed904")!!.video)
        assertTrue(EpisodeProgress.isPlayed(shown("feed904")["feed904"]))
        assertNull(EpisodeMarks.get("feed903"))
        assertNull(EpisodeMarks.get("feed902"))
        // Its own 0% in the feed does not undo that.
        YouTube.episodesListener!!.run { onEpisodes(account(), show.podcastIds.first(), true, rows) }
        assertEquals(EpisodeMarks.State.FINISHED, EpisodeMarks.state("feed904"))
    }

    /** One row of New Episodes ([show] null) or of a show's page, as they come within a second on a first start. */
    private fun oneRow(id: String, show: String?, percent: Int) {
        val row = SongItem(id, "Title $id", emptyList(), Album("Show", "MPSPfirst"), thumbnail = "", isEpisode = true, playbackProgressPercent = percent)
        YouTube.episodesListener!!.run { onEpisodes(account(), show, true, listOf(row)) }
        EpisodeResumeHints.remember(listOf(EpisodeProgress.Ref(id, percent, 3600)))
    }

    @Test
    fun `two answers that disagree on the first start are not a watch`() = runBlocking {
        val id = board.startQueue(null, "One", listOf(episode("s5a"), episode("s5b")))
        savePosition("s5a", 900_000L)
        oneRow("s5a", show = null, percent = 0)
        now += 297
        oneRow("s5a", show = "MPSPfirst", percent = 100)
        assertNull(EpisodeMarks.get("s5a"))
        assertTrue(board.playedInQueues().isEmpty())
        board.releaseSweep()
        board.sweepPlayed("test")
        assertEquals(listOf("s5a", "s5b"), board.songIds(id))
    }

    @Test
    fun `starting an episode only YouTube calls finished keeps the place saved here`() = runBlocking {
        board.startQueue(null, "One", listOf(episode("s6a"), episode("s6b")))
        savePosition("s6a", 900_000L)
        savePosition("s6b", 900_000L)
        EpisodeMarks.set("s6a", EpisodeMarks.State.FINISHED, video = "s6a")
        // Finished here: that one starts from the top.
        EpisodeMarks.set("s6b", EpisodeMarks.State.FINISHED)
        assertEquals(setOf("s6a", "s6b"), board.keepPlayed(listOf("s6a", "s6b")))
        val positions = withContext(Dispatchers.IO) { listOf("s6a", "s6b").map { internal.dao.getPlaybackPosition(it) } }
        assertEquals(listOf(900_000L, null), positions)
        assertEquals(EpisodeMarks.State.KEPT, EpisodeMarks.state("s6a"))
    }

    @Test
    fun `finished in YouTube after the first look it is marked and leaves the queue, whichever lists are read`() = runBlocking {
        val id = board.startQueue(null, "One", listOf(episode("s7a"), episode("s7b")))
        savePosition("s7a", 900_000L)
        board.releaseSweep()
        oneRow("s7a", show = null, percent = 20)
        oneRow("s7a", show = "MPSPfirst", percent = 20)
        now += 6 * HOUR
        oneRow("s7a", show = null, percent = 100)
        assertNull(EpisodeMarks.get("s7a"))
        oneRow("s7a", show = "MPSPfirst", percent = 100)
        assertEquals("s7a", EpisodeMarks.get("s7a")!!.video)
        board.sweepPlayed("test")
        assertEquals(listOf("s7b"), board.songIds(id))
    }

    /** The files as the first build with this left them, then the same two answers again. */
    @Test
    fun `the first build's false mark goes, does not come back, was not sent, and the place stands`() = runBlocking {
        val id = board.startQueue(null, "One", listOf(episode("s8a"), episode("s8b")))
        java.io.File(context.noBackupFilesDir, "played_sweep_released").delete()
        savePosition("s8a", 900_000L)
        val falseMark = EpisodeMarks.Mark(EpisodeMarks.State.FINISHED, now, video = "s8a")
        // While the clear-out is held, that build did not send it.
        val marks = java.io.File(context.filesDir, "test_episode_marks.json")
        marks.writeText("""{"s8a":{"state":"FINISHED","at":$now,"video":"s8a"},"s8b":{"state":"FINISHED","at":$now}}""")
        val seen = java.io.File(context.noBackupFilesDir, "test_youtube_marks.json")
        seen.writeText("""{"${youTubeAccountKey()}":{"readings":{"s8a":{"seen":"NEW","at":${now + 297},"after":$now}}}}""")
        EpisodeMarks.attach(marks)
        YouTubeMarks.attach(seen)
        assertNull(EpisodeMarks.get("s8a"))
        assertNull(YouTubeMarks.reading(youTubeAccountKey()!!, "s8a"))
        repeat(3) {
            oneRow("s8a", show = null, percent = 0)
            now += 297
            oneRow("s8a", show = "MPSPfirst", percent = 100)
            now += 6 * HOUR
        }
        EpisodeMarks.merge(mapOf("s8a" to falseMark))
        assertNull(EpisodeMarks.get("s8a"))
        assertEquals(setOf("s8b"), board.exportForSync(id)!!.first.episodeMarks!!.keys)
        assertEquals(listOf("s8b"), board.playedInQueues().map { it.episodeId })
        assertTrue(board.keepPlayed(listOf("s8a")).isEmpty())
        val saved = withContext(Dispatchers.IO) { internal.dao.getPlaybackPosition("s8a") }
        assertEquals(900_000L, saved)
        assertEquals(900_000L, EpisodeProgress.resumeAt(EpisodeResumeHints.youtubePercent("s8a"), saved, 3_600_000L, EpisodeMarks.get("s8a"), onYouTube = false))
        // What was finished here still leaves at once, held or not.
        board.sweepPlayed("test")
        assertEquals(listOf("s8a"), board.songIds(id))
        assertFalse(board.sweepReleased())
        EpisodeMarks.awaitWrites()
        assertFalse("s8a" in marks.readText())
    }

    /** The first build's own rule: such a mark is not sent while the clear-out is held. */
    @Test
    fun `a mark on YouTube's word is not sent while held`() = runBlocking {
        val id = board.startQueue(null, "One", listOf(episode("s9a"), episode("s9b")))
        java.io.File(context.noBackupFilesDir, "played_sweep_released").delete()
        EpisodeMarks.set("s9a", EpisodeMarks.State.FINISHED, video = "s9a")
        assertTrue(board.exportForSync(id)!!.first.episodeMarks!!.isEmpty())
        board.releaseSweep()
        assertEquals(setOf("s9a"), board.exportForSync(id)!!.first.episodeMarks!!.keys)
    }

    private companion object {
        const val HOUR = 60 * 60_000L
    }
}
