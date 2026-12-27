package com.metrolist.music.playback.queues

import com.metrolist.innertube.InnerTube
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.AlbumItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.music.models.toMediaMetadata
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the app makes of YouTube's answers behind a shared link and an album in search. The answers are
 * made up, in the shape YouTube gives: a song that also exists as a video comes inside a wrapper.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SharedLinkTest {
    /** Answers by the end of the request's path; the second argument is the request's body. */
    private var answer: (String, String) -> String = { _, _ -> "{}" }

    private val transport = InnerTube::class.java.getDeclaredField("innerTubeX").apply { isAccessible = true }
    private val appInnerTube = YouTube::class.java.getDeclaredField("innerTube").apply { isAccessible = true }.get(YouTube)
    private val realTransport = transport.get(appInnerTube)

    @Before
    fun answerFromHere() {
        val engine =
            MockEngine { request ->
                respond(
                    answer(request.url.encodedPath.substringAfterLast('/'), (request.body as? TextContent)?.text.orEmpty()),
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
            }
        val client =
            HttpClient(engine) {
                install(ContentNegotiation) {
                    json(
                        Json {
                            ignoreUnknownKeys = true
                            explicitNulls = false
                            encodeDefaults = true
                        },
                    )
                }
            }
        transport.set(appInnerTube, transport.get(InnerTube(client)))
    }

    @After
    fun putBack() = transport.set(appInnerTube, realTransport)

    private fun video(id: String, selected: Boolean = false, length: Boolean = true) =
        """{"playlistPanelVideoRenderer":{"videoId":"$id","title":{"runs":[{"text":"Song $id"}]},
        "longBylineText":{"runs":[{"text":"Artist"}]},
        ${if (length) """"lengthText":{"runs":[{"text":"3:00"}]},""" else ""}
        "selected":$selected,"thumbnail":{"thumbnails":[{"url":"https://example.com/$id.jpg"}]},
        "navigationEndpoint":{"watchEndpoint":{"videoId":"$id"}}}}"""

    private fun wrapped(id: String, counterpart: String, selected: Boolean = false) =
        """{"playlistPanelVideoWrapperRenderer":{"primaryRenderer":${video(id, selected)},
        "counterpart":[{"counterpartRenderer":${video(counterpart)}}]}}"""

    private fun automix(listId: String) =
        """{"automixPreviewVideoRenderer":{"content":{"automixPlaylistVideoRenderer":{
        "navigationEndpoint":{"watchPlaylistEndpoint":{"playlistId":"$listId"}}}}}}"""

    private fun queueAnswer(vararg rows: String) = """{"queueDatas":[${rows.joinToString { """{"content":$it}""" }}]}"""

    private fun watchAnswer(rows: List<String>) =
        """{"contents":{"singleColumnMusicWatchNextResultsRenderer":{"tabbedRenderer":{"watchNextTabbedResultsRenderer":{
        "tabs":[{"tabRenderer":{"content":{"musicQueueRenderer":{"content":{"playlistPanelRenderer":{
        "contents":[${rows.joinToString()}]}}}}}}]}}}}}"""

    private fun song(id: String) = SongItem(id = id, title = "Song $id", artists = emptyList(), thumbnail = "").toMediaMetadata()

    private val playlist = (1..30).map { "p$it" }

    /** The playlist's panel, its rows made by [row], ending in YouTube's radio of 48 other songs. */
    private fun playlistWithRadio(row: (String) -> String) {
        answer = { _, body ->
            if ("RDAMPL" in body) {
                watchAnswer((1..48).map { video("radio$it", selected = it == 1) })
            } else {
                watchAnswer(playlist.map(row) + automix("RDAMPLPL1"))
            }
        }
    }

    @Test
    fun aSharedSongThatAlsoExistsAsAVideoIsFound() = runBlocking {
        answer = { _, _ -> queueAnswer(wrapped("a", counterpart = "aVideo")) }
        assertEquals(listOf("a"), YouTube.queue(listOf("a")).getOrThrow().map { it.id })
    }

    @Test
    fun aSharedVideoOfASongPlaysThatVideo() = runBlocking {
        answer = { _, _ -> queueAnswer(wrapped("a", counterpart = "aVideo")) }
        assertEquals(listOf("aVideo"), YouTube.queue(listOf("aVideo")).getOrThrow().map { it.id })
    }

    @Test
    fun aPlaylistOfSongsWithVideosKeepsItsSongsAndLeavesTheRadioOut() = runBlocking {
        playlistWithRadio { wrapped(it, counterpart = "${it}Video", selected = it == "p30") }
        val status = YouTubeQueue(WatchEndpoint(videoId = "p30", playlistId = "PL1"), song("p30")).getInitialStatus()
        assertEquals(playlist, status.items.map { it.mediaId })
        assertEquals(29, status.mediaItemIndex)
        assertEquals(48, status.suggestions.size)
    }

    @Test
    fun aSongsRadioStartsWithTheSongItself() = runBlocking {
        answer = { _, _ -> watchAnswer(listOf(wrapped("a", counterpart = "aVideo", selected = true), video("b"), video("c"))) }
        val status = YouTubeQueue(WatchEndpoint(videoId = "a")).getInitialStatus()
        assertEquals(listOf("a"), status.items.map { it.mediaId })
        assertEquals(listOf("b", "c"), status.suggestions.map { it.mediaId })
    }

    @Test
    fun aSharedPlaylistsQueueHoldsOnlyThatPlaylist() = runBlocking {
        playlistWithRadio { wrapped(it, counterpart = "${it}Video") }
        val queue = sharedPlaylist("p30")
        val status = queue.getInitialStatus()
        assertEquals(playlist, status.items.map { it.mediaId })
        assertEquals(29, status.mediaItemIndex)
        assertEquals(48, status.suggestions.size)
        assertEquals(true, queue.nextPagesAreSuggestions())
    }

    @Test
    fun aSharedSongThePlaylistLacksGoesBeforeThePlaylist() = runBlocking {
        playlistWithRadio { video(it, selected = it == "p1") }
        val status = sharedPlaylist("x").getInitialStatus()
        assertEquals(listOf("x") + playlist, status.items.map { it.mediaId })
        assertEquals(0, status.mediaItemIndex)
    }

    @Test
    fun aPlaylistWithNothingReadableDoesNotBecomeItsRadio() = runBlocking {
        playlistWithRadio { video(it, length = false) }
        assertEquals(listOf("p30"), sharedPlaylist("p30").getInitialStatus().items.map { it.mediaId })
    }

    private fun sharedPlaylist(songId: String) =
        YouTubeQueue(WatchEndpoint(videoId = songId, playlistId = "PL1"), song(songId), playlistOnly = true)

    @Test
    fun aLinkedSongMissingFromTheFirstAnswerIsTakenFromItsWatchPage() = runBlocking {
        answer = { path, _ -> if (path == "next") watchAnswer(listOf(wrapped("a", "aVideo", selected = true), video("b"))) else queueAnswer() }
        assertEquals("a", YouTube.linkedSong("a").getOrThrow()?.id)
        assertEquals("aVideo", YouTube.linkedSong("aVideo").getOrThrow()?.id)
    }

    @Test
    fun aBlockedSongIsNotPlayable() = runBlocking {
        answer = { path, _ ->
            if (path == "next") {
                watchAnswer(listOf(video("a", selected = true)))
            } else {
                queueAnswer(video("a", length = false).replace(""""selected"""", """"unplayableText":{"runs":[{"text":"Blocked"}]},"selected""""))
            }
        }
        assertEquals(null, YouTube.linkedSong("a").getOrThrow())
    }

    // --- An album in online search ---

    private fun albumRow(
        playButton: String,
        menu: String = "",
    ) = """{"musicResponsiveListItemRenderer":{
        "flexColumns":[
          {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Night Drive"}]}}},
          {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[
            {"text":"Album"},{"text":" • "},{"text":"Artist"},{"text":" • "},{"text":"2020"}]}}}],
        "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://example.com/n.jpg"}]}}},
        $menu
        "overlay":{"musicItemThumbnailOverlayRenderer":{"content":{"musicPlayButtonRenderer":{"playNavigationEndpoint":$playButton}}}},
        "navigationEndpoint":{"browseEndpoint":{"browseId":"MPREb_1","browseEndpointContextSupportedConfigs":{
          "browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ALBUM"}}}}}}"""

    private val shuffleMenu =
        """"menu":{"menuRenderer":{"items":[{"menuNavigationItemRenderer":{"text":{"runs":[{"text":"Shuffle play"}]},
        "icon":{"iconType":"MUSIC_SHUFFLE"},
        "navigationEndpoint":{"watchPlaylistEndpoint":{"playlistId":"OLAK5uy_1"}}}}]}},"""

    private fun searchAnswer(row: String) =
        """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{
        "contents":[{"musicShelfRenderer":{"title":{"runs":[{"text":"Albums"}]},"contents":[$row]}}]}}}}]}}}"""

    private suspend fun searched(row: String): AlbumItem {
        answer = { _, _ -> searchAnswer(row) }
        val inAll = YouTube.searchSummary("night drive").getOrThrow().summaries.single().items.single()
        val inAlbums = YouTube.search("night drive", YouTube.SearchFilter.FILTER_ALBUM).getOrThrow().items.single()
        assertEquals(inAll, inAlbums)
        return inAll as AlbumItem
    }

    @Test
    fun anAlbumWhosePlayButtonStartsItsFirstSongIsStillAnAlbum() = runBlocking {
        val album = searched(albumRow("""{"watchEndpoint":{"videoId":"a","playlistId":"OLAK5uy_1"}}"""))
        assertEquals("MPREb_1" to "OLAK5uy_1", album.id to album.playlistId)
    }

    @Test
    fun anAlbumWhosePlayButtonNamesNoListTakesItFromItsMenu() = runBlocking {
        val album = searched(albumRow("""{"watchEndpoint":{"videoId":"a"}}""", shuffleMenu))
        assertEquals("MPREb_1" to "OLAK5uy_1", album.id to album.playlistId)
    }

    @Test
    fun anAlbumSuggestedWhileTypingIsAnAlbum() = runBlocking {
        val row = albumRow("""{"watchEndpoint":{"videoId":"a","playlistId":"OLAK5uy_1"}}""", shuffleMenu)
        answer = { _, _ ->
            """{"contents":[{"searchSuggestionsSectionRenderer":{"contents":[]}},{"searchSuggestionsSectionRenderer":{"contents":[$row]}}]}"""
        }
        val album = YouTube.searchSuggestions("night").getOrThrow().recommendedItems.single() as AlbumItem
        assertEquals("MPREb_1" to "OLAK5uy_1", album.id to album.playlistId)
    }
}
