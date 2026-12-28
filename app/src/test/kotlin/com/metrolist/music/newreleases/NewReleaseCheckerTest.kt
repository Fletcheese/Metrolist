/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import com.metrolist.innertube.models.AlbumItem
import com.metrolist.innertube.models.ArtistItem
import com.metrolist.innertube.models.BrowseEndpoint
import com.metrolist.innertube.pages.ArtistItemsContinuationPage
import com.metrolist.innertube.pages.ArtistItemsPage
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
    private val fullLists = mutableMapOf<String, List<AlbumItem>>()
    private val listErrors = mutableMapOf<String, Throwable>()
    private val listsAsked = mutableListOf<String>()
    private val tracks = mutableMapOf<String, List<String>>()
    private val tracksAsked = mutableListOf<String>()
    private val library = mutableMapOf<String, List<LibrarySong>>()
    private var singles = true
    private var pauses = 0
    private var canNotify = true

    private fun item(id: String, title: String = "Title $id", year: Int? = 2026, type: String? = null) =
        AlbumItem(id, "PL$id", title = title, artists = null, year = year, thumbnail = "", releaseType = type)

    private fun page(id: String) =
        ArtistPage(
            ArtistItem(id, id, null, shuffleEndpoint = null, radioEndpoint = null),
            listOf(
                ArtistSection("Albums", albums[id].orEmpty().map { (album, title) -> item(album, title) }, BrowseEndpoint("list-$id").takeIf { id in fullLists }),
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
            fetchList = { endpoint ->
                listsAsked += endpoint.browseId
                val id = endpoint.browseId.removePrefix("list-")
                listErrors[id]?.let { Result.failure(it) }
                    ?: Result.success(ArtistItemsPage("Albums", fullLists.getValue(id).take(100), "$id/100".takeIf { fullLists.getValue(id).size > 100 }))
            },
            fetchNext = { continuation ->
                listsAsked += continuation
                val (id, from) = continuation.split("/")
                val rest = fullLists.getValue(id).drop(from.toInt())
                Result.success(ArtistItemsContinuationPage(rest.take(100), "$id/${from.toInt() + 100}".takeIf { rest.size > 100 }))
            },
            tracksOf = {
                tracksAsked += it
                tracks[it]
            },
            librarySongs = { library[it].orEmpty() },
            singles = { singles },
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
    fun `the photo on the page is kept, without a request of its own, and outlasts a page without one`() {
        var photo: String? = "https://example.com/1"
        val fetch: suspend (String) -> Result<ArtistPage> = { id ->
            val page = page(id)
            Result.success(if (id == "UC1") page.copy(artist = page.artist.copy(thumbnail = photo)) else page)
        }
        artists.forEach { albums[it.id] = listOf("${it.id}-old" to "Old ${it.id}") }
        run(fetch = fetch)
        assertEquals(mapOf("UC1" to "https://example.com/1"), state().photos)
        assertEquals(listOf("UC1", "UC2", "UC3"), asked.sorted())
        assertEquals("only the pauses between the three pages", 2, pauses)
        now += day
        photo = null
        run(fetch = fetch)
        assertEquals(mapOf("UC1" to "https://example.com/1"), state().photos)
    }

    @Test
    fun `a page that came without its albums the first time raises no alert an hour later`() {
        artists.forEach { albums[it.id] = listOf("${it.id}-old" to "Old ${it.id}") }
        albums["UC2"] = listOf("x" to "Night Bus") + (1..9).map { "a$it" to "Title a$it" }
        val singlesOnly: suspend (String) -> Result<ArtistPage> = { id ->
            val single = ArtistSection("Singles & EPs", listOf(item("s-$id")), null)
            val page = page(id)
            Result.success(page.copy(sections = if (id == "UC2" && asked.size <= 3) listOf(single) else page.sections + single))
        }
        run(fetch = singlesOnly)
        now += day
        run(fetch = singlesOnly)
        assertTrue(notifications.isEmpty())
        assertEquals(10, state().releases.count { it.quiet })
        // An artist added later, by hand or because fewer songs are needed, starts the same way.
        artists = artists + ArtistAlert(AlertArtistRow("UC4", "Artist 4", null, true, false, false))
        albums["UC4"] = listOf("z" to "Copper Sky")
        release("UC2", "y")
        now += day
        run(fetch = singlesOnly)
        assertEquals(listOf(listOf("y")), notifications)
        assertEquals(setOf("UC2"), state().releases.flatMap { release -> release.artists.map { it.id } }.toSet())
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
        assertEquals("a pause between requests: three artists, the tracks of two albums", 4, pauses)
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

    /** Ten on the page of UC1, and [count] in the full list behind it. */
    private fun withFullList(count: Int) {
        albums["UC1"] = (1..10).map { "a$it" to "Title a$it" }
        fullLists["UC1"] = (1..count).map { item("a$it") }
        run()
        assertTrue("old ones do not alert", notifications.isEmpty() && state().releases.isEmpty())
        listsAsked.clear()
        now += day
    }

    @Test
    fun `a release the page does not show is found in the full list, read every third day`() {
        withFullList(150)
        fullLists["UC1"] = listOf(item("x")) + fullLists["UC1"]!!
        run()
        assertTrue("not today", listsAsked.isEmpty() && notifications.isEmpty())
        now += 2 * day
        run()
        assertEquals("both parts, as the first is all of this year", listOf("list-UC1", "UC1/100"), listsAsked)
        assertEquals(listOf(listOf("x")), notifications)
    }

    @Test
    fun `a full list is read no further than last year`() {
        withFullList(10)
        fullLists["UC1"] = List(100) { item("b$it", year = 2026 - it / 10) } + List(100) { item("c$it", year = 2010) }
        now += 2 * day
        run()
        assertEquals(listOf("list-UC1"), listsAsked)
    }

    @Test
    fun `something at the end of the page is looked up at once`() {
        withFullList(30)
        albums["UC1"] = albums["UC1"]!!.drop(1) + ("x" to "Remix")
        fullLists["UC1"] = listOf(item("x", "Remix")) + fullLists["UC1"]!!
        run()
        assertEquals(listOf("list-UC1"), listsAsked)
        assertEquals(listOf(listOf("x")), notifications)
    }

    @Test
    fun `a full list that is gone costs nothing but itself, and a refusal stops the run`() {
        withFullList(30)
        now += 2 * day
        release("UC1", "x")
        listErrors["UC1"] = InnerTubeHttpException("browse", HttpStatusCode.NotFound)
        assertEquals(NewReleaseChecker.End.ROUND_DONE, run().end)
        assertEquals(listOf(listOf("x")), notifications)
        now += day
        release("UC1", "y")
        listErrors["UC1"] = InnerTubeHttpException("browse", HttpStatusCode.TooManyRequests)
        val outcome = run()
        assertEquals(NewReleaseChecker.End.STOPPED to "HTTP 429", outcome.end to outcome.why)
        assertEquals("nothing of this artist is recorded, so it is found next time", 1, state().releases.size)
        listErrors.clear()
        run()
        assertEquals(listOf(listOf("x"), listOf("y")), notifications)
    }

    @Test
    fun `old music is recorded with the reason and not alerted, by title, by an old album or by its tracks`() {
        albums["UC1"] = listOf("a" to "Glass Rivers")
        fullLists["UC1"] = listOf(item("a", "Glass Rivers"), item("old", "Slow Tram", year = 1998))
        library["UC1"] = listOf(LibrarySong("Paper Kites", "old", null), LibrarySong("Low Tide", "old", null))
        run()
        now += day
        release("UC1", "live", "Night Bus (Live in Oslo)")
        release("UC1", "deluxe", "Slow Tram (Deluxe)")
        release("UC1", "hits", "Collected")
        release("UC1", "new", "Copper Sky")
        tracks["hits"] = listOf("Paper Kites", "Low Tide")
        tracks["new"] = listOf("Paper Kites", "Copper Sky")
        run()
        assertEquals(listOf(listOf("new")), notifications)
        assertEquals("only those the title does not settle", setOf("hits", "new"), tracksAsked.toSet())
        assertEquals(
            mapOf("live" to LeftOut.LIVE, "deluxe" to LeftOut.REISSUE, "hits" to LeftOut.REUPLOAD, "new" to null),
            state().releases.associate { it.id to it.leftOut },
        )
        now += day
        run()
        assertEquals(1, notifications.size)
    }

    @Test
    fun `turned off, a single found before does not alert, nor when turned on again`() {
        baseline()
        fun single(artist: String, id: String) {
            fullLists[artist] = listOf(item(id, type = "Single"))
        }
        single("UC1", "s0")
        run()
        now += 3 * day
        singles = false
        single("UC1", "s1")
        release("UC2", "x")
        run()
        assertEquals(listOf(listOf("x")), notifications)
        assertTrue("s1" in state().releases.map { it.id })
        singles = true
        now += day
        run()
        assertEquals(1, notifications.size)
    }

    @Test
    fun `track lists are read ten a round, each once, and not when refused`() = runBlocking {
        val file = File(folder.root, "album_tracks.json")
        val read = mutableListOf<String>()
        var refuse = false
        val reader =
            AlbumListReader(AlbumListStore(file), { id ->
                read += id
                when {
                    refuse -> Result.failure(IOException())
                    id == "a3" -> Result.failure(InnerTubeHttpException("browse", HttpStatusCode.NotFound))
                    else -> Result.success(AlbumList(id, emptyList(), listOf(ListedTrack("t", "T")), 0))
                }
            }, { pauses++ }, { now })
        val wanted = (1..13).map { "a$it" }
        assertEquals(10, reader.run(wanted, now))
        assertEquals("the round's ten are done", 0, reader.run(wanted, now))
        now += day
        refuse = true
        assertEquals(0, reader.run(wanted, now))
        assertEquals("one try", 11, read.size)
        refuse = false
        assertEquals(3, reader.run(wanted, now))
        now += day
        assertEquals("the one that is gone is not asked for again", 0, reader.run(wanted, now))
        assertEquals(14, pauses)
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
