/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Row 280: what counts as new. All artists and releases are made up. */
class NewReleaseStateTest {
    private val a = ReleaseArtist("UCa", "Paper Harbour")
    private val b = ReleaseArtist("UCb", "Tin Comet")
    private val day = NewReleaseState.ROUND_EVERY_MS
    private val start = Instant.parse("2026-06-10T12:00:00Z").toEpochMilli()

    private fun album(id: String, title: String = "Title $id", year: Int? = 2026) = ListedRelease(id, title, "Albums", year, null)

    private fun single(id: String, title: String = "Title $id", year: Int? = 2026) = ListedRelease(id, title, "Singles & EPs", year, null)

    private fun NewReleaseState.found() = releases.map { it.id }.toSet()

    @Test
    fun `the first check only records`() {
        val state = NewReleaseState().withRound(start).checked(a, listOf(listOf(album("1"), album("2"))), start)
        assertTrue(state.releases.isEmpty())
        assertTrue(state.closedIfDone(listOf(a)).toNotify(emptySet(), start).isEmpty())
    }

    @Test
    fun `an album and a single out since are new, once`() {
        val first = listOf(listOf(album("1")), listOf(single("2")))
        val next = listOf(listOf(album("3", "Night Bus"), album("1")), listOf(single("4", "Night Bus"), single("2")))
        var state = NewReleaseState().checked(a, first, start).checked(a, next, start + day)
        assertEquals(setOf("3", "4"), state.found())
        val ids = state.toNotify(emptySet(), start + day).map { it.id }.toSet()
        assertEquals(setOf("3", "4"), ids)
        state = state.notified(ids, start + day, "Phone").checked(a, next, start + 2 * day)
        assertTrue(state.toNotify(emptySet(), start + 2 * day).isEmpty())
        assertEquals(2, state.releases.size)
    }

    /** Found, but as if he had seen it: nothing to alert about here, and nothing for the server to hand out. */
    private fun NewReleaseState.assertQuiet(vararg ids: String) {
        assertEquals(ids.toSet(), found())
        assertTrue(copy(roundOpen = false).toNotify(emptySet(), releases.maxOf { it.foundAt }).isEmpty())
        assertTrue(releases.all { it.quiet && it.shared().seenAt > 0 && it.shared().notifiedAt == 0L })
        assertTrue("other devices can tell as well", releases.all { it.shared().found().quiet })
    }

    @Test
    fun `a heading the first check did not get does not alert when it turns up, this year's are listed`() {
        val singles = listOf(single("s1"))
        val albums = listOf(album("new", "Night Bus")) + (1..9).map { album("$it", year = 2026 - it) }
        var state = NewReleaseState().checked(a, listOf(singles), start).checked(a, listOf(albums, singles), start + day / 24)
        state.assertQuiet("new")
        // From then on it is a heading like any other.
        state = state.checked(a, listOf(listOf(album("next")) + albums.dropLast(1), singles), start + day)
        assertEquals(listOf("next"), state.toNotify(emptySet(), start + day).map { it.id })
    }

    @Test
    fun `the first release of an artist who had none is listed without an alert`() {
        NewReleaseState().checked(a, emptyList(), start).checked(a, listOf(listOf(single("1"))), start + day).assertQuiet("1")
    }

    @Test
    fun `a heading missing for a while was not read, and what came out meanwhile is new`() {
        val december = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
        val singles = listOf(single("s1"))
        var state = NewReleaseState().checked(a, listOf(listOf(album("1")), singles), december)
        repeat(60) { state = state.checked(a, listOf(singles), december + (it + 1) * day) }
        state = state.checked(a, listOf(listOf(album("2", year = 2026), album("1")), singles), december + 61 * day)
        assertEquals("also last year's", listOf("2"), state.toNotify(emptySet(), december + 61 * day).map { it.id })
    }

