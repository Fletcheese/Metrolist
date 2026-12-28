/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queue

import androidx.media3.common.Player

/**
 * FletchTunes: whether the place within the current song was moved while paused. Neither a pause
 * nor a song change follows it, which are what saves a queue's place, so an app that is killed next
 * would come back to where it was before.
 */
fun jumpedWhilePaused(
    @Player.DiscontinuityReason reason: Int,
    playWhenReady: Boolean,
    from: Player.PositionInfo,
    to: Player.PositionInfo,
): Boolean =
    reason == Player.DISCONTINUITY_REASON_SEEK && !playWhenReady &&
        from.mediaItemIndex == to.mediaItemIndex && from.positionMs != to.positionMs
