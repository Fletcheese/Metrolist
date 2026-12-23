/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.adfree

import com.metrolist.innertube.models.EpisodeItem
import com.metrolist.music.models.MediaMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

/**
 * FletchTunes (rows 257, 258): which podcast an episode belongs to, for rows that were stored
 * without one (queued from a list that does not name the show, or synced from another device).
 *
 * Only ids count, never a title: either YouTube's watch answer for the episode names the show, or
 * the episode's id is in the episode list of a show whose titles look like this one. So another
 * show's "#907" cannot be taken for Lex's. An answer is given to [store] and not asked for again.
 */
class EpisodeShowLookup(
    /** YouTube's show for an episode id, or null when its answer names none. Throws when it fails. */
    private val watchShow: suspend (String) -> MediaMetadata.Album?,
    /** The episodes on a show's page, by podcast id. Throws when it fails. */
    private val showPage: suspend (String) -> List<EpisodeItem>,
    /** Keeps a found show with the episode's row. */
    private val store: suspend (String, MediaMetadata.Album) -> Unit,
    private val isOnline: () -> Boolean = { true },
    private val timeoutMs: Long = TIMEOUT_MS,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    sealed interface Result {
        data class Found(val show: MediaMetadata.Album) : Result

        /** [retry] is true when the lookup itself failed, so a later try may succeed. */
        data class Unknown(val reason: String, val retry: Boolean) : Result
    }

    private data class Remembered(val result: Result, val untilMs: Long)

    private val remembered = ConcurrentHashMap<String, Remembered>()
    private val pages = ConcurrentHashMap<String, Pair<List<EpisodeItem>, Long>>()

    /** The show of [metadata]: its own when it has one, else looked up. Never throws, and gives up after [timeoutMs]. */
    suspend fun showOf(metadata: MediaMetadata): Result {
        metadata.album?.takeIf { it.id.startsWith(PODCAST_PREFIX) }?.let { return Result.Found(it) }
        remembered[metadata.id]?.takeIf { nowMs() < it.untilMs }?.let { return it.result }
        if (!isOnline()) return Result.Unknown("offline", retry = true)
        val result =
            try {
                withTimeout(timeoutMs) { lookUp(metadata) }
            } catch (e: TimeoutCancellationException) {
                Result.Unknown("lookup timed out", retry = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.Unknown("lookup failed: ${e::class.simpleName}: ${e.message}", retry = true)
            }
        val lifetimeMs =
            when (result) {
                is Result.Found -> Long.MAX_VALUE / 2
                is Result.Unknown -> if (result.retry) FAILED_LIFETIME_MS else UNKNOWN_LIFETIME_MS
            }
        remembered[metadata.id] = Remembered(result, nowMs() + lifetimeMs)
        if (result is Result.Found) {
            try {
                store(metadata.id, result.show)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The answer still serves this play; the next run asks again.
            }
        }
        return result
    }

    private suspend fun lookUp(metadata: MediaMetadata): Result {
        var failure: Exception? = null
        try {
            watchShow(metadata.id)?.let { return Result.Found(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e
        }
        val member =
            supervisorScope {
                AdFreeShows
                    .candidatesFor(metadata.title)
                    .flatMap { show -> show.podcastIds.map { show to it } }
                    .map { (show, podcastId) ->
                        async {
                            try {
                                if (episodes(podcastId).any { it.id == metadata.id }) MediaMetadata.Album(podcastId, show.name) else null
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                failure = e
                                null
                            }
                        }
                    }.awaitAll()
                    .firstNotNullOfOrNull { it }
            }
        if (member != null) return Result.Found(member)
        failure?.let { throw it }
        return Result.Unknown("YouTube names no show for it", retry = false)
    }

    /** A show page's episodes, kept for half an hour. Throws when the page cannot be read. */
    suspend fun episodes(podcastId: String): List<EpisodeItem> {
        pages[podcastId]?.takeIf { nowMs() - it.second < PAGE_LIFETIME_MS }?.let { return it.first }
        return showPage(podcastId).also { pages[podcastId] = it to nowMs() }
    }

    companion object {
        private const val PODCAST_PREFIX = "MPSP"

        /** Playback waits for this at most once per episode, so it is short. */
        const val TIMEOUT_MS = 4_000L
        const val FAILED_LIFETIME_MS = 10L * 60 * 1000
        const val UNKNOWN_LIFETIME_MS = 60L * 60 * 1000
        private const val PAGE_LIFETIME_MS = 30L * 60 * 1000
    }
}
