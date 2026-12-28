/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queue

import com.metrolist.music.playback.adfree.AdFreeSwap
import com.metrolist.music.utils.EpisodeMarks
import com.metrolist.music.utils.EpisodeProgress
import kotlin.math.abs

/**
 * FletchTunes: where an episode starts. All times are the episode's own (feed) time, like the saved
 * positions; [toPlayer] gives the matching place in the ad-free upload that plays instead.
 *
 * With the length known, the place is known before the player opens the audio, so it opens there
 * ([place]). Without it, a saved place could be the very end and YouTube's percentage means nothing,
 * so the player starts at the top and is moved once the length is known ([placeIn]).
 */
data class EpisodeStart(
    val savedMs: Long?,
    val youtubePercent: Int?,
    val lengthMs: Long?,
    val mark: EpisodeMarks.Mark?,
    val onYouTube: Boolean,
    val swap: AdFreeSwap? = null,
) {
    /** Something says where it was left, though it may turn out to be played. */
    val hasPlace: Boolean get() = savedMs != null || youtubePercent != null

    /** Where it starts, or null for the top or when only the length can tell. */
    val place: Long? get() = lengthMs?.let(::placeIn)

    /** Where an episode of [durationMs] starts, or null for the top. */
    fun placeIn(durationMs: Long?): Long? =
        if (hasPlace) EpisodeProgress.resumeAt(youtubePercent, savedMs, durationMs, mark, onYouTube) else null

    fun toPlayer(placeMs: Long): Long = swap?.toUpload(placeMs) ?: placeMs

    companion object {
        /** The player runs on while this is worked out, so a start in the right place is a little past it. */
        private const val NEAR_MS = 2_000L

        /**
         * @param storedSeconds the length kept with the episode, which a finished one was saved at.
         * @param otherLengthMs a length from elsewhere (the list it was tapped in, its stream), used last.
         */
        fun of(
            savedMs: Long?,
            storedSeconds: Int?,
            youtubePercent: Int?,
            mark: EpisodeMarks.Mark?,
            onYouTube: Boolean,
            swap: AdFreeSwap? = null,
            otherLengthMs: Long? = null,
        ) = EpisodeStart(
            savedMs = savedMs?.takeIf { it > 0 },
            // Being listened to again: YouTube's "Played" is from the last time.
            youtubePercent =
                youtubePercent?.takeIf {
                    it > 0 && !(mark?.state == EpisodeMarks.State.KEPT && EpisodeProgress.isPlayed(it))
                },
            lengthMs =
                storedSeconds?.takeIf { it > 0 }?.let { it * 1000L }
                    ?: swap?.let { if (it.translate) it.feedDurationMs else it.uploadDurationMs }?.takeIf { it > 0 }
                    ?: otherLengthMs?.takeIf { it > 0 },
            mark = mark,
            onYouTube = onYouTube,
            swap = swap,
        )

        /** The player already is at [placeMs], so moving it there would only open the audio again. */
        fun isAt(playerMs: Long, placeMs: Long): Boolean = abs(playerMs - placeMs) < NEAR_MS
    }
}
