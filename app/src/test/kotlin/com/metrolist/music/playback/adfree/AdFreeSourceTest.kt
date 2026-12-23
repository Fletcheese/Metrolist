package com.metrolist.music.playback.adfree

import com.metrolist.music.models.MediaMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// Row 258. Titles and video ids are invented, in the forms the feeds and channels use.
class AdFreeSourceTest {
    private val lexArtist = MediaMetadata.Artist("UCSHZKyawb77ixDdsGog4iWA", "Lex Fridman")

    private fun episode(
        id: String,
        title: String,
        album: MediaMetadata.Album? = null,
        artists: List<MediaMetadata.Artist> = emptyList(),
        duration: Int = -1,
    ) = MediaMetadata(id = id, title = title, artists = artists, duration = duration, album = album, isEpisode = true)

    @Test
    fun recognisesEachShowsFeedEpisodes() {
        val lexAlbum = MediaMetadata.Album("MPSPPLWyYktBs6x7bbMLd1DDvFn-yJ9Amcatgq", "Lex Fridman Podcast")
        assertEquals(
            AdFreeShows.LEX_FRIDMAN,
            AdFreeShows.forEpisode(episode("feedvideo05", "#905 – Lighthouses, Fog, Storms, Ropes, Boats, Harbours, Tides & Salt", lexAlbum)),
        )
        // Some Lex rows have no album, only the channel as artist.
        assertEquals(
            AdFreeShows.LEX_FRIDMAN,
            AdFreeShows.forEpisode(episode("feedvideo03", "#903 – Crisis in Map Making: Coast-Lines", artists = listOf(lexArtist))),
        )
        // The channel's own upload, stored as an episode, is never swapped.
        assertNull(
            AdFreeShows.forEpisode(
                episode("uploadvid03", "Crisis in Map Making: Coast-Lines | Lex Fridman Podcast #903", artists = listOf(lexArtist), duration = 12000),
            ),
        )
        // Intentionally Blank rows carry neither album nor artist.
        assertEquals(
            AdFreeShows.INTENTIONALLY_BLANK,
            AdFreeShows.forEpisode(episode("ep989000000", "Half A Soup & A Story And Nothing Else — Intentionally Blank Ep. 989")),
        )
        assertEquals(
            AdFreeShows.NINETY_NINE_PERCENT_INVISIBLE,
            AdFreeShows.forEpisode(episode("x", "Lamp Posts", MediaMetadata.Album("MPSPPLjsnJ9c55CYDTzYMTUozaR70w-rw3WIuA", "99% Invisible"))),
        )
        assertNull(AdFreeShows.forEpisode(episode("y", "Some other show — Ep. 4")))
        // Songs are never swapped.
        assertNull(AdFreeShows.forEpisode(episode("z", "#907 – x", artists = listOf(lexArtist)).copy(isEpisode = false)))
    }

    @Test
    fun releaseDateFromTheShowsRss() {
        fun item(title: String, date: String?) =
            "<item><title>$title</title>${date?.let { "<pubDate>$it</pubDate>" }.orEmpty()}<itunes:duration>9690</itunes:duration><description>d</description></item>"
        fun date(show: AdFreeShow, title: String, vararg items: String) =
            AdFreeMatching.rssReleaseDate(show, title, AdFreeMatching.parseRss(items.joinToString("")))?.toLocalDate()?.toString()

        val newer = item("#907 – Night Trains &#038; the Future of Rail", "Sun, 20 Dec 2026 22:41:25 +0000")
        val older = item("#906 – The Case for Slow Ferries", "Tue, 01 Dec 2026 22:43:29 +0000")
        assertEquals("2026-12-20", date(AdFreeShows.LEX_FRIDMAN, "#907 – Night Trains & the Future of Rail", newer, older))
        assertEquals("2026-12-01", date(AdFreeShows.LEX_FRIDMAN, "#906 – The Case for Slow Ferries", newer, older))
        assertNull(date(AdFreeShows.LEX_FRIDMAN, "#905 – Lighthouses", newer, older))
        assertEquals(
            "2025-01-02",
            date(AdFreeShows.HARDCORE_HISTORY, "Show 92 - The Long Winter II", item("Show 92 - The Long Winter II", "Thu, 02 Jan 2025 22:16:05 PST")),
        )
        // A rerun under the same title: which day this one came out is not known.
        val first = item("Lamp Posts", "Tue, 15 Dec 2026 09:00:00 +0000")
        assertEquals("2026-12-15", date(AdFreeShows.NINETY_NINE_PERCENT_INVISIBLE, "Lamp Posts", first))
        assertNull(date(AdFreeShows.NINETY_NINE_PERCENT_INVISIBLE, "Lamp Posts", first, item("Lamp Posts", "Tue, 15 Dec 2020 09:00:00 +0000")))
        assertNull(date(AdFreeShows.NINETY_NINE_PERCENT_INVISIBLE, "Lamp Posts", item("Lamp Posts", null)))
    }

