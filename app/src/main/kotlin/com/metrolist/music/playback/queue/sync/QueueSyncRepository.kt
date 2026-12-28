/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queue.sync

import android.os.SystemClock
import com.metrolist.music.logging.AppLog
import com.metrolist.music.logging.SyncRun
import android.content.Context
import com.metrolist.music.constants.DEFAULT_QUEUE_SYNC_URL
import com.metrolist.music.constants.QueueSyncCursorKey
import com.metrolist.music.constants.QueueSyncEnabledKey
import com.metrolist.music.constants.QueueSyncLastSuccessKey
import com.metrolist.music.constants.QueueSyncStatusKey
import com.metrolist.music.constants.QueueSyncTokenKey
import com.metrolist.music.constants.QueueSyncUrlKey
import com.metrolist.music.db.entities.QueueSyncEntity
import com.metrolist.music.di.ApplicationScope
import com.metrolist.music.playback.queue.PodcastQueue
import com.metrolist.music.playback.queue.QueueBoard
import com.metrolist.music.playback.queue.SingleSongs
import com.metrolist.music.utils.EpisodeMarks
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.get
import com.metrolist.music.utils.safeDataStoreEdit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject
import javax.inject.Singleton

/** Two devices both changed [queueId] since they last agreed. The user picks which copy wins. */
data class SyncConflict(
    val queueId: String,
    val title: String,
    val remote: RemoteQueue,
    val localDeleted: Boolean,
)

/**
 * FletchTunes queue sync: keeps every queue the same on all of the user's devices through the
 * `fletchtunes-sync` Worker. Local Room stays the source of truth for playback, and nothing here
 * ever waits on the network on the main thread or blocks playback; a failed sync is retried.
 *
 * One worker coroutine runs every sync, so two never overlap. It runs when:
 *  - the app comes to the foreground, and every [PERIOD_MS] while it stays there;
 *  - a queue's content is edited ([EDIT_DELAY_MS] later, so a burst of edits is one sync);
 *  - playback pauses or the queue switches ([FLUSH_DELAY_MS] later);
 *  - the app goes to the background, and on "Sync now";
 *  - after a failure, backing off from [RETRY_MIN_MS] to [RETRY_MAX_MS].
 * Position updates during playback are saved locally every 10 s and only sent on those triggers.
 * In the background each scheduled sync is also backed by an allow-while-idle alarm
 * ([QueueSyncAlarm]), so it still runs on time, with network, while the phone dozes.
 *
 * Each sync pulls what changed on the server since the last one, then for every queue applies
 * [decideContent] and [decidePlayback]. See QueueSyncMerge.kt for the rules.
 */
