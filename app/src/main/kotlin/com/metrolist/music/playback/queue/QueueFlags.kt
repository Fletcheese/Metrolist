/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queue

import com.metrolist.music.db.entities.QueueEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * FletchTunes: a set of queue ids kept in a small file, one id per line: the pinned queues and
 * the queues archived by hand. A file beside the shuffle-order and original-order files rather
 * than a Room column, so the schema (AGENTS.md rule 5), its migration and upstream merges stay
 * out of it. Both sets travel to the other devices in QueueContent (pinned, archived).
 */
class QueueIdSet(private val file: File) {
    private val lock = Any()
    @Volatile private var loaded = false
    private val _ids = MutableStateFlow<Set<String>>(emptySet())

    /** Live, for the Queues list. Empty until the first read. */
    val ids: StateFlow<Set<String>> = _ids.asStateFlow()

    fun get(): Set<String> {
        load()
        return _ids.value
    }

    operator fun contains(id: String): Boolean = id in get()

    /** Adds or removes [id]. True if that changed the set. */
    fun set(id: String, present: Boolean): Boolean = synchronized(lock) {
        load()
        val before = _ids.value
        val after = if (present) before + id else before - id
        if (after == before) return false
        write(after)
        _ids.value = after
        true
    }

    fun load() {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            _ids.value = runCatching {
                if (file.exists()) file.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toSet() else emptySet()
            }.getOrDefault(emptySet())
            loaded = true
        }
    }

    private fun write(ids: Set<String>) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(ids.sorted().joinToString("\n"))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }
}

/** The Queues list: pinned queues first, each group in the order given (most recently played first). */
fun pinnedFirst(queues: List<QueueEntity>, pinned: Set<String>): List<QueueEntity> {
    val (top, rest) = queues.partition { it.id in pinned }
    return top + rest
}

/** Of the queues untouched since the cutoff ([staleIds]), the ones the weekly sweep may archive: never a pinned one. */
fun autoArchivable(staleIds: List<String>, pinned: Set<String>): List<String> = staleIds.filter { it !in pinned }
