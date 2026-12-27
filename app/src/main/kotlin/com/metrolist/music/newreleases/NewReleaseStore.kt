/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** What the check knows and found. A cache of YouTube and of the shared list, so it needs no table here. */
class NewReleaseStore(file: File) : JsonFile<NewReleaseState>(file, NewReleaseState.serializer(), NewReleaseState())

/** This device's copy of the shared list, and what it has still to send. */
class ReleaseListStore(file: File) : JsonFile<ReleaseList>(file, ReleaseList.serializer(), ReleaseList())

/** One value kept in one JSON file. */
open class JsonFile<T : Any>(
    private val file: File,
    private val serializer: KSerializer<T>,
    private val empty: T,
) {
    private val lock = Any()

    private val _state = MutableStateFlow<T?>(null)

    /** Null until [load] has run. */
    val state: StateFlow<T?> = _state.asStateFlow()

    /** Reads the file the first time. An unreadable one counts as none: the next round only records. */
    fun load(): T =
        synchronized(lock) {
            _state.value ?: read().also { _state.value = it }
        }

    /**
     * Applies [change]. With [save] it is also written, and undone in memory if that fails. False
     * means it is not on disk: nothing may be notified on the strength of it.
     */
    fun update(save: Boolean = true, change: (T) -> T): Boolean =
        synchronized(lock) {
            val before = load()
            val after = change(before)
            _state.value = after
            if (!save) return true
            write(after).also { saved -> if (!saved) _state.value = before }
        }

    private fun read(): T =
        try {
            if (file.exists()) JSON.decodeFromString(serializer, file.readText()) else empty
        } catch (e: Exception) {
            Timber.tag("NewReleases").w(e, "Could not read ${file.name}; starting afresh")
            empty
        }

    /** Not AtomicFile: that hides a failed rename, and a notification depends on the answer. */
    private fun write(value: T): Boolean =
        try {
            val bytes = JSON.encodeToString(serializer, value).encodeToByteArray()
            val next = File(file.path + ".new")
            FileOutputStream(next).use {
                it.write(bytes)
                it.fd.sync()
            }
            Files.move(next.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (e: Exception) {
            Timber.tag("NewReleases").w(e, "Could not save ${file.name}")
            false
        }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
