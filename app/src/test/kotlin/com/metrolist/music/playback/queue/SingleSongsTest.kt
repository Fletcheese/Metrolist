package com.metrolist.music.playback.queue

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.queue.sync.PlaybackState
import com.metrolist.music.playback.queue.sync.QueueContent
import com.metrolist.music.playback.queue.sync.RemoteQueue
import com.metrolist.music.playback.queue.sync.SyncSong
import com.metrolist.music.playback.queues.ListQueue
import com.metrolist.music.playback.queues.YouTubeQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

/** "Single songs" against a real (in-memory) database and QueueBoard: the player's part is not covered here. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SingleSongsTest {
    private lateinit var database: InternalDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var board: QueueBoard

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, InternalDatabase::class.java).build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        board = QueueBoard(database.queueDao, database.dao, scope, context)
    }

    @After
    fun tearDown() {
        scope.cancel()
        database.close()
    }

    private fun song(id: String, episode: Boolean = false) =
        MediaMetadata(id = id, title = id, artists = emptyList(), duration = 100, isEpisode = episode)

    private fun items(vararg ids: String) = ids.map { song(it).toMediaItem() }

    /** A tap with another queue loaded: what is waiting comes from the saved queue. */
    private suspend fun tap(id: String) = board.startSingleSong(song(id), waiting = null, title = "Single songs")

    private suspend fun songsOf(id: String) = board.loadSongs(id).map { it.id }

    // --- Which starts are single songs ---

    @Test
    fun aSongTappedInAListIsASingleSongAndTheRestGoToAutoplay() = runBlocking {
        val queue = ListQueue(title = "All songs", items = items("a", "b", "c"), startIndex = 1, songOnly = true)
        assertTrue(queue.isSingleSong)
        assertEquals("b", queue.singleSong?.id)
        assertEquals(listOf("c"), queue.getInitialStatus().suggestions.map { it.mediaId })
    }

    @Test
    fun playlistsAlbumsAndSelectionsAreNotSingleSongsEvenWithOneSong() {
        assertFalse(ListQueue(title = "Road", items = items("a"), sourceKey = "playlist:LProad").isSingleSong)
        assertFalse(ListQueue(title = "Album", items = items("a"), sourceKey = "album:x").isSingleSong)
        assertFalse(ListQueue(title = "Selection", items = items("a")).isSingleSong)
    }

    @Test
    fun aSongFromSearchOrALinkIsASingleSong() {
        assertEquals("a", YouTubeQueue.radio(song("a")).takeIf { it.isSingleSong }?.singleSong?.id)
        assertTrue(YouTubeQueue(WatchEndpoint(videoId = "a"), song("a")).isSingleSong)
        // A pasted link: the song is not known yet.
        val link = YouTubeQueue(WatchEndpoint(videoId = "a"))
        assertTrue(link.isSingleSong)
        assertNull(link.singleSong)
    }

    @Test
    fun radioPlaylistAndMixStartsKeepTheirOwnQueue() {
        assertFalse(YouTubeQueue.radio(song("a"), isStartRadio = true).isSingleSong)
        assertFalse(YouTubeQueue(WatchEndpoint(videoId = "a", playlistId = "PL1"), song("a")).isSingleSong)
        assertFalse(YouTubeQueue(WatchEndpoint(videoId = "a", playlistId = "RDAMVMa")).isSingleSong)
        assertFalse(YouTubeQueue(WatchEndpoint(playlistId = "PL1")).isSingleSong)
    }

    @Test
    fun aSongTappedOnAnArtistPageIsASingleSongWhateverListItsLinkNames() {
        assertTrue(YouTubeQueue(WatchEndpoint(videoId = "a", playlistId = "OLAK1"), song("a"), songOnly = true).isSingleSong)
    }

    @Test
    fun anEpisodeStillGoesToPodcasts() {
        val tapped = ListQueue(items = listOf(song("e", episode = true).toMediaItem()), songOnly = true)
        assertEquals("e", tapped.podcastEpisodeToStart()?.id)
        assertEquals("e", YouTubeQueue.radio(song("e", episode = true)).podcastEpisodeToStart()?.id)
    }

    // --- The queue ---

    @Test
    fun everySingleSongUsesTheOneFixedPinnedQueue() = runBlocking {
        tap("a")
        tap("b")
        val queue = board.activeQueues.first().single()
        assertEquals(SingleSongs.ID, queue.id)
        assertEquals(SingleSongs.SOURCE_KEY, queue.sourceKey)
        assertEquals("b", queue.currentSongId)
        assertEquals(listOf("b"), songsOf(SingleSongs.ID))
        assertTrue(SingleSongs.ID in board.pinnedIds.value)
        assertTrue(autoArchivable(listOf(SingleSongs.ID), board.pinnedIds.value).isEmpty())
    }

    @Test
    fun songsAddedByHandStayAfterTheNewSong() = runBlocking {
        tap("a")
        board.recordQueueEdit(SingleSongs.ID, listOf(song("a"), song("x"), song("y")), currentIndex = 0, positionMs = 5_000)
        val started = tap("b")
        assertEquals(listOf("b", "x", "y"), started.songs.map { it.id })
        val queue = board.queueFlow(SingleSongs.ID).first()!!
        assertEquals(0, queue.currentIndex)
        assertEquals(0L, queue.positionMs)
        assertEquals(3, queue.songCount)
    }

    @Test
    fun songsAlreadyPlayedDoNotPileUp() = runBlocking {
        tap("a")
        // Autoplay carried on through two suggestions.
        board.recordQueueEdit(SingleSongs.ID, listOf(song("a"), song("r1"), song("r2")), currentIndex = 2, positionMs = 0)
        tap("b")
        assertEquals(listOf("b"), songsOf(SingleSongs.ID))
    }

    @Test
    fun aWaitingSongThatIsTappedPlaysOnce() {
        assertEquals(listOf("y", "x"), SingleSongs.start("y", listOf("x", "y")))
    }

    @Test
    fun withTheQueueLoadedThePlayersOwnWaitingSongsAreUsed() = runBlocking {
        tap("a")
        val started = board.startSingleSong(song("b"), waiting = listOf(song("x")), title = "Single songs")
        assertEquals(listOf("b", "x"), started.songs.map { it.id })
    }

    @Test
    fun theQueueHeWasInKeepsItsSongsSongAndPosition() = runBlocking {
        val road = board.startQueue("playlist:LProad", "Road", listOf(song("a"), song("b"), song("c")), startIndex = 1)
        board.recordPlaybackState(road, 1, "b", 42_000)
        val before = board.queueFlow(road).first()
        tap("b")
        assertEquals(before, board.queueFlow(road).first())
        assertEquals(listOf("a", "b", "c"), songsOf(road))
        assertEquals(2, board.activeQueues.first().size)
    }

    @Test
    fun anArchivedOrRenamedQueueIsUsedAgain() = runBlocking {
        tap("a")
        board.rename(SingleSongs.ID, "One-offs")
        board.archive(SingleSongs.ID)
        assertEquals("One-offs", tap("b").title)
        assertEquals(SingleSongs.ID, board.activeQueues.first().single().id)
        assertTrue(board.archivedQueues.first().isEmpty())
    }

    @Test
    fun unpinningIsRespected() = runBlocking {
        tap("a")
        board.setPinned(SingleSongs.ID, false)
        tap("b")
        assertFalse(SingleSongs.ID in board.pinnedIds.value)
    }

    @Test
    fun itIsTheQueueToResumeOnlyUntilAnotherQueuePlays() = runBlocking {
        tap("a")
        assertEquals(SingleSongs.ID, board.mostRecentQueue()?.first?.id)
        Thread.sleep(5)
        val road = board.startQueue("playlist:LProad", "Road", listOf(song("b")))
        assertEquals(road, board.mostRecentQueue()?.first?.id)
    }

    // --- Sync: both devices played a single song ---

    private fun remote(editedAt: Long, index: Int, vararg ids: String) =
        RemoteQueue(
            id = SingleSongs.ID,
            rev = 7,
            content = QueueContent(title = "Single songs", sourceKey = SingleSongs.SOURCE_KEY, songs = ids.map { SyncSong(id = it) }, pinned = true),
            editedAt = editedAt,
            playback = PlaybackState(currentIndex = index, currentSongId = ids[index], positionMs = 9_000),
        )

    @Test
    fun aConflictKeepsTheNewerSongAndTheOtherSidesWaitingSongs() = runBlocking {
        tap("mine")
        board.recordQueueEdit(SingleSongs.ID, listOf(song("mine"), song("x")), currentIndex = 0, positionMs = 1_000)
        assertTrue(board.applySingleSongsMerge(remote(System.currentTimeMillis() + 60_000, 1, "old", "theirs")))
        assertEquals(listOf("old", "theirs", "x"), songsOf(SingleSongs.ID))
        val queue = board.queueFlow(SingleSongs.ID).first()!!
        assertEquals("theirs", queue.currentSongId)
        assertEquals(9_000L, queue.positionMs)
    }

    @Test
    fun aConflictWithAnOlderEditKeepsThisDevicesSong() = runBlocking {
        tap("mine")
        assertTrue(board.applySingleSongsMerge(remote(1L, 0, "theirs", "y")))
        assertEquals(listOf("mine", "y"), songsOf(SingleSongs.ID))
        assertEquals("mine", board.queueFlow(SingleSongs.ID).first()?.currentSongId)
        assertEquals(7L, board.syncState(SingleSongs.ID)?.baseRev)
    }

    @Test
    fun songsAddedWithNothingLoadedGetASavedQueue() = runBlocking {
        val one = SingleSongs.queueForAdded(listOf(song("a").toMediaItem()))
        assertTrue(one.isSingleSong)
        assertEquals("a", one.singleSong?.id)

        // Several get a new queue of their own, with every song in it.
        val several = SingleSongs.queueForAdded(listOf(song("a").toMediaItem(), song("b").toMediaItem()))
        assertFalse(several.isSingleSong)
        assertNull(several.queueSourceKey)
        val status = several.getInitialStatus()
        assertEquals(listOf("a", "b"), status.items.map { it.mediaId })
        assertTrue(status.suggestions.isEmpty())
    }
}