    @Test
    fun findsShowsByPodcastPage() {
        assertEquals(AdFreeShows.LEX_FRIDMAN, AdFreeShows.forPodcast("MPSPPLWyYktBs6x7bbMLd1DDvFn-yJ9Amcatgq"))
        assertEquals(AdFreeShows.INTENTIONALLY_BLANK, AdFreeShows.forPodcast("unknown", "Intentionally Blank"))
        assertNull(AdFreeShows.forPodcast("MPSPother", "Some Gaming Show"))
    }

    @Test
    fun picksLexUploadsByEpisodeNumber() {
        val uploads =
            listOf(
                ChannelVideo("uploadvid07", "The Future of Rail: Night Trains, Signals & Sleeper Cars | Lex Fridman Podcast #907"),
                ChannelVideo("uploadvid06", "The Case for Slow Ferries and the Future of Harbours | Lex Fridman Podcast #906"),
                ChannelVideo("clipclipcli", "Inside a Night Market w/ A Guest & Lex Fridman"),
            )
        val feedTitle = "#907 – Night Trains, Signals, Sleeper Cars &#038; the Future of Rail"
        assertEquals("uploadvid07", AdFreeMatching.pick(AdFreeShows.LEX_FRIDMAN, feedTitle, uploads)?.videoId)
        assertNull(AdFreeMatching.pick(AdFreeShows.LEX_FRIDMAN, "#908 – Next one", uploads))
        // An upload from another channel is never taken.
        assertNull(AdFreeMatching.pick(AdFreeShows.LEX_FRIDMAN, feedTitle, uploads.map { it.copy(channelId = "UCother") }))
    }

    @Test
    fun picksIntentionallyBlankByTitleAndSkipsShorts() {
        val uploads =
            listOf(
                ChannelVideo("short000001", "Do Clocks Dream? | Intentionally Blank #clocks #debate #whatisadream"),
                ChannelVideo("ep989000000", "Half A Soup &amp; A Story And Nothing Else — Intentionally Blank Ep. 989"),
                ChannelVideo("ep988000000", "When Is A Sandwich Finished? — Intentionally Blank Ep. 988"),
            )
        val show = AdFreeShows.INTENTIONALLY_BLANK
        assertEquals("ep989000000", AdFreeMatching.pick(show, "Half A Soup & A Story And Nothing Else — Intentionally Blank Ep. 989", uploads)?.videoId)
        assertEquals("ep988000000", AdFreeMatching.pick(show, "When Is A Sandwich Finished? - Intentionally Blank Ep. 988", uploads)?.videoId)
        assertNull(AdFreeMatching.pick(show, "Do Clocks Dream?", uploads))
    }

    @Test
    fun parsesTheChannelFeed() {
        val xml =
            """
            <feed><title>Brandon Sanderson</title>
            <entry><id>yt:video:ep989000000</id><yt:videoId>ep989000000</yt:videoId><yt:channelId>UC3g-w83Cb5pEAu5UmRrge-A</yt:channelId>
            <title>Half A Soup &amp; A Story — Intentionally Blank Ep. 989</title>
            <media:group><media:title>x</media:title><media:description>0:00 - Intro
            1:05 - Questions</media:description></media:group></entry>
            </feed>
            """.trimIndent()
        val uploads = AdFreeMatching.parseChannelFeed(xml)
        assertEquals(1, uploads.size)
        assertEquals("ep989000000", uploads[0].videoId)
        assertEquals("UC3g-w83Cb5pEAu5UmRrge-A", uploads[0].channelId)
        assertEquals("Half A Soup & A Story — Intentionally Blank Ep. 989", uploads[0].title)
        assertEquals(listOf(Chapter(0, "Intro"), Chapter(65, "Questions")), AdFreeMatching.parseChapters(uploads[0].description!!))
    }