@Singleton
class QueueSyncRepository @Inject constructor(
    private val queueBoard: QueueBoard,
    @ApplicationContext private val context: Context,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val _conflicts = MutableStateFlow<List<SyncConflict>>(emptyList())
    val conflicts: StateFlow<List<SyncConflict>> = _conflicts.asStateFlow()

    private val client by lazy { QueueSyncApi.defaultClient() }
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val lock = Any()
    private var dueAt = Long.MAX_VALUE
    private var dueWhy = ""
    private var run = SyncRun("", 0, SystemClock::elapsedRealtime)
    @Volatile private var foreground = false
    @Volatile private var syncing = false
    /** Counts finished sync attempts, so an alarm can wait for the one it started. */
    private val attempts = MutableStateFlow(0L)
    private var failures = 0

    private enum class Choice { LOCAL, REMOTE }
    private val resolutions = mutableMapOf<String, Pair<SyncConflict, Choice>>()

    private sealed interface Outcome {
        data object Done : Outcome
        /** Not settled this time (the queue is playing here, say); pull it again next sync. */
        data object Deferred : Outcome
        data class Conflicted(val conflict: SyncConflict) : Outcome
    }

    init {
        scope.launch(Dispatchers.IO) { runLoop() }
        scope.launch {
            queueBoard.syncNudges.collect { nudge ->
                if (nudge == QueueBoard.SyncNudge.CONTENT) schedule(EDIT_DELAY_MS, "edit") else schedule(FLUSH_DELAY_MS, "place")
            }
        }
    }

    fun onForeground() {
        foreground = true
        schedule(0, "opened")
    }

    fun onBackground() {
        foreground = false
        schedule(0, "left")
    }

    fun syncNow() = schedule(0, "asked")

    fun keepLocal(conflict: SyncConflict) = resolve(conflict, Choice.LOCAL)

    fun keepRemote(conflict: SyncConflict) = resolve(conflict, Choice.REMOTE)

    private fun resolve(conflict: SyncConflict, choice: Choice) {
        synchronized(lock) { resolutions[conflict.queueId] = conflict to choice }
        _conflicts.value = _conflicts.value.filterNot { it.queueId == conflict.queueId }
        schedule(0, "settled")
    }

    private fun schedule(delayMs: Long, why: String) {
        val due =
            synchronized(lock) {
                val asked = System.currentTimeMillis() + delayMs
                if (asked < dueAt) {
                    dueAt = asked
                    dueWhy = why
                }
                dueAt
            }
        wake.trySend(Unit)
        // In the background the coroutine timer can't be trusted (Doze stops it and blocks the
        // network), so an allow-while-idle alarm backs it up. See QueueSyncAlarm.
        if (!foreground) QueueSyncAlarm.set(context, due)
    }

    /**
     * Called by [QueueSyncAlarmReceiver]: runs the sync that is due now, inside the alarm's short
     * network window, and returns once it has finished (or after [ALARM_WINDOW_MS]).
     */
    suspend fun runDueFromAlarm() {
        val pending = synchronized(lock) { dueAt != Long.MAX_VALUE }
        if (!pending && !syncing) return
        val before = attempts.value
        Timber.tag(TAG).d("Alarm: running the due sync (pending=$pending, syncing=$syncing)")
        if (pending) {
            synchronized(lock) { dueAt = minOf(dueAt, System.currentTimeMillis()) }
            wake.trySend(Unit)
        }
        withTimeoutOrNull(ALARM_WINDOW_MS) { attempts.first { it > before } }
    }

    private suspend fun runLoop() {
        while (true) {
            val wait = synchronized(lock) { dueAt } .let { if (it == Long.MAX_VALUE) null else it - System.currentTimeMillis() }
            when {
                wait == null -> wake.receive()
                wait > 0 -> withTimeoutOrNull(wait) { wake.receive() }
                else -> {
                    synchronized(lock) {
                        run = SyncRun(dueWhy, -wait, SystemClock::elapsedRealtime)
                        dueAt = Long.MAX_VALUE
                    }
                    syncing = true
                    var error: Exception? = null
                    val ok = try {
                        syncOnce()
                    } catch (e: Exception) {
                        error = e
                        Timber.tag(TAG).w(e, "Queue sync failed")
                        setStatus("Failed: ${e.message ?: e.javaClass.simpleName}")
                        false
                    } finally {
                        syncing = false
                    }
                    run.fields(ok, error)?.let { AppLog.event("sync.run", *it.toTypedArray()) }
                    attempts.value++
                    if (ok) {
                        failures = 0
                        if (foreground) schedule(PERIOD_MS, "period")
                    } else {
                        failures++
                        if (foreground || failures <= BACKGROUND_RETRIES) {
                            val first = if (foreground) RETRY_MIN_MS else BACKGROUND_RETRY_MIN_MS
                            schedule(minOf(first shl minOf(failures - 1, 10), RETRY_MAX_MS), "retry")
                        }
                    }
                }
            }
        }
    }

    /** One full sync. False if it failed and should be retried; true if done or switched off. */
    private suspend fun syncOnce(): Boolean {
        val store = context.dataStore
        val token = store.get(QueueSyncTokenKey, "").trim()
        val url = store.get(QueueSyncUrlKey, DEFAULT_QUEUE_SYNC_URL).trim().ifEmpty { DEFAULT_QUEUE_SYNC_URL }
        if (!store.get(QueueSyncEnabledKey, true)) {
            setStatus("Off")
            return true
        }
        if (token.isEmpty()) {
            setStatus("Not set up: paste the sync token")
            return true
        }
        val api = QueueSyncApi(url, token, client)
        val device = syncDeviceName(context)

        val chosen = synchronized(lock) { resolutions.values.toList().also { resolutions.clear() } }
        for ((conflict, choice) in chosen) {
            when (choice) {
                Choice.LOCAL -> {
                    val state = queueBoard.syncState(conflict.queueId)
                    if (state?.deleted == true) pushDelete(api, conflict.queueId, state, force = true)
                    else pushContent(api, conflict.queueId, force = true, device = device)
                }
                Choice.REMOTE -> queueBoard.applyRemote(conflict.remote, force = true)
            }
        }

        val cursor = store.get(QueueSyncCursorKey, 0L)
        val pulled = api.list(if (cursor > 0) maxOf(cursor - CURSOR_OVERLAP_MS, 0L) else 0L)
        run.pulled = pulled.queues.size
        val remotes = pulled.queues.associateBy { it.id }
        val (localIds, states) = queueBoard.syncSnapshot()

        var nextCursor = pulled.serverTime
        val conflicts = mutableListOf<SyncConflict>()
        for (id in localIds + states.keys + remotes.keys) {
            val remote = remotes[id]
            val outcome = try {
                syncQueue(api, id, id in localIds, states[id], remote, device)
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                // One bad queue must not stop the others syncing.
                Timber.tag(TAG).e(e, "Sync of queue $id failed")
                Outcome.Deferred
            }
            if (outcome != Outcome.Done && remote != null) nextCursor = minOf(nextCursor, remote.serverUpdatedAt - 1)
            if (outcome is Outcome.Conflicted) conflicts += outcome.conflict
            if (outcome == Outcome.Deferred) run.deferred++
        }
        _conflicts.value = conflicts
        run.conflicts = conflicts.size

        context.safeDataStoreEdit {
            it[QueueSyncCursorKey] = nextCursor
            it[QueueSyncLastSuccessKey] = System.currentTimeMillis()
        }
        val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())
        setStatus(
            buildString {
                append("Synced at $time")
                if (conflicts.isNotEmpty()) append(", ${conflicts.size} conflict${if (conflicts.size == 1) "" else "s"} to settle")
            },
        )
        Timber.tag(TAG).d("Synced: ${pulled.queues.size} pulled, ${localIds.size} local, ${conflicts.size} conflicts")
        return true
    }

    private suspend fun syncQueue(
        api: QueueSyncApi,
        id: String,
        localExists: Boolean,
        state: QueueSyncEntity?,
        remote: RemoteQueue?,
        device: String,
    ): Outcome {
        remote?.content?.episodeMarks?.let { EpisodeMarks.merge(it) }
        val localHash = if (localExists) queueBoard.localContentHash(id) else null
        when (val decision = decideContent(localHash, state, remote)) {
            ContentDecision.None -> Unit
            ContentDecision.Push -> {
                val outcome = pushContent(api, id, force = false, device = device)
                if (outcome != Outcome.Done) return outcome
            }
            ContentDecision.PushDelete -> return pushDelete(api, id, state ?: QueueSyncEntity(queueId = id, deleted = true), force = false)
            is ContentDecision.ApplyRemote -> {
                if (queueBoard.isLoadedInPlayer(id) && queueBoard.playerPlaying) {
                    // Playing here (row 195): songs taken out elsewhere come out live, and the
                    // song playing carries on; any other change waits until playback pauses.
                    val content = decision.remote.content ?: return Outcome.Deferred
                    val index = queueBoard.liveApplyIndex(id, content) ?: return Outcome.Deferred
                    return if (queueBoard.applyRemote(decision.remote, livePlayingIndex = index)) applied() else Outcome.Deferred
                }
                return if (queueBoard.applyRemote(decision.remote)) applied() else Outcome.Deferred
            }
            is ContentDecision.Adopt -> adopt(id, decision.remote, localHash)
            is ContentDecision.Conflict -> {
                if (!isAutoMerge(id, state, decision.remote)) {
                    return settlePlayedDrops(api, id, decision.remote, device)
                        ?: settleAppends(api, id, state, decision.remote, device)
                        ?: Outcome.Conflicted(conflictFor(id, decision.remote, state))
                }
                val outcome = mergeQueue(api, id, decision.remote, device)
                if (outcome != Outcome.Done) return outcome
            }
        }

        val fresh = queueBoard.syncState(id)
        when (decidePlayback(queueBoard.exportPlayback(id) != null, fresh, remote)) {
            PlaybackDecision.None -> Unit
            PlaybackDecision.ApplyRemote -> {
                // Playing here: this device's position is the live one and goes up next time.
                if (!(queueBoard.isLoadedInPlayer(id) && queueBoard.playerPlaying)) {
                    queueBoard.applyRemotePlayback(remote!!)
                    applied()
                }
            }
            PlaybackDecision.Push -> pushPlayback(api, id, fresh!!, device)
        }
        return Outcome.Done
    }

    private fun applied(): Outcome {
        run.applied++
        return Outcome.Done
    }

    private suspend fun pushContent(api: QueueSyncApi, id: String, force: Boolean, device: String): Outcome {
        val (content, hash, playback) = queueBoard.exportForSync(id) ?: return Outcome.Done
        val state = queueBoard.syncState(id) ?: QueueSyncEntity(queueId = id)
        val playbackAt = maxOf(state.playbackAt, 1L)
        val body = PutBody(
            baseRev = state.baseRev,
            force = force.takeIf { it },
            content = content,
            editedAt = state.editedAt.takeIf { it > 0 } ?: System.currentTimeMillis(),
            editedBy = state.editedBy ?: device,
            playback = playback,
            playbackAt = playbackAt,
            playbackBy = device,
        )
        return when (val result = api.put(id, body).also { run.sent++ }) {
            is PutResult.Ok -> {
                queueBoard.updateSyncState(id) {
                    it.copy(
                        baseRev = result.queue.rev,
                        syncedHash = hash,
                        localHash = it.localHash ?: hash,
                        editedAt = body.editedAt!!,
                        editedBy = body.editedBy,
                        playbackSyncedAt = maxOf(it.playbackSyncedAt, playbackAt),
                    )
                }
                Outcome.Done
            }
            is PutResult.Conflict -> {
                val remote = result.queue
                if (remote == null) {
                    // The server has no such queue at our base revision (it was reset): start over.
                    if (state.baseRev == 0L) return Outcome.Deferred
                    queueBoard.updateSyncState(id) { it.copy(baseRev = 0L) }
                    return pushContent(api, id, force, device)
                }
                when (val again = decideContent(hash, state, remote)) {
                    is ContentDecision.Adopt -> {
                        adopt(id, remote, hash)
                        Outcome.Done
                    }
                    is ContentDecision.ApplyRemote -> if (queueBoard.applyRemote(remote)) Outcome.Done else Outcome.Deferred
                    // Podcasts and Single songs merge on the next pass rather than asking.
                    is ContentDecision.Conflict ->
                        if (isAutoMerge(id, state, again.remote) || appendWinner(state, content, again.remote) != null ||
                            isPlayedDrops(id, state, again.remote)
                        ) {
                            Outcome.Deferred
                        } else {
                            Outcome.Conflicted(conflictFor(id, again.remote, state))
                        }
                    else -> if (isAutoMerge(id, state, remote)) Outcome.Deferred else Outcome.Conflicted(conflictFor(id, remote, state))
                }
            }
            PutResult.NotFound -> Outcome.Done
        }
    }

    /**
     * Conflicts on the Podcasts and "Single songs" queues are settled without a prompt
     * (PodcastQueue.merge, SingleSongs.merge): both sides still have the queue. A deletion on either side still asks, as for any queue.
     */
    private fun isAutoMerge(id: String, state: QueueSyncEntity?, remote: RemoteQueue): Boolean =
        (id == PodcastQueue.ID || id == SingleSongs.ID) && state?.deleted != true && !remote.deleted && remote.content != null

    private fun appendWinner(state: QueueSyncEntity?, local: QueueContent, remote: RemoteQueue): AppendWinner? {
        if (state?.deleted == true || remote.deleted) return null
        return remote.content?.let { appendOnlyWinner(local, it) }
    }

    /**
     * Row 260: a playlist's queue that got the playlist's new songs on two devices, one of them
     * further along ([appendOnlyWinner]), settled without a prompt. Null if it is a real conflict.
     */
    private suspend fun settleAppends(
        api: QueueSyncApi,
        id: String,
        state: QueueSyncEntity?,
        remote: RemoteQueue,
        device: String,
    ): Outcome? {
        val (local, hash) = queueBoard.exportForSync(id) ?: return null
        return when (appendWinner(state, local, remote) ?: return null) {
            AppendWinner.REMOTE -> {
                // Playing here: wait for a pause, as other synced changes do.
                if (queueBoard.isLoadedInPlayer(id) && queueBoard.playerPlaying) return Outcome.Deferred
                if (queueBoard.applyRemote(remote, replacing = hash)) Outcome.Done else Outcome.Deferred
            }
            AppendWinner.LOCAL -> {
                queueBoard.updateSyncState(id) { it.copy(baseRev = remote.rev, syncedHash = remote.content!!.hash()) }
                pushContent(api, id, force = false, device = device)
            }
        }
    }

    /** Whether [settlePlayedDrops] would settle this conflict. */
    private suspend fun isPlayedDrops(id: String, state: QueueSyncEntity, remote: RemoteQueue): Boolean {
        if (state.deleted || remote.deleted) return false
        val drops = remote.content?.playedDrops
        return (drops != null && state.syncedHash in drops.from && drops.result == remote.content.hash()) ||
            queueBoard.onlyPlayedDrops(id) != null
    }

    /**
     * Row 252: both devices changed the queue, but on one of them all that changed is that played
     * episodes left it. They leave the other copy too, whose other edits stand; nothing to ask.
     * Null if it is a real conflict.
     */
    private suspend fun settlePlayedDrops(api: QueueSyncApi, id: String, remote: RemoteQueue, device: String): Outcome? {
        if (remote.deleted || remote.content == null) return null
        when (queueBoard.takePlayedDrops(remote)) {
            QueueBoard.DropsOutcome.LATER -> return Outcome.Deferred
            QueueBoard.DropsOutcome.TAKEN -> {
                Timber.tag(TAG).d("Queue $id: took out the episodes another device had played")
                if (queueBoard.localContentHash(id) == remote.content.hash()) return Outcome.Done
                return pushContent(api, id, force = false, device = device)
            }
            QueueBoard.DropsOutcome.NOT_DROPS -> Unit
        }
        val (ids, hash) = queueBoard.onlyPlayedDrops(id) ?: return null
        // Playing here: wait for a pause, as other synced changes do.
        if (queueBoard.isLoadedInPlayer(id) && queueBoard.playerPlaying) return Outcome.Deferred
        if (!queueBoard.applyRemote(remote, replacing = hash, dropAgain = ids)) return Outcome.Deferred
        Timber.tag(TAG).d("Queue $id: took the server's rev ${remote.rev} without the episodes played here")
        return if (queueBoard.localContentHash(id) == remote.content.hash()) Outcome.Done else pushContent(api, id, force = false, device = device)
    }

    private suspend fun mergeQueue(api: QueueSyncApi, id: String, remote: RemoteQueue, device: String): Outcome {
        // Playing here: wait for a pause, as other synced changes do.
        if (queueBoard.isLoadedInPlayer(id) && queueBoard.playerPlaying) return Outcome.Deferred
        val merged = if (id == SingleSongs.ID) queueBoard.applySingleSongsMerge(remote) else queueBoard.applyPodcastMerge(remote)
        if (!merged) return Outcome.Deferred
        Timber.tag(TAG).d("Queue $id: merged with the server's rev ${remote.rev}")
        val state = queueBoard.syncState(id)
        if (state != null && queueBoard.localContentHash(id) == state.syncedHash) return Outcome.Done
        return pushContent(api, id, force = false, device = device)
    }

    private suspend fun pushDelete(api: QueueSyncApi, id: String, state: QueueSyncEntity, force: Boolean): Outcome {
        val body = PutBody(
            baseRev = state.baseRev,
            force = force.takeIf { it },
            deleted = true,
            editedAt = state.editedAt.takeIf { it > 0 } ?: System.currentTimeMillis(),
            editedBy = state.editedBy ?: syncDeviceName(context),
        )
        return when (val result = api.put(id, body).also { run.sent++ }) {
            is PutResult.Ok -> {
                queueBoard.updateSyncState(id) { it.copy(baseRev = result.queue.rev, syncedHash = TOMBSTONE_HASH, deleted = true) }
                Outcome.Done
            }
            is PutResult.Conflict -> {
                val remote = result.queue
                when {
                    // Never reached the server, so there is nothing there to delete.
                    remote == null -> queueBoard.updateSyncState(id) { it.copy(syncedHash = TOMBSTONE_HASH) }
                    remote.deleted -> queueBoard.updateSyncState(id) { it.copy(baseRev = remote.rev, syncedHash = TOMBSTONE_HASH) }
                    else -> return Outcome.Conflicted(conflictFor(id, remote, state))
                }
                Outcome.Done
            }
            PutResult.NotFound -> Outcome.Done
        }
    }

    private suspend fun pushPlayback(api: QueueSyncApi, id: String, state: QueueSyncEntity, device: String) {
        val playback = queueBoard.exportPlayback(id) ?: return
        val result = api.put(id, PutBody(playback = playback, playbackAt = state.playbackAt, playbackBy = device))
        run.sent++
        if (result is PutResult.Ok) {
            queueBoard.updateSyncState(id) { it.copy(playbackSyncedAt = maxOf(it.playbackSyncedAt, state.playbackAt)) }
        }
    }

    private suspend fun adopt(id: String, remote: RemoteQueue, localHash: String?) {
        queueBoard.updateSyncState(id) {
            it.copy(
                baseRev = remote.rev,
                syncedHash = if (remote.deleted) TOMBSTONE_HASH else localHash,
                localHash = localHash ?: it.localHash,
                deleted = remote.deleted || it.deleted,
            )
        }
    }

    private suspend fun conflictFor(id: String, remote: RemoteQueue, state: QueueSyncEntity?): SyncConflict {
        val title = remote.content?.title ?: queueBoard.queueFlow(id).firstOrNull()?.title ?: "Queue"
        return SyncConflict(queueId = id, title = title, remote = remote, localDeleted = state?.deleted == true)
    }

    private suspend fun setStatus(status: String) {
        context.safeDataStoreEdit { it[QueueSyncStatusKey] = status }
    }

    private companion object {
        const val TAG = "QueueSync"
        /** While the app is open, so an edit on another device shows up here within a minute. */
        const val PERIOD_MS = 60_000L
        const val EDIT_DELAY_MS = 5_000L
        const val FLUSH_DELAY_MS = 2_000L
        const val RETRY_MIN_MS = 30_000L
        /** First retry in the background; an alarm delivers it, so it gets a network window. */
        const val BACKGROUND_RETRY_MIN_MS = 10_000L
        /** About how long Android keeps the network open after an allow-while-idle alarm. */
        const val ALARM_WINDOW_MS = 9_000L
        const val RETRY_MAX_MS = 15 * 60_000L
        const val BACKGROUND_RETRIES = 4
        /** Re-pull a minute of overlap, in case a write landed just as the last pull read. */
        const val CURSOR_OVERLAP_MS = 60_000L
    }
}
