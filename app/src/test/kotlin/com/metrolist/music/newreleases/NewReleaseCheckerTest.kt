/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import com.metrolist.innertube.models.AlbumItem
import com.metrolist.innertube.models.ArtistItem
import com.metrolist.innertube.pages.ArtistPage
import com.metrolist.innertube.pages.ArtistSection
import com.metrolist.innertubex.InnerTubeHttpException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.time.Instant

/** Row 280: whole runs of the check against a real file, with YouTube, the clock and notifications stood in for. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class NewReleaseCheckerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val path by lazy { File(folder.root, "new_releases.json") }
    private var now = Instant.parse("2026-06-10T12:00:00Z").toEpochMilli()
    private val day = NewReleaseState.ROUND_EVERY_MS

    private var artists = (1..3).map { ArtistAlert(AlertArtistRow("UC$it", "Artist $it", null, true, false, false)) }
    private val albums = mutableMapOf<String, List<Pair<String, String>>>()
    private val errors = mutableMapOf<String, Throwable>()
    private val credits = mutableMapOf<String, Set<String>>()
    private val asked = mutableListOf<String>()
    private val creditsAsked = mutableListOf<String>()
    private val notifications = mutableListOf<List<String>>()
    private var pauses = 0
    private var canNotify = true

    private fun page(id: String) =
        ArtistPage(
            ArtistItem(id, id, null, shuffleEndpoint = null, radioEndpoint = null),
            listOf(
                ArtistSection("Albums", albums[id].orEmpty().map { (album, title) -> AlbumItem(album, "PL$album", title = title, artists = null, year = 2026, thumbnail = "") }, null),
            ),
            null,
            null,
        )

    private fun run(
        store: NewReleaseStore = NewReleaseStore(path),
        shared: Boolean = false,
        fetch: suspend (String) -> Result<ArtistPage> = { id -> errors[id]?.let { Result.failure(it) } ?: Result.success(page(id)) },
    ) = runBlocking {
        NewReleaseChecker(
            store = store,
            alerts = { AlertArtists(null, artists) },
            fetch = {
                asked += it
                fetch(it)
            },
            creditedOn = {
                creditsAsked += it
                credits[it]
            },
            pause = {
                pauses++
                now += 4_000
            },
            clock = { now },
            canNotify = { canNotify },
            notify = { found -> notifications += found.map { it.id } },
            shared = shared,
            deviceName = "Phone",
        ).run()
    }

    private fun state() = NewReleaseStore(path).load()

    private fun baseline() {
        artists.forEach { albums[it.id] = listOf("${it.id}-old" to "Old ${it.id}") }
        run()
        asked.clear()
        pauses = 0
        now += day
    }

    private fun release(artist: String, id: String, title: String = "New $id") {
        albums[artist] = listOf(id to title) + albums[artist].orEmpty()
    }

    @Test
    fun `everything new comes in one notification, once, also after a restart`() {
        baseline()
        assertTrue("the first round is silent", notifications.isEmpty())
        release("UC1", "x")
        release("UC3", "y")
        val outcome = run()
        assertEquals(NewReleaseChecker.Outcome(NewReleaseChecker.End.ROUND_DONE, 3, 0, 2), outcome)
        assertEquals(listOf(listOf("x", "y")), notifications.map { it.sorted() })
        assertEquals("a pause between requests", 2, pauses)
        assertEquals("not again the same day", NewReleaseChecker.End.NOT_DUE, run().end)
        assertEquals(3, asked.size)
        now += day
        run()
        assertEquals(1, notifications.size)
    }

    @Test
    fun `no network stops the run, blames nobody and picks up later`() {
        baseline()
        release("UC1", "x")
        release("UC2", "y")
        errors["UC2"] = IOException("no network")
        val outcome = run()
        assertEquals(NewReleaseChecker.End.STOPPED, outcome.end)
        assertEquals(listOf("UC1", "UC2"), asked)
        assertEquals(0, state().artists["UC2"]!!.failures)
        assertTrue(state().nextRunIn(now) > NewReleaseState.BETWEEN_RUNS_MS)
        assertTrue("the round is not over", notifications.isEmpty())
        errors.clear()
        run()
        assertEquals("the first is not asked again", listOf("UC1", "UC2", "UC2", "UC3"), asked)
        assertEquals(listOf(listOf("x", "y")), notifications.map { it.sorted() })
    }

    @Test
    fun `a refusal by YouTube stops the run`() {
        errors["UC1"] = InnerTubeHttpException("browse", HttpStatusCode.TooManyRequests)
        assertEquals("HTTP 429", run().why)
        assertEquals(1, asked.size)
    }

    @Test
    fun `one artist who fails is skipped and tried again the next day`() {
        baseline()
        release("UC2", "x")
        errors["UC2"] = NullPointerException("a page without a header")
        val outcome = run()
        assertEquals(NewReleaseChecker.End.ROUND_DONE, outcome.end)
        assertEquals(1, outcome.failed)
        assertTrue(notifications.isEmpty())
        errors.clear()
        now += day
        run()
        assertEquals(listOf(listOf("x")), notifications)
    }

    @Test
    fun `a page that lost its releases is a failure`() {
        baseline()
        val old = albums["UC1"]!!
        albums["UC1"] = emptyList()
        assertEquals(1, run().failed)
        albums["UC1"] = old
        now += day
        run()
        assertTrue(notifications.isEmpty())
    }

    @Test
    fun `failures in a row stop the run`() {
        artists = (1..20).map { ArtistAlert(AlertArtistRow("UC$it", "Artist $it", null, true, false, false)) }
        artists.forEach { errors[it.id] = NullPointerException() }
        assertEquals(NewReleaseChecker.End.STOPPED, run().end)
        assertEquals(NewReleaseChecker.MAX_FAILED_IN_A_ROW, asked.size)
    }

    @Test
    fun `a long list is spread over runs`() {
        artists = (1..300).map { ArtistAlert(AlertArtistRow("UC$it", "Artist $it", null, true, false, false)) }
        var runs = 0
        do {
            val outcome = run()
            runs++
            now += state().nextRunIn(now)
        } while (outcome.end == NewReleaseChecker.End.TIME_UP && runs < 10)
        assertEquals(3, runs)
        assertEquals("one request each", 300, asked.size)
        assertEquals(300, asked.toSet().size)
    }

    @Test
    fun `a run Android stops half way keeps what it did and blames nobody`() {
        baseline()
        release("UC1", "x")
        val stopped =
            runCatching {
                run { id ->
                    if (id == "UC2") {
                        currentCoroutineContext()[Job]!!.cancel()
                        Result.failure(CancellationException("stopped"))
                    } else {
                        Result.success(page(id))
                    }
                }
            }
        assertTrue(stopped.exceptionOrNull() is CancellationException)
        assertEquals(0, state().artists["UC2"]!!.failures)
        assertEquals(listOf("x"), state().releases.map { it.id })
        run()
        assertEquals(listOf("UC1", "UC2", "UC2", "UC3"), asked)
        assertEquals(listOf(listOf("x")), notifications)
    }

    @Test
    fun `nothing is notified that could not be saved`() {
        baseline()
        release("UC1", "x")
        val store = NewReleaseStore(path)
        store.load()
        // A folder in the file's way: every write fails.
        path.delete()
        File(path, "blocked").mkdirs()
        File(path.path + ".new").mkdirs()
        run(store)
        assertTrue(notifications.isEmpty())
    }

    @Test
    fun `with notifications off a find waits for them`() {
        baseline()
        release("UC1", "x")
        canNotify = false
        run()
        assertTrue(notifications.isEmpty())
        canNotify = true
        run()
        assertEquals(listOf(listOf("x")), notifications)
    }

    @Test
    fun `the same single under two artists' ids is one release if the credits say so`() {
        baseline()
        release("UC1", "x", "Two Lanterns")
        release("UC2", "y", "Two Lanterns")
        release("UC3", "z", "Two Lanterns")
        credits["y"] = setOf("UC1", "UC2")
        credits["z"] = setOf("UC3")
        run()
        assertEquals("asked only for namesakes", listOf("y", "z"), creditsAsked)
        assertEquals(listOf(listOf("x", "z")), notifications.map { it.sorted() })
        assertEquals(listOf("UC1", "UC2"), state().releases.first { it.id == "x" }.artists.map { it.id })
    }

    @Test
    fun `in a shared round it neither starts one nor alerts`() {
        baseline()
        release("UC1", "x")
        assertEquals(NewReleaseChecker.End.NOT_DUE, run(shared = true).end)
        NewReleaseStore(path).update { it.inRound(now) }
        assertEquals(1, run(shared = true).found)
        assertTrue(notifications.isEmpty())
        assertTrue(state().releases.single().let { it.unsent && !it.notified })
        assertFalse(state().roundOpen)
    }

    @Test
    fun `a muted artist is not asked about`() {
        baseline()
        release("UC1", "x")
        artists = artists.map { if (it.id == "UC1") it.copy(choice = Choice.MUTED) else it }
        run()
        assertEquals(listOf("UC2", "UC3"), asked)
        assertTrue(notifications.isEmpty())
    }

    @Test
    fun `an unreadable file starts afresh, silently`() {
        baseline()
        release("UC1", "x")
        path.writeText("{ not json")
        run()
        assertTrue(notifications.isEmpty())
        assertEquals(3, state().artists.size)
    }
}
