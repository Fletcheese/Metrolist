package com.metrolist.music.logging

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class StartTrackerTest {
    private val events = mutableListOf<Pair<String, Map<String, Any?>>>()
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private var clock = 1_000L
    private var on = true
    private val starts =
        StartTracker(
            log = { name, fields -> events += name to fields.toMap().filterValues { it != null } },
            enabled = { on },
            clock = { clock },
            later = { delay, action -> timers += delay to action },
            surroundings = { listOf("net" to "cell") },
        )

    private fun names() = events.map { it.first }

    private fun last() = events.last().second

    @Test
    fun `a start from the car is timed step by step`() {
        val sid = starts.request("car", "playlist", list = "PLx1", caller = "some.car.app")
        assertEquals(mapOf("sid" to 1, "from" to "car", "caller" to "some.car.app", "kind" to "playlist", "list" to "PLx1", "net" to "cell"), last())
        clock += 2_000
        starts.queueLoaded(sid, 724, "Example list")
        assertEquals(mapOf("sid" to 1, "songs" to 724, "name" to "Example list", "ms" to 2_000L), last())
        starts.ready(sid, "song1")
        clock += 3_000
        starts.stream("song1", "lookup", 2_900, lookup = true, client = "WEB")
        assertEquals(5_000L, last()["ms"])
        assertEquals(true, last()["ok"])
        clock += 500
        starts.playing("song1")
        assertEquals(mapOf("sid" to 1, "song" to "song1", "total_ms" to 5_500L), last())
        assertEquals(listOf("start.request", "start.queue_loaded", "start.stream", "start.playing"), names())
        // Over: a later pause and the give-up timer say nothing more.
        starts.paused("asked")
        timers.single().second()
        assertEquals(4, events.size)
    }

    @Test
    fun `asking again before it plays shows as replaced and again`() {
        val first = starts.request("car", "playlist", list = "PLx1")
        clock += 4_000
        starts.request("car", "playlist", list = "PLx1")
        assertEquals("start.end" to mapOf("sid" to 1, "result" to "replaced", "ms" to 4_000L, "by" to 2), events[1])
        assertEquals(true, last()["again"])
        starts.request("app", "song", song = "song9")
        assertFalse("again" in last())
        // What the first one still does is not the new one's.
        val before = events.size
        starts.ready(first, "old")
        starts.queueLoaded(first, 3)
        starts.end(first, "nothing_found")
        assertEquals(before, events.size)
    }

    @Test
    fun `the song that was playing before does not end a start`() {
        val sid = starts.request("app", "list")
        starts.playing("old song")
        starts.paused("asked")
        assertEquals(1, events.size)
        starts.ready(sid, "new song")
        starts.playing("new song")
        assertEquals("start.playing", names().last())
    }

    @Test
    fun `an error then a stop is a failed start, an error then sound is not`() {
        val failed = starts.request("car", "song")
        starts.ready(failed, "song1")
        starts.error("song1", "ERROR_CODE_IO_BAD_HTTP_STATUS")
        starts.paused("asked")
        assertEquals("failed", last()["result"])
        assertEquals("ERROR_CODE_IO_BAD_HTTP_STATUS", last()["error"])

        val recovered = starts.request("car", "song")
        starts.ready(recovered, "song1")
        starts.error("song1", "ERROR_CODE_IO_BAD_HTTP_STATUS")
        starts.playing("song1")
        assertEquals("start.playing", names().last())
        assertEquals("ERROR_CODE_IO_BAD_HTTP_STATUS", last()["after_error"])
    }

    @Test
    fun `a start that never plays is given up on after a minute`() {
        starts.request("car", "playlist")
        clock += StartTracker.GIVE_UP_MS
        assertEquals(StartTracker.GIVE_UP_MS, timers.single().first)
        timers.single().second()
        assertEquals(mapOf("sid" to 1, "result" to "never_played", "ms" to 60_000L), last())
    }

    @Test
    fun `only the first answer about a song's audio is logged, and every lookup`() {
        starts.stream("song0", "cache", 1)
        assertEquals("nothing is starting", 0, events.size)
        val sid = starts.request("app", "list")
        starts.ready(sid, "song1")
        repeat(3) { starts.stream("song1", "cache", 1) }
        assertEquals(1, names().count { it == "start.stream" })
        starts.stream("song2", "lookup", 900, lookup = true, error = "UnknownHostException")
        assertEquals("stream.lookup", names().last())
        assertEquals(false, last()["ok"])
    }

    @Test
    fun `an error that nothing else shows still ends the start`() {
        val sid = starts.request("app", "list")
        starts.threw(sid, null)
        starts.threw(sid, kotlinx.coroutines.CancellationException("stopped"))
        assertEquals(1, events.size)
        starts.threw(sid, IllegalStateException("broken"))
        assertEquals("failed", last()["result"])
        assertEquals("IllegalStateException", last()["error"])
    }

    @Test
    fun `the code a start runs through joins it, other code does not`() =
        runBlocking {
            val sid = starts.request("car", "playlist")
            launch(Dispatchers.IO + starts.carry(sid)) {
                withContext(Dispatchers.Default) { assertEquals(sid, starts.begin("app", "list")) }
            }.join()
            assertEquals(1, events.size)
            assertNull(starts.currentId())
            assertEquals(2, starts.begin("app", "list"))
            starts.within(sid) { assertEquals(sid, starts.currentId()) }
            assertNull(starts.currentId())
        }

    @Test
    fun `nothing is followed when the log is off`() {
        on = false
        assertNull(starts.request("car", "playlist"))
        assertNull(starts.begin("app", "list"))
        assertEquals(0, events.size + timers.size)
    }
}