    @Test
    fun `a heading that shows fewer than it should is not read until its full list is, or the second time`() {
        val part = listOf(listOf(album("1"), album("2")))
        val whole = (0..12).map { album("$it") }
        val first = NewReleaseState().checked(a, part, start, withMore = setOf("Albums"))
        first.checked(a, listOf(whole.take(10)), start + day, withMore = setOf("Albums")).assertQuiet("0", "3", "4", "5", "6", "7", "8", "9")
        val twice = first.checked(a, part, start + day, withMore = setOf("Albums"))
        assertEquals(setOf("x"), twice.checked(a, listOf(listOf(album("x")) + part.single()), start + 2 * day, withMore = setOf("Albums")).found())
        val read = NewReleaseState().checked(a, part, start, full = mapOf("Albums" to whole), withMore = setOf("Albums"))
        assertEquals(setOf("x"), read.checked(a, listOf(listOf(album("x")) + part.single()), start + day, withMore = setOf("Albums")).found())
    }

    @Test
    fun `what the version before remembers tells which headings it read`() {
        // As that version wrote it: Paper Harbour's page came without albums, Tin Comet's was whole.
        val stored =
            NewReleaseState(
                artists =
                    mapOf(
                        a.id to ArtistRecord(start, start, 0, setOf("full list|$SINGLES|20614", "s1", "$SINGLES|title s1|2026")),
                        b.id to ArtistRecord(start, start, 0, setOf("b1", "Albums|title b1|2026", "s2", "$SINGLES|title s2|2026")),
                    ),
            )
        val albums = (1..10).map { album("$it") }
        val upgraded = stored.checked(a, listOf(albums, listOf(single("s1"))), start + day)
        upgraded.assertQuiet(*albums.map { it.id }.toTypedArray())
        val state = upgraded.checked(b, listOf(listOf(album("b2"), album("b1")), listOf(single("s2"))), start + day)
        assertEquals("and what is really new still alerts", listOf("b2"), state.toNotify(emptySet(), start + day).map { it.id })
    }

    @Test
    fun `an announced first album alerts when it is out`() {
        val singles = listOf(single("s1"))
        val state =
            NewReleaseState().checked(a, listOf(singles), start)
                .checked(a, listOf(listOf(album("1", year = null)), singles), start + day)
                .checked(a, listOf(listOf(album("1")), singles), start + 2 * day)
        assertEquals(listOf("1"), state.toNotify(emptySet(), start + 2 * day).map { it.id })
    }

    @Test
    fun `which headings were read is shared, and a version that does not know the note keeps it`() {
        val singles = listOf(single("s1"))
        val mine = NewReleaseState().checked(a, listOf(listOf(album("0", year = null)), singles), start)
        fun reply(record: SharedRecord) =
            SyncReply(serverTime = start, cursor = 1, full = false, settings = ListSettings(), check = ListCheck(), checks = listOf(record))
        val theirs = NewReleaseState().merged(reply(mine.artists[a.id]!!.shared(a.id)))
        val next = listOf(listOf(album("1")), singles)
        assertEquals(1, theirs.checked(a, next, start + day).copy(roundOpen = false).toNotify(emptySet(), start + day).size)
        // Muted on the server: afresh, so the first check only records.
        val afresh = mine.sent(mine.artists, emptyList()).merged(reply(SharedRecord(a.id, 0, 0, 0, emptyList())))
        assertTrue(afresh.checked(a, next, start + day).releases.isEmpty())
    }

    @Test
    fun `the same album under a second id is one release`() {
        val state =
            NewReleaseState()
                .checked(a, listOf(listOf(album("1", "Old"))), start)
                .checked(a, listOf(listOf(album("2", "Night Bus"), album("3", "night bus"), album("1", "Old"))), start + day)
        assertEquals(1, state.releases.size)
        // And when the second id only appears later.
        val later = state.checked(a, listOf(listOf(album("9", "Night Bus"), album("1", "Old"))), start + 2 * day)
        assertEquals(1, later.releases.size)
    }

