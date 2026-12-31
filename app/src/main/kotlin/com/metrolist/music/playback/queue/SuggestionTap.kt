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
