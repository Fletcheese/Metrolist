package com.metrolist.music.utils

import com.metrolist.innertube.models.MusicMultiRowListItemRenderer
import com.metrolist.music.utils.EpisodeMarks.Mark
import com.metrolist.music.utils.EpisodeMarks.State
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Row 252: what counts as played, and the marks that settle it. */
class EpisodeMarksTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Before
    @After
    fun reset() = EpisodeMarks.reset()

    @Test
    fun `marks survive a restart`() {
        val file = folder.root.resolve("marks.json")
        EpisodeMarks.attach(file)
        EpisodeMarks.set("a", State.FINISHED, at = 5L)
        EpisodeMarks.awaitWrites()
        EpisodeMarks.reset()
        assertNull(EpisodeMarks.get("a"))
        EpisodeMarks.attach(file)
        assertEquals(Mark(State.FINISHED, 5L), EpisodeMarks.get("a"))
    }

    @Test
    fun `a new mark is always newer than the one it replaces`() {
        EpisodeMarks.set("a", State.FINISHED, at = 100L)
        assertEquals(Mark(State.FINISHED, 100L), EpisodeMarks.set("a", State.OPEN, at = 50L))
        assertEquals(Mark(State.OPEN, 101L), EpisodeMarks.get("a"))
    }

    @Test
    fun `another device's mark wins only if it is newer`() {
        EpisodeMarks.set("a", State.KEPT, at = 100L)
        assertFalse(EpisodeMarks.merge(mapOf("a" to Mark(State.FINISHED, 90L))))
        assertEquals(State.KEPT, EpisodeMarks.state("a"))
        assertTrue(EpisodeMarks.merge(mapOf("a" to Mark(State.FINISHED, 110L), "b" to Mark(State.KEPT, 1L))))
        assertEquals(State.FINISHED, EpisodeMarks.state("a"))
        assertEquals(State.KEPT, EpisodeMarks.state("b"))
    }

    @Test
    fun `an episode being heard again is settled by YouTube's later progress`() {
        val hour = 60 * 60_000L
        EpisodeMarks.set("a", State.KEPT, at = hour)
        EpisodeMarks.settle("a", 100, now = 10 * hour)
        assertEquals(State.KEPT, EpisodeMarks.state("a"))
        EpisodeMarks.settle("a", 30, now = hour + 1)
        assertEquals(State.KEPT, EpisodeMarks.state("a"))
        EpisodeMarks.settle("a", 30, now = 10 * hour)
        assertEquals(State.OPEN, EpisodeMarks.state("a"))
    }

    @Test
    fun `a mark settles played or not, whatever the progress`() {
        assertEquals(100, EpisodeProgress.percent(10, 60_000L, 3600, State.FINISHED))
        assertEquals(100, EpisodeProgress.percent(null, null, null, State.FINISHED))
        // Played on YouTube before, now a quarter in again.
        assertEquals(25, EpisodeProgress.percent(100, 900_000L, 3600, State.KEPT))
        assertNull(EpisodeProgress.percent(100, null, 3600, State.KEPT))
        assertEquals(99, EpisodeProgress.percent(null, 3_600_000L, 3600, State.KEPT))
        // Undone: as if never marked.
        assertEquals(40, EpisodeProgress.percent(40, null, 3600, State.OPEN))
        assertEquals(100, EpisodeProgress.percent(100, null, 3600, State.OPEN))
    }

    @Test
    fun `the lists and the queue use the marks`() {
        EpisodeMarks.set("done", State.FINISHED)
        EpisodeMarks.set("again", State.KEPT)
        val refs = listOf(EpisodeProgress.Ref("done", 5, 3600), EpisodeProgress.Ref("again", 100, 3600), EpisodeProgress.Ref("other", 99, 3600))
        val progress = EpisodeProgress.merge(refs, emptyList())
        assertEquals(mapOf("done" to 100, "other" to 99), progress)
        assertEquals(listOf("again", "other"), EpisodeProgress.unplayed(refs.map { it.id }, progress, null) { it })
    }

    /** What YouTube sends for every episode carries the label to show once it is played. */
    @Test
    fun `YouTube's played label alone does not mean played`() {
        fun percent(json: String) = MusicMultiRowListItemRenderer.PlaybackProgress.percent(Json.parseToJsonElement(json))
        val played = """"playedText":{"runs":[{"text":" • "},{"text":"Played"}]}"""
        assertNull(percent("""{"musicPlaybackProgressRenderer":{$played}}"""))
        assertEquals(0, percent("""{"musicPlaybackProgressRenderer":{"playbackProgressPercentage":0,$played}}"""))
        assertEquals(100, percent("""{"musicPlaybackProgressRenderer":{"playbackProgressPercentage":100,$played}}"""))
    }
}
