/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import com.metrolist.innertube.pages.ArtistPage
import com.metrolist.innertubex.InnerTubeHttpException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

/**
 * FletchTunes (row 280): one run of the release check. It asks YouTube for one artist's page at a
 * time, with a pause between, until the round is done, [RUN_MS] is up, or something other than one
 * artist goes wrong. Everything it needs comes in from outside, so tests run it whole.
 */
class NewReleaseChecker(
    private val store: NewReleaseStore,
    private val alerts: suspend () -> AlertArtists,
    private val fetch: suspend (artistId: String) -> Result<ArtistPage>,
    /** The ids and names of everyone credited on an album, or null if it cannot be read. */
    private val creditedOn: suspend (albumId: String) -> Set<String>?,
    private val pause: suspend () -> Unit,
    private val clock: () -> Long,
    private val canNotify: () -> Boolean,
    private val notify: (List<FoundRelease>) -> Unit,
    /** The server gave out the round and says who alerts, so neither is decided here. */
    private val shared: Boolean = false,
    private val deviceName: String? = null,
) {
    enum class End { ROUND_DONE, TIME_UP, STOPPED, NOT_DUE }

    data class Outcome(val end: End, val checked: Int, val failed: Int, val found: Int, val why: String? = null)

    suspend fun run(force: Boolean = false): Outcome {
        val startedAt = clock()
        val list = alerts()
        val muted = list.artists.filter { it.muted }.mapTo(HashSet()) { it.id }
        val onList = list.artists.filter { it.state == AlertState.ON }.map { ReleaseArtist(it.id, it.artist.name) }
        store.update { state -> state.without(muted).let { if (shared) it else it.withRound(startedAt, force) } }

        var checked = 0
        var failed = 0
        var failedInARow = 0
        val releasesBefore = store.load().releases.size
        var end = if (store.load().roundOpen) End.ROUND_DONE else End.NOT_DUE
        var why: String? = null
        try {
            for ((index, artist) in store.load().due(onList).withIndex()) {
                if (clock() - startedAt >= RUN_MS) {
                    end = End.TIME_UP
                    break
                }
                if (index > 0) pause()
                val result = fetch(artist.id)
                // A cancelled request comes back as a failure. It says nothing about the artist.
                currentCoroutineContext().ensureActive()
                val listed = result.getOrNull()?.let(::releasesOn)
                val hadReleases = store.load().artists[artist.id]?.known.orEmpty().isNotEmpty()
                val error =
                    result.exceptionOrNull()
                        ?: IllegalStateException("No releases listed, where there were some").takeIf { listed!!.isEmpty() && hadReleases }

                if (error == null) {
                    val sameAs = foundUnderAnotherId(artist, listed!!)
                    val before = store.load().releases
                    store.update(save = false) { it.checked(artist, listed, clock(), sameAs) }
                    checked++
                    failedInARow = 0
                    if (store.load().releases != before || checked % SAVE_EVERY == 0) save()
                    continue
                }
                if (!isAboutOneArtist(error)) {
                    why = nameOf(error)
                    break
                }
                store.update(save = false) { it.failed(artist.id, clock()) }
                failed++
                if (++failedInARow >= MAX_FAILED_IN_A_ROW) {
                    why = "$failedInARow in a row: ${nameOf(error)}"
                    break
                }
            }
            if (why != null) {
                end = End.STOPPED
                store.update(save = false) { it.stopped(clock()) }
            }
        } finally {
            // Also when Android stops the run half way: what is done is not asked for again.
            save { it.closedIfDone(onList) }
        }
        if (!shared) notifyOnce(muted)
        return Outcome(end, checked, failed, (store.load().releases.size - releasesBefore).coerceAtLeast(0), why)
    }

    /** Marked as notified on disk before it is shown: a crash in between loses a notification, never repeats one. */
    private fun notifyOnce(muted: Set<String>) {
        val releases = store.load().toNotify(muted, clock())
        if (releases.isEmpty() || !canNotify()) return
        if (store.update { it.notified(releases.mapTo(HashSet()) { release -> release.id }, clock(), deviceName) }) notify(releases)
    }

    private fun save(change: (NewReleaseState) -> NewReleaseState = { it }) {
        store.update(change = change)
    }

    /**
     * A song by two artists on the list can be on each one's page under its own id. If a new
     * release has the title, kind and year of one found through someone else, its credits settle it.
     */
    private suspend fun foundUnderAnotherId(artist: ReleaseArtist, listed: List<List<ListedRelease>>): Map<String, String> {
        val state = store.load()
        return buildMap {
            for (release in state.newIn(artist.id, listed)) {
                val alike =
                    state.releases.filter { found ->
                        found.id != release.id && found.key == release.key && found.artists.none { it.id == artist.id }
                    }
                if (alike.isEmpty()) continue
                pause()
                val credited = creditedOn(release.id) ?: continue
                alike.firstOrNull { found -> found.artists.any { it.id in credited || it.name in credited } }
                    ?.let { put(release.id, it.id) }
            }
        }
    }

    private fun isAboutOneArtist(error: Throwable): Boolean =
        when (error) {
            is IOException -> false
            is InnerTubeHttpException -> error.status.value == 400 || error.status.value == 404
            else -> true
        }

    private fun nameOf(error: Throwable) =
        if (error is InnerTubeHttpException) "HTTP ${error.status.value}" else error.javaClass.simpleName

    companion object {
        /** Android gives a job ten minutes. */
        const val RUN_MS = 7 * 60_000L
        const val MAX_FAILED_IN_A_ROW = 5
        private const val SAVE_EVERY = 10
    }
}
