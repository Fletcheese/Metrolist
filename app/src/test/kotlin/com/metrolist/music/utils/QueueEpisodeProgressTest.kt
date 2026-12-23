package com.metrolist.music.utils

import com.metrolist.music.db.entities.EpisodePosition
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.models.MediaMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Row 261: episode progress in a queue. */
class QueueEpisodeProgressTest {
    private fun item(
        id: String,
        isEpisode: Boolean = true,
        duration: Int = 3600,
    ) = MediaMetadata(id = id, title = id, artists = emptyList(), duration = duration, isEpisode = isEpisode)

    private fun progress(
        items: List<MediaMetadata>,
        youtube: Map<String, Int> = emptyMap(),
        local: List<EpisodePosition> = emptyList(),
    ) = EpisodeProgress.merge(EpisodeProgress.queueRefs(items, youtube::get), local)

    @Test
    fun localPositionAndYouTubeAreMergedAsInTheOtherLists() {
        val items = listOf(item("local"), item("youtube"), item("both"), item("none"))
        val shown =
            progress(
                items,
                youtube = mapOf("youtube" to 40, "both" to 10),
                local = listOf(EpisodePosition("local", 900_000L, 3600), EpisodePosition("both", 1_800_000L, 3600)),
            )
        assertEquals(mapOf("local" to 25, "youtube" to 40, "both" to 50), shown)
    }

    @Test
    fun songsNeverShowProgress() {
        val song = item("song", isEpisode = false)
        assertEquals(
            emptyMap<String, Int>(),
            progress(listOf(song), mapOf("song" to 50), listOf(EpisodePosition("song", 900_000L, 3600))),
        )
        assertNull(EpisodeProgress.playing(song, 900_000L, 3_600_000L))
        assertNull(SongEntity(id = "s", title = "s", duration = 3600, playbackPosition = 900_000L).episodeProgressPercent())
    }

    @Test
    fun storedEpisodeHasItsProgress() {
        val episode = SongEntity(id = "stored", title = "s", duration = 3600, isEpisode = true, playbackPosition = 900_000L)
        assertEquals(25, episode.episodeProgressPercent())
        assertNull(episode.copy(playbackPosition = null).episodeProgressPercent())
    }

    @Test
    fun anEpisodeQueuedTwiceIsLookedUpOnce() {
        assertEquals(listOf("a", "b"), EpisodeProgress.queueRefs(listOf(item("a"), item("b"), item("a"))) { null }.map { it.id })
    }

    @Test
    fun unknownQueueDurationUsesTheStoredOne() {
        assertEquals(
            mapOf("a" to 25),
            progress(listOf(item("a", duration = -1)), local = listOf(EpisodePosition("a", 900_000L, 3600))),
        )
    }

    @Test
    fun playingEpisodeShowsThePlayersPosition() {
        val playing = EpisodeProgress.playing(item("a"), 1_080_000L, 3_600_000L)
        assertEquals(EpisodeProgress.Playing("a", 30), playing)
        val saved = mapOf("a" to 60, "b" to 10)
        // Rewound to 30%: the row follows the player; the others keep their saved progress.
        assertEquals(30, EpisodeProgress.shown("a", saved, playing))
        assertEquals(10, EpisodeProgress.shown("b", saved, playing))
        assertNull(EpisodeProgress.shown("c", saved, playing))
        assertEquals(60, EpisodeProgress.shown("a", saved, null))
    }

    @Test
    fun playingFallsBackBeforeTheResumeSeekAndWithoutALength() {
        assertNull(EpisodeProgress.playing(item("a"), 0L, 3_600_000L))
        assertNull(EpisodeProgress.playing(item("a"), 2_999L, 3_600_000L))
        assertNull(EpisodeProgress.playing(null, 60_000L, 3_600_000L))
        // Player length not known yet: the item's own length; neither known: nothing.
        assertEquals(25, EpisodeProgress.playing(item("a"), 900_000L, 0L)?.percent)
        assertNull(EpisodeProgress.playing(item("a", duration = -1), 900_000L, 0L))
        // Not played until it ends.
        assertEquals(98, EpisodeProgress.playing(item("a"), 3_550_000L, 3_600_000L)?.percent)
    }

    @Test
    fun fractionOfTheArtwork() {
        assertEquals(0f, EpisodeProgress.fraction(null), 0f)
        assertEquals(0f, EpisodeProgress.fraction(0), 0f)
        assertEquals(0.01f, EpisodeProgress.fraction(1), 0.0001f)
        assertEquals(0.5f, EpisodeProgress.fraction(50), 0f)
        assertEquals(0.94f, EpisodeProgress.fraction(94), 0.0001f)
        // Only a played episode is wholly marked.
        assertEquals(0.95f, EpisodeProgress.fraction(95), 0.0001f)
        assertEquals(0.99f, EpisodeProgress.fraction(99), 0.0001f)
        assertEquals(1f, EpisodeProgress.fraction(100), 0f)
    }
}
