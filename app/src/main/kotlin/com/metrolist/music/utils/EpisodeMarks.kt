/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** FletchTunes (row 252): one small value kept as a JSON file, replaced whole so a kill mid-write loses nothing. */
class JsonFile<T>(private val file: File, private val serializer: KSerializer<T>) {
    /** Null if there is no file, or it cannot be read. */
    fun read(): T? =
        runCatching { if (file.exists()) JSON.decodeFromString(serializer, file.readText()) else null }
            .onFailure { Timber.w(it, "Could not read ${file.name}") }
            .getOrNull()

    fun write(value: T) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(JSON.encodeToString(serializer, value))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }.onFailure { Timber.w(it, "Could not write ${file.name}") }
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
    }
}

/**
 * FletchTunes (row 252): what the listener did with an episode, over and above how far it was
 * listened to. YouTube's progress and the saved position still say how far; a mark settles whether
 * the episode counts as played ([EpisodeProgress]). Marks travel between devices with the queues
 * (QueueContent.episodeMarks), the newer one winning.
 *
 * One per process, like [EpisodeResumeHints]: MusicService, the lists and the sync all read it.
 */
object EpisodeMarks {
    @Serializable
    enum class State {
        /** Played to its end here, or marked watched: played, whatever YouTube still says. */
        FINISHED,

        /** Started or queued again after it was played: not played until it finishes again. */
        KEPT,

        /** "Mark watched" was undone: as if there were no mark, but newer than the mark it cancels. */
        OPEN,
    }

    /**
     * @param video set when it is played only because YouTube's mark on this video is new: the
     * episode's own id, or its video version's ([YouTubeMarks]).
     * @param rules for a mark with [video], the [YouTubeMarks.RULES] it was made under. The first
     * build to make them did not say, and an older build passing one on leaves it out.
     */
    @Serializable
    data class Mark(val state: State, val at: Long, val video: String? = null, val rules: Int = 0) {
        /**
         * Finished on YouTube's word alone, by rules since found wanting: two of YouTube's lists that
         * disagreed counted as a watch. A finish or "Mark watched" in the app never has a [video].
         */
        val unproven get() = state == State.FINISHED && video != null && rules < YouTubeMarks.RULES
    }

    /** Past this many, the oldest marks are dropped. */
    private const val MAX_MARKS = 2_000

    private val lock = Any()
    private val writer by lazy { Executors.newSingleThreadExecutor { Thread(it, "EpisodeMarks").apply { isDaemon = true } } }

    private var file: JsonFile<Map<String, Mark>>? = null

    @Volatile private var marks: Map<String, Mark> = emptyMap()

    private val _version = MutableStateFlow(0)

    /** Goes up when any mark changes, so lists follow. */
    val version: StateFlow<Int> = _version.asStateFlow()

    /** The [Mark.unproven] marks [attach] took away. */
    @Volatile var dropped: Map<String, Mark> = emptyMap()
        private set

    /**
     * Loads the marks kept in [path] and keeps later ones there. Call once storage is unlocked.
     * [Mark.unproven] ones are taken away, as if never made: a newer mark in their place could win
     * over a real finish on another device.
     */
    fun attach(path: File) {
        synchronized(lock) {
            val opened = JsonFile(path, MapSerializer(String.serializer(), Mark.serializer()))
            file = opened
            val stored = opened.read().orEmpty()
            dropped = stored.filterValues { it.unproven }
            marks = stored
            if (dropped.isNotEmpty()) store(stored - dropped.keys)
        }
        _version.update { it + 1 }
    }

    fun get(episodeId: String): Mark? = marks[episodeId]

    fun state(episodeId: String): State? = marks[episodeId]?.state

    /** Whether it was finished or marked watched in FletchTunes, on any device, and not only on YouTube. */
    fun finishedInApp(episodeId: String): Boolean = marks[episodeId].let { it?.state == State.FINISHED && it.video == null }

    /** Marks [episodeId], and returns the mark it had. */
    fun set(
        episodeId: String,
        state: State,
        at: Long = System.currentTimeMillis(),
        video: String? = null,
    ): Mark? {
        val before: Mark?
        synchronized(lock) {
            before = marks[episodeId]
            // Always newer than what it replaces, or another device would keep the replaced one.
            store(marks + (episodeId to Mark(state, maxOf(at, (before?.at ?: 0L) + 1), video, if (video != null) YouTubeMarks.RULES else 0)))
        }
        _version.update { it + 1 }
        return before
    }

    /** Takes another device's marks where they are newer, but not [Mark.unproven] ones. True if any was. */
    fun merge(theirs: Map<String, Mark>): Boolean {
        synchronized(lock) {
            val newer = theirs.filter { (id, mark) -> !mark.unproven && mark.at > (marks[id]?.at ?: 0L) }
            if (newer.isEmpty()) return false
            store(marks + newer)
        }
        _version.update { it + 1 }
        return true
    }

    /**
     * YouTube reports [youtubePercent] for [episodeId]. Once that is short of played, an episode
     * kept for another listen no longer needs its mark, and finishing it in the YouTube app counts.
     */
    fun settle(
        episodeId: String,
        youtubePercent: Int,
        now: Long = System.currentTimeMillis(),
    ) {
        val mark = marks[episodeId] ?: return
        if (mark.state != State.KEPT || EpisodeProgress.isPlayed(youtubePercent)) return
        if (now - mark.at >= KEPT_SETTLES_MS) set(episodeId, State.OPEN, now)
    }

    /** Long enough that a list loaded before the episode was started again is not taken as news. */
    private const val KEPT_SETTLES_MS = 60 * 60_000L

    private fun store(next: Map<String, Mark>) {
        val kept =
            if (next.size <= MAX_MARKS) {
                next
            } else {
                next.entries.sortedByDescending { it.value.at }.take(MAX_MARKS).associate { it.key to it.value }
            }
        marks = kept
        val target = file ?: return
        writer.execute { target.write(kept) }
    }

    /** Tests: waits for the file to be written. */
    internal fun awaitWrites() {
        writer.submit {}.get(5, TimeUnit.SECONDS)
    }

    /** Tests: forgets everything, and the file. */
    internal fun reset() {
        synchronized(lock) {
            file = null
            marks = emptyMap()
            dropped = emptyMap()
        }
        _version.update { it + 1 }
    }
}
