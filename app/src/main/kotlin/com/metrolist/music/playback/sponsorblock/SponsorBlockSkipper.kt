/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.sponsorblock

/**
 * The skip decision from upstream's observeSponsorBlockSkipping, as a plain class so it can be
 * tested: one instance per episode, fed the position on each tick.
 *
 * It seeks once per segment. If the seek has not landed yet (the next tick still reads a position
 * inside the same segment) it does not seek again; once the position leaves the segment, a later
 * re-entry (the listener dragging back into it) skips again.
 */
internal class SponsorBlockSkipper(
    private val segments: List<SponsorBlockSegment>,
) {
    private var pendingTarget: Long? = null

    /** The position to seek to now, or null to leave playback alone. */
    fun onTick(
        positionMs: Long,
        durationMs: Long,
        playing: Boolean,
    ): Long? {
        val target = segments.skipTarget(positionMs, durationMs)
        if (target == null) {
            pendingTarget = null
            return null
        }
        if (!playing || target == pendingTarget) return null
        pendingTarget = target
        return target
    }
}
