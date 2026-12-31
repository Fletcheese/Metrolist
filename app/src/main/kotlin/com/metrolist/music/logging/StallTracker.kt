/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.logging

/**
 * Silences in the middle of playing, when the audio did not come in fast enough. `play.stall` is
 * logged when one ends, with how it ended. One that lasts [LONG_MS] is also logged then, as
 * `play.stall_long`, in case the app does not live to see its end; `n` ties the two together.
 *
 * Waiting that someone caused is not a stall: a start, a jump, another song picked. The gap before
 * the next song of the queue is one. All on the player's thread.
 */
class StallTracker internal constructor(
    private val log: (String, List<Pair<String, Any?>>) -> Unit,
    private val enabled: () -> Boolean,
    private val clock: () -> Long,
    private val later: (Long, () -> Unit) -> Unit,
    private val network: () -> String,
) {
    enum class State { IDLE, BUFFERING, READY, ENDED }

    private class Stall(val n: Int, val at: Long, val song: String?, val positionMs: Long, val net: String)

    private var count = 0
    private var stall: Stall? = null

    /** It has been heard since the last start or jump, so silence now is not part of one. */
    private var flowing = false

    /** The player's state after something about it changed. */
    fun changed(state: State, playWhenReady: Boolean, isPlaying: Boolean, song: String?, positionMs: Long) {
        when {
            isPlaying -> {
                finish("resumed")
                flowing = true
            }
            !playWhenReady -> interrupted("paused")
            state == State.IDLE -> interrupted("stopped")
            state == State.ENDED -> interrupted("ended")
            state == State.BUFFERING && flowing && stall == null && enabled() -> {
                val opened = Stall(++count, clock(), song, positionMs, network())
                stall = opened
                later(LONG_MS) { if (stall === opened) log("play.stall_long", fields(opened)) }
            }
        }
    }

    /** Someone jumped, or picked something else to play. */
    fun jumped() = interrupted("jumped")

    private fun interrupted(result: String) {
        finish(result)
        flowing = false
    }

    private fun finish(result: String) {
        val ended = stall ?: return
        stall = null
        log("play.stall", fields(ended) + ("result" to result))
    }

    private fun fields(stall: Stall): List<Pair<String, Any?>> =
        listOf(
            // Not "n": that is the number of the line in the log.
            "stall" to stall.n,
            "song" to stall.song,
            "at_ms" to stall.positionMs,
            "ms" to clock() - stall.at,
            "net" to stall.net,
            "net_now" to network().takeIf { it != stall.net },
        )

    companion object {
        const val LONG_MS = 10_000L
    }
}
