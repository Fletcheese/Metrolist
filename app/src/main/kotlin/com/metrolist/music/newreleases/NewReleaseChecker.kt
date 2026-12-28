/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import com.metrolist.innertube.models.BrowseEndpoint
import com.metrolist.innertube.pages.ArtistItemsContinuationPage
import com.metrolist.innertube.pages.ArtistItemsPage
import com.metrolist.innertube.pages.ArtistPage
import com.metrolist.innertubex.InnerTubeHttpException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

/**
 * FletchTunes (row 280): one run of the release check. It asks YouTube for one artist's page at a
 * time, with a pause between, until the round is done, [RUN_MS] is up, or something other than one
 * artist goes wrong. Everything it needs comes in from outside, so tests run it whole.
 *
 * The page shows ten releases of each kind. Where there are more, the full list is read every few
 * days, and at once if the page has something new or unclear: it settles what is new, and says what
 * else the artist has out, which tells old music from new ([OldMusic]).
 */
class NewReleaseChecker(
    private val store: NewReleaseStore,
    private val alerts: suspend () -> AlertArtists,
    private val fetch: suspend (artistId: String) -> Result<ArtistPage>,
    /** The ids and names of everyone credited on an album, or null if it cannot be read. */
    private val creditedOn: suspend (albumId: String) -> Set<String>?,
    /** The first part of a full list, and the next ones. */
    private val fetchList: suspend (BrowseEndpoint) -> Result<ArtistItemsPage>,
    private val fetchNext: suspend (continuation: String) -> Result<ArtistItemsContinuationPage>,
    /** The titles of an album's tracks, or null if it cannot be read. */
    private val tracksOf: suspend (albumId: String) -> List<String>?,
    private val librarySongs: suspend (artistId: String) -> List<LibrarySong>,
    private val singles: () -> Boolean,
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
                val hadReleases = store.load().artists[artist.id]?.known.orEmpty().any { !ArtistRecord.isNote(it) }
                val error =
                    result.exceptionOrNull()
                        ?: IllegalStateException("No releases listed, where there were some").takeIf { listed!!.isEmpty() && hadReleases }

                if (error == null) {
                    val read =
                        try {
                            readMore(artist, result.getOrThrow(), listed!!)
                        } catch (e: Stop) {
                            // Not recorded: the next run asks for this artist again.
                            why = nameOf(e.error)
                            break
                        }
                    val sameAs = foundUnderAnotherId(artist, listed, read.lists)
                    val before = store.load().releases
                    val photo = result.getOrThrow().artist.thumbnail
                    store.update(save = false) {
                        it.checked(artist, listed, clock(), sameAs, read.lists, read.withMore, read.leftOut, singles(), photo)
                    }
                    checked++
                    failedInARow = 0
                    if (store.load().releases != before || checked % SAVE_EVERY == 0) save()
                    continue
                }
                if (!isAboutOnePage(error)) {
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

    private class More(val lists: Map<String, List<ListedRelease>>, val withMore: Set<String>, val leftOut: Map<String, LeftOut>)

    private class Stop(val error: Throwable) : Exception()

    private suspend fun readMore(artist: ReleaseArtist, page: ArtistPage, listed: List<List<ListedRelease>>): More {
        val kinds = listed.mapTo(HashSet()) { it.first().kind }
        val more = page.sections.mapNotNull { section -> section.moreEndpoint?.takeIf { section.title in kinds }?.let { section.title to it } }.toMap()
        val lists = LinkedHashMap<String, List<ListedRelease>>()

        suspend fun read(kind: String) {
            fullList(more.getValue(kind), kind)?.let { lists[kind] = it }
        }
        for (kind in more.keys) {
            if (!store.load().fullListDue(artist.id, kind, clock())) continue
            store.update(save = false) { it.copy(fullListsRead = it.fullListsRead + 1) }
            read(kind)
        }
        (store.load().unclearIn(artist.id, listed) intersect more.keys).filter { it !in lists }.forEach { read(it) }

        fun found() = store.load().newIn(artist.id, listed, lists).filter { new -> store.load().releases.none { it.id == new.id } }
        if (found().isNotEmpty()) more.keys.filter { it !in lists }.forEach { read(it) }
        val new = found()
        val firstSeen = store.load().firstSeenIn(artist.id, listed)
        if (new.isEmpty() && firstSeen.isEmpty()) return More(lists, more.keys, emptyMap())

        val others = (listed + lists.values).flatten().distinctBy { it.id }
        val songs = librarySongs(artist.id)
        val leftOut =
            buildMap {
                // These do not alert anyway, so their tracks are not worth a request.
                for (release in firstSeen) OldMusic.byTitle(release, others, songs)?.let { put(release.id, it) }
                for (release in new) {
                    val reason =
                        OldMusic.byTitle(release, others, songs)
                            ?: if (release.single) null else tracks(release.id)?.let { OldMusic.byTracks(release, it, others, songs) }
                    reason?.let { put(release.id, it) }
                }
            }
        return More(lists, more.keys, leftOut)
    }

    private suspend fun tracks(albumId: String): List<String>? {
        pause()
        return tracksOf(albumId).also { currentCoroutineContext().ensureActive() }
    }

    /** Newest first, a hundred at a time, as far as last year or [MAX_PARTS]. Null if this list cannot be read. */
    private suspend fun fullList(endpoint: BrowseEndpoint, kind: String): List<ListedRelease>? {
        pause()
        val first = fetchList(endpoint).orStop() ?: return null
        val list = releasesIn(first.items, kind).toMutableList()
        var next = first.continuation
        var parts = 1
        while (next != null && parts < MAX_PARTS && (list.lastOrNull()?.year ?: 0) >= yearOf(clock()) - 1) {
            pause()
            val part = fetchNext(next).orStop() ?: break
            list += releasesIn(part.items, kind)
            next = part.continuation
            parts++
        }
        return list.distinctBy { it.id }.ifEmpty { null }
    }

    private suspend fun <T> Result<T>.orStop(): T? {
        currentCoroutineContext().ensureActive()
        return getOrElse { if (isAboutOnePage(it)) null else throw Stop(it) }
    }

    /** Marked as notified on disk before it is shown: a crash in between loses a notification, never repeats one. */
    private fun notifyOnce(muted: Set<String>) {
        val releases = store.load().toNotify(muted, clock())
        if (releases.isEmpty() || !canNotify()) return
        if (store.update { it.notified(releases.mapTo(HashSet()) { release -> release.id }, clock(), deviceName) }) {
            releases.filter { singles() || it.single != true }.ifEmpty { null }?.let(notify)
        }
    }

    private fun save(change: (NewReleaseState) -> NewReleaseState = { it }) {
        store.update(change = change)
    }

    /**
     * A song by two artists on the list can be on each one's page under its own id. If a new
     * release has the title, kind and year of one found through someone else, its credits settle it.
     */
    private suspend fun foundUnderAnotherId(
        artist: ReleaseArtist,
        listed: List<List<ListedRelease>>,
        full: Map<String, List<ListedRelease>>,
    ): Map<String, String> {
        val state = store.load()
        return buildMap {
            for (release in state.newIn(artist.id, listed, full) + state.firstSeenIn(artist.id, listed)) {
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

    private fun nameOf(error: Throwable) =
        if (error is InnerTubeHttpException) "HTTP ${error.status.value}" else error.javaClass.simpleName

    companion object {
        /** Android gives a job ten minutes. */
        const val RUN_MS = 7 * 60_000L
        const val MAX_FAILED_IN_A_ROW = 5

        /** Of a full list, a hundred releases each. */
        const val MAX_PARTS = 3
        private const val SAVE_EVERY = 10
    }
}

/** False if YouTube refuses or the network is gone: then the next page would fail too. */
fun isAboutOnePage(error: Throwable): Boolean =
    when (error) {
        is IOException -> false
        is InnerTubeHttpException -> error.status.value == 400 || error.status.value == 404
        else -> true
    }
