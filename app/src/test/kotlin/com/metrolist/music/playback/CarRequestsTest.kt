/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.exoplayer.offline.Download
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.util.concurrent.ListenableFuture
import com.metrolist.innertube.models.Artist
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.pages.HomePage
import com.metrolist.music.R
import com.metrolist.music.constants.AndroidAutoMyMusicPlaylistKey
import com.metrolist.music.constants.HidePlayedEpisodesKey
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.Playlist
import com.metrolist.music.db.entities.AlbumEntity
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.SongAlbumMap
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.logging.AppLog
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.queue.PlaylistLink
import com.metrolist.music.playback.queue.PlaylistQueues
import com.metrolist.music.playback.queue.QueueBoard
import com.metrolist.music.playback.queues.ListQueue
import com.metrolist.music.playback.queues.Queue
import com.metrolist.music.utils.NewReleaseMix
import com.metrolist.music.utils.dataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.LocalDateTime
import java.util.concurrent.CopyOnWriteArrayList

/** Row 81: what the car's requests do, against a real (in-memory) database and QueueBoard. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CarRequestsTest {
    private lateinit var database: InternalDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var board: QueueBoard
    private lateinit var callback: MediaLibrarySessionCallback

    // What reached the player's side.
    private val resumed = mutableListOf<String>()
    private val songsLoadedToResume = mutableListOf<Int>()
    private val started = mutableListOf<String>()
    private val singles = mutableListOf<String?>()
    private val startedQueues = mutableListOf<Queue>()
    private var playedLoaded = 0
    private var episodeFetches = 0

    private val songsILike = PlaylistEntity(id = "LPlike", name = "3.\uD83C\uDFB8 Songs I like", bookmarkedAt = LocalDateTime.now())
    private val gym = PlaylistEntity(id = "LPgym", name = "Gym", bookmarkedAt = LocalDateTime.now())

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, InternalDatabase::class.java).build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        board = QueueBoard(database.queueDao, database.dao, scope, context)
        runBlocking { context.dataStore.edit { it.clear() } }
        val links = PlaylistQueues(board, database.dao)
        val downloads = bare<DownloadUtil>().also { util ->
            DownloadUtil::class.java.getDeclaredField("downloads").apply { isAccessible = true }
                .set(util, MutableStateFlow(emptyMap<String, Download>()))
        }
        callback = MediaLibrarySessionCallback(NamedResources(context), MusicDatabase(database), downloads, board, links)
        // The real lookup of the playlist's queue; only the player itself is left out.
        callback.resumeLinked = { link, queue, shuffle, _ ->
            songsLoadedToResume += (queue as ListQueue).items.size
            links.find(link)?.also { resumed += "${it.id} shuffle=$shuffle" } != null
        }
        callback.prepareQueue = { queue, title, _, shuffle, _ -> started += "$title ${queue.queueSourceKey} shuffle=$shuffle" }
        callback.playSingleSong = {
            startedQueues += it
            singles += it.takeIf { queue -> queue.isSingleSong }?.singleSong?.id
        }
        callback.playLoaded = { playedLoaded++ }
    }

    @After
    fun tearDown() {
        AppLog.sink = null
        callback.release()
        scope.cancel()
        database.close()
    }

    @Test
    fun `an empty voice request never sets an empty queue`() {
        // "Play some music on FletchTunes" in the car: Media3 sends no media id and a blank query,
        // and puts whatever list comes back into the player. Only a failed request leaves the
        // player as it was.
        assertNull(songsSet(voiceRequest("")))
    }

    @Test
    fun `browsing still works after the app started a queue itself`() {
        val id = runBlocking { board.startQueue("list:Road", "Road", listOf(MediaMetadata("a", "a", emptyList(), 100))) }
        // Fails on purpose: Media3 is to leave the player to the app.
        assertNull(songsSet(MediaItem.Builder().setMediaId("$AA_QUEUES/$id").build()))
        val children = callback.onGetChildren(bare<MediaLibrarySession>(), bare(), MusicService.ROOT, 0, 100, null)
        assertTrue(await(children))
        assertFalse(children.isCancelled)
    }

    @Test
    fun `an empty voice request starts Songs I like shuffled when it has no queue`() {
        add(gym, "x")
        add(songsILike, "a", "b", "c")
        assertEquals(listOf("a", "b", "c"), songsSet(voiceRequest("")))
        assertEquals(listOf("${songsILike.name} playlist:LPlike shuffle=true"), started)
        assertTrue(resumed.isEmpty())
        assertEquals(0, playedLoaded)
    }

    @Test
    fun `My music carries on in the queue it has, by voice and by tap, without shuffling it`() {
        add(songsILike, "a", "b")
        val id = queueOf(songsILike, "a", "b")
        val requests = listOf(voiceRequest(""), voiceRequest("play my music on FletchTunes"), voiceRequest("songs I like"), tap(MyMusic.MEDIA_ID))
        for (request in requests) assertNull(songsSet(request))
        assertEquals(List(requests.size) { "$id shuffle=false" }, resumed)
        assertTrue(started.isEmpty())
        // The playlist itself was not loaded for it (row 277).
        assertEquals(List(requests.size) { 0 }, songsLoadedToResume)
    }

    @Test
    fun `asking for a shuffle shuffles the queue My music has`() {
        add(songsILike, "a", "b")
        val id = queueOf(songsILike, "a", "b")
        assertNull(songsSet(voiceRequest("shuffle my music")))
        assertEquals(listOf("$id shuffle=true"), resumed)
    }

    @Test
    fun `with no Songs I like playlist what is loaded plays on`() {
        add(gym, "x")
        assertNull(songsSet(voiceRequest("")))
        assertNull(songsSet(voiceRequest("my music")))
        assertNull(songsSet(tap(MyMusic.MEDIA_ID)))
        assertEquals(3, playedLoaded)
        assertTrue(started.isEmpty() && resumed.isEmpty())
    }

    @Test
    fun `an empty My music playlist leaves the player alone`() {
        add(songsILike)
        assertNull(songsSet(voiceRequest("")))
        assertTrue(started.isEmpty())
    }

    @Test
    fun `the playlist chosen in Settings is My music`() {
        add(songsILike, "a")
        add(gym, "x", "y")
        choose(gym.id)
        assertEquals(listOf("x", "y"), songsSet(voiceRequest("some music")))
        // Deleted since: back to the default.
        choose("LPgone")
        assertEquals(listOf("a"), songsSet(voiceRequest("some music")))
    }

    @Test
    fun `one tap plays a playlist from the top, or carries on in its queue`() {
        add(gym, "x", "y")
        assertEquals(listOf("x", "y"), songsSet(tap(playlistMediaId(gym.id))))
        assertEquals(listOf("Gym playlist:LPgym shuffle=false"), started)
        val id = queueOf(gym, "x", "y")
        assertNull(songsSet(tap(playlistMediaId(gym.id))))
        assertEquals(listOf("$id shuffle=false"), resumed)
    }

    @Test
    fun `an empty playlist leaves the player alone`() {
        add(gym)
        assertNull(songsSet(tap(playlistMediaId(gym.id))))
        assertTrue(started.isEmpty())
    }

    @Test
    fun `My music leads the Playlists tab, then playlists by name, then the built-in lists`() {
        add(gym, "x")
        add(PlaylistEntity(id = "LPch", name = "chill", bookmarkedAt = LocalDateTime.now()), "y")
        add(songsILike, "a")
        val tab = children(MusicService.PLAYLIST)
        assertEquals(
            listOf(MyMusic.MEDIA_ID, "playlist/LPlike/", "playlist/LPch/", "playlist/LPgym/", AA_DISCOVER, AA_NEW_EPISODES, AA_DISCOVER_MIX, AA_NEW_RELEASE_MIX, "playlist/LP_LIKED", "playlist/LP_DOWNLOADED"),
            tab.map { it.mediaId },
        )
        assertEquals(List(4) { true } + List(6) { false }, tab.map { it.mediaMetadata.isPlayable })
        assertEquals(List(4) { false } + List(6) { true }, tab.map { it.mediaMetadata.isBrowsable })
        assertEquals(songsILike.name, tab.first().mediaMetadata.subtitle)
        // A page at a time gives the same list.
        assertEquals(tab.map { it.mediaId }, (0..3).flatMap { children(MusicService.PLAYLIST, it, 3) }.map { it.mediaId })
    }

    @Test
    fun `New Release Mix says so when there is none, and nothing else plays for it`() {
        add(gym, "New Release Mix Tape")
        val realHome = NewReleaseMix.home
        try {
            for ((home, text) in listOf(
                Result.success(HomePage(null, emptyList())) to R.string.new_release_mix_not_found,
                Result.failure<HomePage>(IOException("no network")) to R.string.account_mix_unreachable,
            )) {
                NewReleaseMix.home = { home }
                val message = children(AA_NEW_RELEASE_MIX).single()
                assertEquals("s$text", message.mediaMetadata.title)
                assertFalse(message.mediaMetadata.isPlayable!!)
                assertTrue(children(message.mediaId).isEmpty())
                assertNull(songsSet(voiceRequest("play new release mix")))
            }
            assertTrue(started.isEmpty() && resumed.isEmpty() && singles.isEmpty())
        } finally {
            NewReleaseMix.home = realHome
        }
    }

    @Test
    fun `My music leads the Queues tab, and is left out when there is no such playlist`() {
        add(gym, "x")
        val id = queueOf(gym, "x")
        assertEquals(listOf("$AA_QUEUES/$id"), children(AA_QUEUES).map { it.mediaId })
        add(songsILike, "a")
        assertEquals(listOf(MyMusic.MEDIA_ID, "$AA_QUEUES/$id"), children(AA_QUEUES).map { it.mediaId })
    }

    @Test
    fun `New Episodes lists them as on the phone, and one tap plays an episode in Podcasts`() {
        newEpisodes("ep1", "ep2", "ep3")
        runBlocking(Dispatchers.IO) {
            // Played to its end here.
            database.dao.insert(SongEntity(id = "ep2", title = "ep2", duration = 100, isEpisode = true, playbackPosition = 100_000))
        }
        assertTrue(isBrowsableMediaId(AA_NEW_EPISODES))
        val list = children(AA_NEW_EPISODES)
        assertEquals(listOf("$AA_NEW_EPISODES/ep1", "$AA_NEW_EPISODES/ep3"), list.map { it.mediaId })
        assertTrue(list.all { it.mediaMetadata.isPlayable == true && it.mediaMetadata.isBrowsable == false })
        assertEquals("Night Signal", list.first().mediaMetadata.subtitle)

        assertNull(songsSet(tap(list.last().mediaId)))
        val started = startedQueues.single() as ListQueue
        // What MusicService.playQueue() sends to the Podcasts queue.
        assertEquals("ep3", started.podcastEpisodeToStart()?.id)
        assertEquals("one browse for the list and the tap", 1, episodeFetches)

        runBlocking { ApplicationProvider.getApplicationContext<Context>().dataStore.edit { it[HidePlayedEpisodesKey] = false } }
        assertEquals(3, children(AA_NEW_EPISODES).size)
    }

    @Test
    fun `an episode tapped in a list from before the app restarted is looked up again`() {
        newEpisodes("ep1")
        assertNull(songsSet(tap("$AA_NEW_EPISODES/ep1")))
        assertEquals("ep1", (startedQueues.single() as ListQueue).podcastEpisodeToStart()?.id)
        assertNull(songsSet(tap("$AA_NEW_EPISODES/gone")))
        assertEquals(1, startedQueues.size)
    }

    @Test
    fun `New Episodes says so when there are none or YouTube is out of reach`() {
        newEpisodes()
        assertEquals("s${R.string.no_new_episodes}", children(AA_NEW_EPISODES).single().mediaMetadata.title)
        callback.newEpisodes.fetch = { Result.failure(IOException("no network")) }
        val message = children(AA_NEW_EPISODES).single()
        assertEquals("s${R.string.account_mix_unreachable}", message.mediaMetadata.title)
        assertFalse(message.mediaMetadata.isPlayable!!)
        assertTrue(children(message.mediaId).isEmpty())
    }

    @Test
    fun `each queue in the Queues tab has its current song's artwork, in the queues' order`() {
        runBlocking(Dispatchers.IO) {
            listOf("a", "b").forEach { database.dao.insert(SongEntity(id = it, title = it, thumbnailUrl = "https://example.com/$it.jpg")) }
            database.dao.insert(SongEntity(id = "c", title = "c"))
        }
        listOf("One" to "a", "Two" to "b", "Three" to "c", "Four" to "a").forEach { (name, song) ->
            runBlocking { board.startQueue("list:$name", name, listOf(MediaMetadata(song, song, emptyList(), 100))) }
        }
        val queues = runBlocking { board.activeQueues.first() }
        val tab = children(AA_QUEUES)
        assertEquals(4, tab.size)
        assertEquals(queues.map { it.title }, tab.map { it.mediaMetadata.title })
        val artwork = tab.associate { it.mediaMetadata.title.toString() to it.mediaMetadata.artworkUri.toString() }
        assertEquals("https://example.com/a.jpg", artwork["One"])
        assertEquals("https://example.com/b.jpg", artwork["Two"])
        assertEquals("https://example.com/a.jpg", artwork["Four"])
        assertTrue(artwork.getValue("Three").startsWith("android.resource://"))
    }

    @Test
    fun `one song picked in the car or asked for by voice plays in Single songs`() {
        add(gym, "Zebra Quartz", "Other")
        val library = LocalDateTime.now()
        runBlocking(Dispatchers.IO) {
            listOf("Zebra Quartz", "Other").forEach { database.dao.update(SongEntity(id = it, title = it, inLibrary = library)) }
        }
        val requests = listOf(tap("${MusicService.SONG}/Zebra Quartz"), tap("${MusicService.SEARCH}/zebra/Zebra Quartz"), voiceRequest("zebra quartz"))
        for (request in requests) assertNull(songsSet(request))
        assertEquals(List<String?>(requests.size) { "Zebra Quartz" }, singles)
        assertTrue(started.isEmpty() && resumed.isEmpty())
    }

    @Test
    fun `a song tapped in an album plays in the album's queue`() {
        addAlbum()
        // No queue yet: a new one under the album's key, from the tapped song.
        assertEquals(listOf("a", "b"), songsSet(tap("${MusicService.ALBUM}/MPREb_1/b")))
        assertEquals(listOf("Night Drive album:MPREb_1 shuffle=false"), started)
        val id = albumQueue()
        val tapped = mutableListOf<String?>()
        callback.resumeLinked = { link, _, shuffle, song ->
            tapped += "${link.key} $shuffle ${song?.mediaId}"
            true
        }
        assertNull(songsSet(tap("${MusicService.ALBUM}/MPREb_1/b")))
        assertEquals(listOf<String?>("album:MPREb_1 false b"), tapped)
        assertEquals(listOf("a", "b"), runBlocking { board.songIds(id) })
    }

    @Test
    fun `an album asked for by voice carries on in its queue, shuffled only if asked`() {
        addAlbum()
        assertEquals(listOf("a", "b"), songsSet(albumByVoice("play Night Drive")))
        assertEquals(setOf("a", "b"), songsSet(albumByVoice("shuffle Night Drive"))?.toSet())
        assertEquals(listOf("Night Drive album:MPREb_1 shuffle=false", "Night Drive album:MPREb_1 shuffle=true"), started)
        val id = albumQueue()
        assertNull(songsSet(albumByVoice("play Night Drive")))
        assertNull(songsSet(albumByVoice("shuffle Night Drive")))
        assertEquals(listOf("$id shuffle=false", "$id shuffle=true"), resumed)
    }

    @Test
    fun `the log says which screen the car opened and what came back`() {
        add(gym, "a", "b")
        val log = recordLog()
        children(MusicService.PLAYLIST)
        children("${MusicService.PLAYLIST}/LPgym")
        children("${MusicService.PLAYLIST}/LPnone", page = 1)
        // A screen is logged just after its answer is handed over.
        val deadline = System.nanoTime() + 10_000_000_000L
        while (log.count { it.first == "browse.screen" } < 3 && System.nanoTime() < deadline) Thread.sleep(5)
        val screens = log.filter { it.first == "browse.screen" }.map { it.second }
        assertEquals(listOf("playlist", "playlist", "playlist"), screens.map { it["screen"] })
        assertEquals(listOf(null, "LPgym", "LPnone"), screens.map { it["id"] })
        // Shuffle and the two songs.
        assertEquals(3, screens[1]["items"])
        assertEquals(listOf("ok", "ok", "empty"), screens.map { it["result"] })
        assertTrue(screens.all { it["ms"] is Long })
    }

    @Test
    fun `the log follows a tap in the car to its songs`() {
        addAlbum()
        val log = recordLog()
        assertEquals(listOf("a", "b"), songsSet(tap("${MusicService.ALBUM}/MPREb_1/b")))
        assertEquals(listOf("start.request", "start.queue_loaded"), log.map { it.first })
        val request = log[0].second
        assertEquals(listOf("album", "MPREb_1", "b"), listOf(request["kind"], request["list"], request["song"]))
        assertEquals(2, log[1].second["songs"])
        assertEquals(request["sid"], log[1].second["sid"])
    }

    @Test
    fun `the log says when a request found nothing`() {
        val log = recordLog()
        assertNull(songsSet(tap("${MusicService.PLAYLIST}/LPnone/${MusicService.SHUFFLE_ACTION}")))
        assertEquals("nothing_found", log.last { it.first == "start.end" }.second["result"])
    }

    @Test
    fun `the log says what a voice request was taken for`() {
        addAlbum()
        val log = recordLog()
        assertEquals(listOf("a", "b"), songsSet(albumByVoice("play Night Drive")))
        val heard = log.single { it.first == "voice.heard" }.second
        assertEquals("play Night Drive", heard["query"])
        assertEquals("album", heard["taken_as"])
        val match = log.single { it.first == "voice.match" }.second
        assertEquals(listOf("album", "Night Drive"), listOf(match["as"], match["name"]))
        assertEquals("voice", log.single { it.first == "start.request" }.second["kind"])
        assertEquals(1, setOf(heard["sid"], match["sid"], log.single { it.first == "start.request" }.second["sid"]).size)
    }

    @Test
    fun `only a request that names nothing counts as an empty voice request`() {
        assertEquals("", voiceRequest("").voiceQuery())
        assertEquals("", voiceRequest(null).voiceQuery())
        assertEquals("hello", voiceRequest("hello").voiceQuery())
        assertNull(tap(MyMusic.MEDIA_ID).voiceQuery())
        assertNull(MediaItem.fromUri("https://example.com/a.mp3").voiceQuery())
    }

    /** What reaches the log from here on. */
    // What arms FocusRetry. The caller is told apart by a real session, so these use one.

    @Test
    fun `a song picked in the car arms the retry with its log id`() {
        val log = recordLog()
        withSession { session ->
            assertTrue(await(callback.onSetMediaItems(session, car, mutableListOf(voiceRequest("")), C.INDEX_UNSET, C.TIME_UNSET)))
            assertEquals(listOf(loggedStart(log)), armed)
            assertTrue(await(callback.onSetMediaItems(session, headset, mutableListOf(voiceRequest("")), C.INDEX_UNSET, C.TIME_UNSET)))
            assertEquals(1, armed.size)
        }
    }

    @Test
    fun `the car resuming with nothing loaded arms the retry with its log id`() {
        val log = recordLog()
        withSession { session ->
            // Only asks what could be resumed.
            callback.onPlaybackResumption(session, car, false)
            callback.onPlaybackResumption(session, headset, true)
            assertEquals(emptyList<Int?>(), armed)
            callback.onPlaybackResumption(session, car, true)
            assertEquals(listOf(loggedStart(log)), armed)
        }
    }

    @Test
    fun `Play from the car with a queue loaded arms the retry without a log id`() {
        withSession { session ->
            callback.onPlayerCommandRequest(session, headset, Player.COMMAND_PLAY_PAUSE)
            callback.onPlayerCommandRequest(session, car, Player.COMMAND_SEEK_TO_NEXT)
            assertEquals(emptyList<Int?>(), armed)
            callback.onPlayerCommandRequest(session, car, Player.COMMAND_PLAY_PAUSE)
            assertEquals(listOf<Int?>(null), armed)
        }
        armed.clear()
        // The same command while it plays is a pause.
        withSession(playing = true) { session ->
            callback.onPlayerCommandRequest(session, car, Player.COMMAND_PLAY_PAUSE)
            assertEquals(emptyList<Int?>(), armed)
        }
    }

    private val armed = mutableListOf<Int?>()
    private val car = controller("com.google.android.projection.gearhead")
    private val headset = controller("com.android.bluetooth")

    private fun controller(packageName: String): MediaSession.ControllerInfo =
        MediaSession.ControllerInfo.createTestOnlyControllerInfo(
            packageName,
            /* pid = */ 1,
            /* uid = */ 1,
            /* libraryVersion = */ 0,
            /* interfaceVersion = */ 0,
            /* trusted = */ true,
            /* connectionHints = */ Bundle.EMPTY,
            /* isPackageNameVerified = */ true,
        )

    /** The id of the last start in [log]. */
    private fun loggedStart(log: List<Pair<String, Map<String, Any?>>>) =
        log.last { it.first == "start.request" }.second.getValue("sid")

    /** A session on a player that does nothing, for [block], which must not need the service. */
    private fun withSession(playing: Boolean = false, block: (MediaSession) -> Unit) {
        callback.carAsksToPlay = { armed += it }
        val player =
            object : SimpleBasePlayer(Looper.getMainLooper()) {
                override fun getState(): State =
                    State.Builder()
                        .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
                        .setPlayWhenReady(playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                        .build()
            }
        val session = MediaSession.Builder(ApplicationProvider.getApplicationContext(), player).setId("test").build()
        try {
            block(session)
        } finally {
            session.release()
        }
    }

    private fun recordLog(): List<Pair<String, Map<String, Any?>>> {
        // A start left open by an earlier test would be logged as replaced.
        AppLog.sink = AppLog.Sink { _, _ -> }
        AppLog.starts.end(AppLog.starts.request("test", "test"), "over")
        val log = CopyOnWriteArrayList<Pair<String, Map<String, Any?>>>()
        AppLog.sink = AppLog.Sink { name, fields -> log += name to fields.toMap() }
        return log
    }

    private fun add(playlist: PlaylistEntity, vararg ids: String) = runBlocking {
        withContext(Dispatchers.IO) {
            database.dao.insert(playlist)
            ids.forEach { database.dao.insert(SongEntity(id = it, title = it)) }
        }
        database.dao.addSongsToPlaylist(Playlist(playlist, 0, emptyList()), ids.map { it to null }, false)
    }

    /** What YouTube Music gives as New Episodes. */
    private fun newEpisodes(vararg ids: String) {
        callback.newEpisodes.fetch = {
            episodeFetches++
            Result.success(
                ids.map { SongItem(id = it, title = it, artists = listOf(Artist("Night Signal", null)), thumbnail = "https://example.com/$it.jpg", isEpisode = true) },
            )
        }
        callback.newEpisodes.fillShows = { it }
    }

    private fun queueOf(playlist: PlaylistEntity, vararg ids: String): String = runBlocking {
        board.startQueue(PlaylistLink.of(playlist).key, playlist.name, ids.map { MediaMetadata(it, it, emptyList(), 100) })
    }

    private fun addAlbum() = runBlocking(Dispatchers.IO) {
        val library = LocalDateTime.now()
        database.dao.insert(AlbumEntity(id = "MPREb_1", title = "Night Drive", songCount = 2, duration = 200))
        listOf("a", "b").forEachIndexed { index, id ->
            database.dao.insert(SongEntity(id = id, title = id, albumId = "MPREb_1", inLibrary = library))
            database.dao.insert(SongAlbumMap(songId = id, albumId = "MPREb_1", index = index))
        }
    }

    private fun albumQueue(): String = runBlocking {
        board.startQueue("album:MPREb_1", "Night Drive", listOf("a", "b").map { MediaMetadata(it, it, emptyList(), 100) })
    }

    /** Assistant names an album in the request's extras. */
    private fun albumByVoice(query: String): MediaItem {
        val extras = Bundle().apply {
            putString(VoiceQuery.EXTRA_FOCUS, "vnd.android.cursor.item/album")
            putString(VoiceQuery.EXTRA_ALBUM, "Night Drive")
        }
        return MediaItem.Builder()
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery(query).setExtras(extras).build())
            .build()
    }

    private fun choose(playlistId: String) = runBlocking<Unit> {
        ApplicationProvider.getApplicationContext<Context>().dataStore.edit { it[AndroidAutoMyMusicPlaylistKey] = playlistId }
    }

    private fun children(parentId: String, page: Int = 0, pageSize: Int = 100): List<MediaItem> {
        val future = callback.onGetChildren(bare<MediaLibrarySession>(), bare(), parentId, page, pageSize, null)
        assertTrue(await(future))
        return future.get().value!!
    }

    private fun tap(mediaId: String) = MediaItem.Builder().setMediaId(mediaId).build()

    private fun voiceRequest(query: String?) =
        MediaItem.Builder()
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery(query).build())
            .build()

    /** The songs Media3 would put in the player for [request], or null if it would leave the player alone. */
    private fun songsSet(request: MediaItem): List<String>? {
        val future = callback.onSetMediaItems(bare<MediaSession>(), bare(), mutableListOf(request), C.INDEX_UNSET, C.TIME_UNSET)
        assertTrue("the request never finished", await(future))
        return runCatching { future.get().mediaItems.map { it.mediaId } }.getOrNull()
    }

    /** Runs the main looper until [future] is done, which work handed to the main thread needs. */
    private fun await(future: ListenableFuture<*>): Boolean {
        val deadline = System.nanoTime() + 20_000_000_000L
        while (!future.isDone && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return future.isDone
    }

    /** An instance with nothing set up, for arguments that are only passed along. */
    private inline fun <reified T> bare(): T {
        val unsafe = Class.forName("sun.misc.Unsafe")
        val instance = unsafe.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return unsafe.getMethod("allocateInstance", Class::class.java).invoke(instance, T::class.java) as T
    }
}

/** Unit tests are built without the app's resources, so strings and icons get stand-in names. */
@Suppress("DEPRECATION")
private class NamedResources(base: Context) : ContextWrapper(base) {
    private val named = object : Resources(base.assets, base.resources.displayMetrics, base.resources.configuration) {
        override fun getText(id: Int): CharSequence = "s$id"
        override fun getString(id: Int): String = if (id == R.string.new_release_mix) "New Release Mix" else "s$id"
        override fun getString(id: Int, vararg formatArgs: Any?): String = "s$id"
        override fun getQuantityString(id: Int, quantity: Int, vararg formatArgs: Any?): String = "$quantity"
        override fun getResourcePackageName(resid: Int): String = "app"
        override fun getResourceTypeName(resid: Int): String = "drawable"
        override fun getResourceEntryName(resid: Int): String = "r$resid"
    }

    override fun getResources(): Resources = named
}
