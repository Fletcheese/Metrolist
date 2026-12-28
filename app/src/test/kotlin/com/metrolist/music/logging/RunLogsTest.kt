/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.logging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class RunLogsTest {
    private val events = mutableListOf<Pair<String, Map<String, Any?>>>()
    private var clock = 1_000L
    private val starts =
        StartTracker({ name, fields -> events += name to fields.toMap().filterValues { it != null } }, { true }, { clock }, { _, _ -> }, { emptyList() })

    private fun opening(byte: Long) = Opening("song1", byte, starts) { clock }

    @Test
    fun `both openings of a file tell their byte and which part took long`() {
        val sid = starts.request("app", "song")
        starts.ready(sid, "song1")
        clock += 100
        opening(0).run {
            part("format") { clock += 20 }
            part("cache") { clock += 1 }
            clock += 400
            answered("lookup", lookup = true, client = "WEB")
        }
        opening(5_000).run {
            part("downloads") { clock += 30 }
            part("downloads") { clock += 40 }
            answered("saved_address")
        }
        starts.playing("song1")
        val steps = events.last()
        assertEquals("start.steps", steps.first)
        assertEquals(
            mapOf(
                "sid" to 1,
                "open_ms" to 100L, "open_took" to 421L, "open_byte" to 0L, "open_from" to "lookup", "open_format" to 20L,
                "open_2_ms" to 521L, "open_2_took" to 70L, "open_2_byte" to 5_000L, "open_2_from" to "saved_address", "open_2_downloads" to 70L,
            ),
            steps.second,
        )
        assertEquals(listOf("lookup", "saved_address"), events.filter { it.first == "start.stream" }.map { it.second["source"] })
    }

    @Test
    fun `a part that fails is timed and still fails`() {
        val opening = opening(0)
        val error = runCatching { opening.part("format") { throw IOException("made up") } }.exceptionOrNull()
        assertTrue(error is IOException)
    }

    @Test
    fun `an error is told by its types and never by its messages`() {
        assertEquals(
            "IllegalStateException < IOException",
            errorKinds(IllegalStateException("https://example.com/a?token=x", IOException("example.com"))),
        )
        assertNull(errorKinds(null))
    }

    @Test
    fun `a sync that changed nothing is not logged`() {
        val run = SyncRun("period", 0) { clock }
        run.pulled = 1
        clock += 300
        assertNull(run.fields(ok = true))
    }

    @Test
    fun `a sync that did something, failed or came late is`() {
        val sent = SyncRun("place", 0) { clock }
        sent.sent = 1
        clock += 300
        val fields = sent.fields(ok = true)!!.toMap().filterValues { it != null }
        assertEquals(mapOf("why" to "place", "ok" to true, "ms" to 300L, "pulled" to 0, "applied" to 0, "sent" to 1), fields)

        val failed = SyncRun("retry", 0) { clock }.fields(ok = false, error = IOException("example.com"))!!.toMap()
        assertEquals("IOException", failed["error"])
        assertEquals(45_000L, SyncRun("period", 45_000) { clock }.fields(ok = true)!!.toMap()["late_ms"])
    }

    @Test
    fun `only the app's own processes count as its ends`() {
        assertTrue(AppLog.isOwnProcess(null))
        assertTrue(AppLog.isOwnProcess("com.example.app"))
        assertTrue(AppLog.isOwnProcess("com.example.app:crash"))
        assertFalse(AppLog.isOwnProcess("com.example.app:sandboxed_process0:org.chromium.content.app.SandboxedProcessService0:0"))
    }
}