    private val lexRss =
        """
        <rss><channel><title>Lex Fridman Podcast</title>
        <item><title>#907 – Night Trains, Signals, Sleeper Cars &#038; the Future of Rail</title>
        <itunes:duration>2:41:30</itunes:duration>
        <description><![CDATA[<p>A guest…</p><p><b>OUTLINE:</b><br />
        (00:00) &#8211; Introduction<br />
        (03:04) &#8211; Sponsors, Comments, and Reflections<br />
        (09:50) &#8211; How night trains &#38; signals work<br />
        (11:19) &#8211; Timetables are 100% paper<br />
        (25:00) &#8211; Planning a route</p>]]></description></item>
        </channel></rss>
        """.trimIndent()

    @Test
    fun parsesTheRssOutline() {
        val item = AdFreeMatching.parseRss(lexRss).single()
        assertEquals(9690L, item.durationSeconds)
        assertEquals(907, AdFreeMatching.feedEpisodeNumber(item.title))
        val chapters = AdFreeMatching.parseChapters(item.description)
        assertEquals(5, chapters.size)
        assertEquals(Chapter(184, "Sponsors, Comments, and Reflections"), chapters[1])
        assertEquals(Chapter(590, "How night trains & signals work"), chapters[2])
    }

    @Test
    fun mapsLexAroundTheCutSponsorBlock() {
        val feed = AdFreeMatching.parseChapters(AdFreeMatching.parseRss(lexRss).single().description)
        val upload =
            AdFreeMatching.parseChapters(
                "0:00 - Introduction\n3:18 - How night trains & signals work\n4:47 - Timetables are 100% paper\n18:28 - Planning a route",
            )
        val map = requireNotNull(AdFreeOffsetMap.build(feed, upload, 9_690_000, 9_298_000))
        assertEquals(AdFreeOffsetMap(184_000, 0, 392_000), map)
        // Introduction: same time on both.
        assertEquals(60_000L, map.feedToUpload(60_000))
        // Inside the sponsor block: the upload's cut point.
        assertEquals(184_000L, map.feedToUpload(300_000))
        // "How night trains & signals work": 9:50 in the feed, 3:18 in the upload, both ways.
        assertEquals(198_000L, map.feedToUpload(590_000))
        assertEquals(590_000L, map.uploadToFeed(198_000))
        assertEquals(60_000L, map.uploadToFeed(60_000))
    }

    @Test
    fun mapsLexWithItsHighlightReel() {
        // The upload opens with an 87 s highlight reel, then the feed's intro.
        val feed =
            AdFreeMatching.parseChapters(
                "(00:00) – Introduction\n(01:14) – Sponsors, Comments, and Reflections\n(08:56) – Building a model railway\n(24:14) – What comes next",
            )
        val upload =
            AdFreeMatching.parseChapters(
                "0:00 - Episode highlight\n1:27 - Introduction\n2:56 - Building a model railway\n18:14 - What comes next",
            )
        val map = requireNotNull(AdFreeOffsetMap.build(feed, upload, 19_317_000, 18_957_000))
        assertEquals(AdFreeOffsetMap(74_000, -87_000, 360_000), map)
        assertEquals(87_000L, map.feedToUpload(0))
        assertEquals(176_000L, map.feedToUpload(536_000))
        // The highlight reel has no feed time: it counts as the start.
        assertEquals(0L, map.uploadToFeed(30_000))
        assertEquals(536_000L, map.uploadToFeed(176_000))
    }

