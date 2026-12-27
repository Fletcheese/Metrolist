/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import com.metrolist.innertube.models.AlbumItem
import com.metrolist.innertube.pages.ArtistPage
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneId

/** An album or single on an artist's page. [kind] is the page's own heading: "Albums", "Singles & EPs". */
data class ListedRelease(
    val id: String,
    val title: String,
    val kind: String,
    val year: Int?,
    val thumbnail: String?,
) {
    /** The same release under another id (clean and explicit, say). A single and its album share a title, not a kind. */
    val key get() = "$kind|${title.trim().lowercase()}|${year ?: ""}"
}

/** The releases on [page], one list per heading, in the page's order: newest first, ten at most. */
fun releasesOn(page: ArtistPage): List<List<ListedRelease>> =
    page.sections.mapNotNull { section ->
        section.items
            .filterIsInstance<AlbumItem>()
            .map { ListedRelease(it.id, it.title, section.title, it.year, it.thumbnail) }
            .ifEmpty { null }
    }

/**
 * What is remembered of an artist. [checkedAt] is the last check that worked, 0 if none has yet;
 * [triedAt] also counts those that failed. [known] holds ids and [ListedRelease.key]s.
 */
@Serializable
data class ArtistRecord(
    val checkedAt: Long = 0,
    val triedAt: Long = 0,
    val failures: Int = 0,
    val known: Set<String> = emptySet(),
)

@Serializable
data class ReleaseArtist(val id: String, val name: String)

@Serializable
data class FoundRelease(
    val id: String,
    val title: String,
    val kind: String,
    val year: Int?,
    val thumbnail: String?,
    val artists: List<ReleaseArtist>,
    val foundAt: Long,
    /** Set before the notification is shown, or once he has opened the list. Never cleared. */
    val notified: Boolean = false,
) {
    val key get() = ListedRelease(id, title, kind, year, thumbnail).key
}

/**
 * FletchTunes (row 280): everything the release check remembers. Pure rules, unit-tested
 * (NewReleaseStateTest). A round checks each artist once and is spread over several runs.
 *
 * YouTube gives a release's year, not its date, so "new" means "not on the page when it was last
 * read", with the year as a guard.
 */
