package com.metrolist.music.logging

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import android.media.AudioManager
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
        clock += StartTracker.CUT_WITHIN_MS + 1
        starts.paused("asked")
        timers.single().second()
        assertEquals(4, events.size)
    }

    private fun playSong(song: String): Int? =
        starts.request("car", "resume").also {
            starts.ready(it, song)
            clock += 2_000
            starts.playing(song)
        }

    @Test
    fun `a start that stops soon after it began is logged as cut, once`() {
        playSong("song1")
        clock += 2_000
        starts.paused("interrupted")
        assertEquals("start.cut" to mapOf("sid" to 1, "song" to "song1", "after_ms" to 2_000L, "why" to "interrupted"), events.last())
        val before = events.size
        starts.paused("asked")
        starts.request("car", "resume")
        assertEquals(before + 1, events.size)
    }

    @Test
    fun `a start replaced soon after it began is cut, one that lasted is not`() {
        playSong("song1")
        clock += StartTracker.CUT_WITHIN_MS
        playSong("song2")
        val cut = events.single { it.first == "start.cut" }.second
        assertEquals(mapOf("sid" to 1, "song" to "song1", "after_ms" to 10_000L, "why" to "replaced", "by" to 2), cut)
        clock += StartTracker.CUT_WITHIN_MS + 1
        starts.paused("asked")
        starts.request("app", "song")
        assertEquals(1, names().count { it == "start.cut" })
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
    fun `which file it is goes with the answer`() {
        starts.stream("song1", "lookup", 900, lookup = true, file = streamFile(1, "audio/mp4", 5_000, hadLength = 7_000))
        assertEquals(listOf(1, "audio/mp4", 5_000L, 7_000L), listOf("itag", "type", "len", "had_len").map { last()[it] })
        assertFalse("had_itag" in last())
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

    private val beats = ArrayDeque<Pair<Long, () -> Unit>>()
    private val beating =
        StartTracker(
            log = { name, fields -> events += name to fields.toMap().filterValues { it != null } },
            enabled = { on },
            clock = { clock },
            later = { _, _ -> },
            surroundings = { emptyList() },
            beat = { delay, action -> beats += clock + delay to action },
        )

    /** The main thread is free until [until]: what is due by then runs on time. */
    private fun freeUntil(until: Long) {
        while (beats.isNotEmpty() && beats.first().first <= until) {
            val (at, action) = beats.removeFirst()
            clock = maxOf(clock, at)
            action()
        }
        clock = maxOf(clock, until)
    }

    @Test
    fun `what happened on the way to sound is one line, counted from the request`() {
        val sid = starts.request("app", "queue", list = "q1")
        starts.step("decoder")
        clock += 100
        starts.ready(sid, "song1")
        starts.timed(sid, "set_items", "songs" to 724, "from_ms" to 80_000L) { clock += 40 }
        starts.step("load", song = "song1", at = clock + 10, more = listOf("byte" to 0L))
        starts.step("load", song = "another", at = clock + 11)
        starts.step("load_end", song = "song1", at = 900, took = 50)
        clock += 300
        starts.step("load", song = "song1", more = listOf("byte" to 5_000L))
        starts.step("load", song = "song1", more = listOf("byte" to 6_000L))
        assertEquals(1, events.size)
        clock += 60
        starts.playing("song1")
        assertEquals(listOf("start.request", "start.playing", "start.steps"), names())
        assertEquals(
            mapOf<String, Any?>(
                "sid" to 1,
                "set_items_ms" to 100L, "set_items_took" to 40L, "set_items_songs" to 724, "set_items_from_ms" to 80_000L,
                "load_ms" to 150L, "load_byte" to 0L,
                "load_2_ms" to 440L, "load_2_byte" to 5_000L,
            ),
            last(),
        )
        starts.step("output")
        assertEquals(3, events.size)
    }

    @Test
    fun `the longest time the main thread was busy is noted, also when it lasts until the sound`() {
        val sid = beating.request("app", "queue")
        beating.ready(sid, "song1")
        freeUntil(1_100)
        clock = 1_500 // busy
        freeUntil(1_700)
        clock = 1_800 // busy, but shorter
        freeUntil(1_900)
        beating.playing("song1")
        val steps = last()
        assertEquals(500L, steps["stall_end_ms"])
        assertEquals(400.0, (steps["stall_took"] as Long).toDouble(), StartTracker.BEAT_MS.toDouble())
        // Over: no more signs of life are asked for.
        freeUntil(3_000)
        assertEquals(0, beats.size)

        val second = beating.request("app", "queue")
        beating.ready(second, "song2")
        clock += 800
        beating.playing("song2")
        assertEquals(800L, last()["stall_end_ms"])
    }

    @Test
    fun `where in the song the sound started is logged`() {
        val sid = starts.request("app", "song")
        starts.ready(sid, "song1")
        starts.playing("song1", 600_000)
        assertEquals(600_000L, events.first { it.first == "start.playing" }.second["from_ms"])
    }

    @Test
    fun `what another app does to the sound has its own words`() {
        assertEquals("lost", audioFocusName(AudioManager.AUDIOFOCUS_LOSS))
        assertEquals("lost_for_a_moment", audioFocusName(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT))
        assertEquals("quieter_for_a_moment", audioFocusName(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK))
        assertEquals("back", audioFocusName(AudioManager.AUDIOFOCUS_GAIN))
    }

    @Test
    fun `the main thread is not asked for longer than ten seconds`() {
        beating.request("app", "queue")
        freeUntil(clock + 60_000)
        assertEquals(0, beats.size)
        assertEquals(1, events.size)
    }

    @Test
    fun `a saved queue's request is logged before its songs are read, and the read counts`() =
        runBlocking {
            starts
                .launchQueue(this, "q1", {
                    assertEquals(listOf("start.request"), names())
                    clock += 200
                    listOf("a", "b")
                }) { songs ->
                    // What playQueue() does.
                    val sid = starts.begin("app", "queue", list = "q1")
                    clock += 15
                    starts.queueLoaded(sid, songs.size)
                }.join()
            assertEquals(listOf("start.request", "start.queue_loaded"), names())
            assertEquals(215L, last()["ms"])
            starts.launchQueue(this, "q2", { emptyList<String>() }) { error("nothing to play") }.join()
            assertEquals("nothing_found", last()["result"])
        }
}
