package com.metrolist.music.playback

import com.metrolist.music.playback.FocusRetry.Answer
import com.metrolist.music.playback.FocusRetry.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusRetryTest {
    private var clock = 50_000L
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private val done = mutableListOf<String>()
    private val events = mutableListOf<Map<String, Any?>>()
    private var answer = Answer.GRANTED
    private var obstacle: String? = null

    /** Set to hold the answer about the car back. */
    private var held: MutableList<(String?) -> Unit>? = null
    private val begun = clock

    private val retry: FocusRetry =
        FocusRetry(
            clock = { clock },
            later = { delay, action -> timers += (clock + delay) to action },
            obstacle = { reply -> held?.add(reply) ?: reply(obstacle) },
            ask = { answer.also { done += "ask ${clock - begun}" } },
            play = { play() },
            putBack = { place ->
                done += "back ${place.positionMs}"
                // The player reports the jump, as it does one of his.
                moved()
            },
            log = { events += it.toMap() },
        )

    private fun play() {
        done += "play"
        retry.played()
    }

    private fun moved() = retry.controlled("moved")

    private fun runUntil(at: Long) {
        while (true) {
            val next = timers.filter { it.first <= begun + at }.minByOrNull { it.first } ?: break
            timers.remove(next)
            clock = maxOf(clock, next.first)
            next.second()
        }
        clock = begun + at
    }

    private fun lostAt(at: Long, positionMs: Long = 90_000L) {
        runUntil(at)
        retry.lost(Place("song", 3, positionMs))
    }

    private fun result() = events.last()["result"] to events.last()["why"]

    @Test
    fun `the sound given and taken away again is asked for twice, and the place stays`() {
        retry.started(7)
        // Loading: the car's own Play.
        retry.played()
        lostAt(4_000, positionMs = 90_000)
        runUntil(6_999)
        assertEquals(listOf("ask 5000", "play"), done)
        lostAt(7_000, positionMs = 92_000)
        assertEquals("back 90000", done.last())
        lostAt(11_000, positionMs = 92_000)
        runUntil(60_000)
        assertEquals(listOf("ask 5000", "play", "back 90000", "ask 9000", "play", "back 90000"), done)
        assertEquals("stopped" to "no_tries_left", result())
    }

    @Test
    fun `the log names the start that asked, and none for a plain Play`() {
        for (sid in listOf(12, null)) {
            events.clear()
            timers.clear()
            clock = begun
            answer = Answer.REFUSED
            retry.started(sid)
            lostAt(1_000)
            runUntil(60_000)
            assertEquals(listOf(sid, sid, sid), events.map { it.getValue("sid") })
        }
    }

    @Test
    fun `a try that lasts ends it`() {
        retry.started(7)
        lostAt(2_000)
        lostAt(30_000, positionMs = 118_000)
        runUntil(60_000)
        assertEquals(listOf("ask 3000", "play"), done)
        assertEquals(listOf("granted"), events.map { it["result"] })
    }

    @Test
    fun `a refusal is asked again without playing, and later counts as one`() {
        for (no in listOf(Answer.REFUSED, Answer.LATER)) {
            done.clear()
            events.clear()
            timers.clear()
            clock = begun
            answer = no
            retry.started(7)
            lostAt(1_000)
            runUntil(60_000)
            assertEquals(listOf("ask 2000", "ask 4000"), done)
            assertEquals(listOf(no.logged, no.logged, "stopped"), events.map { it["result"] })
        }
    }

    @Test
    fun `granted after a refusal plays`() {
        answer = Answer.REFUSED
        retry.started(7)
        lostAt(1_000)
        runUntil(2_500)
        answer = Answer.GRANTED
        runUntil(60_000)
        assertEquals(listOf("ask 2000", "ask 4000", "play"), done)
    }

    @Test
    fun `nothing is asked after the window`() {
        retry.started(7)
        lostAt(9_001)
        runUntil(60_000)
        assertTrue(done.isEmpty())
        assertEquals("stopped" to "window_over", result())
        retry.started(7)
        lostAt(60_000 + 9_000)
        runUntil(120_000)
        assertEquals(listOf("ask 70000", "play"), done)
    }

    @Test
    fun `without a start from the car nothing is asked`() {
        lostAt(1_000)
        runUntil(60_000)
        assertTrue(done.isEmpty() && events.isEmpty())
    }

    @Test
    fun `whatever he does while a try is due ends it`() {
        val ends =
            listOf<Pair<String, () -> Unit>>(
                "paused" to { retry.stop("paused") },
                "moved" to { moved() },
                "another_start" to { retry.played() },
                "call" to { obstacle = "call" },
                "car_gone" to { obstacle = "car_gone" },
            )
        for ((why, end) in ends) {
            done.clear()
            timers.clear()
            obstacle = null
            clock = begun
            retry.started(7)
            lostAt(3_000)
            end()
            lostAt(9_500)
            runUntil(60_000)
            assertEquals(why, emptyList<String>(), done)
            assertEquals("stopped" to why, result())
        }
    }

    @Test
    fun `a pause while a try plays ends it, and a jump then is not undone`() {
        for (end in listOf({ retry.stop("paused") }, { moved() })) {
            done.clear()
            timers.clear()
            clock = begun
            retry.started(7)
            lostAt(1_000)
            runUntil(3_000)
            end()
            lostAt(4_000, positionMs = 500_000)
            runUntil(60_000)
            assertEquals(listOf("ask 2000", "play"), done)
        }
    }

    @Test
    fun `a pause during the start itself ends it, a skip does not`() {
        retry.started(7)
        runUntil(1_000)
        moved()
        lostAt(2_000)
        runUntil(3_500)
        assertEquals(listOf("ask 3000", "play"), done)
        retry.started(7)
        retry.stop("paused")
        lostAt(4_000)
        runUntil(60_000)
        assertEquals(2, done.size)
    }

    @Test
    fun `an answer about the car that comes after a pause or the window is ignored`() {
        val replies = mutableListOf<(String?) -> Unit>()
        held = replies
        retry.started(7)
        lostAt(1_000)
        runUntil(2_100)
        retry.stop("paused")
        replies.single()(null)
        assertTrue(done.isEmpty())
        clock = begun
        replies.clear()
        retry.started(7)
        lostAt(9_000)
        runUntil(10_200)
        replies.single()(null)
        assertTrue(done.isEmpty())
        assertEquals("stopped" to "window_over", result())
    }

    @Test
    fun `a new start from the car opens a new window`() {
        retry.started(7)
        lostAt(1_000)
        retry.started(7)
        retry.played()
        runUntil(4_000)
        assertTrue(done.isEmpty())
        lostAt(9_000)
        runUntil(10_500)
        assertEquals(listOf("ask 10000", "play"), done)
    }
}