    @Test
    fun `an album by two artists on the list is one release with both names`() {
        val old = listOf(listOf(album("1")))
        val shared = listOf(listOf(album("2"), album("1")))
        val state =
            NewReleaseState().checked(a, old, start).checked(b, old, start)
                .checked(a, shared, start + day).notified(setOf("2"), start + day, "Phone").checked(b, shared, start + day)
        assertEquals(listOf(a, b), state.releases.single().artists)
        assertTrue(state.releases.single().notified)
    }

    @Test
    fun `an old album that slides back into a full list is not new`() {
        val ten = (1..10).map { album("$it") }
        val state = NewReleaseState().checked(a, listOf(ten), start)
        assertTrue(state.checked(a, listOf(ten.drop(1) + album("11")), start + day).releases.isEmpty())
        // At the top it is new, full list or not.
        assertEquals(setOf("12"), state.checked(a, listOf(listOf(album("12")) + ten.dropLast(1)), start + day).found())
    }

    @Test
    fun `an album from an earlier year is not new, but last year's is in January`() {
        val state = NewReleaseState().checked(a, listOf(listOf(album("1"))), start)
        assertTrue(state.checked(a, listOf(listOf(album("2", year = 2019), album("1"))), start + day).releases.isEmpty())
        val january = Instant.parse("2027-01-02T12:00:00Z").toEpochMilli()
        val winter = NewReleaseState().checked(a, listOf(listOf(album("1"))), january)
        assertEquals(setOf("4"), winter.checked(a, listOf(listOf(album("4"), album("1"))), january + day).found())
    }

    @Test
    fun `an announced album is new once, on the day it is out`() {
        val announced = listOf(listOf(album("2", year = null), album("1")))
        var state = NewReleaseState().checked(a, listOf(listOf(album("1"))), start).checked(a, announced, start + day)
        assertTrue(state.releases.isEmpty())
        val out = listOf(listOf(album("2"), album("1")))
        state = state.checked(a, out, start + 2 * day)
        assertEquals(setOf("2"), state.found())
        state = state.notified(setOf("2"), start + 2 * day, "Phone").checked(a, out, start + 3 * day)
        assertTrue(state.toNotify(emptySet(), start + 3 * day).isEmpty())
        // Also if it was already announced when the artist was first looked at.
        assertEquals(setOf("2"), NewReleaseState().checked(a, announced, start).checked(a, out, start + day).found())
        // An older version alerted when it was announced: it knows the id, so not again.
        val early = NewReleaseState(artists = mapOf(a.id to ArtistRecord(start, start, 0, setOf("1", "2"))))
        assertTrue(early.checked(a, out, start + day).releases.isEmpty())
    }

    private val ten = (1..10).map { single("$it") }
    private val more = (1..30).map { single("$it") }

    @Test
    fun `the first full list only adds to what is known, the next one finds what the page does not show`() {
        val first = NewReleaseState().checked(a, listOf(ten), start)
        val withList = first.checked(a, listOf(ten), start + day, full = mapOf(SINGLES to more))
        assertTrue("twenty old ones", withList.releases.isEmpty())
        val state = withList.checked(a, listOf(ten), start + 2 * day, full = mapOf(SINGLES to listOf(single("31")) + more))
        assertEquals(setOf("31"), state.found())
        assertEquals("the page still finds things the day of the first full list", setOf("32"),
            first.checked(a, listOf(listOf(single("32")) + ten.dropLast(1)), start + day, full = mapOf(SINGLES to more)).found())
    }

