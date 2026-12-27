/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Keeps [NewReleaseState] in one JSON file: it is a cache of what YouTube showed, so it needs no table. */
class NewReleaseStore(private val file: File) {
    private val lock = Any()

    private val _state = MutableStateFlow<NewReleaseState?>(null)

    /** Null until [load] has run. */
    val state: StateFlow<NewReleaseState?> = _state.asStateFlow()

    /** Reads the file the first time. An unreadable one counts as none: the next round only records. */
    fun load(): NewReleaseState =
        synchronized(lock) {
            _state.value ?: read().also { _state.value = it }
        }

    /**
     * Applies [change]. With [save] it is also written, and undone in memory if that fails. False
     * means it is not on disk: nothing may be notified on the strength of it.
     */
    fun update(save: Boolean = true, change: (NewReleaseState) -> NewReleaseState): Boolean =
        synchronized(lock) {
            val before = load()
            val after = change(before)
            _state.value = after
            if (!save) return true
            write(after).also { saved -> if (!saved) _state.value = before }
        }

    private fun read(): NewReleaseState =
        try {
            if (file.exists()) JSON.decodeFromString(NewReleaseState.serializer(), file.readText()) else NewReleaseState()
        } catch (e: Exception) {
            Timber.tag("NewReleases").w(e, "Could not read what is known; starting afresh")
            NewReleaseState()
        }

    /** Not AtomicFile: that hides a failed rename, and a notification depends on the answer. */
    private fun write(state: NewReleaseState): Boolean =
        try {
            val bytes = JSON.encodeToString(NewReleaseState.serializer(), state).encodeToByteArray()
            val next = File(file.path + ".new")
            FileOutputStream(next).use {
                it.write(bytes)
                it.fd.sync()
            }
            Files.move(next.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (e: Exception) {
            Timber.tag("NewReleases").w(e, "Could not save")
            false
        }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
