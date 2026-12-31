/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

/**
 * FletchTunes: asks for the sound again when something takes it in the first seconds of a start
 * from the car. A car hands the sound around while it connects, and Android reports a lasting loss
 * for it, after which nothing would ever play.
 *
 * Only within [WINDOW_MS] of the car's request, and at most [WAITS_MS] tries, since each could take
 * the sound back from something he has just chosen. Each try asks first and plays only if granted.
 * If the sound goes again right away, the place is put back, so that repeated fragments do not move
 * it. Everything he does himself ends it. Main thread only.
 */
class FocusRetry(
    private val clock: () -> Long,
    private val later: (Long, () -> Unit) -> Unit,
    /** Answers with why the app must not ask now, or null if it may. */
    private val obstacle: ((String?) -> Unit) -> Unit,
    private val ask: () -> Answer,
    private val play: () -> Unit,
    private val putBack: (Place) -> Unit,
    private val log: (List<Pair<String, Any?>>) -> Unit,
) {
    enum class Answer(val logged: String) { GRANTED("granted"), REFUSED("refused"), LATER("later") }

    data class Place(val song: String?, val index: Int, val positionMs: Long)

    private class Start(val at: Long, val sid: Int?) {
        var tries = 0

        /** Where he was when the sound first went. */
        var place: Place? = null
        var triedAt: Long? = null

        /** A try is due, or being decided. */
        var waiting = false
    }

    private var start: Start? = null

    /** While this class itself plays or moves the player. */
    private var own = false

    /** The car asks to play: a new window. [sid]: that start in the log, if it is one. */
    fun started(sid: Int?) {
        stop("another_start")
        start = Start(clock(), sid)
    }

    /** Something took the sound for good, and the app has just paused at [place]. */
    fun lost(place: Place) {
        val now = start ?: return
        val triedAt = now.triedAt
        if (triedAt == null) {
            now.place = place
        } else if (clock() - triedAt <= FAILED_WITHIN_MS) {
            now.place?.let { place -> byItself { putBack(place) } }
        } else {
            // The try worked. What takes the sound this much later is something else.
            start = null
            return
        }
        next(now)
    }

    /** The player was told to play. Unless a try did it, someone has taken over. */
    fun played() {
        stopRetrying("another_start")
    }

    /** He moved, skipped or chose something while a try was due or had just played. */
    fun controlled(why: String) = stopRetrying(why)

    /** He paused or stopped, the car or the service went: no more of this start. */
    fun stop(why: String) {
        stopRetrying(why)
        start = null
    }

    /** Ends the tries once there was a loss. Before one, moving within the start changes nothing. */
    private fun stopRetrying(why: String) {
        val now = start ?: return
        if (own || now.place == null) return
        if (now.waiting) logStopped(now, why)
        start = null
    }

    private fun next(now: Start) {
        val wait = WAITS_MS.getOrNull(now.tries)
        if (wait == null || clock() + wait - now.at > WINDOW_MS) {
            now.waiting = false
            logStopped(now, if (wait == null) "no_tries_left" else "window_over")
            start = null
            return
        }
        now.waiting = true
        later(wait) { if (start === now && now.waiting) decide(now) }
    }

    private fun decide(now: Start) {
        obstacle { why ->
            if (start !== now || !now.waiting) return@obstacle
            when {
                why != null -> stopRetrying(why)
                // The answer about the car took too long.
                clock() - now.at > WINDOW_MS -> stopRetrying("window_over")
                else -> attempt(now)
            }
        }
    }

    private fun attempt(now: Start) {
        now.tries++
        now.waiting = false
        val answer = ask()
        log(listOf("sid" to now.sid, "try" to now.tries, "after_ms" to clock() - now.at, "result" to answer.logged))
        if (answer != Answer.GRANTED) {
            next(now)
            return
        }
        now.triedAt = clock()
        byItself(play)
    }

    private fun byItself(action: () -> Unit) {
        own = true
        try {
            action()
        } finally {
            own = false
        }
    }

    private fun logStopped(now: Start, why: String) =
        log(listOf("sid" to now.sid, "try" to now.tries, "after_ms" to clock() - now.at, "result" to "stopped", "why" to why))

    companion object {
        const val WINDOW_MS = 10_000L

        /** The wait before each try, from the loss or the refusal before it. */
        val WAITS_MS = listOf(1_000L, 2_000L)

        /** The sound going this soon after a try means that the try failed. */
        const val FAILED_WITHIN_MS = 5_000L
    }
}
