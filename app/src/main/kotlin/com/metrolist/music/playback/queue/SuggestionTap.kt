/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queue

/**
 * FletchTunes: where the tapped suggestion [id] is in the player, whose songs are [ids]: its first
 * copy after the song playing at [current], as suggestions are only ever put behind that one. Null
 * if it is not there.
 */
internal fun suggestionIndex(
    ids: List<String>,
    current: Int,
    id: String,
): Int? = (current + 1 until ids.size).firstOrNull { ids[it] == id }

/**
 * A suggestion that is tapped leaves the list, and the next one moves up under the finger. So for a
 * moment after a tap that started one, further taps are not meant for what is there now. One guard
 * for all rows. [now]: time since the phone started, which nobody can set back.
 */
internal class TapGuard(
    private val quietMs: Long = 500,
    private val now: () -> Long,
) {
    private var startedAt: Long? = null

    /** Does [start], which tells whether it started something, unless something was just started. */
    fun tap(start: () -> Boolean) {
        val last = startedAt
        if (last != null && now() - last < quietMs) return
        if (start()) startedAt = now()
    }
}
