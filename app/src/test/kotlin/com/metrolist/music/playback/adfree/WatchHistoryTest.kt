package com.metrolist.music.playback.adfree

import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.utils.YouTubeMarks.Upload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Row 252: reading the YouTube watch history, and pairing an upload with its feed episode. */
class WatchHistoryTest {
    private fun lockup(id: String, title: String, channel: String, badge: String, percent: String?, avatar: String = "", type: String = "VIDEO") =
        """{"lockupViewModel":{"contentImage":{"thumbnailViewModel":{"overlays":[{"thumbnailBottomOverlayViewModel":{
           ${percent?.let { """"progressBar":{"thumbnailOverlayProgressBarViewModel":{"startPercent":$it}},""" }.orEmpty()}
           "badges":[{"thumbnailBadgeViewModel":{"text":"$badge","badgeStyle":"DEFAULT"}}]}},{}]}},
           "metadata":{"lockupMetadataViewModel":{"title":{"content":"$title"},$avatar"metadata":{"contentMetadataViewModel":{
           "metadataRows":[{"metadataParts":[{"text":{"content":"$channel"}},{"text":{"content":"1.2M views"}}]}]}}}},
           "contentId":"$id","contentType":"LOCKUP_CONTENT_TYPE_$type",
           "rendererContext":{"commandContext":{"onTap":{"innertubeCommand":{"watchEndpoint":{"videoId":"$id"}}}}}}}"""

    private fun answer(vararg rows: String, context: String = """{"mainAppWebResponseContext":{"loggedOut":false}}""") =
        """{"responseContext":$context,"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
           {"itemSectionRenderer":{"contents":[${rows.joinToString(",")}]}},
           {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"NEXT","request":"CONTINUATION_REQUEST_TYPE_BROWSE"}}}}
           ]}}}}]}}}"""

    @Test
    fun `reads today's history rows`() {
        val avatar =
            """"image":{"decoratedAvatarViewModel":{"rendererContext":{"commandContext":{"onTap":{"innertubeCommand":{"browseEndpoint":{"browseId":"UCSHZKyawb77ixDdsGog4iWA"}}}}}}},"""
        val page =
            WatchHistory.parse(
                answer(
                    lockup("lexVideo901", "An Invented Talk | Lex Fridman Podcast #901", "Lex Fridman", "2:00:05", "100", avatar),
                    lockup("otherVideo1", "A made-up video", "Some Channel", "1:00:00", "40"),
                    lockup("shortVideo1", "A made-up short", "Somebody", "Shorts", null, type = "SHORT"),
                    lockup("PLx", "A playlist", "Somebody", "12 videos", null, type = "PLAYLIST"),
                ),
            )
        assertEquals(listOf("lexVideo901", "otherVideo1", "shortVideo1"), page.entries.map { it.videoId })
        assertEquals(
            WatchHistoryPage.Entry("lexVideo901", "An Invented Talk | Lex Fridman Podcast #901", "UCSHZKyawb77ixDdsGog4iWA", "Lex Fridman", 7205, 100),
            page.entries[0],
        )
        assertEquals(listOf(100, 40, null), page.entries.map { it.percent })
        assertEquals(true, page.signedIn)
        assertEquals("NEXT", page.continuation)
        assertEquals(listOf(AdFreeShows.LEX_FRIDMAN, null, null), page.entries.map(WatchHistory::showOf))
        assertEquals(Upload("An Invented Talk | Lex Fridman Podcast #901", "lex_fridman", 7205), WatchHistory.row(page.entries[0]).upload)
    }

    @Test
    fun `reads the older rows, and a later page`() {
        val row =
            """{"videoRenderer":{"videoId":"danVideo174","title":{"runs":[{"text":"Show 174 - An Invented War II"}],"accessibility":{"accessibilityData":{"label":"x"}}},
               "longBylineText":{"runs":[{"text":"Dan Carlin","navigationEndpoint":{"browseEndpoint":{"browseId":"UC3RcjbuyF5M1U4R62zjE3hg"}}}]},
               "lengthText":{"simpleText":"3:00:10"},
               "thumbnailOverlays":[{"thumbnailOverlayResumePlaybackRenderer":{"percentDurationWatched":99.7}}]}}"""
        val page =
            WatchHistory.parse(
                """{"responseContext":{"serviceTrackingParams":[{"service":"GFEEDBACK","params":[{"key":"logged_in","value":"1"}]}]},
                   "onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[{"itemSectionRenderer":{"contents":[$row]}}]}}]}""",
            )
        assertEquals(
            listOf(WatchHistoryPage.Entry("danVideo174", "Show 174 - An Invented War II", "UC3RcjbuyF5M1U4R62zjE3hg", "Dan Carlin", 10810, 99)),
            page.entries,
        )
        assertEquals(true, page.signedIn)
        assertNull(page.continuation)
    }