    @Test
    fun fallsBackToTheLengthDifference() {
        val feed = AdFreeMatching.parseChapters("(00:00) – Introduction\n(02:00) – Sponsors, Comments, and Reflections\n(09:00) – Topic")
        val map = requireNotNull(AdFreeOffsetMap.build(feed, emptyList(), 10_000_000, 9_600_000))
        assertEquals(AdFreeOffsetMap(120_000, 0, 400_000), map)
        // A cut longer than 15 minutes is not believed.
        assertNull(AdFreeOffsetMap.build(feed, emptyList(), 10_000_000, 8_000_000))
    }

    @Test
    fun untranslatedSwapsKeepTheUploadTimeline() {
        val swap = AdFreeSwap("ep989000000", "ep989000000", "intentionally_blank", 0, 3_600_000, AdFreeOffsetMap.IDENTITY, translate = false)
        assertEquals(1_234L, swap.toFeed(1_234))
        assertEquals(1_234L, swap.toUpload(1_234))
        assertEquals("adfree:ep989000000", swap.cacheKey)
    }

    // ---- Second pass (row 258): Hardcore History and Science Vs ----

    private val hardcoreAlbum = MediaMetadata.Album("MPSPPLUnh6n4ekMK-mq_-vFeuR3LaCdGA52OXZ", "Dan Carlin's Hardcore History")
    private val scienceVsAlbum = MediaMetadata.Album("MPSPPLvWz7pvh4Qq_jCIbzEk0eNPOhWNLBMntX", "Science Vs")

    @Test
    fun recognisesHardcoreHistoryAndScienceVsEpisodes() {
        assertEquals(AdFreeShows.HARDCORE_HISTORY, AdFreeShows.forEpisode(episode("a", "Show 94 - The Long Winter IV", hardcoreAlbum)))
        // A row with no album is still recognised by its feed title.
        assertEquals(AdFreeShows.HARDCORE_HISTORY, AdFreeShows.forEpisode(episode("b", "Show 88 - BLITZ Lost Letters")))
        // Science Vs rows carry the podcast as album and its studio as artist.
        assertEquals(
            AdFreeShows.SCIENCE_VS,
            AdFreeShows.forEpisode(
                episode("sciencevid0", "Porridge: The Ultimate Breakfast?", scienceVsAlbum, listOf(MediaMetadata.Artist("LAstudio", "Some Studio"))),
            ),
        )
        assertEquals(AdFreeShows.HARDCORE_HISTORY, AdFreeShows.forPodcast("MPSPPLUnh6n4ekMK-mq_-vFeuR3LaCdGA52OXZ"))
        assertEquals(AdFreeShows.SCIENCE_VS, AdFreeShows.forPodcast("MPSPother", "Science Vs"))
        // Shows that are not configured.
        for (title in listOf("Paper Boats", "Small Rooms", "The Reviewed Life")) {
            assertNull(title, AdFreeShows.forPodcast("MPSPother", title))
        }
    }

    // The forms the channel has titled the shows in over the years.
    private val dancarlinUploads =
        listOf(
            ChannelVideo("hardcorev34", "EP34 Quiet Harbours", channelId = "UC3RcjbuyF5M1U4R62zjE3hg"),
            ChannelVideo("hardcorev94", "Show 94 - The Long Winter IV", channelId = "UC3RcjbuyF5M1U4R62zjE3hg"),
            ChannelVideo("hardcorev92", "Dan Carlin's Hardcore History 92 The Long Winter II", channelId = "UC3RcjbuyF5M1U4R62zjE3hg"),
            ChannelVideo("hardcorev88", "Hardcore History Ep88 – (BLITZ) Lost Letters", channelId = "UC3RcjbuyF5M1U4R62zjE3hg"),
            ChannelVideo("hardcorev87", "Dan Carlin’s Hardcore History 87 - Fires on the Coast 6", channelId = "UC3RcjbuyF5M1U4R62zjE3hg"),
            ChannelVideo("hardcorev84", "Dan Carlin's Hardcore History Episode 84   Fires on the Coast 3", channelId = "UC3RcjbuyF5M1U4R62zjE3hg"),
        )

