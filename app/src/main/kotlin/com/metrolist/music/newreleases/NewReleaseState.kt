/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import com.metrolist.innertube.models.AlbumItem
import com.metrolist.innertube.models.YTItem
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
    /** One song (or two), not an EP or album. */
    val single: Boolean = false,
) {
    /** The same release under another id (clean and explicit, say). A single and its album share a title, not a kind. */
    val key get() = "$kind|${title.trim().lowercase()}|${year ?: ""}"
}

/**
 * The releases on [page], one list per heading: ten at most, the artist's main ones before remixes
 * and live albums, so not strictly newest first. The full list behind it is.
 */
fun releasesOn(page: ArtistPage): List<List<ListedRelease>> =
    page.sections.mapNotNull { section -> releasesIn(section.items, section.title).ifEmpty { null } }

fun releasesIn(items: List<YTItem>, kind: String): List<ListedRelease> =
    items.filterIsInstance<AlbumItem>().map {
        ListedRelease(it.id, it.title, kind, it.year, it.thumbnail, single = it.releaseType.equals("Single", ignoreCase = true))
    }

/**
 * What is remembered of an artist. [checkedAt] is the last check that worked, 0 if none has yet;
 * [triedAt] also counts those that failed. [known] holds ids and [ListedRelease.key]s, and for each
 * full list that was read, a note of the day ([fullListReadOn]), and for each heading a note that
 * it was read ([newFrom]): it is all a server of any version has to keep. Of a full list only this
 * year's and last year's are in it, as older ones are never new.
 */
@Serializable
data class ArtistRecord(
    val checkedAt: Long = 0,
    val triedAt: Long = 0,
    val failures: Int = 0,
    val known: Set<String> = emptySet(),
    /** Not on the server yet. */
    val unsent: Boolean = false,
) {
    /** The day the full list under heading [kind] was last read, null if never: then it has nothing new, only things not known yet. */
    fun fullListReadOn(kind: String): Long? =
        known.filter { it.startsWith(FULL + kind + "|") }.maxOfOrNull { it.substringAfterLast('|').toLongOrNull() ?: 0 }

    /**
     * The earliest year of what can be new under heading [kind] of the page, by when that was last
     * read. Null if it never was: YouTube sometimes leaves a heading out, so that it was not there
     * says nothing. Versions before this note kept only the releases, and those name their heading.
     */
    fun newFrom(kind: String): Int? {
        val noted = known.filter { it.startsWith("$HEADING$kind|") }.maxOfOrNull { it.substringAfterLast('|').toIntOrNull() ?: INCOMPLETE }
        if (noted != null) return noted.takeIf { it != INCOMPLETE }
        return yearOf(checkedAt - YEAR_GRACE_MS).takeIf { known.any { it.startsWith("$kind|") } || fullListReadOn(kind) != null }
    }

    /** The headings read so far. */
    val headings: Set<String>
        get() = known.filter { '|' in it }.mapTo(LinkedHashSet()) { it.removePrefix(HEADING).removePrefix(FULL).substringBefore('|') }

    companion object {
        const val FULL = "full list|"
        const val HEADING = "heading|"

        /** In place of the year: there, but not all of it. */
        const val INCOMPLETE = 0

        fun isNote(known: String) = known.startsWith(FULL) || known.startsWith(HEADING)

        /** A release out in late December can first show in January. */
        const val YEAR_GRACE_MS = 30 * 24 * 3_600_000L
    }
}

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
    val foundBy: String? = null,
    /** When and on which device the notification was, 0 if there was none. */
    val notifiedAt: Long = 0,
    val notifiedBy: String? = null,
    /** When he first had it in front of him in the list, opened it, or swiped its notification away. */
    val seenAt: Long = 0,
    val openedAt: Long = 0,
    val dismissedAt: Long = 0,
    /** Not on the server yet, or changed since. */
    val unsent: Boolean = false,
    /** Null if found by a version that did not note it. */
    val single: Boolean? = null,
    /** Old music put up again: kept to be looked at, never alerted. */
    val leftOut: LeftOut? = null,
) {
    val key get() = ListedRelease(id, title, kind, year, thumbnail).key

    /**
     * It was recorded as seen when it was found, so no device alerted: see [NewReleaseState.checked].
     * Told by the times, which every version and the server keep.
     */
    val quiet get() = seenAt > 0 && seenAt == foundAt && notifiedAt == 0L
}