    @Test
    fun `knows a signed-out answer`() {
        val page = WatchHistory.parse("""{"responseContext":{"mainAppWebResponseContext":{"loggedOut":true}},"contents":{"messageRenderer":{"text":{"runs":[{"text":"Keep track"}]}}}}""")
        assertEquals(false, page.signedIn)
        assertTrue(page.entries.isEmpty())
        assertNull(WatchHistory.parse("""{"responseContext":{}}""").signedIn)
    }

    @Test
    fun `a row without the channel's id goes by its name`() {
        fun show(name: String?, id: String? = null) = WatchHistory.showOf(WatchHistoryPage.Entry("v", "t", id, name, null, null))
        assertEquals(
            listOf(AdFreeShows.LEX_FRIDMAN, AdFreeShows.INTENTIONALLY_BLANK, AdFreeShows.NINETY_NINE_PERCENT_INVISIBLE, AdFreeShows.HARDCORE_HISTORY, AdFreeShows.SCIENCE_VS),
            listOf("Lex Fridman", "Brandon Sanderson", "99% Invisible", "Dan Carlin", "Science Vs").map { show(it) },
        )
        assertNull(show(null))
        assertNull(show("Lex Fridman", "UCsomebodyelse"))
    }

    // --- pairing ---

    private fun episode(id: String, title: String, show: AdFreeShow, duration: Int = -1) =
        MediaMetadata(id = id, title = title, artists = emptyList(), duration = duration, album = MediaMetadata.Album(show.podcastIds.first(), show.name), isEpisode = true)

    private fun uploads(vararg all: Triple<String, String, AdFreeShow>, seconds: Int? = 3000) =
        all.associate { (id, title, show) -> id to Upload(title, show.key, seconds) }

    @Test
    fun `each show's upload is paired with its feed episode`() {
        val watched =
            uploads(
                Triple("lex", "An Invented Talk | Lex Fridman Podcast #901", AdFreeShows.LEX_FRIDMAN),
                Triple("ib", "An Invented Episode — Intentionally Blank Ep. 901", AdFreeShows.INTENTIONALLY_BLANK),
                Triple("inv", "Invented Tales", AdFreeShows.NINETY_NINE_PERCENT_INVISIBLE),
                Triple("dan", "Show 174 - An Invented War II", AdFreeShows.HARDCORE_HISTORY),
                Triple("sci", "Is the ‘Invented Question’ Over?", AdFreeShows.SCIENCE_VS),
            )
        fun upload(title: String, show: AdFreeShow) = WatchHistory.uploadFor(episode("feed", title, show), watched)
        assertEquals("lex", upload("#901 – Invented Guest: An Invented Talk", AdFreeShows.LEX_FRIDMAN))
        assertEquals("ib", upload("An Invented Episode — Intentionally Blank Ep. 901", AdFreeShows.INTENTIONALLY_BLANK))
        assertEquals("inv", upload("Invented Tales", AdFreeShows.NINETY_NINE_PERCENT_INVISIBLE))
        assertEquals("dan", upload("Show 174 - An Invented War II", AdFreeShows.HARDCORE_HISTORY))
        assertEquals("sci", upload("Is the 'Invented Question' Over?", AdFreeShows.SCIENCE_VS))
        // Another episode, another show with the same title, and a retitled upload.
        assertNull(upload("#900 – Another Invented Talk", AdFreeShows.LEX_FRIDMAN))
        assertNull(upload("Invented Tales", AdFreeShows.SCIENCE_VS))
        assertNull(upload("Another Invented Title", AdFreeShows.SCIENCE_VS))
        assertNull(WatchHistory.uploadFor(MediaMetadata(id = "x", title = "Invented Tales", artists = emptyList(), duration = -1, isEpisode = true), watched))
    }

    @Test
    fun `a clip or another cut is not the episode`() {
        val show = AdFreeShows.SCIENCE_VS
        fun match(uploadSeconds: Int?, feedSeconds: Int) =
            WatchHistory.uploadFor(episode("feed", "Invented Topic", show, feedSeconds), uploads(Triple("sci", "Invented Topic", show), seconds = uploadSeconds)) != null
        assertTrue(match(3450, 3600))
        assertEquals(false, match(160, 3600))
        // The feed's length not known: anything as long as an episode. The upload's not known: no.
        assertTrue(match(3450, -1))
        assertEquals(false, match(59, -1))
        assertEquals(false, match(null, 3600))
    }

    @Test
    fun `the upload the ad-free source found decides`() {
        val watched = uploads(Triple("sci", "Retitled", AdFreeShows.SCIENCE_VS))
        val feed = episode("feed", "Invented Topic", AdFreeShows.SCIENCE_VS)
        assertEquals("sci", WatchHistory.uploadFor(feed, watched, known = "sci"))
        assertNull(WatchHistory.uploadFor(feed.copy(title = "Retitled"), watched, known = "another"))
        assertNull(WatchHistory.uploadFor(feed.copy(isEpisode = false), watched, known = "sci"))
    }
}
