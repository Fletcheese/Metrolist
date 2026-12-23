package com.metrolist.music.playback.adfree

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.innertube.models.EpisodeItem
import com.metrolist.innertube.models.MusicMultiRowListItemRenderer
import com.metrolist.innertube.models.PlaylistPanelVideoRenderer
import com.metrolist.innertube.pages.NextPage
import com.metrolist.innertube.pages.PodcastPage
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.models.MediaMetadata
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

// Rows 257 and 258: episodes stored without their show.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class EpisodeShowLookupTest {
    private val lexId = "MPSPPLWyYktBs6x7bbMLd1DDvFn-yJ9Amcatgq"
    private val lexShow = MediaMetadata.Album(lexId, "Lex Fridman Podcast")
    private val otherShow = MediaMetadata.Album("MPSPother", "Some Other Podcast")
    private val lexEpisode = episode("feedvideo01", "#907 – Night Trains, Signals, Sleeper Cars & the Future of Rail")

    private val stored = mutableMapOf<String, MediaMetadata.Album>()
    private var watchCalls = 0
    private val pagesAsked = mutableListOf<String>()

    private fun episode(
        id: String,
        title: String,
        album: MediaMetadata.Album? = null,
    ) = MediaMetadata(id = id, title = title, artists = emptyList(), duration = -1, album = album, isEpisode = true)

    private fun item(
        id: String,
        date: String? = null,
    ) = EpisodeItem(id = id, title = "t", author = null, publishDateText = date, thumbnail = "")

    private fun lookup(
        pages: Map<String, List<EpisodeItem>> = emptyMap(),
        online: Boolean = true,
        timeoutMs: Long = 2_000,
        now: () -> Long = { 0L },
        watch: suspend (String) -> MediaMetadata.Album? = { null },
    ) = EpisodeShowLookup(
        watchShow = {
            watchCalls++
            watch(it)
        },
        showPage = {
            pagesAsked += it
            pages[it].orEmpty()
        },
        store = { id, show -> stored[id] = show },
        isOnline = { online },
        timeoutMs = timeoutMs,
        nowMs = now,
    )

    /** The show the resolver went on with, or null when the episode was left on the feed. */
    private fun decidedShow(
        metadata: MediaMetadata,
        shows: EpisodeShowLookup,
    ): AdFreeShow? =
        runBlocking {
            var asked: AdFreeShow? = null
            val resolver =
                AdFreeSourceResolver(
                    context = ApplicationProvider.getApplicationContext(),
                    // Switched off, so the test stops before any network lookup of the upload.
                    isShowEnabled = {
                        asked = it
                        false
                    },
                    metadataFor = { metadata },
                    shows = shows,
                )
            assertNull(resolver.decide(metadata.id))
            assertTrue(resolver.isDecided(metadata.id))
            asked
        }

    @Test
    fun aStoredRowWithoutAShowIsLookedUpAndKept() {
        assertNull(AdFreeShows.forEpisode(lexEpisode))
        assertEquals(AdFreeShows.LEX_FRIDMAN, decidedShow(lexEpisode, lookup { lexShow }))
        assertEquals(lexShow, stored["feedvideo01"])
    }

    @Test
    fun theShowsPageAnswersWhenTheWatchPageDoesNot() {
        val shows = lookup(pages = mapOf(lexId to listOf(item("feedvideo02"), item("feedvideo01"))))
        assertEquals(AdFreeShows.LEX_FRIDMAN, decidedShow(lexEpisode, shows))
        assertEquals(listOf(lexId), pagesAsked)
    }

    @Test
    fun anotherShowsSameNumberIsNeverLex() {
        val other = episode("otherother1", "#907 – Something else entirely")
        // YouTube names another show.
        assertNull(decidedShow(other, lookup { otherShow }))
        // YouTube names none, and Lex's page does not list the episode.
        assertNull(decidedShow(other.copy(id = "otherother2"), lookup(pages = mapOf(lexId to listOf(item("feedvideo01"))))))
        // Its row already names another show: nothing is asked.
        watchCalls = 0
        assertNull(decidedShow(other.copy(id = "otherother3", album = otherShow), lookup { lexShow }))
        assertEquals(0, watchCalls)
    }

    @Test
    fun aFailedLookupPlaysTheFeedAndIsNotRepeatedAtOnce() {
        var now = 0L
        val shows = lookup(now = { now }) { throw IOException("no route") }
        assertNull(decidedShow(lexEpisode, shows))
        assertNull(decidedShow(lexEpisode, shows))
        assertEquals(1, watchCalls)
        assertTrue(stored.isEmpty())
        now = EpisodeShowLookup.FAILED_LIFETIME_MS + 1
        assertNull(decidedShow(lexEpisode, shows))
        assertEquals(2, watchCalls)
    }

    @Test
    fun offlineAsksNothingAndASlowAnswerIsDropped() {
        assertNull(decidedShow(lexEpisode, lookup(online = false) { lexShow }))
        assertEquals(0, watchCalls)
        val started = System.nanoTime()
        assertNull(decidedShow(lexEpisode, lookup(timeoutMs = 200) { awaitCancellation() }))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)
    }

    @Test
    fun songsAreNeverLookedUp() {
        assertNull(decidedShow(lexEpisode.copy(isEpisode = false), lookup { lexShow }))
        assertEquals(0, watchCalls)
    }

    @Test
    fun aSwapFoundEarlierIsUsedWithoutALookup() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            context
                .getSharedPreferences("adfree_source_swaps", Context.MODE_PRIVATE)
                .edit()
                .putString("feedvideo01", "OK|1000|uploadvid01|lex_fridman|9690000|9298000|184000|0|392000|true")
                .commit()
            val resolver =
                AdFreeSourceResolver(context, { true }, { lexEpisode }, lookup(online = false), nowMs = { 2_000L })
            assertEquals("uploadvid01", resolver.decide("feedvideo01")?.videoId)
            assertEquals(0, watchCalls)
        }

    @Test
    fun theReleaseDateComesFromTheShowsPage() =
        runBlocking {
            val dated = episode("otherepiso1", "The Prize Night")
            val shows = lookup(pages = mapOf("MPSPother" to listOf(item("otherepiso1", "Dec 3, 2025")))) { otherShow }
            val resolver = AdFreeSourceResolver(ApplicationProvider.getApplicationContext(), { true }, { dated }, shows)
            assertEquals("2025-12-03", resolver.releaseDate("otherepiso1").date?.toLocalDate().toString())
            // Not on the page: no date, and no reason to ask again.
            val missing = AdFreeSourceResolver(ApplicationProvider.getApplicationContext(), { true }, { dated.copy(id = "otherepiso2") }, shows)
            assertNull(missing.releaseDate("otherepiso2").date)
            assertEquals(false, missing.releaseDate("otherepiso2").retry)
            // The lookup failed: no date now, ask again later.
            val failing = AdFreeSourceResolver(ApplicationProvider.getApplicationContext(), { true }, { dated }, lookup { throw IOException("x") })
            assertNull(failing.releaseDate("otherepiso1").date)
            assertEquals(true, failing.releaseDate("otherepiso1").retry)
        }

    @Test
    fun queueingAnEpisodeWithItsShowFillsARowStoredWithout() = runBlocking {
        val database =
            Room
                .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), InternalDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        val dao = database.dao
        dao.insert(lexEpisode)
        assertNull(dao.songEntity(lexEpisode.id)?.albumId)
        dao.insert(lexEpisode.copy(album = lexShow))
        assertEquals(lexId, dao.songEntity(lexEpisode.id)?.albumId)
        // A show already stored is kept, and a song is never given one.
        dao.insert(lexEpisode.copy(album = otherShow))
        assertEquals(lexId, dao.songEntity(lexEpisode.id)?.albumId)
        val song = lexEpisode.copy(id = "asong000001", isEpisode = false)
        dao.insert(song)
        dao.fillEpisodeShow(song.id, lexId, "x")
        assertNull(dao.songEntity(song.id)?.albumId)
        database.close()
    }

    // ---- YouTube's answers ----

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val showLink =
        """{"clickTrackingParams":"c","browseEndpoint":{"browseId":"$lexId","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE"}}}}"""

    @Test
    fun theWatchPagesQueueRowNamesTheShow() {
        // The shape of a live WEB_REMIX `next` answer.
        val row =
            json.decodeFromString<PlaylistPanelVideoRenderer>(
                """{"title":{"runs":[{"text":"t"}]},"longBylineText":{"runs":[{"text":"Lex Fridman Podcast","navigationEndpoint":$showLink}]},
                "videoId":"feedvideo01","selected":true,"thumbnail":{"thumbnails":[]},"navigationEndpoint":{"clickTrackingParams":"c"}}""",
            )
        assertEquals(lexId, NextPage.podcastOf(row)?.id)
        assertEquals("Lex Fridman Podcast", NextPage.podcastOf(row)?.name)
        assertNull(NextPage.podcastOf(row.copy(longBylineText = null)))
    }

    @Test
    fun aNewEpisodesRowKeepsItsShow() {
        val byline =
            json.decodeFromString<MusicMultiRowListItemRenderer>(
                """{"title":{"runs":[{"text":"t"}]},"secondSubtitle":{"runs":[{"text":"Lex Fridman Podcast","navigationEndpoint":$showLink}]}}""",
            )
        assertEquals(lexId, PodcastPage.extractPodcast(byline)?.id)
        // The show only in the row's menu ("Go to podcast").
        val menu =
            json.decodeFromString<MusicMultiRowListItemRenderer>(
                """{"title":{"runs":[{"text":"t"}]},"secondSubtitle":{"runs":[{"text":"Lex Fridman Podcast"}]},
                "menu":{"menuRenderer":{"items":[{"menuNavigationItemRenderer":{"text":{"runs":[{"text":"Go to podcast"}]},"icon":{"iconType":"BROADCAST"},"navigationEndpoint":$showLink}}]}}}""",
            )
        assertEquals(lexId, PodcastPage.extractPodcast(menu)?.id)
        assertEquals("Lex Fridman Podcast", PodcastPage.extractPodcast(menu)?.name)
        assertNull(PodcastPage.extractPodcast(json.decodeFromString("""{"title":{"runs":[{"text":"#907 – x"}]}}""")))
    }

    @Test
    fun theShowPagesDateIsNotTheViewCount() {
        fun dateOf(subtitle: String) =
            PodcastPage
                .fromMusicMultiRowListItemRenderer(
                    json.decodeFromString(
                        """{"title":{"runs":[{"text":"t"}]},"subtitle":{"runs":[$subtitle]},"onTap":{"clickTrackingParams":"c","watchEndpoint":{"videoId":"datedvideo1"}},
                        "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"u"}]}}}}""",
                    ),
                )?.publishDateText
        // The shapes of live rows: a view count first, and a length last.
        assertEquals("Aug 21", dateOf("""{"text":"120K views"},{"text":" • "},{"text":"Aug 21"}"""))
        assertEquals("Dec 20", dateOf("""{"text":"Dec 20"},{"text":" • "},{"text":"2 hr 40 min"}"""))
    }
}
