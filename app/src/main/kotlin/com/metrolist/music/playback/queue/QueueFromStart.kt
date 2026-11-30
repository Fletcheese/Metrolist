/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queue

import androidx.media3.common.Player

/**
 * FletchTunes (row 218, 2026-11-30): the Queues tab's "Play from beginning" makes a queue the
 * playing one and starts its first song at 0:00, where picking a queue normally resumes its saved
 * song and position. "First" is the first song in play order, the order the Queue page shows, so a
 * shuffled queue stays shuffled and starts its shuffle order again (as a queue that ends does, row
 * 198).
 *
 * A queue already loaded in the player is seeked in place ([seekToQueueStart]); any other queue is
 * loaded from its saved copy at play-order index 0, position 0 ([fromStartReloads]).
 */
fun fromStartReloads(queueId: String, loadedQueueId: String?, playerItemCount: Int): Boolean =
    queueId != loadedQueueId || playerItemCount == 0

/**
 * Seeks [player] to the first of [playOrder] (media indices in play order, without the waiting
 * Autoplay suggestion) at 0:00 and plays. One seek and one play-when-ready, no playlist change, so
 * nothing here can reach the analytics listeners as a batch of playlist edits (row 194). Returns
 * false if there is nothing to play.
 */
fun seekToQueueStart(player: Player, playOrder: List<Int>): Boolean {
    val first = playOrder.firstOrNull() ?: return false
    if (first !in 0 until player.mediaItemCount) return false
    if (player.playbackState == Player.STATE_IDLE) player.prepare()
    player.seekTo(first, 0L)
    player.playWhenReady = true
    return true
}
