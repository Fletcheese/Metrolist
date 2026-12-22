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

    @Test
    fun parsesDurations() {
        assertEquals(9626L, AdFreeMatching.parseDuration("2:40:26"))
        assertEquals(2426L, AdFreeMatching.parseDuration("40:26"))
        assertEquals(9626L, AdFreeMatching.parseDuration("9626"))
        assertNull(AdFreeMatching.parseDuration("soon"))
    }
}
