/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import kotlin.math.abs

/** A smaller change of place than this is not a move he made. */
private const val MOVE_MS = 1_000L

/** Whether he moved between [fromMs] and [toMs], which is then where he wants to be. */
internal fun movedSince(
    fromMs: Long,
    toMs: Long,
): Boolean = abs(toMs - fromMs) > MOVE_MS

/**
 * FletchTunes: the place of an episode that an error sent back to its start. Until it is clear that he
 * goes on from there, this place is saved instead of the real one, which would take the episode's
 * place away here and on the other devices. In episode (feed) time. Main thread.
 */
internal class HeldPlace(private val keepForMs: Long = 5 * 60_000L) {
    private var song: String? = null
    private var placeMs = 0L
    private var listenedMs = 0L
    private var outdated = false

    /** A second error on the way does not replace the place with a worse one. */
    fun hold(
        song: String,
        placeMs: Long,
    ) {
        if (this.song != song) {
            this.song = song
            this.placeMs = placeMs
            outdated = false
        }
        listenedMs = 0L
    }

    /** The place held for [song], if any. */
    fun of(song: String?): Long? = placeMs.takeIf { song != null && song == this.song && !outdated }

    /** What to save for [song], which is at [realMs]. Null: nothing, a newer place is already saved. */
    fun toSave(
        song: String?,
        realMs: Long,
    ): Long? = if (song == null || song != this.song) realMs else placeMs.takeIf { !outdated }

    /** He listened on for [ms] more. */
    fun listened(ms: Long) {
        if (song == null) return
        listenedMs += ms
        if (listenedMs >= keepForMs) end()
    }

    /** He moved within the song. */
    fun moved(
        fromMs: Long,
        toMs: Long,
    ) {
        if (movedSince(fromMs, toMs)) end()
    }

    /** A newer place came from another device and is about to be loaded: neither place may replace it. */
    fun outdate() {
        outdated = true
    }

    fun end() {
        song = null
        outdated = false
        listenedMs = 0L
    }
}
