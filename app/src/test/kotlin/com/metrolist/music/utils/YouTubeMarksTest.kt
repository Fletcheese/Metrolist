package com.metrolist.music.utils

import com.metrolist.music.utils.EpisodeMarks.Mark
import com.metrolist.music.utils.EpisodeMarks.State
import com.metrolist.music.utils.YouTubeMarks.HistoryRow
import com.metrolist.music.utils.YouTubeMarks.Reading
import com.metrolist.music.utils.YouTubeMarks.Row
import com.metrolist.music.utils.YouTubeMarks.Seen
import com.metrolist.music.utils.YouTubeMarks.Source
import com.metrolist.music.utils.YouTubeMarks.Upload
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Row 252: which of YouTube's "Played" marks are new since this device first looked. */
class YouTubeMarksTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val hour = 60 * 60_000L

    @Before
    @After
    fun reset() = YouTubeMarks.reset()

    /** One show's page, newest first, at [hours] o'clock. */
    private fun page(hours: Int, vararg rows: Pair<String, Int?>, signedIn: Boolean? = true, account: String = "me", show: String? = "show", playing: String? = null) =
        YouTubeMarks.observeEpisodes(account, Source.SHOW_PAGE, rows.map { (id, p) -> Row(id, p, show) }, signedIn, playing, now = hours * hour)

    private fun history(hours: Int, vararg rows: Pair<String, Int?>, signedIn: Boolean? = true) =
        YouTubeMarks.observeHistory(
            "me",
            rows.map { (id, p) -> HistoryRow(id, p, if (id.startsWith("u")) Upload("Title $id", "show", 3600) else null) },
            signedIn,
            now = hours * hour,
        )

    private fun seen(id: String, account: String = "me") = YouTubeMarks.reading(account, id)?.seen

    // --- the baseline ---

    @Test
    fun `marks already there at the first look are old and stay so`() {
        page(1, "a" to 100, "b" to 0, "c" to 40)
        assertEquals(listOf(Seen.OLD, Seen.UNPLAYED, Seen.UNPLAYED), listOf("a", "b", "c").map { seen(it) })
        page(50, "a" to 100, "b" to 0, "c" to 40)
        assertEquals(Seen.OLD, seen("a"))
    }

    @Test
    fun `a mark that appears on an episode read before is new`() {
        page(1, "a" to 0, "b" to 40, "c" to 0)
        page(5, "a" to 0, "b" to 40, "c" to 0)
        page(9, "a" to 100, "b" to 100, "c" to 0)
        assertEquals(Reading(Seen.NEW, 9 * hour, after = 5 * hour), YouTubeMarks.reading("me", "a"))
        assertEquals(Seen.NEW, seen("b"))
        assertEquals(Seen.UNPLAYED, seen("c"))
        // It stays so, dated as it was.
        page(20, "a" to 100, "b" to 100, "c" to 0)
        assertEquals(9 * hour, YouTubeMarks.reading("me", "a")!!.at)
    }

    @Test
    fun `an episode never read before is not taken as new`() {
        page(1, "a" to 0, "b" to 0)
        // Older ones, further down the page than any read so far, and one with no show named.
        page(5, "a" to 0, "b" to 0, "older" to 100)
        page(6, "stray" to 100, show = null)
        page(7, "z" to 100, "y" to 0, show = "a show first seen now")
        assertEquals(listOf(Seen.OLD, Seen.OLD, Seen.OLD), listOf("older", "stray", "z").map { seen(it) })
    }

    @Test
    fun `an episode that came out since the show was last read is new`() {
        page(1, "b" to 0, "c" to 100)
        page(9, "newest" to 100, "newer" to 0, "b" to 0, "c" to 100)
        assertEquals(Reading(Seen.NEW, 9 * hour, after = hour), YouTubeMarks.reading("me", "newest"))
        assertEquals(Seen.OLD, seen("c"))
        // Not if nothing on the page was there before.
        page(10, "p" to 100, "q" to 100)
        assertEquals(Seen.OLD, seen("p"))
    }

    @Test
    fun `YouTube with no progress for an episode says nothing of it`() {
        page(1, "a" to null, "b" to 10)
        assertNull(seen("a"))
        page(2, "a" to 100, "b" to 10)
        assertEquals(Seen.OLD, seen("a"))
    }

    // --- answers that prove nothing ---

    @Test
    fun `a signed-out answer, all at zero, is not a baseline`() {
        assertFalse(page(1, "a" to 0, "b" to 0, signedIn = false))
        assertFalse(page(2, "a" to 0, "b" to 0, signedIn = null))
        assertNull(seen("a"))
        assertTrue(page(3, "a" to 100, "b" to 0, signedIn = null))
        assertEquals(Seen.OLD, seen("a"))
    }

    @Test
    fun `everything played suddenly at zero is not believed`() {
        page(1, "a" to 100, "b" to 100, "c" to 0)
        assertFalse(page(9, "a" to 0, "b" to 0, "c" to 0))
        page(10, "a" to 100, "b" to 100, "c" to 0)
        assertEquals(listOf(Seen.OLD, Seen.OLD), listOf("a", "b").map { seen(it) })
    }

    // --- going back ---

    @Test
    fun `an old mark that goes away, and comes back later, is new`() {
        page(1, "a" to 100, "b" to 5)
        page(10, "a" to 20, "b" to 5)
        assertEquals(Seen.UNPLAYED, seen("a"))
        page(12, "a" to 100, "b" to 5)
        assertEquals(Seen.NEW, seen("a"))
    }

    @Test
    fun `what FletchTunes told YouTube itself is never new`() {
        page(1, "a" to 0, "b" to 5)
        YouTubeMarks.told("me", "a", now = 2 * hour)
        // Not shown yet, a moment later.
        YouTubeMarks.observeEpisodes("me", Source.SHOW_PAGE, listOf(Row("a", 0, "show"), Row("b", 5, "show")), true, now = 2 * hour + 60_000)
        page(3, "a" to 100, "b" to 5)
        assertEquals(Seen.OLD, seen("a"))
        // Nor one never read.
        YouTubeMarks.told("me", "x", now = 3 * hour)
        page(4, "x" to 100, "a" to 100, "b" to 5)
        assertEquals(Seen.OLD, seen("x"))
    }

    @Test
    fun `the episode playing here waits for the next answer`() {
        page(1, "a" to 0, "b" to 5)
        page(2, "a" to 100, "b" to 5, playing = "a")
        assertEquals(Seen.UNPLAYED, seen("a"))
        page(3, "a" to 100, "b" to 5)
        assertEquals(Seen.NEW, seen("a"))
    }

    // --- where it is kept ---

    @Test
    fun `the baseline survives a restart and an update, and starts over without its file`() {
        val file = folder.root.resolve("youtube_marks.json")
        YouTubeMarks.attach(file)
        page(1, "a" to 100, "b" to 0)
        YouTubeMarks.awaitWrites()
        YouTubeMarks.reset()
        YouTubeMarks.attach(file)
        page(2, "new" to 100, "a" to 100, "b" to 100)
        assertEquals(listOf(Seen.NEW, Seen.OLD, Seen.NEW), listOf("new", "a", "b").map { seen(it) })
        // A phone set up from a backup, which does not have the file; and a damaged one.
        YouTubeMarks.awaitWrites()
        YouTubeMarks.reset()
        file.writeText("{")
        YouTubeMarks.attach(file)
        page(3, "new" to 100, "a" to 100, "b" to 100)
        assertEquals(listOf(Seen.OLD, Seen.OLD, Seen.OLD), listOf("new", "a", "b").map { seen(it) })
    }

    @Test
    fun `each account has its own`() {
        page(1, "a" to 0, "b" to 5)
        page(2, "a" to 100, "b" to 5, account = "other")
        assertEquals(Seen.OLD, seen("a", account = "other"))
        assertEquals(Seen.UNPLAYED, seen("a"))
    }

    // --- against what was done here ---

    @Test
    fun `a new mark counts unless the episode was started again, or the mark undone, since`() {
        val new = Reading(Seen.NEW, at = 9 * hour, after = 5 * hour)
        assertTrue(YouTubeMarks.counts(new, null))
        assertFalse(YouTubeMarks.counts(Reading(Seen.OLD, 9 * hour), null))
        assertFalse(YouTubeMarks.counts(null, null))
        assertFalse(YouTubeMarks.counts(new, Mark(State.FINISHED, 1L)))
        assertTrue(YouTubeMarks.counts(new, Mark(State.KEPT, 4 * hour)))
        // Started again between the two looks: which came first is not known.
        assertFalse(YouTubeMarks.counts(new, Mark(State.KEPT, 6 * hour)))
        assertTrue(YouTubeMarks.counts(new, Mark(State.OPEN, 6 * hour)))
        assertFalse(YouTubeMarks.counts(new, Mark(State.OPEN, 10 * hour)))
    }

    // --- the watch history ---

    private val older = (1..12).map { "x$it" to (50 as Int?) }.toTypedArray()

    @Test
    fun `uploads in the first look at the history are old`() {
        assertTrue(history(1, "u1" to 100, "u2" to 30, *older))
        assertEquals(listOf(Seen.OLD, Seen.UNPLAYED), listOf("u1", "u2").map { seen(it) })
        // Only the shows' uploads are followed.
        assertNull(seen("x1"))
        assertTrue(YouTubeMarks.ledger("me").uploads.isEmpty())
    }

    @Test
    fun `an upload watched since the last look is new`() {
        history(1, "u1" to 100, "u2" to 30, *older)
        // u3 started and finished, u2 finished, u1 opened again (which moves it up) and still at its end.
        history(7, "x5" to 60, "u3" to 100, "u1" to 100, "u2" to 100, *older)
        assertEquals(Reading(Seen.NEW, 7 * hour, after = hour), YouTubeMarks.reading("me", "u3"))
        assertEquals(listOf(Seen.NEW, Seen.OLD), listOf("u2", "u1").map { seen(it) })
        assertEquals(setOf("u2", "u3"), YouTubeMarks.ledger("me").uploads.keys)
    }

    @Test
    fun `an upload below what was read last time is old`() {
        history(1, *older)
        history(7, *older, "u9" to 100)
        assertEquals(Seen.OLD, seen("u9"))
    }

    @Test
    fun `after a lot of watching everything read is new, but not after a very short history`() {
        history(1, *older)
        history(90, "y1" to 10, "u1" to 100, "y2" to 10)
        assertEquals(Seen.NEW, seen("u1"))
        history(91, "z1" to 10, "u5" to 100)
        assertEquals(Seen.OLD, seen("u5"))
    }

    @Test
    fun `a signed-out or empty history changes nothing`() {
        history(1, "u1" to 40, *older)
        assertFalse(history(2, signedIn = true))
        assertFalse(history(3, "u1" to 100, signedIn = false))
        assertEquals(Seen.UNPLAYED, seen("u1"))
        assertEquals(hour, YouTubeMarks.ledger("me").history!!.at)
    }

    @Test
    fun `an upload FletchTunes played to its end is not news, and one resumed in YouTube leaves`() {
        history(1, "u1" to 40, "u2" to 40, *older)
        YouTubeMarks.told("me", "u1", now = 2 * hour)
        history(3, "u1" to 100, "u2" to 100, *older)
        assertEquals(listOf(Seen.OLD, Seen.NEW), listOf("u1", "u2").map { seen(it) })
        history(5, "u2" to 30, "u1" to 100, *older)
        assertTrue(YouTubeMarks.ledger("me").uploads.isEmpty())
    }

    // --- answers that disagree ---

    private val lists = listOf(Source.SHOW_PAGE, Source.NEW_EPISODES, Source.HISTORY)

    /** [source] gives [id] at [percent], among others; [at] in milliseconds. */
    private fun says(source: Source, percent: Int, at: Long, id: String = "v") =
        assertTrue(
            if (source == Source.HISTORY) {
                YouTubeMarks.observeHistory("me", listOf(HistoryRow(id, percent, Upload("Title", "show", 3600)), HistoryRow("other", 30, null)), true, at)
            } else {
                YouTubeMarks.observeEpisodes("me", source, listOf(Row(id, percent, "show"), Row("other", 30, "show")), true, now = at)
            },
        )

    private fun restart() {
        val file = folder.root.resolve("restart.json")
        YouTubeMarks.awaitWrites()
        YouTubeMarks.reset()
        YouTubeMarks.attach(file)
    }

    /** The first start of the first build with this: 0.297 s apart, and again nine seconds later. */
    @Test
    fun `New Episodes without the mark and the show page with it are not a watch`() {
        val start = 100 * hour
        says(Source.NEW_EPISODES, 0, start)
        says(Source.SHOW_PAGE, 100, start + 297)
        assertEquals(Seen.OLD, seen("v"))
        says(Source.NEW_EPISODES, 0, start + 8_963)
        says(Source.SHOW_PAGE, 100, start + 9_260)
        assertEquals(Seen.OLD, seen("v"))
        assertEquals(listOf("v"), YouTubeMarks.disputed("me"))
        val told = YouTubeMarks.describe("me", "v")
        assertTrue(told, "New Episodes 0%" in told && "show page 100%" in told)
        // Nor when New Episodes comes round to it days later.
        says(Source.NEW_EPISODES, 100, start + 50 * hour)
        says(Source.SHOW_PAGE, 100, start + 50 * hour + 297)
        assertEquals(Seen.OLD, seen("v"))
    }

    @Test
    fun `no two lists that keep disagreeing make a watch, in either order, however far apart, restarted or not`() {
        for (not in lists) for (played in lists - not) for (playedFirst in listOf(true, false)) for (gap in listOf(297L, 2 * hour, 60 * hour)) for (restarted in listOf(true, false)) {
            YouTubeMarks.awaitWrites()
            YouTubeMarks.reset()
            folder.root.resolve("restart.json").delete()
            YouTubeMarks.attach(folder.root.resolve("restart.json"))
            var at = 100 * hour
            repeat(4) {
                for (source in if (playedFirst) listOf(played, not) else listOf(not, played)) {
                    says(source, if (source == played) 100 else 0, at)
                    assertTrue("$not says 0, $played 100, playedFirst=$playedFirst, gap=$gap, $restarted", seen("v") != Seen.NEW)
                    at += gap
                    if (restarted) restart()
                }
            }
        }
    }

    @Test
    fun `one list that contradicts itself within the hour is not a watch, then or later`() {
        for (source in lists) {
            YouTubeMarks.reset()
            says(source, 0, 100 * hour)
            says(source, 100, 100 * hour + 297)
            assertEquals(Seen.OLD, seen("v"))
            says(source, 100, 110 * hour)
            says(source, 0, 111 * hour)
            says(source, 100, 113 * hour)
            assertEquals(Seen.OLD, seen("v"))
        }
        // Nor one answer that has it both ways.
        page(1, "a" to 0, "b" to 5)
        page(9, "a" to 0, "a" to 100, "b" to 5)
        page(20, "a" to 100, "b" to 5)
        assertEquals(Seen.OLD, seen("a"))
    }

    @Test
    fun `a show page first opened days later proves nothing`() {
        restart()
        says(Source.NEW_EPISODES, 0, 100 * hour)
        says(Source.NEW_EPISODES, 0, 170 * hour)
        restart()
        says(Source.SHOW_PAGE, 100, 200 * hour)
        assertEquals(Seen.OLD, seen("v"))
    }

    @Test
    fun `New Episodes alone never proves a watch`() {
        says(Source.NEW_EPISODES, 0, 100 * hour)
        says(Source.NEW_EPISODES, 100, 150 * hour)
        says(Source.NEW_EPISODES, 100, 160 * hour)
        assertEquals(Seen.OLD, seen("v"))
    }

    @Test
    fun `an episode finished in YouTube after both lists were read is new`() {
        restart()
        says(Source.NEW_EPISODES, 10, 100 * hour)
        says(Source.SHOW_PAGE, 10, 100 * hour + 297)
        restart()
        says(Source.NEW_EPISODES, 100, 106 * hour)
        says(Source.SHOW_PAGE, 100, 106 * hour + 297)
        assertEquals(Reading(Seen.NEW, 106 * hour + 297, after = 100 * hour + 297), YouTubeMarks.reading("me", "v"))
    }

    @Test
    fun `it waits while New Episodes still has it as not played, until that agrees or drops it`() {
        fun finishedOnThePage() {
            YouTubeMarks.reset()
            says(Source.NEW_EPISODES, 0, 100 * hour)
            says(Source.SHOW_PAGE, 0, 100 * hour)
            says(Source.NEW_EPISODES, 0, 106 * hour)
            says(Source.SHOW_PAGE, 100, 106 * hour + 297)
            assertEquals(Seen.UNPLAYED, seen("v"))
        }
        finishedOnThePage()
        says(Source.NEW_EPISODES, 100, 112 * hour)
        assertEquals(Seen.NEW, seen("v"))
        finishedOnThePage()
        says(Source.NEW_EPISODES, 0, 112 * hour, id = "w")
        says(Source.SHOW_PAGE, 100, 112 * hour + 297)
        assertEquals(Seen.NEW, seen("v"))
        // And one that counted stops counting if another list then says otherwise.
        says(Source.NEW_EPISODES, 0, 118 * hour)
        assertEquals(Seen.UNPLAYED, seen("v"))
    }

    @Test
    fun `a mark soon after the last look without it waits for a later one`() {
        says(Source.SHOW_PAGE, 0, 100 * hour)
        says(Source.SHOW_PAGE, 0, 110 * hour)
        says(Source.SHOW_PAGE, 100, 110 * hour + hour / 2)
        assertEquals(Seen.UNPLAYED, seen("v"))
        says(Source.SHOW_PAGE, 100, 112 * hour)
        assertEquals(Reading(Seen.NEW, 110 * hour + hour / 2, after = 110 * hour), YouTubeMarks.reading("me", "v"))
    }

    @Test
    fun `an old mark does not become new by a passing zero`() {
        page(1, "a" to 100, "b" to 5)
        page(10, "a" to 0, "b" to 5)
        page(20, "a" to 100, "b" to 5)
        assertEquals(Seen.OLD, seen("a"))
    }

    @Test
    fun `an episode higher on the show page than in New Episodes did not come out since`() {
        YouTubeMarks.observeEpisodes("me", Source.NEW_EPISODES, listOf(Row("c", 0, "show"), Row("d", 5, "show")), true, now = hour)
        page(9, "a" to 100, "b" to 100, "c" to 0, "d" to 5)
        assertEquals(listOf(Seen.OLD, Seen.OLD), listOf("a", "b").map { seen(it) })
    }

    @Test
    fun `what the first build noted is not used`() {
        val file = folder.root.resolve("youtube_marks.json")
        file.writeText(
            """{"me":{"readings":{"a":{"seen":"NEW","at":3600297,"after":3600000},"b":{"seen":"UNPLAYED","at":3600000},"c":{"seen":"OLD","at":3600000}},""" +
                """"shows":{"show":{"ids":["b","c"],"at":3600000}},"history":{"ids":["x","y"],"at":3600000}}}""",
        )
        YouTubeMarks.attach(file)
        assertEquals(setOf("a"), YouTubeMarks.dropped)
        assertNull(YouTubeMarks.reading("me", "a"))
        page(50, "a" to 100, "b" to 100, "c" to 100)
        assertEquals(listOf(Seen.OLD, Seen.OLD, Seen.OLD), listOf("a", "b", "c").map { seen(it) })
        // It is gone from the file too, and the next start keeps what this one noted.
        YouTubeMarks.awaitWrites()
        YouTubeMarks.reset()
        YouTubeMarks.attach(file)
        assertTrue(YouTubeMarks.dropped.isEmpty())
        assertEquals(Seen.OLD, seen("a"))
    }
}
