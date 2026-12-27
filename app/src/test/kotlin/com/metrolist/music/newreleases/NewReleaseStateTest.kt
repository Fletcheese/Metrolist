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

    @Test
    fun `the first release of an artist who had none is new`() {
        val state = NewReleaseState().checked(a, emptyList(), start).checked(a, listOf(listOf(single("1"))), start + day)
        assertEquals(setOf("1"), state.found())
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
        assertEquals(setOf("3"), state.checked(a, listOf(listOf(album("3", year = null), album("1"))), start + day).found())
        val january = Instant.parse("2027-01-02T12:00:00Z").toEpochMilli()
        val winter = NewReleaseState().checked(a, listOf(listOf(album("1"))), january)
        assertEquals(setOf("4"), winter.checked(a, listOf(listOf(album("4"), album("1"))), january + day).found())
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
}
