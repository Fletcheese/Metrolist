/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import com.metrolist.music.db.entities.FormatEntity

/**
 * The formats found by the last few lookups, for a short while. A start in the middle of a song opens
 * its file twice, and the second time comes right after the lookup has written the format to the
 * database: reading it back from there would wait for that write and for every screen that is read
 * again because of it. Any thread.
 */
internal class RecentFormats(
    private val clock: () -> Long,
    private val keepMs: Long = 30_000L,
    private val maxEntries: Int = 8,
) {
    private val formats = LinkedHashMap<String, Pair<FormatEntity, Long>>()

    @Synchronized
    fun put(format: FormatEntity) {
        formats.remove(format.id)
        formats[format.id] = format to clock()
        if (formats.size > maxEntries) formats.remove(formats.keys.first())
    }

    /** For when a newer lookup could not tell the format. */
    @Synchronized
    fun forget(id: String) {
        formats.remove(id)
    }

    @Synchronized
    operator fun get(id: String): FormatEntity? {
        val (format, at) = formats[id] ?: return null
        if (clock() - at <= keepMs) return format
        formats.remove(id)
        return null
    }
}