    @Test
    fun `something new at the end of the page waits for the full list to tell`() {
        val before = NewReleaseState().checked(a, listOf(ten), start, full = mapOf(SINGLES to more))
        val page = listOf(ten.drop(1) + single("31"))
        assertEquals(setOf(SINGLES), before.unclearIn(a.id, page))
        val waiting = before.checked(a, page, start + day, withMore = setOf(SINGLES))
        assertTrue(waiting.releases.isEmpty())
        assertFalse("31" in waiting.artists[a.id]!!.known)
        assertEquals(setOf("31"), waiting.checked(a, page, start + 2 * day, full = mapOf(SINGLES to listOf(single("31")) + more), withMore = setOf(SINGLES)).found())
        // At the end there too: an old one that came back.
        assertTrue(waiting.checked(a, page, start + 2 * day, full = mapOf(SINGLES to more + single("31")), withMore = setOf(SINGLES)).releases.isEmpty())
    }

    @Test
    fun `what a server drops from a very long list does not come back as new`() {
        val long = (1..250).map { single("$it") }
        val state = NewReleaseState().checked(a, listOf(long.take(10)), start, full = mapOf(SINGLES to long))
        val record = state.artists[a.id]!!
        val cut = state.copy(artists = mapOf(a.id to record.copy(known = record.known.take(200).toSet())))
        assertEquals(setOf("new"), cut.checked(a, listOf(long.take(10)), start + 3 * day, full = mapOf(SINGLES to listOf(single("new")) + long)).found())
    }

    @Test
    fun `a full list is read every three days, sixty a round`() {
        var state = NewReleaseState().withRound(start)
        assertTrue(state.fullListDue(a.id, SINGLES, start))
        state = state.checked(a, listOf(ten), start, full = mapOf(SINGLES to more))
        assertTrue("another heading", state.fullListDue(a.id, "Albums", start))
        assertFalse(state.fullListDue(a.id, SINGLES, start + 2 * day))
        assertFalse("the note stays", state.checked(a, listOf(ten), start + day).fullListDue(a.id, SINGLES, start + 2 * day))
        assertTrue(state.fullListDue(a.id, SINGLES, start + 3 * day))
        assertFalse(state.copy(fullListsRead = NewReleaseState.MAX_FULL_LISTS_PER_ROUND).fullListDue(b.id, SINGLES, start))
        assertEquals(0, state.copy(fullListsRead = 60).withRound(start + day).fullListsRead)
    }

    @Test
    fun `what is left out is recorded with the reason and never alerts`() {
        val state =
            NewReleaseState().checked(a, listOf(listOf(album("1"))), start)
                .checked(a, listOf(listOf(album("2"), album("1"))), start + day, leftOut = mapOf("2" to LeftOut.REISSUE))
        assertEquals(LeftOut.REISSUE, state.releases.single().leftOut)
        assertTrue(state.toNotify(emptySet(), start + day).isEmpty())
        val sent = state.releases.single().shared()
        assertTrue("a server that does not know the reason takes it as seen", sent.seenAt > 0)
        assertEquals("reissue", sent.leftOut)
        assertEquals("and the reason stays when such a server answers", LeftOut.REISSUE,
            state.withFinds(listOf(sent.copy(leftOut = null, single = null).found())).releases.single().leftOut)
        assertEquals(LeftOut.REISSUE, sent.found().leftOut)
    }

    @Test
    fun `singles he does not want are recorded, and stay quiet when he wants them again`() {
        val old = listOf(listOf(album("1")), listOf(single("0")))
        val page = listOf(listOf(album("2"), album("1")), listOf(single("3").copy(single = true), single("4")))
        val state = NewReleaseState().checked(a, old, start).checked(a, page, start + day, singles = false)
        assertEquals(setOf("2", "3", "4"), state.found())
        assertEquals("the album and the EP", setOf("2", "4"), state.toNotify(emptySet(), start + day).map { it.id }.toSet())
        val again = state.checked(a, listOf(page[0], listOf(single("5").copy(single = true)) + page[1]), start + 2 * day, singles = true)
        assertEquals(setOf("2", "4", "5"), again.toNotify(emptySet(), start + 2 * day).map { it.id }.toSet())
    }

