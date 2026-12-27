/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import com.metrolist.music.playback.queue.sync.QueueSyncException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import java.io.IOException
import java.util.UUID

/**
 * FletchTunes (row 280): keeps this device's list, what the check knows and what it found the same
 * as the server's. Each sync sends what is new here and takes in what is new there.
 */
class ReleaseListSync(
    private val known: NewReleaseStore,
    private val list: ReleaseListStore,
    /** Null without a sync token, or with sync turned off. */
    private val api: suspend () -> ReleaseListApi?,
    private val deviceName: () -> String,
    private val canNotify: () -> Boolean,
    /** What this device's library says now. */
    private val library: suspend () -> LibraryReport,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    enum class Mode {
        /** There is no shared list to use: this device works on its own, as before there was one. */
        LOCAL,
        SHARED,

        /** There is one, but not now. Nothing is checked or alerted, as another device may do it. */
        UNREACHABLE,
    }

    private val syncing = Mutex()
    private val alerting = Mutex()

    /** The server's time, as well as this device knows it. */
    fun now(): Long = clock() + list.load().clockOffset

    suspend fun sync(): Mode =
        syncing.withLock {
            reach { api ->
                if (list.load().cursor == 0L) known.update { it.allUnsent() }
                var report = reportDue()
                // A few rounds at most: a long list goes up a hundred at a time.
                repeat(MAX_CALLS) {
                    val before = list.load()
                    val changes = before.sendable.take(BATCH)
                    val records = known.load().artists.filter { it.value.unsent && ID.matches(it.key) }.entries.take(BATCH)
                    val finds = known.load().releases.filter { it.unsent }.take(BATCH)
                    val sentAt = clock()
                    val reply =
                        api.sync(
                            SyncRequest(
                                device = thisDevice(),
                                since = before.cursor,
                                sentAt = sentAt,
                                changes = changes,
                                report = report,
                                checks = records.map { it.value.shared(it.key) },
                                finds = finds.map { it.shared() },
                            ),
                        )
                    val startedAfresh = reply.full && before.cursor > 0
                    // The cursor is saved last: if the app stops in between, the same comes again.
                    val saved =
                        known.update { state ->
                            state.sent(records.associate { it.key to it.value }, finds)
                                .let { if (startedAfresh) it.allUnsent() else it }
                                .merged(reply)
                                .let { if (before.settings.singles == null && reply.settings.singles != null) it.notesUnsent() else it }
                        } && list.update { it.synced(reply, changes, report?.hashCode(), clock(), newId) }
                    if (!saved) throw IOException("Could not save")
                    report = if (startedAfresh) library().takeIf { it.artists.isNotEmpty() } else null
                    val more =
                        startedAfresh || list.load().sendable.isNotEmpty() ||
                            known.load().let { state -> state.releases.any { it.unsent } || state.artists.any { it.value.unsent && ID.matches(it.key) } }
                    if (!more) return@reach
                }
            }
        }

    /** Asks to do the day's check. Null if the server could not be asked. */
    suspend fun claimCheck(force: Boolean): CheckReply? = ask { it.check(CheckRequest(thisDevice(), "claim", force = force)) }

    suspend fun finishCheck(round: Long): Boolean =
        ask { it.check(CheckRequest(thisDevice(), "finish", round = round)) }?.finished == true

    /**
     * What this device is to alert about, already marked as alerted on the server and on disk: a
     * crash in between loses an alert, never repeats one.
     */
    suspend fun claimAlerts(): List<FoundRelease> = alerting.withLock { claimedAlerts() }

    private suspend fun claimedAlerts(): List<FoundRelease> {
        if (!canNotify() || list.load().let { it.alertDevice != it.deviceId }) return emptyList()
        // On disk before it is asked, so that a reply that gets lost can be asked for again.
        val claim = list.load().alertClaim ?: newId()
        if (!list.update { it.copy(alertClaim = claim) }) return emptyList()
        val reply = ask { it.alerts(AlertsRequest(thisDevice(), claim)) } ?: return emptyList()
        val finds = reply.finds.map { it.found() }
        val saved = known.update { it.withFinds(finds) } && list.update { it.copy(alertClaim = null) }
        val singles = list.load().singles
        // From the store: a server of before may not say what is a single.
        val told = finds.mapNotNull { find -> known.load().releases.firstOrNull { it.id == find.id } }
        return if (saved) told.filter { it.seenAt == 0L && it.openedAt == 0L && it.leftOut == null && (singles || it.single != true) } else emptyList()
    }

    private suspend fun <A : Any> ask(call: suspend (ReleaseListApi) -> A): A? {
        var answer: A? = null
        reach { answer = call(it) }
        return answer
    }

    private suspend fun reach(calls: suspend (ReleaseListApi) -> Unit): Mode {
        val api = api()
        if (list.load().deviceId.isEmpty()) list.update { it.copy(deviceId = newId()) }
        val problem =
            try {
                if (api != null) {
                    calls(api)
                    return Mode.SHARED
                }
                null
            } catch (_: NoReleaseListException) {
                null
            } catch (e: QueueSyncException) {
                // Perhaps an earlier version was put back, which takes no singles setting: hold that until it says it does.
                if (e.message == "HTTP 400") list.update { it.copy(settings = it.settings.copy(singles = null)) }
                e.message
            } catch (e: IOException) {
                e.javaClass.simpleName
            } catch (e: SerializationException) {
                e.javaClass.simpleName
            }
        val alone = problem == null
        if (list.load().let { it.problem != problem || it.alone != alone }) list.update { it.copy(problem = problem, alone = alone) }
        return if (alone) Mode.LOCAL else Mode.UNREACHABLE
    }

    private fun thisDevice() = ThisDevice(list.load().deviceId, deviceName(), canNotify())

    /** An empty library is not sent: it is one that has not loaded, or a new phone's. */
    private suspend fun reportDue(): LibraryReport? {
        val report = library().takeIf { it.artists.isNotEmpty() } ?: return null
        val sent = list.load()
        val age = clock() - sent.reportedAt
        return report.takeIf { it.hashCode() != sent.reportHash || age !in 0 until REPORT_EVERY_MS }
    }

    companion object {
        /** What the server takes as an id. Anything else (there should be none) stays on this device. */
        val ID = Regex("[A-Za-z0-9._-]{1,128}")
        private const val BATCH = 100
        private const val MAX_CALLS = 40
        private const val REPORT_EVERY_MS = 20 * 3_600_000L
    }
}
