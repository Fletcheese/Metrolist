/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.logging

import androidx.media3.common.Player
import kotlin.math.abs

/** What the player was doing, for telling what a press changed. */
data class PlayerMoment(
    val playWhenReady: Boolean,
    val isPlaying: Boolean,
    val song: String?,
    val index: Int,
    val positionMs: Long,
    val shuffle: Boolean,
    val repeat: Int,
) {
    companion object {
        /** On the player's thread. */
        fun of(player: Player) =
            PlayerMoment(
                player.playWhenReady,
                player.isPlaying,
                player.currentMediaItem?.mediaId,
                player.currentMediaItemIndex,
                player.currentPosition,
                player.shuffleModeEnabled,
                player.repeatMode,
            )
    }
}

/**
 * Presses that reach the media session: the car's buttons, Bluetooth, a headset, the notification.
 * `control` is the press and `control.end` how it turned out, tied by `cid`. The app's own buttons
 * drive the player directly and are not here.
 */
class ControlTracker internal constructor(
    private val log: (String, List<Pair<String, Any?>>) -> Unit,
    private val enabled: () -> Boolean,
    private val clock: () -> Long,
    private val later: (Long, () -> Unit) -> Unit,
) {
    private class Press(val cid: Int, val at: Long, val action: String, val before: PlayerMoment)

    private var count = 0

    @Volatile
    private var pending: Press? = null
    private var last: PlayerMoment? = null

    /** True while a press has not turned out yet, so the player need not be read for nothing. */
    val waiting: Boolean get() = pending != null

    fun pressed(caller: Caller, action: String, before: PlayerMoment, car: String?) {
        if (!enabled()) return
        val cid = open(caller, action, before, car)
        later(WAIT_MS) { giveUp(cid) }
    }

    @Synchronized
    private fun open(caller: Caller, action: String, before: PlayerMoment, car: String?): Int {
        val cid = ++count
        pending?.let { finish(it, "replaced", before) }
        last = before
        log(
            "control",
            listOf(
                "cid" to cid,
                "from" to caller.kind,
                "caller" to caller.packageName,
                "action" to action,
                "was" to if (before.playWhenReady) "playing" else "paused",
                "song" to before.song,
                "car" to car,
            ),
        )
        pending = Press(cid, clock(), action, before)
        return cid
    }

    /** The last press has been carried out, and shows in nothing the player does (a like, say). */
    @Synchronized
    fun done() {
        pending?.let { finish(it, "done", it.before) }
    }

    @Synchronized
    fun changed(now: PlayerMoment) {
        val press = pending ?: return
        last = now
        outcome(press.action, press.before, now, clock() - press.at)?.let { finish(press, it, now) }
    }

    @Synchronized
    private fun giveUp(cid: Int) {
        val press = pending?.takeIf { it.cid == cid } ?: return
        val now = last ?: press.before
        finish(press, if (now.playWhenReady && !now.isPlaying) "not_playing" else "no_change", now)
    }

    private fun finish(press: Press, result: String, now: PlayerMoment) {
        pending = null
        log(
            "control.end",
            listOf(
                "cid" to press.cid,
                "action" to press.action,
                "result" to result,
                "ms" to clock() - press.at,
                "song" to now.song.takeIf { it != press.before.song },
            ),
        )
    }

    companion object {
        const val WAIT_MS = 10_000L
        private const val JUMP_MS = 2_000L

        /** How a press turned out, or null while that is still open. */
        internal fun outcome(action: String, before: PlayerMoment, now: PlayerMoment, elapsedMs: Long): String? =
            when (action) {
                // Media3 has one command for both; what was playing decides which it was.
                "play_pause" ->
                    when {
                        before.playWhenReady -> if (now.playWhenReady) null else "paused"
                        else -> if (now.isPlaying) "playing" else null
                    }
                "stop" -> if (now.isPlaying) null else "stopped"
                "shuffle" -> if (now.shuffle == before.shuffle) null else if (now.shuffle) "on" else "off"
                "repeat" -> if (now.repeat == before.repeat) null else "mode_${now.repeat}"
                "next", "previous", "seek", "seek_to_song", "forward", "back" -> {
                    val settled = now.isPlaying || !now.playWhenReady
                    val expected = before.positionMs + if (before.isPlaying) elapsedMs else 0L
                    when {
                        !settled -> null
                        now.index != before.index || now.song != before.song -> "other_song"
                        abs(now.positionMs - expected) > JUMP_MS -> "moved_within"
                        else -> null
                    }
                }
                else -> null
            }
    }
}