    @Test
    fun `a failed check is not nothing new`() {
        val before = NewReleaseState().checked(a, listOf(listOf(album("1"))), start)
        val failed = before.failed(a.id, start + day)
        assertEquals(before.artists[a.id]!!.known, failed.artists[a.id]!!.known)
        assertEquals(start, failed.artists[a.id]!!.checkedAt)
        assertEquals(1, failed.artists[a.id]!!.failures)
        val next = failed.checked(a, listOf(listOf(album("2"), album("1"))), start + 2 * day)
        assertEquals(setOf("2"), next.found())
        assertEquals(0, next.artists[a.id]!!.failures)
        // A first check that failed records nothing, so the next one is still the first.
        val never = NewReleaseState().failed(a.id, start).checked(a, listOf(listOf(album("1"))), start + day)
        assertTrue(never.releases.isEmpty())
    }

    @Test
    fun `what came out while muted is not news when unmuted`() {
        val state = NewReleaseState().checked(a, listOf(listOf(album("1"))), start).without(setOf(a.id))
        assertTrue(state.checked(a, listOf(listOf(album("2"), album("1"))), start + day).releases.isEmpty())
    }

    @Test
    fun `a release only muted artists have is not notified`() {
        val state =
            NewReleaseState().checked(a, listOf(listOf(album("1"))), start).checked(a, listOf(listOf(album("2"), album("1"))), start + day)
        assertTrue(state.toNotify(setOf(a.id), start + day).isEmpty())
        assertEquals(1, state.toNotify(setOf(b.id), start + day).size)
        assertTrue("found long ago", state.toNotify(emptySet(), start + 30 * day).isEmpty())
    }

    @Test
    fun `a round is once a day, checks each artist once, and notifies when it ends`() {
        var state = NewReleaseState().checked(a, listOf(listOf(album("1"))), start - day).withRound(start)
        assertEquals(listOf(b, a), state.due(listOf(a, b)))
        state = state.checked(a, listOf(listOf(album("2"), album("1"))), start + 1).closedIfDone(listOf(a, b))
        assertEquals(listOf(b), state.due(listOf(a, b)))
        assertTrue("not before the round is over", state.toNotify(emptySet(), start + 1).isEmpty())
        assertEquals("unless it is held up", 1, state.toNotify(emptySet(), start + day / 2).size)
        state = state.failed(b.id, start + 2).closedIfDone(listOf(a, b))
        assertFalse(state.roundOpen)
        assertEquals(1, state.toNotify(emptySet(), start + 2).size)
        assertFalse(state.withRound(start + day - 1).roundOpen)
        assertTrue(state.withRound(start + day).roundOpen)
        assertTrue("a clock set back", state.withRound(start - 5 * day).roundOpen)
    }

    @Test
    fun `a day's checks are capped, and the rest come first the next day`() {
        val many = (1..500).map { ReleaseArtist("UC$it", "Artist $it") }
        var state = NewReleaseState().withRound(start)
        val today = state.due(many)
        assertEquals(NewReleaseState.MAX_PER_ROUND, today.size)
        today.forEach { state = state.checked(it, emptyList(), start + 1) }
        assertTrue(state.due(many).isEmpty())
        state = state.closedIfDone(many).withRound(start + day)
        assertEquals(many.drop(400), state.due(many).take(100))
    }

    @Test
    fun `each stop in a row waits longer, up to half a day`() {
        var state = NewReleaseState().withRound(start)
        val waits = List(7) { state = state.stopped(start); state.nextRunIn(start) / 60_000 }
        assertEquals(listOf(30L, 60L, 120L, 240L, 480L, 720L, 720L), waits)
        state = state.checked(a, emptyList(), start)
        assertEquals(NewReleaseState.BETWEEN_RUNS_MS, state.nextRunIn(start))
        assertEquals(day - 5, state.closedIfDone(listOf(a)).nextRunIn(start + 5))
    }

    private companion object {
        const val SINGLES = "Singles & EPs"
    }
}
