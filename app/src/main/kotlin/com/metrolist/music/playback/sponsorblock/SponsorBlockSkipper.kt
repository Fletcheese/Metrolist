/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.sponsorblock

/**
 * The skip decision from upstream's observeSponsorBlockSkipping, as a plain class so it can be
 * tested: one instance per episode, fed the position on each tick (playing or paused).
 *
 * It seeks once per segment. If the seek has not landed yet (the next tick still reads a position
 * inside the same segment) it does not seek again.
 *
 * FletchTunes (row 256): any position inside a segment skips, however it got there (normal
 * playback, a forward seek, a resume, an episode starting mid-segment), except after a rewind.
 * When the position goes backwards between two ticks by more than [REWIND_TOLERANCE_MS] (the -15s
 * button, a headset or car Previous-seek, dragging the slider back) and lands inside a segment,
 * that segment is left alone until the position leaves it, or a forward jump of more than
 * [FORWARD_SEEK_MS] (a +30s tap) shows the listener seeking ahead again. The skipper's own seeks
 * only go forward, to a segment's end, so they never count as a rewind.
 */
internal class SponsorBlockSkipper(
    private val segments: List<SponsorBlockSegment>,
) {
    private var pendingTarget: Long? = null
    private var lastPositionMs: Long? = null

    /** The end of the segment the listener rewound into, which is not skipped while inside it. */
    private var rewoundInto: Long? = null

    /** The position to seek to now, or null to leave playback alone. */
    fun onTick(
        positionMs: Long,
        durationMs: Long,
        playing: Boolean,
    ): Long? {
        val previous = lastPositionMs
        lastPositionMs = positionMs
        val target = segments.skipTarget(positionMs, durationMs)
        if (target == null) {
            pendingTarget = null
            rewoundInto = null
            return null
        }
        if (previous != null) {
            when {
                positionMs < previous - REWIND_TOLERANCE_MS -> {
                    rewoundInto = target
                    pendingTarget = null
                }
                positionMs > previous + FORWARD_SEEK_MS -> rewoundInto = null
            }
        }
        if (target != rewoundInto) rewoundInto = null
        if (!playing || target == pendingTarget || target == rewoundInto) return null
        pendingTarget = target
        return target
    }

    companion object {
        /** A backward move smaller than this is jitter, not a rewind. */
        const val REWIND_TOLERANCE_MS = 1_000L

        /**
         * A forward move larger than this between two ticks is a seek, not playback. Ticks are 0.5 s
         * apart while playing (1 s paused), so even fast playback with a late tick stays well under it.
         */
        const val FORWARD_SEEK_MS = 5_000L
    }
}