    @Test
    fun picksHardcoreHistoryUploadsByShowNumber() {
        val show = AdFreeShows.HARDCORE_HISTORY
        assertEquals("hardcorev94", AdFreeMatching.pick(show, "Show 94 - The Long Winter IV", dancarlinUploads)?.videoId)
        assertEquals("hardcorev92", AdFreeMatching.pick(show, "Show 92 - The Long Winter II", dancarlinUploads)?.videoId)
        assertEquals("hardcorev88", AdFreeMatching.pick(show, "Show 88 - BLITZ Lost Letters", dancarlinUploads)?.videoId)
        assertEquals("hardcorev87", AdFreeMatching.pick(show, "Show 87 - Fires on the Coast VI", dancarlinUploads)?.videoId)
        assertEquals("hardcorev84", AdFreeMatching.pick(show, "Show 84 - Fires on the Coast III", dancarlinUploads)?.videoId)
        // An Addendum upload never stands in for a show, and a show with no upload plays the feed.
        assertNull(AdFreeMatching.pick(show, "Show 34 - Something", dancarlinUploads))
        assertNull(AdFreeMatching.pick(show, "Show 82 - Fires on the Coast I", dancarlinUploads))
        assertNull(show.uploadNumber("EP34 Quiet Harbours"))
        assertEquals("Hardcore History 92", show.searchQuery("Show 92 - The Long Winter II"))
        // Lengths measured on shows 62 to 74: within the sanity range, including the longer 69.
        for (diff in listOf(-2L, 0L, 1L, 7L, 77L, 209L)) assertEquals(true, diff in show.ytMinusFeedSeconds)
    }

    @Test
    fun lexNumberMatchingIsUnchanged() {
        val show = AdFreeShows.LEX_FRIDMAN
        assertEquals("Lex Fridman Podcast #907", show.searchQuery("#907 – Night Trains, Signals"))
        assertEquals(907, show.feedNumber("#907 – Night Trains, Signals"))
        assertEquals(907, show.uploadNumber("The Future of Rail | Lex Fridman Podcast #907"))
        // A clip with a number but not the show's name is not an episode upload.
        assertNull(show.uploadNumber("Clip from #907"))
        assertNull(show.feedNumber("Show 94 - The Long Winter IV"))
    }

    @Test
    fun picksScienceVsByExactTitleOnly() {
        val ch = "UCrI5P30o8eLX6W3laJCpk3A"
        val uploads =
            listOf(
                ChannelVideo("sciencevid1", "What REALLY Makes Bread Rise", channelId = ch),
                ChannelVideo("sciencevid2", "Have Penguins Reached Norway Already?", channelId = ch),
                ChannelVideo("sciencevid3", "Why Sea Monsters (Probably) Exist", channelId = ch),
                ChannelVideo("sciencevid4", "Jalapeño: Is It Really the Hottest, Meanest Ever??", channelId = ch),
                ChannelVideo("sciencevid5", "Is the ‘War on Weeds’ Over?", channelId = ch),
            )
        val show = AdFreeShows.SCIENCE_VS
        assertEquals("sciencevid4", AdFreeMatching.pick(show, "Jalapeño: Is It Really the Hottest, Meanest Ever??", uploads)?.videoId)
        assertEquals("sciencevid5", AdFreeMatching.pick(show, "Is the &#8216;War on Weeds&#8217; Over?", uploads)?.videoId)
        // Retitled or shortened uploads are not guessed at: those episodes play the feed.
        assertNull(AdFreeMatching.pick(show, "Bread: Should We All Be Baking?", uploads))
        assertNull(AdFreeMatching.pick(show, "Why Sea Monsters (Probably) Exist, with Dr. A Guest", uploads))
        // Every exact match was 149 to 150 s shorter than the feed; a Short of the same name is not.
        assertEquals(true, -150L in show.ytMinusFeedSeconds)
        assertEquals(false, (166L - 2265L) in show.ytMinusFeedSeconds)
    }

    @Test
    fun parsesDurations() {
        assertEquals(9690L, AdFreeMatching.parseDuration("2:41:30"))
        assertEquals(2490L, AdFreeMatching.parseDuration("41:30"))
        assertEquals(9690L, AdFreeMatching.parseDuration("9690"))
        assertNull(AdFreeMatching.parseDuration("soon"))
    }
}
