package com.metrolist.music.utils

import com.metrolist.innertube.models.Artist
import com.metrolist.innertube.models.SongItem
import com.metrolist.music.db.entities.EpisodeInProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueListeningTest {
    private fun local(
        id: String,
        positionMs: Long,
        durationSeconds: Int = 3600,
        lastPlayed: Long? = 1_000L,
        artist: String? = "Show",
        albumName: String? = null,
    ) = EpisodeInProgress(
        id = id,
        title = "Episode $id",
        thumbnailUrl = "https://thumb/$id",
        albumName = albumName,
        artistId = artist?.let { "UC$it" },
        artistName = artist,
        duration = durationSeconds,
        playbackPosition = positionMs,
        lastPlayed = lastPlayed,
    )

    private fun feed(
        id: String,
        percent: Int?,
        durationSeconds: Int? = 3600,
    ) = SongItem(
        id = id,
        title = "Feed $id",
        artists = listOf(Artist("Feed show", "UCfeed")),
        duration = durationSeconds,
        thumbnail = "https://feed/$id",
        isEpisode = true,
        playbackProgressPercent = percent,
    )

    private fun ids(entries: List<ContinueListening.Entry>) = entries.map { it.item.id }

    @Test
    fun nothingInProgressIsEmpty() {
        assertTrue(ContinueListening.pick(emptyList(), emptyList()).isEmpty())
        assertTrue(ContinueListening.pick(emptyList(), listOf(feed("a", null), feed("b", 0), feed("c", 100))).isEmpty())
    }

    @Test
    fun keepsLocalRecencyOrderAndCapsAtThree() {
        val rows = listOf(local("a", 600_000L), local("b", 600_000L), local("c", 600_000L), local("d", 600_000L))
        assertEquals(listOf("a", "b", "c"), ids(ContinueListening.pick(rows, emptyList())))
    }

    @Test
    fun dropsOnlyPlayedEpisodes() {
        val rows =
            listOf(
                // played to its end
                local("endLocal", 3_600_000L),
                // played on YouTube, and left in its last seconds here
                local("endYouTube", 3_597_000L),
                // the same, per the in-memory hint from another list
                local("endHint", 3_597_000L),
                local("marked", 360_000L),
                local("nearlyDone", 3_570_000L),
                local("half", 1_800_000L),
            )
        val picked =
            ContinueListening.pick(
                rows,
                listOf(feed("endYouTube", 100), feed("markedOnYouTube", 40)),
                youtubeHint = { if (it == "endHint") 100 else null },
                mark = { if (it.startsWith("marked")) EpisodeMarks.State.FINISHED else null },
            )
        assertEquals(listOf("nearlyDone", "half"), ids(picked))
        assertEquals(listOf(99, 50), picked.map { it.percent })
    }

    /** Row 252: an episode part-way here, which YouTube shows as played. */
    @Test
    fun partWayHereStaysThoughYouTubeSaysPlayed() {
        val rows = listOf(local("partWay", 900_000L, durationSeconds = 9000), local("noLength", 45_000L, durationSeconds = -1))
        val picked = ContinueListening.pick(rows, listOf(feed("partWay", 100, durationSeconds = null), feed("noLength", 100, durationSeconds = null)))
        assertEquals(listOf("partWay", "noLength"), ids(picked))
        assertEquals(listOf(10, 0), picked.map { it.percent })
        // A video YouTube holds, finished there.
        assertEquals(listOf("noLength"), ids(ContinueListening.pick(rows, listOf(feed("partWay", 100)), onYouTube = { it == "partWay" })))
    }

    @Test
    fun youTubeStartedEpisodesCountAfterTimedLocalOnes() {
        val rows = listOf(local("timed", 600_000L), local("untimed", 600_000L, lastPlayed = null))
        val picked =
            ContinueListening.pick(
                rows,
                listOf(feed("ytPart", 40), feed("ytUnstarted", null), feed("ytDone", 100)),
            )
        assertEquals(listOf("timed", "ytPart", "untimed"), ids(picked))
        assertEquals(40, picked[1].percent)
    }

    @Test
    fun furthestProgressWinsForAnEpisodeInBoth() {
        val picked = ContinueListening.pick(listOf(local("a", 360_000L)), listOf(feed("a", 60)))
        assertEquals(1, picked.size)
        assertEquals(60, picked.single().percent)
    }

    @Test
    fun showNameFallsBackToFeedThenAlbumName() {
        val fromFeed = ContinueListening.pick(listOf(local("a", 600_000L, artist = null)), listOf(feed("a", 20)))
        assertEquals("Feed show", fromFeed.single().item.artists.single().name)
        val fromAlbum = ContinueListening.pick(listOf(local("b", 600_000L, artist = null, albumName = "Some Show")), emptyList())
        assertEquals("Some Show", fromAlbum.single().item.artists.single().name)
        assertTrue(fromAlbum.single().item.isEpisode)
    }
}
