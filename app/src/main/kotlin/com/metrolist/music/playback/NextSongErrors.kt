/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import com.metrolist.music.logging.rangeErrorOf

/**
 * The key of the song that [error] is about, if that is not the one playing: [mediaId], or the upload
 * [uploadKey] in its place. Null too when the error does not say.
 */
internal fun otherSongIn(
    error: Throwable?,
    mediaId: String,
    uploadKey: String?,
): String? = (fileChangeIn(error)?.key ?: rangeErrorOf(error)?.key)?.takeUnless { isOfSong(it, mediaId, uploadKey) }

/**
 * FletchTunes: what to do when the next song cannot be loaded while another one plays. It is tried
 * again a few times. After that the song playing goes on for as long as it gets further, and then the
 * next one has its turn, with tries of its own. So this always ends. Main thread.
 */
internal class NextSongErrors(limit: Int = 3) {
    private val tries = Tries(limit)
    private var lastPlaceMs = 0L

    /**
     * True to go to the next song now, false to go on where the song playing is: at [placeMs], with
     * [leftMs] to play, or null if its length is unknown.
     */
    fun moveOn(
        key: String,
        placeMs: Long,
        leftMs: Long?,
    ): Boolean {
        val gotFurther = placeMs - lastPlaceMs >= PROGRESS_MS
        lastPlaceMs = placeMs
        if (tries.again(key)) return false
        return !gotFurther || (leftMs != null && leftMs < PROGRESS_MS)
    }

    /** Another song plays. */
    fun clear() {
        tries.clear()
        lastPlaceMs = 0L
    }

    private companion object {
        const val PROGRESS_MS = 1_000L
    }
}
