/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queue

import androidx.media3.common.Player

/** Where the item at [from] was left, in the player's time, when the player went on to [to]. Null when it stayed on it. */
fun placeLeft(from: Player.PositionInfo, to: Player.PositionInfo): Long? =
    from.positionMs.takeIf { from.mediaItem != null && (from.mediaItem?.mediaId != to.mediaItem?.mediaId || from.mediaItemIndex != to.mediaItemIndex) }

/**
 * The place to save for an episode when something else is opened. [leftAtMs] is where the player was;
 * [lastKnownMs] is from the last pause or timer, which a jump made since then does not change, so it
 * only counts when the player's own is missing or too early to be saved.
 */
fun placeToKeep(leftAtMs: Long?, lastKnownMs: Long): Long = leftAtMs?.takeIf { it >= EPISODE_PLACE_MIN_MS } ?: lastKnownMs

/** An episode heard for less than this has no saved place. */
const val EPISODE_PLACE_MIN_MS = 3_000L
