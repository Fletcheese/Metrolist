/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What he chose for an artist himself. [AUTO] leaves it to the reasons. */
@Serializable
enum class Choice {
    @SerialName("auto")
    AUTO,

    @SerialName("always")
    ALWAYS,

    @SerialName("muted")
    MUTED,
}

/**
 * Whole albums of an artist that he likes: [liked] have the heart, [whole] have not, but every
 * song of them is in the playlist. The names are the first few.
 */
@Serializable
data class ArtistAlbums(
    val liked: Int = 0,
    val whole: Int = 0,
    val likedNames: List<String> = emptyList(),
    val wholeNames: List<String> = emptyList(),
) {
    val any get() = liked > 0 || whole > 0

    /** The most of each, as the server combines devices. */
    fun or(other: ArtistAlbums): ArtistAlbums {
        val liker = if (other.liked > liked) other else this
        val holder = if (other.whole > whole) other else this
        return ArtistAlbums(liker.liked, holder.whole, liker.likedNames, holder.wholeNames)
    }

    companion object {
        const val MAX_NAMES = 5
    }
}

/** An artist as the server has them: his choice, and the reasons all his devices gave, combined. */
@Serializable
data class ListArtist(
    val id: String,
    val name: String,
    val thumbnail: String? = null,
    val podcast: Boolean = false,
    val choice: Choice = Choice.AUTO,
    /** 0 if he never chose. */
    val choiceAt: Long = 0,
    val choiceBy: String? = null,
    val followed: Boolean = false,
    val songs: Int = 0,
    /** The id of the device whose count this is. */
    val reasonsBy: String? = null,
    val albums: ArtistAlbums = ArtistAlbums(),
)

@Serializable
data class ListDevice(
    val id: String,
    val name: String,
    val lastSeenAt: Long = 0,
    val canNotify: Boolean = false,
    val reportedAt: Long = 0,
    val playlist: String? = null,
)

@Serializable
data class ListSettings(
    val minSongs: Int = ArtistAlert.MIN_SONGS,
    val alertDevice: String? = null,
    /** Null from a server of before there was this setting. */
    val singles: Boolean? = null,
)

/** The day's check, across all devices. */
@Serializable
data class ListCheck(
    val round: Long = 0,
    val open: Boolean = false,
    val holder: String? = null,
    val holderName: String? = null,
    val leaseUntil: Long = 0,
    val finishedAt: Long = 0,
    val finishedBy: String? = null,
)

/** A change he made here. It stays in the outbox until the server has it, for good if there is none. */
@Serializable
data class ListChange(
    val id: String,
    val kind: String,
    val value: String,
    val changedAt: Long,
    val artistId: String? = null,
    val artistName: String? = null,
    /** From the settings of before there was a list: it has no date, and only fills a gap. */
    val imported: Boolean = false,
) {
    companion object {
        const val CHOICE = "choice"
        const val MIN_SONGS = "minSongs"
        const val ALERT_DEVICE = "alertDevice"
        const val SINGLES = "singles"
        const val ON = "on"
        const val OFF = "off"
    }
}

/** A change from any device. [applied] is false for one that arrived after a newer one had been made. */
@Serializable
data class PastChange(
    val id: String,
    val at: Long,
    val device: String,
    val kind: String,
    val artistId: String? = null,
    val artistName: String? = null,
    val from: String? = null,
    val to: String? = null,
    val applied: Boolean = true,
    val imported: Boolean = false,
)

/**
 * FletchTunes (row 280): this device's copy of the shared list. [artists], [settings], [devices],
 * [check] and [history] are the server's; [outbox] is what he changed here since, and is laid
 * over them, so the list works the same offline and without a server. Pure rules, unit-tested.
 */