/**
 * FletchTunes (row 280): everything the release check remembers. Pure rules, unit-tested
 * (NewReleaseStateTest). A round checks each artist once and is spread over several runs.
 *
 * YouTube gives a release's year, not its date, so "new" means "not on the page when it was last
 * read", with the year as a guard.
 *
 * That needs an earlier reading to compare with, for each heading of the page by itself: "Albums"
 * may be missing one day and be back the next with ten albums. So:
 *  - An artist's first check only records.
 *  - A heading seen for the first time after that never alerts. What is on it from this year is
 *    listed as found without an alert, as it may be a first album or have been out for months.
 *  - A heading that is missing was not read. It keeps what is known, the next round looks again,
 *    and what came out meanwhile is then new.
 *  - A heading that says it has more than it shows, but shows fewer than ten, came incomplete. It
 *    counts as read once its full list was, or the second time.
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
    /** Full lists read in this round because it was their turn. */
    val fullListsRead: Int = 0,
    /** Artist id -> photo, from the page the check read. Many artists in the library have none. */
    val photos: Map<String, String> = emptyMap(),
) {
    /** Opens a new round if the last one started a day ago. A clock set back does not hold it up. */
    fun withRound(now: Long, force: Boolean = false): NewReleaseState =
        if (force || now - roundStartedAt >= ROUND_EVERY_MS || roundStartedAt > now) {
            copy(roundStartedAt = now, roundOpen = true, fullListsRead = 0)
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

    /**
     * What is there that was not before: on the page ([listed]) and in the [full] lists read this
     * time, by heading. Nothing on an artist's first check, nor from a heading or a full list the first time.
     *
     * An album that is announced has no year yet. It is passed over, and not remembered either, so
     * that it is new on the day it has one: when it is out.
     */
    fun newIn(
        artistId: String,
        listed: List<List<ListedRelease>>,
        full: Map<String, List<ListedRelease>> = emptyMap(),
    ): List<ListedRelease> {
        val record = artists[artistId]?.takeIf { it.checkedAt > 0 } ?: return emptyList()
        val fromFull = full.filterKeys { record.fullListReadOn(it) != null }.values
        return (listed.filter { record.newFrom(it.first().kind) != null } + fromFull)
            .flatMap { section -> record.unknownIn(section).filterNot { it.second }.map { it.first } }
            .distinctBy { it.id }
            .distinctBy { it.key }
    }

    /** What could be new, but is under a heading that was not read before. */
    fun firstSeenIn(artistId: String, listed: List<List<ListedRelease>>): List<ListedRelease> {
        val record = artists[artistId]?.takeIf { it.checkedAt > 0 } ?: return emptyList()
        return listed.filter { record.newFrom(it.first().kind) == null }
            .flatMap { section -> record.unknownIn(section).map { it.first } }
            .distinctBy { it.id }
            .distinctBy { it.key }
    }

    /**
     * Headings where the page has something unknown at its end. A page that shows ten drops others,
     * and when one above goes, an old one comes back at the end; but a new remix is put there too.
     * The full list, which is in order, tells which.
     */
    fun unclearIn(artistId: String, listed: List<List<ListedRelease>>): Set<String> {
        val record = artists[artistId]?.takeIf { it.checkedAt > 0 } ?: return emptySet()
        return listed.filter { section -> record.newFrom(section.first().kind) != null && record.unknownIn(section).any { it.second } }.mapTo(HashSet()) { it.first().kind }
    }

    /** The releases of a year that could be new and not known, each with whether it may only have come back. */
    private fun ArtistRecord.unknownIn(section: List<ListedRelease>): List<Pair<ListedRelease, Boolean>> {
        val oldestYear = section.firstOrNull()?.let { newFrom(it.kind) } ?: yearOf(checkedAt - ArtistRecord.YEAR_GRACE_MS)
        val lastKnown = section.indexOfLast { it.isIn(this) }
        return section.mapIndexedNotNull { place, release ->
            if (release.isIn(this) || release.year == null || release.year < oldestYear) return@mapIndexedNotNull null
            release to (section.size >= FULL_SECTION && lastKnown in 0 until place)
        }
    }

    /** Whether it is the turn of the full list under heading [kind]: every few days, and not too many in one round. */
    fun fullListDue(artistId: String, kind: String, now: Long): Boolean {
        if (fullListsRead >= MAX_FULL_LISTS_PER_ROUND) return false
        val day = artists[artistId]?.fullListReadOn(kind) ?: return true
        return now / DAY_MS - day !in 0 until FULL_LIST_EVERY_DAYS
    }

    /**
     * A check that worked. [sameAs] says which of the new ones is a release already found through
     * another artist under a different id, as new id to found id. [leftOut] says which are old
     * music, by id. Those, those [firstSeenIn] a heading, and singles if he wants none ([singles]),
     * are recorded as if he had seen them: no device alerts about them, now or later. [withMore] are the
     * headings that have a full list.
     */
    fun checked(
        artist: ReleaseArtist,
        listed: List<List<ListedRelease>>,
        now: Long,
        sameAs: Map<String, String> = emptyMap(),
        full: Map<String, List<ListedRelease>> = emptyMap(),
        withMore: Set<String> = emptySet(),
        leftOut: Map<String, LeftOut> = emptyMap(),
        singles: Boolean = true,
        photo: String? = null,
    ): NewReleaseState {
        val found = releases.associateByTo(LinkedHashMap()) { it.id }
        val new = newIn(artist.id, listed, full)
        val firstSeen = firstSeenIn(artist.id, listed).filter { release -> new.none { it.id == release.id } }
        (new + firstSeen).forEach { release ->
            val existing = found[sameAs[release.id] ?: release.id]
            if (existing != null) {
                if (existing.artists.none { it.id == artist.id }) {
                    found[existing.id] = existing.copy(artists = existing.artists + artist, unsent = true)
                }
            } else if (artists.none { (_, record) -> release.id in record.known }) {
                val quiet = release in firstSeen || release.id in leftOut || (release.single && !singles)
                found[release.id] =
                    FoundRelease(
                        release.id, release.title, release.kind, release.year, release.thumbnail, listOf(artist), now,
                        notified = quiet,
                        seenAt = if (quiet) now else 0,
                        unsent = true,
                        single = release.single,
                        leftOut = leftOut[release.id],
                    )
            }
        }
        val before = artists[artist.id]
        // The full list has yet to tell what these are.
        val unclear = unclearIn(artist.id, listed).filterTo(HashSet()) { it in withMore && it !in full }
        val undecided =
            if (unclear.isEmpty() || before == null) {
                emptySet()
            } else {
                listed.filter { it.first().kind in unclear }.flatMapTo(HashSet()) { section -> before.unknownIn(section).filter { it.second }.map { it.first.id } }
            }
        val today = now / DAY_MS
        val kinds = full.keys + before?.known.orEmpty().filter { it.startsWith(ArtistRecord.FULL) }.map { it.removePrefix(ArtistRecord.FULL).substringBeforeLast('|') }
        val complete = listed.filter { it.first().kind !in withMore || it.size >= FULL_SECTION || it.first().kind in full }.map { it.first().kind }
        val onPage = listed.map { it.first().kind }
        val seen = before?.headings.orEmpty()
        val headings =
            (seen + onPage).map { kind ->
                val year =
                    when {
                        kind in complete || (kind in onPage && kind in seen) -> yearOf(now - ArtistRecord.YEAR_GRACE_MS)
                        kind in onPage -> ArtistRecord.INCOMPLETE
                        else -> before?.newFrom(kind) ?: ArtistRecord.INCOMPLETE
                    }
                "${ArtistRecord.HEADING}$kind|$year"
            }
        val notes = headings + kinds.map { kind -> "${ArtistRecord.FULL}$kind|${if (kind in full) today else before?.fullListReadOn(kind) ?: today}" }
        val recent = full.values.map { list -> list.filter { (it.year ?: 0) >= yearOf(now) - 1 } }
        // The server keeps a limited number, the first. What it drops is then at the end of each list, where nothing counts as new.
        val inTurn = (0 until (recent.maxOfOrNull { it.size } ?: 0)).flatMap { place -> recent.mapNotNull { it.getOrNull(place) } }
        val known =
            LinkedHashSet(notes).apply {
                (listed.flatten() + inTurn).filter { it.year != null && it.id !in undecided }.forEach {
                    add(it.id)
                    add(it.key)
                }
                before?.known?.filterNotTo(this) { ArtistRecord.isNote(it) }
            }
        return copy(
            artists = artists + (artist.id to ArtistRecord(checkedAt = now, triedAt = now, known = known, unsent = true)),
            releases = newest(found.values),
            photos = if (photo.isNullOrBlank()) photos else photos + (artist.id to photo),
            stops = 0,
            retryAt = 0,
        )
    }

    /** A check that did not work. What was known stays as it was, so the next one still sees what is new. */
    fun failed(artistId: String, now: Long): NewReleaseState {
        val record = artists[artistId] ?: ArtistRecord()
        return copy(artists = artists + (artistId to record.copy(triedAt = now, failures = record.failures + 1, unsent = true)))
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

    fun notified(ids: Set<String>, now: Long, by: String?): NewReleaseState =
        changed(ids) { it.copy(notified = true, notifiedAt = now, notifiedBy = by) }

    /** He has these in front of him in the list: no notification needed any more. */
    fun seen(ids: Set<String>, now: Long): NewReleaseState =
        changed(ids) { if (it.seenAt > 0) it else it.copy(notified = true, seenAt = now) }

    fun opened(ids: Set<String>, now: Long): NewReleaseState =
        changed(ids) { if (it.openedAt > 0) it else it.copy(notified = true, openedAt = now) }

    fun dismissed(ids: Set<String>, now: Long): NewReleaseState =
        changed(ids) { if (it.dismissedAt > 0) it else it.copy(notified = true, dismissedAt = now) }

    private fun changed(ids: Set<String>, change: (FoundRelease) -> FoundRelease) =
        copy(
            releases =
                releases.map { release ->
                    if (release.id in ids) change(release).let { if (it == release) it else it.copy(unsent = true) } else release
                },
        )

    /** Carries on with the round the server gave out, or starts it. */
    fun inRound(startedAt: Long): NewReleaseState =
        copy(roundStartedAt = startedAt, roundOpen = true, fullListsRead = if (startedAt == roundStartedAt) fullListsRead else 0)

    /** For a server that did not keep these two until now. */
    fun notesUnsent(): NewReleaseState =
        copy(releases = releases.map { if (it.single != null || it.leftOut != null) it.copy(unsent = true) else it })

    /** For a server that has nothing from this device. */
    fun allUnsent(): NewReleaseState =
        copy(
            artists = artists.mapValues { it.value.copy(unsent = true) },
            releases = releases.map { it.copy(unsent = true) },
        )

    /** The server has these now, unless they changed here while they were on their way. */
    fun sent(records: Map<String, ArtistRecord>, finds: List<FoundRelease>): NewReleaseState {
        val sentFinds = finds.associateBy { it.id }
        return copy(
            artists = artists.mapValues { (id, record) -> if (record == records[id]) record.copy(unsent = false) else record },
            releases = releases.map { if (it == sentFinds[it.id]) it.copy(unsent = false) else it },
        )
    }

    /** The server's state over this one. What it does not have yet stays and is sent next time. */
    fun merged(reply: SyncReply): NewReleaseState {
        val records = LinkedHashMap(artists)
        reply.checks.forEach { theirs ->
            val ours = records[theirs.artistId]
            val record = ArtistRecord(theirs.checkedAt, theirs.triedAt, theirs.failures, theirs.known.toCollection(LinkedHashSet()))
            // Never tried means started afresh, because he muted them.
            records[theirs.artistId] = if (ours == null || !ours.unsent || theirs.triedAt == 0L) record else ours.and(record)
        }
        return copy(
            artists = records,
            releases = releases.filterNot { it.id in reply.aliases },
            roundStartedAt = reply.check.round,
            fullListsRead = if (reply.check.round == roundStartedAt) fullListsRead else 0,
            roundOpen = reply.check.open,
        ).withFinds(reply.finds.map { it.found() })
    }

    fun withFinds(finds: List<FoundRelease>): NewReleaseState {
        val all = releases.associateByTo(LinkedHashMap()) { it.id }
        finds.forEach { theirs ->
            val ours = all[theirs.id]
            all[theirs.id] =
                if (ours == null || !ours.unsent) {
                    theirs.copy(single = theirs.single ?: ours?.single, leftOut = theirs.leftOut ?: ours?.leftOut)
                } else {
                    theirs.copy(
                        single = theirs.single ?: ours.single,
                        leftOut = theirs.leftOut ?: ours.leftOut,
                        artists = (theirs.artists + ours.artists).distinctBy { it.id },
                        notified = ours.notified || theirs.notified,
                        notifiedAt = theirs.notifiedAt.orElse(ours.notifiedAt),
                        notifiedBy = theirs.notifiedBy ?: ours.notifiedBy,
                        seenAt = theirs.seenAt.orElse(ours.seenAt),
                        openedAt = theirs.openedAt.orElse(ours.openedAt),
                        dismissedAt = theirs.dismissedAt.orElse(ours.dismissedAt),
                        unsent = true,
                    )
                }
        }
        return copy(releases = newest(all.values))
    }

    private fun ArtistRecord.and(theirs: ArtistRecord): ArtistRecord =
        copy(
            checkedAt = maxOf(checkedAt, theirs.checkedAt),
            triedAt = maxOf(triedAt, theirs.triedAt),
            failures = if (triedAt >= theirs.triedAt) failures else theirs.failures,
            known = known + theirs.known,
        )

    private fun Long.orElse(other: Long) = if (this > 0) this else other

    private fun newest(releases: Collection<FoundRelease>) = releases.sortedByDescending { it.foundAt }.take(MAX_RELEASES)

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

        /** At their turn. Those needed to settle something on the page come on top. */
        const val MAX_FULL_LISTS_PER_ROUND = 60
        const val FULL_LIST_EVERY_DAYS = 3

        /** An artist's page shows this many of each kind at most. */
        const val FULL_SECTION = 10

        private const val FIRST_RETRY_MS = 30 * MINUTE_MS
        private const val LAST_RETRY_MS = 12 * HOUR_MS
        private const val NOTIFY_ANYWAY_MS = 6 * HOUR_MS
        private const val STALE_MS = 7 * DAY_MS
        /** As many as the server keeps. */
        private const val MAX_RELEASES = 1000
    }
}

internal fun yearOf(at: Long) = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).year

fun ArtistRecord.shared(artistId: String) = SharedRecord(artistId, checkedAt, triedAt, failures, known.toList())

fun FoundRelease.shared() =
    SharedFind(
        id, title, kind, year, thumbnail, artists, foundAt,
        // One an older version told him about has no time.
        notifiedAt = if (notified && seenAt == 0L && openedAt == 0L && dismissedAt == 0L && notifiedAt == 0L) foundAt else notifiedAt,
        seenAt = seenAt,
        openedAt = openedAt,
        dismissedAt = dismissedAt,
        single = single,
        leftOut = leftOut?.name?.lowercase(),
    )

fun SharedFind.found() =
    FoundRelease(
        id, title, kind, year, thumbnail, artists, foundAt,
        notified = maxOf(notifiedAt, seenAt, openedAt, dismissedAt) > 0,
        foundBy = foundBy,
        notifiedAt = notifiedAt,
        notifiedBy = notifiedBy,
        seenAt = seenAt,
        openedAt = openedAt,
        dismissedAt = dismissedAt,
        single = single,
        leftOut = LeftOut.entries.firstOrNull { it.name.equals(leftOut, ignoreCase = true) },
    )
