/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.os.SystemClock
import com.metrolist.music.models.MediaMetadata

// FletchTunes (row 255): seeking within podcast episodes. The player shows back-15 s and
// forward-30 s buttons on episodes, and, after upstream Metrolist PR #6128, system Previous/Next
// (headset, car, notification, lock screen) seek within an episode instead of changing it.
// Three quick presses in the same direction still change episode, as in #6128.

object PodcastSeek {
    const val FORWARD_MS = 30_000L
    const val BACK_MS = 15_000L

    fun canSeek(
        metadata: MediaMetadata?,
        enabled: Boolean = true,
    ): Boolean = enabled && metadata?.isEpisode == true

    /** The target of a forward or back seek, kept inside the episode. */
    fun target(
        positionMs: Long,
        durationMs: Long,
        forward: Boolean,
    ): Long {
        val raw = if (forward) positionMs + FORWARD_MS else positionMs - BACK_MS
        val max = durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
        return raw.coerceIn(0L, max)
    }
}

/**
 * Counts rapid presses of Previous or Next on one episode, from upstream #6128. The first two
 * presses within [WINDOW_MS] of each other seek; the third changes episode and starts over.
 */
class PodcastSkipPresses(
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private var songId: String? = null
    private var forward = false
    private var lastPressMs = 0L
    private var count = 0

    fun reset() {
        count = 0
    }

    fun shouldSeek(
        id: String,
        forward: Boolean,
        pressedAtMs: Long = nowMs(),
    ): Boolean {
        if (songId != id || this.forward != forward || pressedAtMs - lastPressMs > WINDOW_MS) reset()
        songId = id
        this.forward = forward
        lastPressMs = pressedAtMs
        if (++count < 3) return true
        reset()
        return false
    }

    companion object {
        const val WINDOW_MS = 700L
    }
}
