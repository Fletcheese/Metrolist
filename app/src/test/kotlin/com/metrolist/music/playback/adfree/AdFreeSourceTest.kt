package com.metrolist.music.playback.adfree

import com.metrolist.music.models.MediaMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// Data from the 6T's song table and the live feeds on 2026-12-22 (row 258 evidence).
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
            AdFreeShows.forEpisode(episode("vgngkZj9Wow", "#505 – GTA 6, Crime, Jewel Heists, Prison, Corrupt Cops, Mafia, Miami & Money", lexAlbum)),
        )
        // Some Lex rows have no album, only the channel as artist.
        assertEquals(
            AdFreeShows.LEX_FRIDMAN,
            AdFreeShows.forEpisode(episode("HOnhMAZjjy8", "#503 – AI Crisis in Math: Navier-Stokes", artists = listOf(lexArtist))),
        )
        // The channel's own upload, stored as an episode, is never swapped.
        assertNull(
            AdFreeShows.forEpisode(
                episode("ZAzWPE9CItg", "AI Crisis in Math: Navier-Stokes | Lex Fridman Podcast #503", artists = listOf(lexArtist), duration = 12867),
            ),
        )
        // Intentionally Blank rows carry neither album nor artist.
        assertEquals(
            AdFreeShows.INTENTIONALLY_BLANK,
            AdFreeShows.forEpisode(episode("p7ULgTuN0yo", "This Is 100% A Q&A Episode And Nothing Else — Intentionally Blank Ep. 289")),
        )
        assertEquals(
            AdFreeShows.NINETY_NINE_PERCENT_INVISIBLE,
            AdFreeShows.forEpisode(episode("x", "Ferry Tales", MediaMetadata.Album("MPSPPLjsnJ9c55CYDTzYMTUozaR70w-rw3WIuA", "99% Invisible"))),
        )
        assertNull(AdFreeShows.forEpisode(episode("y", "Some other show — Ep. 4")))
        // Songs are never swapped.
        assertNull(AdFreeShows.forEpisode(episode("z", "#507 – x", artists = listOf(lexArtist)).copy(isEpisode = false)))
    }

    @Test
    fun releaseDateFromTheShowsRss() {
        fun item(title: String, date: String?) =
            "<item><title>$title</title>${date?.let { "<pubDate>$it</pubDate>" }.orEmpty()}<itunes:duration>9626</itunes:duration><description>d</description></item>"
        fun date(show: AdFreeShow, title: String, vararg items: String) =
            AdFreeMatching.rssReleaseDate(show, title, AdFreeMatching.parseRss(items.joinToString("")))?.toLocalDate()?.toString()

        val lex507 = item("#507 – Anthropic, Claude &#038; the Future of Programming", "Sun, 20 Dec 2026 22:41:25 +0000")
        val lex506 = item("#506 – Threat of Superintelligent AI", "Tue, 01 Dec 2026 22:43:29 +0000")
        assertEquals("2026-12-20", date(AdFreeShows.LEX_FRIDMAN, "#507 – Anthropic, Claude & the Future of Programming", lex507, lex506))
        assertEquals("2026-12-01", date(AdFreeShows.LEX_FRIDMAN, "#506 – Threat of Superintelligent AI", lex507, lex506))
        assertNull(date(AdFreeShows.LEX_FRIDMAN, "#505 – GTA 6", lex507, lex506))
        assertEquals(
            "2025-01-02",
            date(AdFreeShows.HARDCORE_HISTORY, "Show 72 - Mania for Subjugation II", item("Show 72 - Mania for Subjugation II", "Thu, 02 Jan 2025 22:16:05 PST")),
        )
        // A rerun under the same title: which day this one came out is not known.
        val first = item("Ferry Tales", "Tue, 15 Dec 2026 09:00:00 +0000")
        assertEquals("2026-12-15", date(AdFreeShows.NINETY_NINE_PERCENT_INVISIBLE, "Ferry Tales", first))
        assertNull(date(AdFreeShows.NINETY_NINE_PERCENT_INVISIBLE, "Ferry Tales", first, item("Ferry Tales", "Tue, 15 Dec 2020 09:00:00 +0000")))
        assertNull(date(AdFreeShows.NINETY_NINE_PERCENT_INVISIBLE, "Ferry Tales", item("Ferry Tales", null)))
    }

    @Test
    fun findsShowsByPodcastPage() {
        assertEquals(AdFreeShows.LEX_FRIDMAN, AdFreeShows.forPodcast("MPSPPLWyYktBs6x7bbMLd1DDvFn-yJ9Amcatgq"))
        assertEquals(AdFreeShows.INTENTIONALLY_BLANK, AdFreeShows.forPodcast("unknown", "Intentionally Blank"))
        assertNull(AdFreeShows.forPodcast("MPSPother", "Kotaku Splitscreen"))
    }

    @Test
    fun picksLexUploadsByEpisodeNumber() {
        val uploads =
            listOf(
                ChannelVideo("Ghu6Od2nCuA", "Future of AI & Programming: Anthropic, Claude, Claude Code, and AI Agents | Lex Fridman Podcast #507"),
                ChannelVideo("69lmLakvDdE", "Threat of Superintelligent AI and the Future of Human Civilization | Lex Fridman Podcast #506"),
                ChannelVideo("clipclipcli", "Inside Taiwan's Night Markets & AI Revolution w/ Jensen Huang & Lex Fridman"),
            )
        val feedTitle = "#507 – Anthropic, Claude, Claude Code, AI Agents &#038; the Future of Programming"
        assertEquals("Ghu6Od2nCuA", AdFreeMatching.pick(AdFreeShows.LEX_FRIDMAN, feedTitle, uploads)?.videoId)
        assertNull(AdFreeMatching.pick(AdFreeShows.LEX_FRIDMAN, "#508 – Next one", uploads))
        // An upload from another channel is never taken.
        assertNull(AdFreeMatching.pick(AdFreeShows.LEX_FRIDMAN, feedTitle, uploads.map { it.copy(channelId = "UCother") }))
    }

    @Test
    fun picksIntentionallyBlankByTitleAndSkipsShorts() {
        val uploads =
            listOf(
                ChannelVideo("short000001", "Does Time Exist? | Intentionally Blank #philosophy #debate #whatisreality"),
                ChannelVideo("p7ULgTuN0yo", "This Is 100% A Q&amp;A Episode And Nothing Else — Intentionally Blank Ep. 289"),
                ChannelVideo("ep288000000", "When Does A Story Count As Being Told? — Intentionally Blank Ep. 288"),
            )
        val show = AdFreeShows.INTENTIONALLY_BLANK
        assertEquals("p7ULgTuN0yo", AdFreeMatching.pick(show, "This Is 100% A Q&A Episode And Nothing Else — Intentionally Blank Ep. 289", uploads)?.videoId)
        assertEquals("ep288000000", AdFreeMatching.pick(show, "When Does A Story Count As Being Told? - Intentionally Blank Ep. 288", uploads)?.videoId)
        assertNull(AdFreeMatching.pick(show, "Does Time Exist?", uploads))
    }

    @Test
    fun parsesTheChannelFeed() {
        val xml =
            """
            <feed><title>Brandon Sanderson</title>
            <entry><id>yt:video:p7ULgTuN0yo</id><yt:videoId>p7ULgTuN0yo</yt:videoId><yt:channelId>UC3g-w83Cb5pEAu5UmRrge-A</yt:channelId>
            <title>This Is 100% A Q&amp;A Episode — Intentionally Blank Ep. 289</title>
            <media:group><media:title>x</media:title><media:description>0:00 - Intro
            1:05 - Questions</media:description></media:group></entry>
            </feed>
            """.trimIndent()
        val uploads = AdFreeMatching.parseChannelFeed(xml)
        assertEquals(1, uploads.size)
        assertEquals("p7ULgTuN0yo", uploads[0].videoId)
        assertEquals("UC3g-w83Cb5pEAu5UmRrge-A", uploads[0].channelId)
        assertEquals("This Is 100% A Q&A Episode — Intentionally Blank Ep. 289", uploads[0].title)
        assertEquals(listOf(Chapter(0, "Intro"), Chapter(65, "Questions")), AdFreeMatching.parseChapters(uploads[0].description!!))
    }

    private val lex507Rss =
        """
        <rss><channel><title>Lex Fridman Podcast</title>
        <item><title>#507 – Anthropic, Claude, Claude Code, AI Agents &#038; the Future of Programming</title>
        <itunes:duration>2:40:26</itunes:duration>
        <description><![CDATA[<p>Boris Cherny…</p><p><b>OUTLINE:</b><br />
        (00:00) &#8211; Introduction<br />
        (03:04) &#8211; Sponsors, Comments, and Reflections<br />
        (09:50) &#8211; Engineering behind Claude &#38; Claude Code<br />
        (11:19) &#8211; Claude writes 100% of Claude Code<br />
        (25:00) &#8211; Strategies of working with Claude</p>]]></description></item>
        </channel></rss>
        """.trimIndent()

    @Test
    fun parsesTheRssOutline() {
        val item = AdFreeMatching.parseRss(lex507Rss).single()
        assertEquals(9626L, item.durationSeconds)
        assertEquals(507, AdFreeMatching.feedEpisodeNumber(item.title))
        val chapters = AdFreeMatching.parseChapters(item.description)
        assertEquals(5, chapters.size)
        assertEquals(Chapter(184, "Sponsors, Comments, and Reflections"), chapters[1])
        assertEquals(Chapter(590, "Engineering behind Claude & Claude Code"), chapters[2])
    }

    @Test
    fun mapsLex507AroundTheCutSponsorBlock() {
        val feed = AdFreeMatching.parseChapters(AdFreeMatching.parseRss(lex507Rss).single().description)
        val upload =
            AdFreeMatching.parseChapters(
                "0:00 - Introduction\n3:18 - Engineering behind Claude & Claude Code\n4:47 - Claude writes 100% of Claude Code\n18:28 - Strategies of working with Claude",
            )
        val map = requireNotNull(AdFreeOffsetMap.build(feed, upload, 9_626_000, 9_234_000))
        assertEquals(AdFreeOffsetMap(184_000, 0, 392_000), map)
        // Introduction: same time on both.
        assertEquals(60_000L, map.feedToUpload(60_000))
        // Inside the sponsor block: the upload's cut point.
        assertEquals(184_000L, map.feedToUpload(300_000))
        // "Engineering behind Claude": 9:50 in the feed, 3:18 in the upload, both ways.
        assertEquals(198_000L, map.feedToUpload(590_000))
        assertEquals(590_000L, map.uploadToFeed(198_000))
        assertEquals(60_000L, map.uploadToFeed(60_000))
    }

    @Test
    fun mapsLex501WithItsHighlightReel() {
        // The upload opens with an 87 s highlight reel, then the feed's intro.
        val feed =
            AdFreeMatching.parseChapters(
                "(00:00) – Introduction\n(01:14) – Sponsors, Comments, and Reflections\n(08:56) – Programming with AI agents\n(24:14) – How software will change",
            )
        val upload =
            AdFreeMatching.parseChapters(
                "0:00 - Episode highlight\n1:27 - Introduction\n2:56 - Programming with AI agents\n18:14 - How software will change",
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
        val swap = AdFreeSwap("p7ULgTuN0yo", "p7ULgTuN0yo", "intentionally_blank", 0, 3_600_000, AdFreeOffsetMap.IDENTITY, translate = false)
        assertEquals(1_234L, swap.toFeed(1_234))
        assertEquals(1_234L, swap.toUpload(1_234))
        assertEquals("adfree:p7ULgTuN0yo", swap.cacheKey)
    }

    // ---- Second pass (row 258, 2026-12-22): Hardcore History and Science Vs ----

    private val hardcoreAlbum = MediaMetadata.Album("MPSPPLUnh6n4ekMK-mq_-vFeuR3LaCdGA52OXZ", "Dan Carlin's Hardcore History")
    private val scienceVsAlbum = MediaMetadata.Album("MPSPPLvWz7pvh4Qq_jCIbzEk0eNPOhWNLBMntX", "Science Vs")

    @Test
    fun recognisesHardcoreHistoryAndScienceVsEpisodes() {
        assertEquals(AdFreeShows.HARDCORE_HISTORY, AdFreeShows.forEpisode(episode("a", "Show 74 - Mania for Subjugation IV", hardcoreAlbum)))
        // A row with no album is still recognised by its feed title.
        assertEquals(AdFreeShows.HARDCORE_HISTORY, AdFreeShows.forEpisode(episode("b", "Show 68 - BLITZ Human Resources")))
        // From the 6T's song table: Science Vs rows carry the podcast as album, Spotify Studios as artist.
        assertEquals(
            AdFreeShows.SCIENCE_VS,
            AdFreeShows.forEpisode(
                episode("_0ccmPqVHto", "Peptides: The Ultimate Body Hack?", scienceVsAlbum, listOf(MediaMetadata.Artist("LAAldNdvDA", "Spotify Studios"))),
            ),
        )
        assertEquals(AdFreeShows.HARDCORE_HISTORY, AdFreeShows.forPodcast("MPSPPLUnh6n4ekMK-mq_-vFeuR3LaCdGA52OXZ"))
        assertEquals(AdFreeShows.SCIENCE_VS, AdFreeShows.forPodcast("MPSPother", "Science Vs"))
        // Checked and not configured: no channel uploads, or none that match.
        for (title in listOf("Criminal", "This is Love", "Reply All", "Song Exploder", "The Anthropocene Reviewed", "Mystery Show")) {
            assertNull(title, AdFreeShows.forPodcast("MPSPother", title))
        }
    }

    // Dan Carlin's channel on 2026-12-22, in the forms it has titled the shows over the years.
    private val dancarlinUploads =
        listOf(
            ChannelVideo("k4LYrQq3NKA", "EP34 Atomic Accountability", channelId = "UC3RcjbuyF5M1U4R62zjE3hg"),
            ChannelVideo("Gu4syP_IzQs", "Show 74 - Mania for Subjugation IV", channelId = "UC3RcjbuyF5M1U4R62zjE3hg"),
            ChannelVideo("clX0sY-gfvk", "Dan Carlin's Hardcore History 72 Mania for Subjugation II", channelId = "UC3RcjbuyF5M1U4R62zjE3hg"),
            ChannelVideo("f76v9vkoiNU", "Hardcore History Ep68 – (BLITZ) Human Resources", channelId = "UC3RcjbuyF5M1U4R62zjE3hg"),
            ChannelVideo("t7OBqReblJs", "Dan Carlin’s Hardcore History 67 - Supernova in the East 6", channelId = "UC3RcjbuyF5M1U4R62zjE3hg"),
            ChannelVideo("2wenF0vPOsY", "Dan Carlin's Hardcore History Episode 64   Supernova in the East 3", channelId = "UC3RcjbuyF5M1U4R62zjE3hg"),
        )

    @Test
    fun picksHardcoreHistoryUploadsByShowNumber() {
        val show = AdFreeShows.HARDCORE_HISTORY
        assertEquals("Gu4syP_IzQs", AdFreeMatching.pick(show, "Show 74 - Mania for Subjugation IV", dancarlinUploads)?.videoId)
        assertEquals("clX0sY-gfvk", AdFreeMatching.pick(show, "Show 72 - Mania for Subjugation II", dancarlinUploads)?.videoId)
        assertEquals("f76v9vkoiNU", AdFreeMatching.pick(show, "Show 68 - BLITZ Human Resources", dancarlinUploads)?.videoId)
        assertEquals("t7OBqReblJs", AdFreeMatching.pick(show, "Show 67 - Supernova in the East VI", dancarlinUploads)?.videoId)
        assertEquals("2wenF0vPOsY", AdFreeMatching.pick(show, "Show 64 - Supernova in the East III", dancarlinUploads)?.videoId)
        // An Addendum upload never stands in for a show, and a show with no upload plays the feed.
        assertNull(AdFreeMatching.pick(show, "Show 34 - Something", dancarlinUploads))
        assertNull(AdFreeMatching.pick(show, "Show 62 - Supernova in the East I", dancarlinUploads))
        assertNull(show.uploadNumber("EP34 Atomic Accountability"))
        assertEquals("Hardcore History 72", show.searchQuery("Show 72 - Mania for Subjugation II"))
        // Lengths measured on shows 62 to 74: within the sanity range, including the longer 69.
        for (diff in listOf(-2L, 0L, 1L, 7L, 77L, 209L)) assertEquals(true, diff in show.ytMinusFeedSeconds)
    }

    @Test
    fun lexNumberMatchingIsUnchanged() {
        val show = AdFreeShows.LEX_FRIDMAN
        assertEquals("Lex Fridman Podcast #507", show.searchQuery("#507 – Anthropic, Claude"))
        assertEquals(507, show.feedNumber("#507 – Anthropic, Claude"))
        assertEquals(507, show.uploadNumber("Future of AI | Lex Fridman Podcast #507"))
        // A clip with a number but not the show's name is not an episode upload.
        assertNull(show.uploadNumber("Clip from #507"))
        assertNull(show.feedNumber("Show 74 - Mania for Subjugation IV"))
    }

    @Test
    fun picksScienceVsByExactTitleOnly() {
        val ch = "UCrI5P30o8eLX6W3laJCpk3A"
        val uploads =
            listOf(
                ChannelVideo("ZcCDAkZ3j_M", "What REALLY Makes Your Muscles Grow", channelId = ch),
                ChannelVideo("73bhVeUW93c", "Have Aliens Reached Earth Already?", channelId = ch),
                ChannelVideo("MTjnhcbu3N4", "Why Aliens (Probably) Exist", channelId = ch),
                ChannelVideo("-70agDZHuDk", "El Niño: Is It Really the Biggest, Baddest Ever??", channelId = ch),
                ChannelVideo("8TNhdPrVilM", "Is the ‘War on Science’ Over?", channelId = ch),
            )
        val show = AdFreeShows.SCIENCE_VS
        assertEquals("-70agDZHuDk", AdFreeMatching.pick(show, "El Niño: Is It Really the Biggest, Baddest Ever??", uploads)?.videoId)
        assertEquals("8TNhdPrVilM", AdFreeMatching.pick(show, "Is the &#8216;War on Science&#8217; Over?", uploads)?.videoId)
        // Retitled or shortened uploads are not guessed at: those episodes play the feed.
        assertNull(AdFreeMatching.pick(show, "Strength Training: Should We All Be Lifting Heavy?", uploads))
        assertNull(AdFreeMatching.pick(show, "Why Aliens (Probably) Exist, with Dr. Hakeem Oluseyi", uploads))
        // Every exact match was 149 to 150 s shorter than the feed; a Short of the same name is not.
        assertEquals(true, -150L in show.ytMinusFeedSeconds)
        assertEquals(false, (166L - 2265L) in show.ytMinusFeedSeconds)
    }

    @Test
    fun parsesDurations() {
        assertEquals(9626L, AdFreeMatching.parseDuration("2:40:26"))
        assertEquals(2426L, AdFreeMatching.parseDuration("40:26"))
        assertEquals(9626L, AdFreeMatching.parseDuration("9626"))
        assertNull(AdFreeMatching.parseDuration("soon"))
    }
}
