/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import com.metrolist.music.newreleases.ReleaseListSync.Mode
import com.metrolist.music.playback.queue.sync.QueueSyncApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Row 280: two devices against a real sync Worker on this computer (`wrangler dev`, with empty
 * storage). Runs only if RELEASE_LIST_TEST_URL and RELEASE_LIST_TEST_TOKEN are set, and only
 * against localhost.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ReleaseListServerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val url = System.getenv("RELEASE_LIST_TEST_URL").orEmpty()
    private val client by lazy { QueueSyncApi.defaultClient() }

    private inner class Device(val name: String, var library: LibraryReport) {
        val known = NewReleaseStore(File(folder.root, "$name-known.json"))
        val list = ReleaseListStore(File(folder.root, "$name-list.json"))
        val sync =
            ReleaseListSync(
                known, list,
                api = { ReleaseListApi(url, System.getenv("RELEASE_LIST_TEST_TOKEN").orEmpty(), client) },
                deviceName = { name },
                canNotify = { true },
                library = { library },
            )

        fun change(kind: String, value: String, artistId: String? = null) {
            list.update { it.changed(ListChange("$name-$kind-$value-$artistId", kind, value, System.currentTimeMillis(), artistId, artistId)) }
        }

        suspend fun synced() = assertEquals(Mode.SHARED, sync.sync())
    }

    @Test
    fun `two devices share one list, one check and one alert`() = runBlocking {
        assumeTrue(url.startsWith("http://localhost:") || url.startsWith("http://127.0.0.1:"))
        val artist = ReleaseArtist("UCa", "Paper Harbour")
        val phone = Device("Phone", LibraryReport("Songs I like", listOf(ReportedArtist("UCa", "Paper Harbour", "https://img.test/a", false, true, 4, ArtistAlbums(1, 0, listOf("Night Bus"))))))
        val tablet = Device("Tablet", LibraryReport(null, emptyList()))
        phone.synced()
        tablet.list.update { it.withImported(mapOf("UCm" to "Tin Comet"), emptyMap(), 1) { "import-1" } }
        tablet.synced()
        phone.synced()
        assertEquals(Choice.MUTED, phone.list.load().choices["UCm"])
        assertEquals(4, tablet.list.load().artists["UCa"]!!.songs)
        assertEquals(ArtistAlbums(1, 0, listOf("Night Bus")), tablet.list.load().artists["UCa"]!!.albums)
        assertEquals(phone.list.load().deviceId, tablet.list.load().alertDevice)

        phone.change(ListChange.CHOICE, "always", "UCm")
        tablet.change(ListChange.MIN_SONGS, "2")
        phone.synced()
        tablet.synced()
        phone.synced()
        assertEquals(Choice.ALWAYS, tablet.list.load().choices["UCm"])
        assertEquals(2, phone.list.load().minSongs)
        assertEquals(phone.list.load().history, tablet.list.load().history)

        val claim = tablet.sync.claimCheck(force = false)!!
        assertTrue(claim.granted)
        assertEquals("busy", phone.sync.claimCheck(force = false)!!.reason)
        tablet.known.update { state ->
            val old = listOf(listOf(ListedRelease("r1", "Night Bus", "Albums", 2026, null)))
            val new = listOf(listOf(ListedRelease("r2", "Slow Tram", "Albums", null, null)) + old.single())
            state.inRound(claim.round).checked(artist, old, claim.serverTime - 1).checked(artist, new, claim.serverTime)
        }
        tablet.synced()
        assertTrue(tablet.sync.finishCheck(claim.round))
        assertEquals("not_due", phone.sync.claimCheck(force = false)!!.reason)

        phone.synced()
        assertEquals(tablet.known.load().artists, phone.known.load().artists)
        assertTrue(tablet.sync.claimAlerts().isEmpty())
        val alerts = List(3) { async { phone.sync.claimAlerts() } }.awaitAll().flatten()
        assertEquals(listOf("r2"), alerts.map { it.id })
        assertTrue(phone.sync.claimAlerts().isEmpty())

        phone.known.update { it.opened(setOf("r2"), phone.sync.now()) }
        phone.synced()
        tablet.synced()
        assertEquals(phone.known.load().releases, tablet.known.load().releases)
        assertTrue(tablet.known.load().releases.single().openedAt > 0)
        assertFalse(tablet.known.load().roundOpen)
    }
}
