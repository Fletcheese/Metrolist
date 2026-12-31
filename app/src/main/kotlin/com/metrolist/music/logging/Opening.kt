/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.logging

/**
 * One time that the player opens a song's file: from which [byte], and how long each part of finding
 * the audio took. It goes into `start.steps` as `open` and `open_2`, since a start in the middle of a
 * song opens it twice. Used by one thread.
 */
class Opening(
    private val song: String,
    private val byte: Long,
    private val starts: StartTracker,
    private val clock: () -> Long,
) {
    private val at = clock()
    private val parts = LinkedHashMap<String, Long>()

    fun <T> part(name: String, block: () -> T): T {
        val from = clock()
        try {
            return block()
        } finally {
            parts[name] = (parts[name] ?: 0L) + clock() - from
        }
    }

    /** Where the audio comes from is known, or finding it failed. */
    fun answered(
        source: String,
        lookup: Boolean = false,
        client: String? = null,
        error: String? = null,
        file: List<Pair<String, Any?>> = emptyList(),
    ) {
        val took = clock() - at
        starts.stream(song, source, took, lookup, client, error, file)
        starts.step(
            "open",
            song = song,
            at = at,
            took = took,
            more = listOf("byte" to byte, "from" to source) + parts.filterValues { it >= SHORTEST_MS }.map { (name, ms) -> name to ms },
        )
    }

    private companion object {
        /** A shorter part explains nothing and only makes the line longer. */
        const val SHORTEST_MS = 5L
    }
}