@Serializable
data class ReleaseList(
    val deviceId: String = "",
    val cursor: Long = 0,
    /** The server's clock less this device's. */
    val clockOffset: Long = 0,
    val artists: Map<String, ListArtist> = emptyMap(),
    val settings: ListSettings = ListSettings(),
    val check: ListCheck = ListCheck(),
    val devices: List<ListDevice> = emptyList(),
    val history: List<PastChange> = emptyList(),
    val outbox: List<ListChange> = emptyList(),
    /** The last library report the server took. */
    val reportHash: Int = 0,
    val reportedAt: Long = 0,
    /** An alert asked for and not yet answered: asking again under the same id gives the same releases. */
    val alertClaim: String? = null,
    val syncedAt: Long = 0,
    /** Why the last sync did not work, null if it did or there is nothing to sync with. */
    val problem: String? = null,
    /** There is no server to share with now: no token, sync turned off, or one that does not know this list. */
    val alone: Boolean = false,
    /** The settings' own copy of the choices, as last written. See [NewReleases]. */
    val mirrored: String? = null,
) {
    val isShared get() = cursor > 0 && !alone

    val minSongs: Int by lazy { latest(ListChange.MIN_SONGS)?.toIntOrNull() ?: settings.minSongs }

    val alertDevice: String? by lazy { latest(ListChange.ALERT_DEVICE) ?: settings.alertDevice }

    /** Whether singles alert. If not, they are still recorded. */
    val singles: Boolean by lazy { latest(ListChange.SINGLES)?.let { it != ListChange.OFF } ?: settings.singles ?: true }

    /** What the server can take now. One that does not know a kind of change refuses the whole request. */
    val sendable: List<ListChange> by lazy {
        outbox.filter {
            (it.artistId == null || ReleaseListSync.ID.matches(it.artistId)) && (it.kind != ListChange.SINGLES || settings.singles != null)
        }
    }

    /** The choices he made, by artist. One set back to automatic is in here too; one never made is not. */
    val choices: Map<String, Choice> by lazy {
        buildMap {
            val changes = outbox.filter { it.kind == ListChange.CHOICE && it.artistId != null }
            changes.filter { it.imported }.forEach { put(it.artistId!!, choiceOf(it.value)) }
            artists.values.filter { it.choiceAt > 0 }.forEach { put(it.id, it.choice) }
            changes.filterNot { it.imported }.forEach { put(it.artistId!!, choiceOf(it.value)) }
        }
    }

    /** The names of all artists here, including those only a waiting change knows. */
    val names: Map<String, String> by lazy {
        outbox.filter { it.artistId != null }.associate { it.artistId!! to (it.artistName ?: it.artistId) } + artists.mapValues { it.value.name }
    }

    fun device(id: String?): ListDevice? = devices.firstOrNull { it.id == id }

    /** What was changed about an artist, newest first. [thisDevice] made those still waiting here. */
    fun changesOf(artistId: String, thisDevice: String): List<PastChange> =
        (
            history.filter { it.artistId == artistId } +
                outbox.filter { it.artistId == artistId }.map {
                    PastChange(it.id, it.changedAt, thisDevice, it.kind, artistId, it.artistName, to = it.value, imported = it.imported)
                }
        ).distinctBy { it.id }.sortedByDescending { it.at }

    fun changed(change: ListChange): ReleaseList {
        val all = outbox + change
        // Without a server nothing leaves the outbox. Past this many, those replaced by a newer one go.
        if (all.size <= MAX_OUTBOX) return copy(outbox = all)
        val last = all.associateBy { it.kind to it.artistId }.values.toHashSet()
        return copy(outbox = all.filter { it in last })
    }

    /** What the settings of an older version hold, for artists he has made no choice about here. */
    fun withImported(muted: Map<String, String>, added: Map<String, String>, now: Long, newId: () -> String): ReleaseList {
        fun changes(names: Map<String, String>, choice: String) =
            names.filterKeys { it !in choices }.map { (id, name) ->
                ListChange(newId(), ListChange.CHOICE, choice, now, id, name, imported = true)
            }
        return copy(outbox = outbox + changes(muted, "muted") + changes(added - muted.keys, "always"))
    }

    /** Takes in a [reply] to the request that sent [sent] and, if [reportSent] is not null, a report with that hash. */
    fun synced(reply: SyncReply, sent: List<ListChange>, reportSent: Int?, deviceNow: Long, newId: () -> String): ReleaseList {
        val ids = sent.mapTo(HashSet()) { it.id }
        val lost =
            // The server started afresh and has none of what it told us before: his choices go back up.
            if (reply.full && cursor > 0) {
                artists.values.filter { it.choice != Choice.AUTO && it.id !in reply.artistIds }.map {
                    ListChange(newId(), ListChange.CHOICE, it.choice.wire, deviceNow, it.id, it.name, imported = true)
                }
            } else {
                emptyList()
            }
        return copy(
            cursor = reply.cursor,
            clockOffset = reply.serverTime - deviceNow,
            artists = (if (reply.full) emptyMap() else artists) + reply.artists.associateBy { it.id },
            settings = reply.settings,
            check = reply.check,
            devices = reply.devices,
            history =
                ((if (reply.full) emptyList() else history) + reply.history)
                    .associateBy { it.id }.values
                    .sortedByDescending { it.at }
                    .take(MAX_HISTORY),
            outbox = lost + outbox.filterNot { it.id in ids },
            reportHash = if (reply.report != null && reportSent != null) reportSent else reportHash,
            reportedAt = if (reply.report != null && reportSent != null) deviceNow else reportedAt,
            syncedAt = deviceNow,
            problem = null,
            alone = false,
        )
    }

    /** What is wrong with where alerts go, if anything is. */
    fun alertTrouble(): AlertTrouble? {
        if (!isShared) return null
        val device = device(alertDevice) ?: return AlertTrouble.NoDevice
        val now = devices.maxOf { it.lastSeenAt }
        val quietDays = ((now - device.lastSeenAt) / DAY_MS).toInt()
        return when {
            quietDays >= QUIET_DAYS -> AlertTrouble.Quiet(device, quietDays)
            !device.canNotify -> AlertTrouble.NotAllowed(device)
            else -> null
        }
    }

    private fun latest(kind: String): String? = outbox.lastOrNull { it.kind == kind }?.value

    companion object {
        const val MAX_SONGS_NEEDED = 20
        const val QUIET_DAYS = 3
        private const val DAY_MS = 24 * 3_600_000L
        private const val MAX_OUTBOX = 500
        private const val MAX_HISTORY = 2000

        private fun choiceOf(value: String) = Choice.entries.firstOrNull { it.wire == value } ?: Choice.AUTO
    }
}

val Choice.wire get() = name.lowercase()

sealed interface AlertTrouble {
    /** No device can alert yet, or the one that did is no longer known. */
    data object NoDevice : AlertTrouble

    data class Quiet(val device: ListDevice, val days: Int) : AlertTrouble

    data class NotAllowed(val device: ListDevice) : AlertTrouble
}

/** What this device's own library says about an artist. */
@Serializable
data class ReportedArtist(
    val id: String,
    val name: String,
    val thumbnail: String?,
    val podcast: Boolean,
    val followed: Boolean,
    val songs: Int,
    val albums: ArtistAlbums = ArtistAlbums(),
)

@Serializable
data class LibraryReport(val playlist: String?, val artists: List<ReportedArtist>)