@Serializable
data class NewReleaseState(
    val roundStartedAt: Long = 0,
    val roundOpen: Boolean = false,
    /** Runs in a row that YouTube or the network stopped, and when to try again. */
    val stops: Int = 0,
    val retryAt: Long = 0,
    val artists: Map<String, ArtistRecord> = emptyMap(),
    val releases: List<FoundRelease> = emptyList(),
) {
    /** Opens a new round if the last one started a day ago. A clock set back does not hold it up. */
    fun withRound(now: Long, force: Boolean = false): NewReleaseState =
        if (force || now - roundStartedAt >= ROUND_EVERY_MS || roundStartedAt > now) {
            copy(roundStartedAt = now, roundOpen = true)
        } else {
            this
        }

    /** A muted artist starts afresh when unmuted, so what came out meanwhile is not news. */
    fun without(muted: Set<String>): NewReleaseState =
        if (artists.keys.none { it in muted }) this else copy(artists = artists - muted)

    /** The artists this round has still to check, those waiting longest first and those that failed last, within the day's cap. */
    fun due(onList: List<ReleaseArtist>): List<ReleaseArtist> {
        if (!roundOpen) return emptyList()
        val tried = artists.values.count { it.triedAt >= roundStartedAt }
        return onList
            .filter { (artists[it.id]?.triedAt ?: 0L) < roundStartedAt }
            .sortedWith(compareBy({ (artists[it.id]?.failures ?: 0) > 0 }, { artists[it.id]?.checkedAt ?: 0L }))
            .take((MAX_PER_ROUND - tried).coerceAtLeast(0))
    }

    /** What [listed] has that was not there before. Nothing on an artist's first check. */
    fun newIn(artistId: String, listed: List<List<ListedRelease>>): List<ListedRelease> {
        val record = artists[artistId]?.takeIf { it.checkedAt > 0 } ?: return emptyList()
        val oldestYear = yearOf(record.checkedAt - YEAR_GRACE_MS)
        return listed
            .flatMap { section ->
                val lastKnown = section.indexOfLast { it.isIn(record) }
                section.filterIndexed { place, release ->
                    // A full list drops its oldest entries. When one above goes, an old one comes back at the end.
                    val cameBack = section.size >= FULL_SECTION && lastKnown in 0 until place
                    !release.isIn(record) && !cameBack && (release.year == null || release.year >= oldestYear)
                }
            }.distinctBy { it.id }
            .distinctBy { it.key }
    }

    /**
     * A check that worked. [sameAs] says which of the new ones is a release already found through
     * another artist under a different id, as new id to found id.
     */
    fun checked(
        artist: ReleaseArtist,
        listed: List<List<ListedRelease>>,
        now: Long,
        sameAs: Map<String, String> = emptyMap(),
    ): NewReleaseState {
        val found = releases.associateByTo(LinkedHashMap()) { it.id }
        newIn(artist.id, listed).forEach { release ->
            val existing = found[sameAs[release.id] ?: release.id]
            if (existing != null) {
                if (existing.artists.none { it.id == artist.id }) {
                    found[existing.id] = existing.copy(artists = existing.artists + artist)
                }
            } else if (artists.none { (_, record) -> release.id in record.known }) {
                found[release.id] =
                    FoundRelease(release.id, release.title, release.kind, release.year, release.thumbnail, listOf(artist), now)
            }
        }
        val known = artists[artist.id]?.known.orEmpty() + listed.flatten().flatMap { listOf(it.id, it.key) }
        return copy(
            artists = artists + (artist.id to ArtistRecord(checkedAt = now, triedAt = now, known = known)),
            releases = found.values.sortedByDescending { it.foundAt }.take(MAX_RELEASES),
            stops = 0,
            retryAt = 0,
        )
    }

    /** A check that did not work. What was known stays as it was, so the next one still sees what is new. */
    fun failed(artistId: String, now: Long): NewReleaseState {
        val record = artists[artistId] ?: ArtistRecord()
        return copy(artists = artists + (artistId to record.copy(triedAt = now, failures = record.failures + 1)))
    }

    /** YouTube or the network is the trouble, not one artist: wait 30 minutes, then twice as long each time, 12 hours at most. */
    fun stopped(now: Long): NewReleaseState =
        copy(stops = stops + 1, retryAt = now + (FIRST_RETRY_MS shl stops.coerceAtMost(5)).coerceAtMost(LAST_RETRY_MS))

    /** Closes the round if [onList] has nobody left to check. */
    fun closedIfDone(onList: List<ReleaseArtist>): NewReleaseState =
        if (roundOpen && due(onList).isEmpty()) copy(roundOpen = false) else this

    /**
     * What to notify about now: everything not yet notified, once the round is over, or after some
     * hours if it is held up. Not a release only muted artists have, nor one found long ago.
     */
    fun toNotify(muted: Set<String>, now: Long): List<FoundRelease> =
        if (roundOpen && now - roundStartedAt < NOTIFY_ANYWAY_MS) {
            emptyList()
        } else {
            releases.filter { release ->
                !release.notified && now - release.foundAt < STALE_MS && release.artists.any { it.id !in muted }
            }
        }

    fun notified(ids: Set<String>): NewReleaseState =
        copy(releases = releases.map { if (it.id in ids) it.copy(notified = true) else it })

    /** How long to wait before the next run. */
    fun nextRunIn(now: Long): Long =
        when {
            retryAt > now -> retryAt - now
            roundOpen -> BETWEEN_RUNS_MS
            else -> (roundStartedAt + ROUND_EVERY_MS - now).coerceIn(0, ROUND_EVERY_MS)
        }

    private fun ListedRelease.isIn(record: ArtistRecord) = id in record.known || key in record.known

    companion object {
        private const val MINUTE_MS = 60_000L
        private const val HOUR_MS = 60 * MINUTE_MS
        private const val DAY_MS = 24 * HOUR_MS

        const val ROUND_EVERY_MS = DAY_MS
        const val BETWEEN_RUNS_MS = 15 * MINUTE_MS

        /** One request each. Past this many, the rest are first in line the next day. */
        const val MAX_PER_ROUND = 400

        /** An artist's page shows this many of each kind at most. */
        const val FULL_SECTION = 10

        /** A release out in late December can first show in January. */
        private const val YEAR_GRACE_MS = 30 * DAY_MS
        private const val FIRST_RETRY_MS = 30 * MINUTE_MS
        private const val LAST_RETRY_MS = 12 * HOUR_MS
        private const val NOTIFY_ANYWAY_MS = 6 * HOUR_MS
        private const val STALE_MS = 7 * DAY_MS
        private const val MAX_RELEASES = 300

        private fun yearOf(at: Long) = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).year
    }
}
