/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import com.metrolist.music.newreleases.ReleaseListSync.Mode
import com.metrolist.music.playback.queue.sync.SyncJson
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/** Row 280: what goes to the server and what is made of its answers. Artists and devices are made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ReleaseListSyncTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val known by lazy { NewReleaseStore(File(folder.root, "known.json")) }
    private val list by lazy { ReleaseListStore(File(folder.root, "list.json")) }
    private var now = 1_000_000L
    private var hasToken = true
    private var canNotify = true
    private var library = LibraryReport("Songs I like", listOf(ReportedArtist("UCa", "Paper Harbour", null, false, true, 4)))
    private var ids = 0

    private val syncs = mutableListOf<SyncRequest>()
    private val claims = mutableListOf<String>()
    private var status = HttpStatusCode.OK
    private var offline = false
    private var dropReply = false
    private var answer: (SyncRequest) -> SyncReply = { SyncReply(serverTime = now + 500, cursor = 7, full = it.since == 0L, report = it.report?.let { "taken" }) }
    private var alerting = listOf<SharedFind>()

    private val client =
        HttpClient(
            MockEngine { request ->
                if (offline) throw IOException("offline")
                val body = (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
                assertEquals("Bearer secret", request.headers[HttpHeaders.Authorization])
                val text =
                    when (val path = request.url.encodedPath) {
                        "/v1/releases/sync" -> {
                            val asked = SyncJson.decodeFromString(SyncRequest.serializer(), body)
                            syncs += asked
                            SyncJson.encodeToString(SyncReply.serializer(), answer(asked))
                        }
                        "/v1/releases/alerts" -> {
                            claims += SyncJson.decodeFromString(AlertsRequest.serializer(), body).claim
                            SyncJson.encodeToString(AlertsReply.serializer(), AlertsReply(now, alerting))
                        }
                        else -> error(path)
                    }
                if (dropReply) throw IOException("lost")
                respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))
            },
        ) { expectSuccess = false }

    private val sync by lazy {
        ReleaseListSync(
            known, list,
            api = { if (hasToken) ReleaseListApi("https://sync.test/", "secret", client) else null },
            deviceName = { "Phone" },
            canNotify = { canNotify },
            library = { library },
            clock = { now },
            newId = { "id-${++ids}" },
        )
    }

    private fun mute(artistId: String) = list.update { it.changed(ListChange("mute-$artistId", ListChange.CHOICE, "muted", now, artistId, "Artist")) }

    private fun find(id: String) =
        FoundRelease(id, "Title $id", "Albums", 2026, null, listOf(ReleaseArtist("UCa", "Paper Harbour")), now, unsent = true)

    private fun run() = runBlocking { sync.sync() }

    @Test
    fun `without a token everything stays here, and goes up when there is one`() {
        hasToken = false
        mute("UCa")
        known.update { it.checked(ReleaseArtist("UCa", "Paper Harbour"), emptyList(), now) }
        assertEquals(Mode.LOCAL, run())
        assertTrue(syncs.isEmpty())
        assertEquals(Choice.MUTED, list.load().choices["UCa"])
        hasToken = true
        assertEquals(Mode.SHARED, run())
        assertEquals(listOf("mute-UCa"), syncs.single().changes.map { it.id })
        assertEquals(listOf("UCa"), syncs.single().checks.map { it.artistId })
        assertTrue(list.load().outbox.isEmpty())
        assertEquals(500, list.load().clockOffset)
    }

    @Test
    fun `a server without the list leaves this device on its own`() {
        status = HttpStatusCode.NotFound
        mute("UCa")
        assertEquals(Mode.LOCAL, run())
        assertTrue(list.load().alone)
        assertNull(list.load().problem)
        assertEquals(1, list.load().outbox.size)
    }

    @Test
    fun `offline or refused keeps the change and says why`() {
        mute("UCa")
        offline = true
        assertEquals(Mode.UNREACHABLE, run())
        offline = false
        status = HttpStatusCode.Unauthorized
        assertEquals(Mode.UNREACHABLE, run())
        assertEquals("Token refused", list.load().problem)
        status = HttpStatusCode.OK
        assertEquals(Mode.SHARED, run())
        assertEquals("sent again under the same id", listOf("mute-UCa"), syncs.last().changes.map { it.id })
        assertNull(list.load().problem)
    }

    @Test
    fun `an empty library is never reported, and an unchanged one once a day`() {
        val full = library
        library = LibraryReport(null, emptyList())
        run()
        assertNull(syncs.last().report)
        library = full
        run()
        assertEquals(full, syncs.last().report)
        run()
        assertNull(syncs.last().report)
        now += 21 * 3_600_000L
        run()
        assertEquals(full, syncs.last().report)
    }

    @Test
    fun `what an older version knew goes up in batches, with what he was told about`() {
        known.update { state ->
            state.copy(
                artists = (1..250).associate { "UC$it" to ArtistRecord(5, 5, 0, setOf("r$it")) },
                releases = listOf(find("x").copy(notified = true, unsent = false)),
            )
        }
        run()
        assertEquals(listOf(100, 100, 50), syncs.map { it.checks.size })
        assertEquals(now, syncs.first().finds.single().notifiedAt)
        assertTrue(known.load().artists.none { it.value.unsent })
        syncs.clear()
        run()
        assertTrue(syncs.single().checks.isEmpty() && syncs.single().finds.isEmpty())
    }

    @Test
    fun `finds and checks of other devices come in, and an alias goes`() {
        known.update { it.copy(releases = listOf(find("mine"))) }
        answer = {
            SyncReply(
                now, 8, full = false,
                check = ListCheck(round = 77, open = true),
                checks = listOf(SharedRecord("UCb", 9, 9, 0, listOf("r1"))),
                finds = listOf(SharedFind("theirs", "Title mine", "Albums", 2026, null, listOf(ReleaseArtist("UCa", "Paper Harbour")), 5, notifiedAt = 6, notifiedBy = "Tablet")),
                aliases = mapOf("mine" to "theirs"),
            )
        }
        run()
        val state = known.load()
        assertEquals(listOf("theirs"), state.releases.map { it.id })
        assertTrue(state.releases.single().notified)
        assertEquals(setOf("r1"), state.artists["UCb"]!!.known)
        assertEquals(77L, state.roundStartedAt)
        assertTrue(state.roundOpen)
    }

    @Test
    fun `only the device that alerts asks for alerts, and a lost answer is asked for again`() {
        run()
        alerting = listOf(find("x").shared().copy(notifiedAt = now, notifiedBy = "Phone"))
        assertTrue(runBlocking { sync.claimAlerts() }.isEmpty())
        assertTrue(claims.isEmpty())
        list.update { it.copy(settings = ListSettings(alertDevice = it.deviceId)) }
        dropReply = true
        assertTrue(runBlocking { sync.claimAlerts() }.isEmpty())
        dropReply = false
        assertEquals(listOf("x"), runBlocking { sync.claimAlerts() }.map { it.id })
        assertEquals("the same claim", claims[0], claims[1])
        assertTrue(known.load().releases.single().notified)
        alerting = emptyList()
        runBlocking { sync.claimAlerts() }
        assertNotEquals(claims[1], claims[2])
        canNotify = false
        runBlocking { sync.claimAlerts() }
        assertEquals(3, claims.size)
    }

    @Test
    fun `the singles setting waits for a server that takes it, and holds up nothing`() {
        fun change(kind: String, value: String) = list.update { it.changed(ListChange("$kind-$value", kind, value, now)) }
        run()
        assertTrue("on by default", list.load().singles)
        change(ListChange.SINGLES, ListChange.OFF)
        change(ListChange.MIN_SONGS, "2")
        assertFalse("here at once", list.load().singles)
        syncs.clear()
        assertEquals(Mode.SHARED, run())
        assertEquals(listOf("minSongs-2"), syncs.flatMap { it.changes }.map { it.id })
        // The server is brought up to date. It also gets what it could not keep before.
        known.update { it.copy(releases = listOf(find("x").copy(unsent = false, leftOut = LeftOut.LIVE, seenAt = 1), find("y").copy(unsent = false))) }
        answer = { asked ->
            SyncReply(now, 9, full = false, settings = ListSettings(singles = asked.changes.none { it.kind == ListChange.SINGLES }))
        }
        syncs.clear()
        run()
        assertEquals(listOf("singles-off"), syncs.flatMap { it.changes }.map { it.id })
        assertEquals(listOf("x" to "live"), syncs.flatMap { it.finds }.map { it.id to it.leftOut })
        // And if the earlier version is put back, the next change waits again.
        change(ListChange.SINGLES, ListChange.ON)
        status = HttpStatusCode.BadRequest
        assertEquals(Mode.UNREACHABLE, run())
        status = HttpStatusCode.OK
        answer = { SyncReply(now, 10, full = false) }
        syncs.clear()
        assertEquals(Mode.SHARED, run())
        assertTrue(syncs.flatMap { it.changes }.isEmpty())
        assertEquals(1, list.load().outbox.size)
    }

    @Test
    fun `a single is not alerted while he wants none, nor afterwards`() {
        run()
        list.update { it.copy(settings = ListSettings(alertDevice = it.deviceId, singles = false)) }
        known.update { it.copy(releases = listOf(find("s").copy(single = true), find("x").copy(single = false))) }
        // From a server that does not say which is which.
        alerting = listOf(find("s"), find("x")).map { it.shared().copy(notifiedAt = now, notifiedBy = "Phone", single = null) }
        assertEquals(listOf("x"), runBlocking { sync.claimAlerts() }.map { it.id })
        assertTrue(known.load().releases.all { it.notified })
    }

    @Test
    fun `nothing is alerted that could not be saved`() {
        run()
        list.update { it.copy(settings = ListSettings(alertDevice = it.deviceId)) }
        alerting = listOf(find("x").shared().copy(notifiedAt = now))
        known.load()
        File(folder.root, "known.json").delete()
        File(folder.root, "known.json/blocked").mkdirs()
        File(folder.root, "known.json.new").mkdirs()
        assertTrue(runBlocking { sync.claimAlerts() }.isEmpty())
        assertTrue("and is asked for again", list.load().alertClaim != null)
    }
}
