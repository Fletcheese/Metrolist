package com.metrolist.music.playback

import com.metrolist.music.playback.WatchedReports.Report
import com.metrolist.music.playback.WatchedReports.Sent
import com.metrolist.music.utils.JsonFile
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Row 252: telling YouTube an episode was watched, at once or when it becomes possible. */
class WatchedReportsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private var now = 1_000_000L
    private var account: String? = "me"
    private var answer = Sent.DONE
    private val sent = mutableListOf<String>()

    /** The same file each time, as after a restart. */
    private fun reports() =
        WatchedReports(
            store = JsonFile(folder.root.resolve("reports.json"), ListSerializer(Report.serializer())),
            account = { account },
            now = { now },
            send = {
                if (answer != Sent.LATER) sent += it.videoId
                answer
            },
        )

    @Test
    fun `a finished episode is reported once, under each of its ids`() = runBlocking {
        val reports = reports()
        assertTrue(reports.add("feed", listOf("feed", "upload"), 0))
        assertTrue(reports.sendDue())
        reports.sendDue()
        assertEquals(listOf("feed", "upload"), sent)
        assertNull(reports.nextDueInMs())
    }

    @Test
    fun `the length goes with the report, after a restart too`() = runBlocking {
        reports().add("a", listOf("a"), 0, lengthSeconds = 9626)
        assertEquals(9626L, reports().pending().single().lengthSeconds)
    }

    @Test
    fun `one finished offline is reported after a restart`() = runBlocking {
        answer = Sent.LATER
        val offline = reports()
        offline.add("a", listOf("a"), 0)
        repeat(WatchedReports.MAX_FAILURES * 2) { assertFalse(offline.sendDue()) }
        answer = Sent.DONE
        assertTrue(reports().sendDue())
        assertEquals(listOf("a"), sent)
        assertTrue(reports().pending().isEmpty())
    }

    @Test
    fun `undo in time means YouTube is never told`() = runBlocking {
        val reports = reports()
        reports.add("a", listOf("a", "upload"), 15_000)
        reports.sendDue()
        assertTrue(sent.isEmpty())
        assertEquals(15_000L, reports.nextDueInMs())
        assertTrue(reports.cancel("a"))
        now += 60_000
        reports.sendDue()
        assertTrue(sent.isEmpty())
        assertFalse(reports.cancel("a"))
    }

    @Test
    fun `signed out or with history paused nothing is queued or sent`() = runBlocking {
        val reports = reports()
        account = null
        assertFalse(reports.add("a", listOf("a"), 0))
        account = "me"
        reports.add("b", listOf("b"), 0)
        account = null
        assertFalse(reports.sendDue())
        account = "someone else"
        reports.sendDue()
        assertTrue(sent.isEmpty())
        account = "me"
        reports.sendDue()
        assertEquals(listOf("b"), sent)
    }

    @Test
    fun `a refused report is tried again a few times, further apart`() = runBlocking {
        answer = Sent.FAILED
        val reports = reports()
        reports.add("a", listOf("a"), 0)
        reports.sendDue()
        assertEquals(WatchedReports.RETRY_MS, reports.nextDueInMs())
        repeat(20) {
            now += 60 * 60_000L
            reports.sendDue()
        }
        assertEquals(WatchedReports.MAX_FAILURES, sent.size)
        assertTrue(reports.pending().isEmpty())
    }

    @Test
    fun `one failing does not hold up the next`() = runBlocking {
        val order = mutableListOf<String>()
        val reports =
            WatchedReports(
                store = JsonFile(folder.root.resolve("two.json"), ListSerializer(Report.serializer())),
                account = { account },
                now = { now },
                send = {
                    order += it.videoId
                    if (it.videoId == "bad") Sent.FAILED else Sent.DONE
                },
            )
        reports.add("bad", listOf("bad"), 0)
        reports.add("good", listOf("good"), 0)
        reports.sendDue()
        assertEquals(listOf("bad", "good"), order)
        assertEquals(listOf("bad"), reports.pending().map { it.videoId })
    }

    @Test
    fun `a report is dropped after a month`() = runBlocking {
        val reports = reports()
        reports.add("a", listOf("a"), 0)
        now += WatchedReports.MAX_AGE_MS + 1
        reports.sendDue()
        assertTrue(sent.isEmpty())
        assertTrue(reports.pending().isEmpty())
    }
}
