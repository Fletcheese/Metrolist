/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Adapted (not ported verbatim: package names, `MediaMetadata` shape and song foreign keys
 * all differ) from OuterTune's `playback/QueueBoard.kt` (GPL-3.0,
 * https://github.com/OuterTune/OuterTune), for FletchTunes' parallel-queue feature.
 *
 * Differences from OuterTune's defaults (see FLETCHTUNES-QUEUES.md for the full writeup):
 *  - No cap on the number of queues (OuterTune caps at 1-30 with oldest-dropped).
 *  - Instead, a queue untouched for [QueueEntity.ARCHIVE_AFTER_MS] (one week) is archived
 *    (hidden, not deleted) by [sweepStaleQueues], which callers should invoke periodically.
 *  - Every mutation here goes straight to Room inside a transaction (`QueueDao.replaceSongMaps`
 *    / `upsertQueue`), so there's no OuterTune-style 5s debounce-behind-a-mutex: SQLite's WAL
 *    mode + Room's transactions already give atomic, durable writes per call. This is the
 *    direct fix for the single-queue "forgotten on close" bug (FLETCHTUNES-QUEUES.md
 *    hypothesis 3): callers are expected to call [recordQueueEdit] on every queue mutation,
 *    not rely on a timer.
 *
 * FletchTunes queue sync: every mutation also updates the queue's `queue_sync` row (when and
 * where its content or playback last changed), and the `apply*` functions take the server's
 * copy. The sync itself lives in `sync/QueueSyncRepository.kt`.
 */

package com.metrolist.music.playback.queue

import android.content.Context
import com.metrolist.music.db.DatabaseDao
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import com.metrolist.music.db.daos.QueueDao
import com.metrolist.music.db.entities.QueueEntity
import com.metrolist.music.db.entities.QueueSongMapEntity
import com.metrolist.music.db.entities.QueueSyncEntity
import com.metrolist.music.di.ApplicationScope
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.utils.EpisodeMarks
import com.metrolist.music.utils.EpisodeProgress
import com.metrolist.music.utils.EpisodeResumeHints
import com.metrolist.music.utils.JsonFile
import com.metrolist.music.playback.queue.sync.PlaybackState
import com.metrolist.music.playback.queue.sync.QueueContent
import com.metrolist.music.playback.queue.sync.RemoteQueue
import com.metrolist.music.playback.queue.sync.TOMBSTONE_HASH
import com.metrolist.music.playback.queue.sync.contentHash
import com.metrolist.music.playback.queue.sync.hash
import com.metrolist.music.playback.queue.sync.syncDeviceName
import com.metrolist.music.playback.queue.sync.toMediaMetadata
import com.metrolist.music.playback.queue.sync.toSyncSong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import timber.log.Timber

@Singleton
class QueueBoard @Inject constructor(
    private val queueDao: QueueDao,
    private val databaseDao: DatabaseDao,
    @ApplicationScope private val scope: CoroutineScope,
    @ApplicationContext private val context: Context,
) {
    private val mutex = Mutex()

    private val _activeQueueId = MutableStateFlow<String?>(null)
    val activeQueueId = _activeQueueId.asStateFlow()

    val activeQueues: Flow<List<QueueEntity>> = queueDao.getActiveQueues()
    val archivedQueues: Flow<List<QueueEntity>> = queueDao.getArchivedQueues()

    // FletchTunes: pinned queues, and queues archived by hand (QueueFlags.kt). The
    // `archived` column stays the display flag: archived by hand, or by the weekly sweep.
    private val pins = QueueIdSet(File(context.filesDir, "queue_pinned_ids"))
    private val handArchived = QueueIdSet(File(context.filesDir, "queue_archived_ids"))

    /** Ids of the pinned queues, live. */
    val pinnedIds: StateFlow<Set<String>> = pins.ids

    /** Queue id -> how many of its songs are podcast episodes (row 187's icon). */
    val episodeCounts: Flow<Map<String, Int>> =
        queueDao.episodeCounts().map { rows -> rows.associate { it.queueId to it.episodes } }

    init {
        scope.launch(Dispatchers.IO) {
            pins.load()
            handArchived.load()
        }
    }

    /** Queue sync: what MusicService has loaded. Set by MusicService; read by the sync. */
    @Volatile var playerAttached = false
    @Volatile var playerPlaying = false

    /** True if [id] is the queue in the player right now, so changing it means reloading the player. */
    fun isLoadedInPlayer(id: String) = playerAttached && _activeQueueId.value == id

    /** Row 252: the song in the player, playing or paused. As an episode it is never taken out of a queue. */
    @Volatile var loadedSongId: String? = null

    // Not in a backup: a phone set up from one has not been released.
    private val sweepGate = PlayedSweepGate(File(context.noBackupFilesDir, "played_sweep_released"))

    private val _loadedDrops = MutableSharedFlow<Map<String, String>>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Played episodes (id to why) to take out of the queue in the player; MusicService does it. */
    val loadedDrops: SharedFlow<Map<String, String>> = _loadedDrops.asSharedFlow()

    enum class SyncNudge { CONTENT, FLUSH }

    private val _syncNudges = MutableSharedFlow<SyncNudge>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Tells the sync that something changed: CONTENT (an edit) or FLUSH (a pause or switch). */
    val syncNudges: SharedFlow<SyncNudge> = _syncNudges.asSharedFlow()

    fun nudgeSync(nudge: SyncNudge) {
        _syncNudges.tryEmit(nudge)
    }

    private val _reloadRequests = MutableSharedFlow<String>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Ids of queues the sync just changed under the player; MusicService reloads (or detaches) them. */
    val reloadRequests: SharedFlow<String> = _reloadRequests.asSharedFlow()

    /** Queue id -> until when the player's stale copy of it must not be saved over the synced one. */
    private val reloadPending = ConcurrentHashMap<String, Long>()

    private fun awaitingReload(id: String): Boolean {
        val until = reloadPending[id] ?: return false
        if (System.currentTimeMillis() < until) return true
        reloadPending.remove(id)
        return false
    }

    /** MusicService has reloaded [id] from the database, so its saves are current again. */
    fun reloadDone(id: String) {
        reloadPending.remove(id)
    }

    fun queueFlow(id: String): Flow<QueueEntity?> = queueDao.getQueue(id)

    /**
     * Get-or-create a queue for [sourceKey] (a stable key per *source*: a playlist id, a radio
     * watch endpoint, an album id, etc). If an active queue already exists for that source its
     * song list is replaced with [items] and it's touched (so replaying a playlist reuses its
     * queue, OuterTune-style); otherwise a fresh queue row is created. [sourceKey] null means
     * always create a new ad hoc queue (used for "Add to queue").
     *
     * Returns the queue id, which becomes [activeQueueId].
     */
    suspend fun startQueue(
        sourceKey: String?,
        title: String,
        items: List<MediaMetadata>,
        startIndex: Int = 0,
        shuffled: Boolean = false,
    ): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            val now = System.currentTimeMillis()
            val existing = sourceKey?.let { queueDao.findActiveBySourceKey(it) }
            val id = existing?.id ?: UUID.randomUUID().toString()

            ensureSongsExist(items)

            queueDao.upsertQueue(
                QueueEntity(
                    id = id,
                    title = title,
                    sourceKey = sourceKey,
                    shuffled = shuffled,
                    currentIndex = startIndex,
                    currentSongId = items.getOrNull(startIndex)?.id,
                    positionMs = 0L,
                    songCount = items.size,
                    createdAt = existing?.createdAt ?: now,
                    lastPlayedAt = now,
                    archived = false,
                ),
            )
            seenPlaylistFile(id).delete()
            // These are all its own songs; suggestions are written down as they join.
            suggestedSongsFile(id).write(SuggestedSongs(complete = true))
            queueDao.replaceSongMaps(id, items.toSongMaps(id))
            // Row 201: [items] are in their real order, which is the order the queue was made in.
            writeOriginalOrder(id, items.map { it.id })
            _activeQueueId.value = id
            markContentChanged(id)
            markPlaybackChanged(id)
            nudgeSync(SyncNudge.FLUSH)
            id
        }
    }

    /** "Add to queue": always a distinct, titled queue rather than mutating whatever's active. */
    suspend fun startAdHocQueue(title: String, items: List<MediaMetadata>): String =
        startQueue(sourceKey = null, title = title, items = items)

    /** Call on every queue mutation (add/remove/move/play-next) — not on a timer. */
    suspend fun recordQueueEdit(
        id: String,
        items: List<MediaMetadata>,
        currentIndex: Int? = null,
        positionMs: Long? = null,
        // FletchTunes: whether the queue plays shuffled, and for each song (in play order) its
        // place in the queue's real order. Null leaves both as they were.
        shuffled: Boolean? = null,
        realPositions: List<Int>? = null,
        // Row 260: false when a playlist added songs to a paused queue. Nobody played it here, so
        // this device's position must not go out as the newest and pull another device back.
        played: Boolean = true,
        // Autoplay suggestions that began to play, and songs put in by hand, since the last save
        // (see SuggestedSongs.kt).
        startedSuggestions: List<String> = emptyList(),
        chosenSongs: Set<String> = emptySet(),
    ) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                // The sync has just replaced this queue; the player's copy is the old one.
                if (awaitingReload(id)) return@withLock
                ensureSongsExist(items)
                val baseline = originalOrderBaseline(id)
                val old = queueDao.getQueueOnce(id)
                val oldIds = queueDao.getSongMapsOnce(id).map { it.songId }
                val oldOrder = if (old?.shuffled == true) readShuffleOrder(id) else null
                val oldHash = currentHash(id)
                val oldSuggested = suggestedSongsFile(id).read()
                val suggested = (oldSuggested ?: SuggestedSongs()).afterEdit(oldIds, items.map { it.id }, startedSuggestions, chosenSongs)
                if (suggested != (oldSuggested ?: SuggestedSongs())) suggestedSongsFile(id).write(suggested)
                queueDao.replaceSongMaps(id, items.toSongMaps(id))
                if (shuffled != null) {
                    queueDao.updateShuffled(id, shuffled)
                    val file = shuffleOrderFile(id)
                    if (shuffled && realPositions != null && realPositions.size == items.size) {
                        writeShuffleOrder(id, realPositions)
                    } else {
                        file.delete()
                    }
                }
                if (!played) {
                    if (currentIndex != null) {
                        val position = positionMs ?: queueDao.getQueueOnce(id)?.positionMs ?: 0L
                        queueDao.updatePlaybackPosition(id, currentIndex, items.getOrNull(currentIndex)?.id, position)
                    }
                } else if (currentIndex != null) {
                    queueDao.updatePlaybackState(
                        id = id,
                        index = currentIndex,
                        songId = items.getOrNull(currentIndex)?.id,
                        positionMs = positionMs ?: queueDao.getQueueOnce(id)?.positionMs ?: 0L,
                        timestamp = System.currentTimeMillis(),
                    )
                } else {
                    queueDao.touch(id, System.currentTimeMillis())
                }
                maintainOriginalOrder(id, baseline)
                if (old != null && oldHash != null) notePlayedDrops(id, old.shuffled, oldIds, oldOrder, oldHash, items.map { it.id })
                if (markContentChanged(id)) nudgeSync(SyncNudge.CONTENT)
                if (played) markPlaybackChanged(id)
            }
        }

    /**
     * Where a queue is up to, including the position within the current song. Deliberately
     * leaves lastPlayedAt alone: this also saves the *outgoing* queue on a switch, and touching
     * it could make that queue the "most recent" one on cold start.
     */
    suspend fun recordPlaybackState(id: String, index: Int, songId: String?, positionMs: Long) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (awaitingReload(id)) return@withLock
                val before = queueDao.getQueueOnce(id) ?: return@withLock
                queueDao.updatePlaybackPosition(id, index, songId, positionMs)
                if (before.currentIndex != index || before.currentSongId != songId || before.positionMs != positionMs) {
                    markPlaybackChanged(id)
                }
            }
        }

    suspend fun setShuffled(id: String, shuffled: Boolean) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                queueDao.updateShuffled(id, shuffled)
                if (markContentChanged(id)) nudgeSync(SyncNudge.CONTENT)
            }
        }

    suspend fun rename(id: String, title: String) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                queueDao.renameQueue(id, title)
                if (markContentChanged(id)) nudgeSync(SyncNudge.CONTENT)
            }
        }

    suspend fun switchTo(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            queueDao.touch(id, System.currentTimeMillis())
            markPlaybackChanged(id)
        }
        _activeQueueId.value = id
        nudgeSync(SyncNudge.FLUSH)
    }

    /**
     * For a queue saved while shuffled: for each song in its saved (play) order, that song's place
     * in the queue's real order. Null when the queue was not shuffled, or the saved order does not
     * fit its [size] songs, in which case the queue resumes in its saved play order, unshuffled.
     *
     * Kept in a small file per queue rather than a new column, so the Room schema is unchanged.
     */
    suspend fun savedShuffleOrder(id: String, size: Int): IntArray? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (queueDao.getQueueOnce(id)?.shuffled != true) return@withLock null
            val order = readShuffleOrder(id)?.toIntArray() ?: return@withLock null
            val isPermutation = order.size == size && order.sorted() == (0 until size).toList()
            order.takeIf { isPermutation }
        }
    }

    private fun shuffleOrderFile(id: String) = File(File(context.filesDir, "queue_shuffle_orders"), id)

    private fun readShuffleOrder(id: String): List<Int>? =
        runCatching { shuffleOrderFile(id).readText().split(',').map { it.trim().toInt() } }.getOrNull()

    private fun writeShuffleOrder(id: String, order: List<Int>) {
        val file = shuffleOrderFile(id)
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(order.joinToString(","))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    // ---- Original order (row 201) ----------------------------------------------------------
    //
    // A queue's original order (see QueueOriginalOrder.kt) is kept in a small file per queue, one
    // song id per line, beside the shuffle-order files: like them it changes on most queue edits,
    // and a file keeps the Room schema, its migration and upstream merges out of it. It travels to
    // the other devices in QueueContent.originalOrder.

    private fun originalOrderFile(id: String) = File(File(context.filesDir, "queue_original_orders"), id)

    private fun readOriginalOrder(id: String): List<String>? =
        runCatching { originalOrderFile(id).takeIf { it.exists() }?.readLines()?.filter { it.isNotEmpty() } }.getOrNull()

    private fun writeOriginalOrder(id: String, order: List<String>) {
        val file = originalOrderFile(id)
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(order.joinToString("\n"))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    /** Queue [id]'s songs in their real order, as saved. */
    private suspend fun savedRealOrder(id: String): List<String>? {
        val queue = queueDao.getQueueOnce(id) ?: return null
        val songIds = queueDao.getSongMapsOnce(id).map { it.songId }
        return realOrderOf(songIds, queue.shuffled, if (queue.shuffled) readShuffleOrder(id) else null)
    }

    /**
     * For a queue saved before row 201, which has no original order yet: its real order as saved,
     * read before an edit changes it, so that order becomes the baseline (set once). Null when the
     * queue already has one.
     */
    private suspend fun originalOrderBaseline(id: String): List<String>? =
        if (originalOrderFile(id).exists()) null else savedRealOrder(id)

    /** Brings queue [id]'s original order up to date with its saved songs, after an edit. */
    private suspend fun maintainOriginalOrder(id: String, baseline: List<String>?, preferred: List<String>? = null) {
        val real = savedRealOrder(id) ?: return
        val stored = readOriginalOrder(id)
        val updated = reconcileOriginalOrder(preferred ?: stored ?: baseline, real)
        if (updated != stored) writeOriginalOrder(id, updated)
    }

    /**
     * Queue [id]'s original order for its songs [realOrder] as the player has them now (real order,
     * no Autoplay suggestion): what "Restore original order" puts the queue in. A queue with no
     * original order yet takes [realOrder] as its baseline, saved once.
     */
    suspend fun originalOrderFor(id: String, realOrder: List<String>): List<String> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val stored = readOriginalOrder(id)
            if (stored == null && queueDao.getQueueOnce(id) != null) writeOriginalOrder(id, realOrder)
            reconcileOriginalOrder(stored, realOrder)
        }
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            shuffleOrderFile(id).delete()
            originalOrderFile(id).delete()
            seenPlaylistFile(id).delete()
            suggestedSongsPath(id).delete()
            playedDropsPath(id).delete()
            pins.set(id, false)
            handArchived.set(id, false)
            queueDao.deleteQueue(id)
            // The sync row stays behind as the tombstone that tells the other devices.
            val state = queueDao.getSyncState(id) ?: QueueSyncEntity(queueId = id)
            queueDao.upsertSyncState(
                state.copy(deleted = true, editedAt = System.currentTimeMillis(), editedBy = syncDeviceName(context)),
            )
        }
        if (_activeQueueId.value == id) _activeQueueId.value = null
        nudgeSync(SyncNudge.CONTENT)
    }

    /**
     * "Merge into": the songs of [sourceId] to append to another queue, in the source queue's
     * saved order, leaving out any song already in [alreadyThere] (the target's songs) and any
     * repeat within the source itself, so a merge never doubles a song up.
     */
    suspend fun songsToMerge(sourceId: String, alreadyThere: Set<String>): List<MediaMetadata> {
        val seen = alreadyThere.toMutableSet()
        return loadSongs(sourceId).filter { seen.add(it.id) }
    }

    /**
     * Appends [songs] to the end of queue [id]'s saved song list, for a queue that is not the one
     * playing (the playing queue is appended to through the player instead, which saves itself).
     * A shuffled queue keeps its saved shuffle order, with the new songs at the end of both its
     * real order and its play order, so it still resumes shuffled.
     */
    suspend fun appendSongs(id: String, songs: List<MediaMetadata>) = withContext(Dispatchers.IO) {
        if (songs.isEmpty()) return@withContext
        mutex.withLock {
            appendLocked(id, songs)
            queueDao.touch(id, System.currentTimeMillis())
            if (markContentChanged(id)) nudgeSync(SyncNudge.CONTENT)
            markPlaybackChanged(id)
        }
    }

    /** [appendSongs]' change to the saved queue. Call inside the mutex. */
    private suspend fun appendLocked(id: String, songs: List<MediaMetadata>) {
        ensureSongsExist(songs)
        val baseline = originalOrderBaseline(id)
        val existingIds = queueDao.getSongMapsOnce(id).map { it.songId }
        val oldSize = existingIds.size
        val newIds = existingIds + songs.map { it.id }
        queueDao.replaceSongMaps(id, newIds.mapIndexed { index, songId -> QueueSongMapEntity(id, songId, index) })
        if (shuffleOrderFile(id).exists()) {
            val order = readShuffleOrder(id)
            if (order != null && order.size == oldSize) writeShuffleOrder(id, order + (oldSize until newIds.size))
        }
        maintainOriginalOrder(id, baseline)
    }

    // ---- Playlist links (row 260, see PlaylistLink.kt and PlaylistQueues.kt) -----------------

    suspend fun allQueues(): List<QueueEntity> = withContext(Dispatchers.IO) { queueDao.allQueuesOnce() }

    suspend fun songIds(id: String): List<String> =
        withContext(Dispatchers.IO) { queueDao.getSongMapsOnce(id).map { it.songId } }

    /**
     * The queue linked to playlist [link] ([chooseLinkedQueue]), now saved under the playlist's own
     * key if it was under an older one. [playlistSongs] is only asked for to check a title match.
     */
    suspend fun linkedQueue(
        link: PlaylistLink,
        titleIsUnique: Boolean,
        playlistSongs: suspend () -> List<String>,
    ): QueueEntity? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val queue = chooseLinkedQueue(queueDao.allQueuesOnce(), link, handArchived.get(), titleIsUnique) { candidate ->
                val songs = queueDao.getSongMapsOnce(candidate.id).map { it.songId }
                if (link.albumId != null) songsAreTheAlbums(songs, playlistSongs()) else songsAreFromPlaylist(songs, playlistSongs())
            } ?: return@withLock null
            if (queue.sourceKey == link.key) return@withLock queue
            Timber.d("Playlist link: queue ${queue.id} was ${queue.sourceKey}, now ${link.key}")
            queueDao.updateSourceKey(queue.id, link.key)
            if (markContentChanged(queue.id)) nudgeSync(SyncNudge.CONTENT)
            queue.copy(sourceKey = link.key)
        }
    }

    /**
     * Songs added to the playlist queue [id] came from, on its end, for a queue that is not the one
     * playing. Unlike [appendSongs] this is not the user using the queue, so it neither becomes the
     * most recent one nor puts off its auto-archive. Songs it already has are left out, and an
     * archived queue is left alone.
     */
    suspend fun appendFromPlaylist(id: String, songs: List<MediaMetadata>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (queueDao.getQueueOnce(id)?.archived != false) return@withLock
            val inQueue = queueDao.getSongMapsOnce(id).mapTo(HashSet()) { it.songId }
            val new = songs.filter { inQueue.add(it.id) }
            if (new.isEmpty()) return@withLock
            appendLocked(id, new)
            if (markContentChanged(id)) nudgeSync(SyncNudge.CONTENT)
        }
    }

    /**
     * The songs queue [id] has seen in its playlist, one id per line in a small file beside the
     * order files; null until it has looked once.
     */
    suspend fun seenPlaylistSongs(id: String): Set<String>? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val file = seenPlaylistFile(id)
            runCatching { if (file.exists()) file.readLines().filterTo(HashSet()) { it.isNotEmpty() } else null }.getOrNull()
        }
    }

    suspend fun setSeenPlaylistSongs(id: String, songIds: Set<String>): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            val file = seenPlaylistFile(id)
            runCatching {
                file.parentFile?.mkdirs()
                val tmp = File(file.path + ".tmp")
                tmp.writeText(songIds.joinToString("\n"))
                if (!tmp.renameTo(file)) {
                    file.delete()
                    tmp.renameTo(file)
                }
            }
        }
    }

    /**
     * Which of queue [id]'s songs joined it as Autoplay suggestions, in a small file beside the
     * order files; null for a queue from before that was kept.
     */
    suspend fun suggestedSongs(id: String): SuggestedSongs? = withContext(Dispatchers.IO) {
        mutex.withLock { suggestedSongsFile(id).read() }
    }

    /**
     * Play on an album or playlist whose own songs have finished: queue [id], not the one in the
     * player, keeps the songs at [places] (play order, see [planRestart]) and is at the first of them.
     */
    suspend fun restartWith(id: String, places: List<Int>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val queue = queueDao.getQueueOnce(id) ?: return@withLock
            val before = queueDao.getSongMapsOnce(id).map { it.songId }
            if (places.isEmpty() || places.any { it !in before.indices }) return@withLock
            val after = places.map { before[it] }
            val order = if (queue.shuffled) readShuffleOrder(id)?.takeIf { it.size == before.size } else null
            val suggested = suggestedSongsFile(id).read()
            writeSongs(
                queue.copy(currentIndex = 0, currentSongId = after.first(), positionMs = 0L),
                after,
                order?.let { saved -> realPositionsOf(places.map { saved[it] }) },
            )
            if (suggested != null) suggestedSongsFile(id).write(suggested.afterEdit(before, after))
            if (markContentChanged(id)) nudgeSync(SyncNudge.CONTENT)
            markPlaybackChanged(id)
        }
    }

    private fun suggestedSongsPath(id: String) = File(File(context.filesDir, "queue_suggested_songs"), id)

    private fun suggestedSongsFile(id: String) = JsonFile(suggestedSongsPath(id), SuggestedSongs.serializer())

    private fun seenPlaylistFile(id: String) = File(File(context.filesDir, "queue_playlist_seen"), id)

    /** Restore from the archive (the Archived section's Restore, or a tap on an archived queue). */
    suspend fun unarchive(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            queueDao.unarchiveQueue(id, System.currentTimeMillis())
            handArchived.set(id, false)
            if (markContentChanged(id)) nudgeSync(SyncNudge.CONTENT)
            markPlaybackChanged(id)
        }
    }

    /**
     * The Queues tab's "Archive queue", which replaced Delete: hidden in the Archived section, kept,
     * and archived on the other devices too. Playback of it, if it is playing, carries on.
     */
    suspend fun archive(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (queueDao.getQueueOnce(id) == null) return@withLock
            handArchived.set(id, true)
            queueDao.archiveQueue(id)
            if (markContentChanged(id)) nudgeSync(SyncNudge.CONTENT)
        }
    }

    /** "Pin queue": top of the Queues list, never auto-archived, on every device. */
    suspend fun setPinned(id: String, pinned: Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (queueDao.getQueueOnce(id) == null) return@withLock
            if (pins.set(id, pinned) && markContentChanged(id)) nudgeSync(SyncNudge.CONTENT)
        }
    }

    // ---- Podcasts queue (see PodcastQueue.kt) ------------------------------------------------

    /**
     * Puts [episode] in the Podcasts queue (making the queue if there is none, pinned, and bringing
     * it out of the archive), where [PodcastQueue.place] says, after taking out episodes already
     * finished. Returns the queue's songs in play order and the index to play from.
     */
    suspend fun putInPodcastQueue(episode: MediaMetadata, title: String): Pair<List<MediaMetadata>, Int> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val id = PodcastQueue.ID
                val now = System.currentTimeMillis()
                val existing = queueDao.getQueueOnce(id)
                val songIds = if (existing != null) queueDao.getSongMapsOnce(id).map { it.songId } else emptyList()
                val pruned = PodcastQueue.prune(songIds, existing?.currentIndex ?: 0, finishedEpisodes(songIds), keepId = episode.id)
                val placed = PodcastQueue.place(pruned.songIds, pruned.index, episode.id)
                ensureSongsExist(listOf(episode))
                val baseline = if (existing != null) originalOrderBaseline(id) else null
                if (existing == null) pins.set(id, true)
                handArchived.set(id, false)
                queueDao.upsertQueue(
                    QueueEntity(
                        id = id,
                        title = existing?.title ?: title,
                        sourceKey = PodcastQueue.SOURCE_KEY,
                        // Saved in play order; a changed song list has no valid shuffle order.
                        shuffled = false,
                        currentIndex = placed.index,
                        currentSongId = episode.id,
                        positionMs = 0L,
                        songCount = placed.songIds.size,
                        createdAt = existing?.createdAt ?: now,
                        lastPlayedAt = now,
                        archived = false,
                    ),
                )
                shuffleOrderFile(id).delete()
                queueDao.replaceSongMaps(id, placed.songIds.mapIndexed { index, songId -> QueueSongMapEntity(id, songId, index) })
                if (existing == null) writeOriginalOrder(id, placed.songIds) else maintainOriginalOrder(id, baseline)
                _activeQueueId.value = id
                markContentChanged(id)
                markPlaybackChanged(id)
                nudgeSync(SyncNudge.FLUSH)
                val songs = loadSongs(id)
                songs to songs.indexOfFirst { it.id == episode.id }.coerceAtLeast(0)
            }
        }

    // ---- Single songs queue (see SingleSongs.kt) ---------------------------------------------

    /** What "Single songs" holds after a start: its title and its songs, the started one first. */
    class SingleSongStart(val title: String, val songs: List<MediaMetadata>)

    /**
     * Puts [song] in the "Single songs" queue (making it if there is none, pinned like Podcasts, and
     * bringing it out of the archive) at 0:00, in place of the song that was current there.
     * [waiting] is what the player has after its current song when that queue is loaded; null takes
     * it from the saved queue.
     */
    suspend fun startSingleSong(song: MediaMetadata, waiting: List<MediaMetadata>?, title: String): SingleSongStart =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val id = SingleSongs.ID
                val now = System.currentTimeMillis()
                val existing = queueDao.getQueueOnce(id)
                val waitingIds =
                    waiting?.map { it.id }
                        ?: existing?.let { SingleSongs.waiting(queueDao.getSongMapsOnce(id).map { map -> map.songId }, it.currentIndex) }
                        ?: emptyList()
                ensureSongsExist(listOf(song) + waiting.orEmpty())
                val songIds = SingleSongs.start(song.id, waitingIds)
                val queueTitle = existing?.title ?: title
                if (existing == null) pins.set(id, true)
                handArchived.set(id, false)
                queueDao.upsertQueue(
                    QueueEntity(
                        id = id,
                        title = queueTitle,
                        sourceKey = SingleSongs.SOURCE_KEY,
                        // Saved in play order; a changed song list has no valid shuffle order.
                        shuffled = false,
                        currentIndex = 0,
                        currentSongId = song.id,
                        positionMs = 0L,
                        songCount = songIds.size,
                        createdAt = existing?.createdAt ?: now,
                        lastPlayedAt = now,
                        archived = false,
                    ),
                )
                shuffleOrderFile(id).delete()
                queueDao.replaceSongMaps(id, songIds.mapIndexed { index, songId -> QueueSongMapEntity(id, songId, index) })
                writeOriginalOrder(id, songIds)
                _activeQueueId.value = id
                markContentChanged(id)
                markPlaybackChanged(id)
                nudgeSync(SyncNudge.FLUSH)
                SingleSongStart(queueTitle, loadSongs(id))
            }
        }

    // ---- Played episodes (row 252, see PlayedEpisodes.kt) ------------------------------------

    /**
     * Of [songIds], the podcast episodes that count as played ([EpisodeProgress]), with why.
     * [allEpisodes]: the caller knows they are episodes; otherwise the database says which are.
     */
    private suspend fun playedEpisodes(songIds: Collection<String>, allEpisodes: Boolean = false): Map<String, String> {
        val ids = songIds.distinct()
        val episodes = if (allEpisodes) ids else ids.chunked(QUERY_IDS).flatMap { databaseDao.episodeIds(it) }
        if (episodes.isEmpty()) return emptyMap()
        val rows = episodes.chunked(QUERY_IDS).flatMap { databaseDao.episodePositions(it).first() }.associateBy { it.id }
        val played = LinkedHashMap<String, String>()
        for (id in episodes) {
            val row = rows[id]
            val youtube = EpisodeResumeHints.youtubePercent(id)
            val mark = EpisodeMarks.state(id)
            if (!EpisodeProgress.isPlayed(EpisodeProgress.percent(youtube, row?.playbackPosition, row?.duration, mark, EpisodeResumeHints.isOnYouTube(id)))) continue
            played[id] = when {
                EpisodeMarks.finishedInApp(id) -> "finished or marked watched in FletchTunes"
                mark == EpisodeMarks.State.FINISHED -> EpisodeMarks.get(id)?.video.let { if (it == null || it == id) "watched on YouTube since" else "its video version $it was watched on YouTube" }
                EpisodeProgress.isPlayed(youtube) -> "YouTube shows it as played"
                else -> "played to its end in FletchTunes"
            }
        }
        return played
    }

    /**
     * Of [songIds], the episodes that may be taken out of the queues, with why. Stricter than
     * [playedEpisodes], because a removal reaches every device and this one may have no position for
     * an episode that is part-way on another. Where only YouTube says "Played", it is believed for a
     * video YouTube holds, never for a podcast-feed episode (older builds had YouTube show those as
     * played after half a minute), nor while it is not known which it is. A mark that appeared on
     * YouTube since this device first looked is believed for all of them (YouTubeMarks).
     *
     * Until the first clear-out is released on this device ([sweepGate]) only the ones finished or
     * marked watched in the app, so nothing else is taken out here or sent to another device.
     * [evenHeld] has them all, for listing.
     */
    private suspend fun playedForRemoval(songIds: Collection<String>, evenHeld: Boolean = false): Map<String, String> {
        val played = playedEpisodes(songIds)
        val removable = played - keptDespiteYouTube(played.keys).keys
        if (evenHeld || sweepGate.isOpen()) return removable
        return removable.filterKeys(EpisodeMarks::finishedInApp)
    }

    /** Of [episodeIds], those only YouTube says are played and that stay in the queues, with why. */
    private suspend fun keptDespiteYouTube(episodeIds: Collection<String>): Map<String, String> {
        val rows = episodeIds.distinct().chunked(QUERY_IDS).flatMap { databaseDao.episodePositions(it).first() }.associateBy { it.id }
        val kept = LinkedHashMap<String, String>()
        for (id in episodeIds.distinct()) {
            if (!EpisodeProgress.isPlayed(EpisodeResumeHints.youtubePercent(id))) continue
            val row = rows[id]
            val mark = EpisodeMarks.state(id)
            val startedHere = (row?.playbackPosition ?: 0L) >= EpisodeProgress.MIN_SAVED_POSITION_MS
            kept[id] = when {
                mark == EpisodeMarks.State.FINISHED -> continue
                mark == EpisodeMarks.State.KEPT -> "started or queued again since"
                EpisodeResumeHints.isOnYouTube(id) -> continue // Finished there, however far it got here.
                EpisodeProgress.isPartWay(row?.playbackPosition, row?.duration) -> "part-way here, at ${row?.playbackPosition?.div(1000)} s"
                startedHere -> continue // At its end here too.
                EpisodeResumeHints.isPublisherHosted(id) == true -> "a podcast-feed episode, which YouTube can show as played too early"
                else -> HOST_UNKNOWN
            }
        }
        return kept
    }

    /** The queued episodes YouTube shows as played that stay all the same, and why. Changes nothing. */
    suspend fun keptInQueues(): List<PlayedInQueue> = withContext(Dispatchers.IO) {
        mutex.withLock {
            queueDao.allQueuesOnce().filter { !it.archived }.flatMap { queue ->
                val songIds = queueDao.getSongMapsOnce(queue.id).map { it.songId }.distinct()
                val episodes = songIds.chunked(QUERY_IDS).flatMap { databaseDao.episodeIds(it) }
                keptDespiteYouTube(episodes).map { (id, reason) ->
                    PlayedInQueue(queue.id, queue.title, id, databaseDao.song(id).first()?.song?.title ?: id, reason, id == loadedSongId)
                }
            }
        }
    }

    /**
     * The episodes YouTube shows as played for which it matters, and is not known, whether YouTube or
     * a publisher holds them: the queued ones first, then the ones part-way here.
     */
    suspend fun hostUnknown(): List<String> = withContext(Dispatchers.IO) {
        val asked = { id: String -> EpisodeResumeHints.isPublisherHosted(id) == null && EpisodeMarks.state(id) != EpisodeMarks.State.KEPT }
        val queued = keptInQueues().map { it.episodeId }.filter(asked)
        val partWay = EpisodeResumeHints.playedOnYouTube().filter { asked(it) && EpisodeMarks.state(it) != EpisodeMarks.State.FINISHED }
            .chunked(QUERY_IDS).flatMap { databaseDao.episodePositions(it).first() }
            .filter { EpisodeProgress.isPartWay(it.playbackPosition, it.duration) }.map { it.id }
        (queued + partWay).distinct()
    }

    /**
     * Every played episode in a queue that is not archived: what [sweepPlayed] takes out, or would
     * once it is released. Changes nothing.
     */
    suspend fun playedInQueues(): List<PlayedInQueue> = withContext(Dispatchers.IO) {
        mutex.withLock {
            queueDao.allQueuesOnce().filter { !it.archived }.flatMap { queue ->
                playedForRemoval(queueDao.getSongMapsOnce(queue.id).map { it.songId }, evenHeld = true).map { (id, reason) ->
                    PlayedInQueue(queue.id, queue.title, id, databaseDao.song(id).first()?.song?.title ?: id, reason, id == loadedSongId)
                }
            }
        }
    }

    /** Whether the first clear-out was released on this device (see [PlayedSweepGate]). */
    fun sweepReleased(): Boolean = sweepGate.isOpen()

    fun releaseSweep(): Boolean = sweepGate.release()

    /**
     * Takes every played episode out of every queue that is not archived, but never the one in the
     * player. The queue in the player is left to MusicService ([loadedDrops]). Until it is
     * released on this device ([sweepGate]) it takes out only what was finished or marked watched in
     * the app, and logs the rest.
     */
    suspend fun sweepPlayed(trigger: String) = withContext(Dispatchers.IO) {
        if (!sweepGate.isOpen()) {
            playedInQueues().filter { !EpisodeMarks.finishedInApp(it.episodeId) }.forEach {
                Timber.tag(PLAYED_TAG).i("Would remove ${it.episodeId} \"${it.episodeTitle}\" from queue \"${it.queueTitle}\": ${it.reason}${if (it.loaded) " (loaded now, so when playback moves on)" else ""}; held until released")
            }
        }
        mutex.withLock {
            for (queue in queueDao.allQueuesOnce()) {
                if (queue.archived || awaitingReload(queue.id)) continue
                val played = playedForRemoval(queueDao.getSongMapsOnce(queue.id).map { it.songId }) - setOfNotNull(loadedSongId)
                if (played.isEmpty()) continue
                if (isLoadedInPlayer(queue.id)) _loadedDrops.tryEmit(played) else dropLocked(queue, played, trigger)
            }
        }
    }

    /**
     * Takes [drop] (episode id to why) out of every queue that is not archived, at once: the
     * episode just finished or was marked watched. The queue in the player is MusicService's.
     */
    suspend fun dropEpisodes(drop: Map<String, String>, trigger: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            for (queue in queueDao.allQueuesOnce()) {
                if (queue.archived || isLoadedInPlayer(queue.id) || awaitingReload(queue.id)) continue
                dropLocked(queue, drop, trigger)
            }
        }
    }

    /**
     * The player emptied queue [id] by taking out its last, played episode. The player's own save
     * skips an empty queue, so it is emptied here.
     */
    suspend fun emptyAfterDrop(id: String, drop: Map<String, String>, trigger: String) = withContext(Dispatchers.IO) {
        mutex.withLock { queueDao.getQueueOnce(id)?.let { dropLocked(it, drop, trigger) } }
    }

    /**
     * Takes [drop] out of the saved [queue]. Not a play: the queue keeps its last-played time, and
     * its playback state goes out only a millisecond newer, so another device takes the new index
     * with the new songs but is not pulled back to this one's position. Call inside the mutex.
     */
    private suspend fun dropLocked(queue: QueueEntity, drop: Map<String, String>, trigger: String): Boolean {
        val id = queue.id
        val songIds = queueDao.getSongMapsOnce(id).map { it.songId }
        val order = if (queue.shuffled) readShuffleOrder(id) else null
        val reduced = withoutEpisodes(songIds, order, queue.currentIndex, drop.keys) ?: return false
        val hash = currentHash(id)
        writeSongs(
            queue.copy(
                currentIndex = reduced.index,
                currentSongId = reduced.songIds.getOrNull(reduced.index),
                positionMs = if (reduced.currentStayed) queue.positionMs else 0L,
            ),
            reduced.songIds,
            reduced.shuffleOrder,
        )
        val gone = songIds.filter { it in drop }.distinct()
        if (hash != null) recordPlayedDrops(id, gone, hash)
        if (markContentChanged(id)) nudgeSync(SyncNudge.CONTENT)
        markIndexMoved(id)
        gone.forEach { Timber.tag(PLAYED_TAG).i("Removed $it from queue \"${queue.title}\" ($id): ${drop[it]} [$trigger]") }
        return true
    }

    /** Saves [queue] with [songIds] in play order. Call inside the mutex. */
    private suspend fun writeSongs(queue: QueueEntity, songIds: List<String>, order: List<Int>?, original: List<String>? = null) {
        val id = queue.id
        val baseline = originalOrderBaseline(id)
        queueDao.upsertQueue(queue.copy(songCount = songIds.size))
        queueDao.replaceSongMaps(id, songIds.mapIndexed { index, songId -> QueueSongMapEntity(id, songId, index) })
        if (queue.shuffled && order != null) writeShuffleOrder(id, order) else shuffleOrderFile(id).delete()
        maintainOriginalOrder(id, baseline, preferred = original)
    }

    private suspend fun markIndexMoved(id: String) {
        val state = queueDao.getSyncState(id) ?: QueueSyncEntity(queueId = id)
        queueDao.upsertSyncState(state.copy(playbackAt = maxOf(state.playbackAt, state.playbackSyncedAt) + 1))
    }

    private fun playedDropsPath(id: String) = File(File(context.filesDir, "queue_played_drops"), id)

    private fun playedDropsFile(id: String) = JsonFile(playedDropsPath(id), PlayedDrops.serializer())

    /** Notes that queue [id], whose content hashed [before], just had [ids] taken out. */
    private suspend fun recordPlayedDrops(id: String, ids: Collection<String>, before: String) {
        val after = currentHash(id) ?: return
        val file = playedDropsFile(id)
        file.write(PlayedDrops.after(file.read(), ids, before, after))
    }

    /** The same for an edit the player saved, if all it did was take played episodes out. */
    private suspend fun notePlayedDrops(
        id: String,
        wasShuffled: Boolean,
        before: List<String>,
        beforeOrder: List<Int>?,
        beforeHash: String,
        after: List<String>,
    ) {
        val gone = removedPositions(before, after)?.mapTo(LinkedHashSet()) { before[it] } ?: return
        if (playedForRemoval(gone).size != gone.size) return
        val reduced = withoutEpisodes(before, beforeOrder, 0, gone) ?: return
        val shuffled = queueDao.getQueueOnce(id)?.shuffled == true
        if (reduced.songIds != after || shuffled != wasShuffled) return
        if (shuffled && reduced.shuffleOrder != readShuffleOrder(id)) return
        recordPlayedDrops(id, gone, beforeHash)
    }

    /**
     * Episodes just started or queued on purpose: any that count as played are kept until they
     * finish again, from the top, or from the place saved here if only YouTube says they were
     * played ([EpisodeProgress.keepsPlace]). Returns those.
     */
    suspend fun keepPlayed(episodeIds: Collection<String>): Set<String> = withContext(Dispatchers.IO) {
        val played = playedEpisodes(episodeIds, allEpisodes = true).keys
        val rows = played.chunked(QUERY_IDS).flatMap { databaseDao.episodePositions(it).first() }.associateBy { it.id }
        played.forEach {
            val keepsPlace = EpisodeProgress.keepsPlace(rows[it]?.playbackPosition, rows[it]?.duration, EpisodeMarks.finishedInApp(it))
            EpisodeMarks.set(it, EpisodeMarks.State.KEPT)
            if (!keepsPlace) databaseDao.updatePlaybackPosition(it, null)
            Timber.tag(PLAYED_TAG).i("Keeping $it: started or queued again after it was played${if (keepsPlace) ", at ${rows[it]?.playbackPosition} ms" else ""}")
        }
        played
    }

    /** "Mark watched": where [episodeId] is in each queue that is not archived, for Undo. */
    suspend fun placesOf(episodeId: String): List<QueuePlace> = withContext(Dispatchers.IO) {
        mutex.withLock {
            queueDao.allQueuesOnce().filter { !it.archived }.mapNotNull { queue ->
                val songIds = queueDao.getSongMapsOnce(queue.id).map { it.songId }
                if (episodeId !in songIds) return@mapNotNull null
                QueuePlace(
                    queueId = queue.id,
                    songIds = songIds,
                    shuffled = queue.shuffled,
                    shuffleOrder = if (queue.shuffled) readShuffleOrder(queue.id) else null,
                    originalOrder = readOriginalOrder(queue.id),
                    currentIndex = queue.currentIndex,
                    currentSongId = queue.currentSongId,
                    positionMs = queue.positionMs,
                )
            }
        }
    }

    /** Undo of "Mark watched" for a saved queue ([withEpisodeBack]). True if the episode went back. */
    suspend fun putBack(place: QueuePlace, episodeId: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val id = place.queueId
            val queue = queueDao.getQueueOnce(id) ?: return@withLock false
            val songIds = queueDao.getSongMapsOnce(id).map { it.songId }
            val order = if (queue.shuffled) readShuffleOrder(id) else null
            val restored = withEpisodeBack(songIds, queue.shuffled, order, queue.currentIndex, place, episodeId) ?: return@withLock false
            val current = restored.songIds[restored.index]
            writeSongs(
                queue.copy(
                    currentIndex = restored.index,
                    currentSongId = current,
                    positionMs = if (current == place.currentSongId && current == episodeId) place.positionMs else queue.positionMs,
                ),
                restored.songIds,
                restored.shuffleOrder,
                original = place.originalOrder.takeIf { restored.exact },
            )
            if (markContentChanged(id)) nudgeSync(SyncNudge.CONTENT)
            markIndexMoved(id)
            Timber.tag(PLAYED_TAG).i("Put $episodeId back in queue \"${queue.title}\" ($id)")
            true
        }
    }

    /** The same for the queue in the player, which saved the song itself: its place in the original order. */
    suspend fun putBackOriginalOrder(place: QueuePlace) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val original = place.originalOrder ?: return@withLock
            val now = queueDao.getSongMapsOnce(place.queueId).map { it.songId }
            if (now.sorted() != original.sorted() || readOriginalOrder(place.queueId) == original) return@withLock
            writeOriginalOrder(place.queueId, original)
            if (markContentChanged(place.queueId)) nudgeSync(SyncNudge.CONTENT)
        }
    }

    /** The shows of the episodes in queues that are not archived; null if there are no episodes. */
    suspend fun queuedEpisodeShows(): List<String>? = withContext(Dispatchers.IO) {
        val songIds = queueDao.allQueuesOnce().filter { !it.archived }.flatMap { queue -> queueDao.getSongMapsOnce(queue.id).map { it.songId } }
        val episodes = songIds.distinct().chunked(QUERY_IDS).flatMap { databaseDao.episodeIds(it) }
        if (episodes.isEmpty()) return@withContext null
        episodes.mapNotNull { databaseDao.song(it).first()?.song?.albumId?.takeIf { show -> show.startsWith("MPSP") } }.distinct()
    }

    enum class DropsOutcome { NOT_DROPS, LATER, TAKEN }

    /**
     * A sync conflict where the server's copy is what this device last had, less some played
     * episodes: the same ones come out here, and this device's own edits stand on top of the
     * server's revision, to be pushed. Not one this device is playing or has kept. [LATER] while
     * the queue in the player still has them ([loadedDrops] takes them out).
     */
    suspend fun takePlayedDrops(remote: RemoteQueue): DropsOutcome = withContext(Dispatchers.IO) {
        mutex.withLock {
            val id = remote.id
            val content = remote.content?.takeUnless { remote.deleted } ?: return@withLock DropsOutcome.NOT_DROPS
            val drops = content.playedDrops ?: return@withLock DropsOutcome.NOT_DROPS
            val state = queueDao.getSyncState(id) ?: return@withLock DropsOutcome.NOT_DROPS
            val hash = content.hash()
            if (state.deleted || drops.result != hash || state.syncedHash !in drops.from) return@withLock DropsOutcome.NOT_DROPS
            val queue = queueDao.getQueueOnce(id) ?: return@withLock DropsOutcome.NOT_DROPS
            val songIds = queueDao.getSongMapsOnce(id).mapTo(HashSet()) { it.songId }
            val drop = droppable(drops.ids).filterKeys { it in songIds }
            if (drop.isNotEmpty()) {
                if (isLoadedInPlayer(id)) {
                    _loadedDrops.tryEmit(drop)
                    return@withLock DropsOutcome.LATER
                }
                dropLocked(queue, drop, "sync")
            }
            queueDao.upsertSyncState(
                (queueDao.getSyncState(id) ?: state).copy(baseRev = remote.rev, syncedHash = hash, localHash = currentHash(id)),
            )
            DropsOutcome.TAKEN
        }
    }

    private suspend fun droppable(ids: Collection<String>): Map<String, String> {
        val rows = databaseDao.episodePositions(ids.take(QUERY_IDS)).first().associateBy { it.id }
        return ids
            .filter { id ->
                val row = rows[id]
                when (EpisodeMarks.state(id).takeIf { id != loadedSongId } ?: EpisodeMarks.State.KEPT.takeIf { id == loadedSongId }) {
                    EpisodeMarks.State.KEPT -> false
                    EpisodeMarks.State.FINISHED -> true
                    else ->
                        !EpisodeProgress.isPartWay(row?.playbackPosition, row?.duration) ||
                            EpisodeResumeHints.isOnYouTube(id) && EpisodeProgress.isPlayed(EpisodeResumeHints.youtubePercent(id))
                }
            }.associateWith { "played, says another device" }
    }

    /**
     * If all that changed here in queue [id] since the last sync is played episodes taken out: those
     * episodes, and this device's content hash. The server's copy can then be taken and they come
     * out of it too ([applyRemote]'s dropAgain).
     */
    suspend fun onlyPlayedDrops(id: String): Pair<Set<String>, String>? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val drops = playedDropsFile(id).read() ?: return@withLock null
            val state = queueDao.getSyncState(id)?.takeUnless { it.deleted } ?: return@withLock null
            if (state.syncedHash !in drops.from || currentHash(id) != drops.result) return@withLock null
            drops.ids.toSet() to drops.result
        }
    }

    /**
     * Queue sync: the Podcasts queue changed here and on another device since they last agreed.
     * Settled without a prompt ([PodcastQueue.merge]); the caller then pushes the merged queue.
     * False if there is nothing to merge into (no local queue, or the server's copy is deleted).
     */
    suspend fun applyPodcastMerge(remote: RemoteQueue): Boolean =
        applyMerge(remote) { existing, localIds, remoteIds ->
            val finished = finishedEpisodes((localIds + remoteIds).distinct()) - setOfNotNull(existing.currentSongId)
            val merged = PodcastQueue.merge(localIds, remoteIds, finished)
            val index = merged.indexOf(existing.currentSongId).takeIf { it >= 0 } ?: 0
            Merged(merged, index, if (merged.getOrNull(index) == existing.currentSongId) existing.positionMs else 0L)
        }

    /** The same for "Single songs" ([SingleSongs.merge]): the side edited last keeps its song and position. */
    suspend fun applySingleSongsMerge(remote: RemoteQueue): Boolean =
        applyMerge(remote) { existing, localIds, remoteIds ->
            val remoteIndex = remote.playback?.currentIndex?.takeIf { it in remoteIds.indices } ?: 0
            if ((queueDao.getSyncState(remote.id)?.editedAt ?: 0L) >= remote.editedAt) {
                Merged(
                    SingleSongs.merge(localIds, SingleSongs.waiting(remoteIds, remoteIndex)),
                    existing.currentIndex,
                    existing.positionMs,
                )
            } else {
                Merged(
                    SingleSongs.merge(remoteIds, SingleSongs.waiting(localIds, existing.currentIndex)),
                    remoteIndex,
                    remote.playback?.positionMs ?: 0L,
                )
            }
        }

    private class Merged(val songIds: List<String>, val index: Int, val positionMs: Long)

    private suspend fun applyMerge(
        remote: RemoteQueue,
        merge: suspend (existing: QueueEntity, localIds: List<String>, remoteIds: List<String>) -> Merged,
    ): Boolean {
        val applied = withContext(Dispatchers.IO) {
            mutex.withLock {
                val id = remote.id
                val content = remote.content?.takeUnless { remote.deleted } ?: return@withLock false
                val existing = queueDao.getQueueOnce(id) ?: return@withLock false
                val localIds = loadSongs(id).map { it.id }
                val remoteSongs = content.songs.map { it.toMediaMetadata() }
                val result = merge(existing, localIds, remoteSongs.map { it.id })
                val merged = result.songIds
                ensureSongsExist(remoteSongs)
                val baseline = originalOrderBaseline(id)
                queueDao.upsertQueue(
                    existing.copy(
                        shuffled = false,
                        currentIndex = result.index,
                        currentSongId = merged.getOrNull(result.index),
                        positionMs = result.positionMs,
                        songCount = merged.size,
                    ),
                )
                shuffleOrderFile(id).delete()
                queueDao.replaceSongMaps(id, merged.mapIndexed { i, songId -> QueueSongMapEntity(id, songId, i) })
                maintainOriginalOrder(id, baseline)
                // Agreed with the server's revision; the merged content is this device's edit on top of it.
                val state = queueDao.getSyncState(id) ?: QueueSyncEntity(queueId = id)
                queueDao.upsertSyncState(
                    state.copy(
                        baseRev = remote.rev,
                        syncedHash = content.hash(),
                        localHash = currentHash(id),
                        editedAt = System.currentTimeMillis(),
                        editedBy = syncDeviceName(context),
                        deleted = false,
                    ),
                )
                true
            }
        }
        if (applied) afterRemoteChange(remote.id)
        return applied
    }

    private suspend fun finishedEpisodes(songIds: List<String>): Set<String> = playedForRemoval(songIds).keys

    /** Most recently played, still-active queue + its songs. Used to restore on cold start. */
    suspend fun mostRecentQueue(): Pair<QueueEntity, List<MediaMetadata>>? = withContext(Dispatchers.IO) {
        val queue = queueDao.getActiveQueues().first().firstOrNull() ?: return@withContext null
        queue to loadSongs(queue.id)
    }

    suspend fun loadSongs(id: String): List<MediaMetadata> = withContext(Dispatchers.IO) {
        queueDao.getSongMapsOnce(id).mapNotNull { map -> databaseDao.song(map.songId).first()?.toMediaMetadata() }
    }

    /** Hides (never deletes) any queue untouched for a week. Call this periodically, not on every action. */
    suspend fun sweepStaleQueues() = withContext(Dispatchers.IO) {
        mutex.withLock {
            // Pinned queues are never auto-archived. Auto-archive stays on this device: each device
            // works it out from lastPlayedAt, which syncs, so it is not a content edit.
            val stale = queueDao.staleQueueIds(System.currentTimeMillis() - QueueEntity.ARCHIVE_AFTER_MS)
            autoArchivable(stale, pins.get()).forEach { queueDao.archiveQueue(it) }
        }
        sweepPlayed("periodic check")
    }

    private fun ensureSongsExist(items: List<MediaMetadata>) {
        items.forEach { databaseDao.insert(it) }
    }

    private fun List<MediaMetadata>.toSongMaps(queueId: String) =
        mapIndexed { index, song -> QueueSongMapEntity(queueId, song.id, index) }

    // ---- Queue sync ------------------------------------------------------------------------

    /** Every queue id this device knows of, live or deleted, with its sync state. */
    suspend fun syncSnapshot(): Pair<Set<String>, Map<String, QueueSyncEntity>> = withContext(Dispatchers.IO) {
        mutex.withLock {
            queueDao.allQueuesOnce().map { it.id }.toSet() to queueDao.allSyncStates().associateBy { it.queueId }
        }
    }

    suspend fun syncState(id: String): QueueSyncEntity? = withContext(Dispatchers.IO) { queueDao.getSyncState(id) }

    /** This device's content hash for queue [id], or null if there is no such queue. */
    suspend fun localContentHash(id: String): String? = withContext(Dispatchers.IO) {
        mutex.withLock { currentHash(id) }
    }

    private suspend fun currentHash(id: String): String? {
        val queue = queueDao.getQueueOnce(id) ?: return null
        val songIds = queueDao.getSongMapsOnce(id).map { it.songId }
        val order = if (queue.shuffled) readShuffleOrder(id) else null
        val original = originalOrderForHash(readOriginalOrder(id), realOrderOf(songIds, queue.shuffled, order))
        return contentHash(queue.title, queue.sourceKey, queue.shuffled, songIds, order, original, id in pins, id in handArchived)
    }

    /** Records a local content edit if [id]'s content really changed. True if it did. */
    private suspend fun markContentChanged(id: String): Boolean {
        val hash = currentHash(id) ?: return false
        val state = queueDao.getSyncState(id) ?: QueueSyncEntity(queueId = id)
        if (state.localHash == hash && !state.deleted) return false
        queueDao.upsertSyncState(
            state.copy(
                localHash = hash,
                editedAt = System.currentTimeMillis(),
                editedBy = syncDeviceName(context),
                deleted = false,
            ),
        )
        return true
    }

    private suspend fun markPlaybackChanged(id: String) {
        if (queueDao.getQueueOnce(id) == null) return
        val state = queueDao.getSyncState(id) ?: QueueSyncEntity(queueId = id)
        queueDao.upsertSyncState(state.copy(playbackAt = System.currentTimeMillis()))
    }

    /** What to send for queue [id]: its content and hash, and its playback state. */
    suspend fun exportForSync(id: String): Triple<QueueContent, String, PlaybackState>? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val queue = queueDao.getQueueOnce(id) ?: return@withLock null
            val maps = queueDao.getSongMapsOnce(id)
            val songs = maps.mapNotNull { map -> databaseDao.song(map.songId).first()?.toMediaMetadata()?.toSyncSong() }
            if (songs.size != maps.size) return@withLock null
            val drops = playedDropsFile(id).read()
            val hash = currentHash(id)
            val episodes = songs.filter { it.isEpisode }.map { it.id } + drops?.ids.orEmpty()
            val content = QueueContent(
                title = queue.title,
                sourceKey = queue.sourceKey,
                shuffled = queue.shuffled,
                songs = songs,
                shuffleOrder = if (queue.shuffled) readShuffleOrder(id) else null,
                createdAt = queue.createdAt,
                // A queue with no original order yet sends its real order, the same as its baseline.
                originalOrder = readOriginalOrder(id) ?: savedRealOrder(id),
                // Always sent, so the other device can tell "not pinned" from an older client's silence.
                pinned = id in pins,
                archived = id in handArchived,
                episodeMarks = episodes.distinct().mapNotNull { episode -> EpisodeMarks.get(episode)?.takeIf(::maySend)?.let { episode to it } }.toMap(),
                playedDrops = drops?.takeIf { it.result == hash },
                suggestedSongs = suggestedSongsFile(id).read(),
            )
            Triple(content, content.hash(), queue.toPlaybackState())
        }
    }

    /**
     * While the first clear-out is held, a mark that only YouTube's word made stays on this device:
     * a device that is released, or whose older build cannot tell such a mark from a finish in the
     * app, would take the episode out and send that back here.
     */
    private fun maySend(mark: EpisodeMarks.Mark) = mark.video == null || sweepGate.isOpen()

    suspend fun exportPlayback(id: String): PlaybackState? = withContext(Dispatchers.IO) {
        queueDao.getQueueOnce(id)?.toPlaybackState()
    }

    private fun QueueEntity.toPlaybackState() = PlaybackState(currentIndex, currentSongId, positionMs, lastPlayedAt)

    /** Updates [id]'s sync state in place (after the server accepted a push, for example). */
    suspend fun updateSyncState(id: String, transform: (QueueSyncEntity) -> QueueSyncEntity) = withContext(Dispatchers.IO) {
        mutex.withLock {
            queueDao.upsertSyncState(transform(queueDao.getSyncState(id) ?: QueueSyncEntity(queueId = id)))
        }
    }

    /**
     * Makes the local queue match the server's [remote] copy: creates or overwrites it, or deletes
     * it for a tombstone. Unless [force] (the user chose the server's copy), this backs off and
     * returns false if the queue was edited here since the sync decided, which the next sync sees
     * as a conflict. A queue loaded in the player is reloaded from the database afterwards.
     */
    /**
     * Queue sync (row 195): if [remote]'s content can be applied to queue [id] while it plays here
     * without stopping the song (see [com.metrolist.music.playback.queue.liveRemovalIndex]), the
     * playing song's play-order index once it is applied; else null.
     */
    suspend fun liveApplyIndex(id: String, remote: QueueContent): Int? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val queue = queueDao.getQueueOnce(id) ?: return@withLock null
            val songIds = queueDao.getSongMapsOnce(id).map { it.songId }
            com.metrolist.music.playback.queue.liveRemovalIndex(
                localSongs = songIds,
                localShuffled = queue.shuffled,
                localOrder = if (queue.shuffled) readShuffleOrder(id) else null,
                currentIndex = queue.currentIndex,
                remoteSongs = remote.songs.map { it.id },
                remoteShuffled = remote.shuffled,
                remoteOrder = remote.shuffleOrder,
            )
        }
    }

    /**
     * [livePlayingIndex]: the queue is playing here and the change is being applied live (row 195),
     * so this device's playback stands: the playing song keeps its place at that index, and the
     * server's playback state is not taken.
     */
    suspend fun applyRemote(
        remote: RemoteQueue,
        force: Boolean = false,
        livePlayingIndex: Int? = null,
        // Row 260: the local content this may replace, when it is not the last synced one.
        replacing: String? = null,
        // Row 252: played episodes this device had taken out, to take out of the server's copy too.
        dropAgain: Set<String> = emptySet(),
    ): Boolean = withContext(Dispatchers.IO) {
        val applied = mutex.withLock {
            val id = remote.id
            val state = queueDao.getSyncState(id)
            if (!force && state != null && !state.deleted && currentHash(id) != (replacing ?: state.syncedHash)) return@withLock false
            val content = remote.content
            if (remote.deleted || content == null) {
                shuffleOrderFile(id).delete()
                originalOrderFile(id).delete()
                seenPlaylistFile(id).delete()
                suggestedSongsPath(id).delete()
                playedDropsPath(id).delete()
                pins.set(id, false)
                handArchived.set(id, false)
                queueDao.deleteQueue(id)
                queueDao.upsertSyncState(
                    (state ?: QueueSyncEntity(queueId = id)).copy(
                        baseRev = remote.rev,
                        syncedHash = TOMBSTONE_HASH,
                        localHash = null,
                        editedAt = remote.editedAt,
                        editedBy = remote.editedBy,
                        deleted = true,
                    ),
                )
                return@withLock true
            }
            val existing = queueDao.getQueueOnce(id)
            val songs = content.songs.map { it.toMediaMetadata() }
            ensureSongsExist(songs)
            val originalBaseline = if (existing != null) originalOrderBaseline(id) else null
            val takePlayback = livePlayingIndex == null && remote.playback != null &&
                remote.playbackAt > maxOf(state?.playbackAt ?: 0L, state?.playbackSyncedAt ?: 0L)
            val playback = if (takePlayback) {
                remote.playback
            } else if (livePlayingIndex != null && existing != null) {
                PlaybackState(livePlayingIndex, existing.currentSongId, existing.positionMs, existing.lastPlayedAt)
            } else if (existing != null) {
                // Row 252: songs may have gone from before the current one, or it may have gone itself.
                val oldIds = queueDao.getSongMapsOnce(id).map { it.songId }
                followCurrent(existing, oldIds, songs.map { it.id })
            } else {
                null
            }
            if (takePlayback) adoptSyncedEpisodePosition(remote.playback)
            val lastPlayedAt = maxOf(existing?.lastPlayedAt ?: 0L, playback?.lastPlayedAt ?: 0L, if (existing == null) remote.editedAt else 0L)
            // An older client sends neither flag: keep this device's.
            content.pinned?.let { pins.set(id, it) }
            content.archived?.let { handArchived.set(id, it) }
            val archived = id in handArchived ||
                ((existing?.archived ?: false) && !playedRecently(lastPlayedAt) && id !in pins)
            queueDao.upsertQueue(
                QueueEntity(
                    id = id,
                    title = content.title,
                    sourceKey = content.sourceKey,
                    shuffled = content.shuffled,
                    currentIndex = playback?.currentIndex ?: existing?.currentIndex ?: 0,
                    currentSongId = playback?.currentSongId ?: existing?.currentSongId ?: songs.firstOrNull()?.id,
                    positionMs = playback?.positionMs ?: existing?.positionMs ?: 0L,
                    songCount = songs.size,
                    createdAt = existing?.createdAt ?: content.createdAt.takeIf { it > 0 } ?: remote.editedAt,
                    lastPlayedAt = lastPlayedAt,
                    archived = archived,
                ),
            )
            queueDao.replaceSongMaps(id, songs.toSongMaps(id))
            val order = content.shuffleOrder
            if (content.shuffled && order != null && order.size == songs.size) writeShuffleOrder(id, order) else shuffleOrderFile(id).delete()
            // Row 201: the server's original order when it has one; from an older client (which
            // drops it) this device's own, brought up to date with the new songs.
            maintainOriginalOrder(id, originalBaseline, preferred = content.originalOrder)
            // An older client drops this, and may have added suggestions of its own.
            (content.suggestedSongs ?: suggestedSongsFile(id).read()?.copy(complete = false))?.let { suggestedSongsFile(id).write(it) }
            val hash = content.hash()
            queueDao.upsertSyncState(
                (state ?: QueueSyncEntity(queueId = id)).copy(
                    baseRev = remote.rev,
                    syncedHash = hash,
                    localHash = hash,
                    editedAt = remote.editedAt,
                    editedBy = remote.editedBy,
                    playbackAt = if (takePlayback) remote.playbackAt else state?.playbackAt ?: 0L,
                    playbackSyncedAt = maxOf(state?.playbackSyncedAt ?: 0L, remote.playbackAt),
                    deleted = false,
                ),
            )
            if (dropAgain.isNotEmpty()) queueDao.getQueueOnce(id)?.let { dropLocked(it, droppable(dropAgain), "sync") }
            true
        }
        if (applied) afterRemoteChange(remote.id)
        applied
    }

    /** This device's place in a queue whose songs change from [before] to [after]. */
    private fun followCurrent(queue: QueueEntity, before: List<String>, after: List<String>): PlaybackState {
        val current = queue.currentSongId
        if (after.getOrNull(queue.currentIndex) == current) {
            return PlaybackState(queue.currentIndex, current, queue.positionMs, queue.lastPlayedAt)
        }
        val at = after.indexOf(current)
        if (at >= 0) return PlaybackState(at, current, queue.positionMs, queue.lastPlayedAt)
        val stayed = after.toSet()
        val next = before.take(queue.currentIndex).count { it in stayed }.coerceIn(0, maxOf(after.size - 1, 0))
        return PlaybackState(next, after.getOrNull(next), 0L, queue.lastPlayedAt)
    }

    /** Takes the server's newer playback state for [remote]'s queue (never a conflict). */
    suspend fun applyRemotePlayback(remote: RemoteQueue) = withContext(Dispatchers.IO) {
        val playback = remote.playback ?: return@withContext
        val applied = mutex.withLock {
            val existing = queueDao.getQueueOnce(remote.id) ?: return@withLock false
            val lastPlayedAt = maxOf(existing.lastPlayedAt, playback.lastPlayedAt)
            val index = playback.currentIndex.coerceIn(0, maxOf(existing.songCount - 1, 0))
            queueDao.updatePlaybackState(
                id = remote.id,
                index = index,
                songId = playback.currentSongId,
                positionMs = playback.positionMs,
                timestamp = lastPlayedAt,
            )
            // Played elsewhere brings an auto-archived queue back. One archived by hand stays until
            // it is restored, which comes as a content change.
            if (existing.archived && playedRecently(lastPlayedAt) && remote.id !in handArchived) {
                queueDao.unarchiveQueue(remote.id, lastPlayedAt)
            }
            adoptSyncedEpisodePosition(playback)
            val state = queueDao.getSyncState(remote.id) ?: QueueSyncEntity(queueId = remote.id)
            queueDao.upsertSyncState(state.copy(playbackAt = remote.playbackAt, playbackSyncedAt = remote.playbackAt))
            // Only a real move reloads the player. Reloading marks the queue played here, which
            // the other device receives as newer; if that also reloaded, the two would echo forever.
            existing.currentIndex != index || existing.currentSongId != playback.currentSongId ||
                existing.positionMs != playback.positionMs
        }
        if (applied) afterRemoteChange(remote.id)
    }

    /**
     * Row 252: an episode's own position (song.playbackPosition, which the listened marker and
     * restoreEpisodePosition read) is kept per device, and the synced queue's position is the only
     * copy of another device's. Starting another episode in the Podcasts queue resets that queue
     * position to 0, so it was lost: one device reached the episode another had stopped in
     * with nothing to resume from. Saving the synced current episode's position as it arrives
     * keeps it whatever later happens to the queue (furthest wins, see
     * [EpisodeProgress.syncedPositionToSave]). Call inside the mutex, on the IO dispatcher.
     */
    private suspend fun adoptSyncedEpisodePosition(playback: PlaybackState?) {
        val songId = playback?.currentSongId ?: return
        if (playback.positionMs < EpisodeProgress.MIN_SAVED_POSITION_MS) return
        if (databaseDao.song(songId).first()?.song?.isEpisode != true) return
        val position = EpisodeProgress.syncedPositionToSave(databaseDao.getPlaybackPosition(songId), playback.positionMs) ?: return
        databaseDao.updatePlaybackPosition(songId, position)
        Timber.d("Queue sync: saved episode $songId at ${position}ms from another device")
    }

    private fun playedRecently(lastPlayedAt: Long) =
        lastPlayedAt > System.currentTimeMillis() - QueueEntity.ARCHIVE_AFTER_MS

    private fun afterRemoteChange(id: String) {
        // Row 252: an older build may have sent a played episode back.
        scope.launch { runCatching { sweepPlayed("sync") }.onFailure { Timber.tag(PLAYED_TAG).e(it, "Sweep after a sync failed") } }
        if (!isLoadedInPlayer(id)) return
        reloadPending[id] = System.currentTimeMillis() + RELOAD_GRACE_MS
        _reloadRequests.tryEmit(id)
    }

    private companion object {
        /** How long a stale player copy is kept from saving over a synced queue, at most. */
        const val RELOAD_GRACE_MS = 5_000L

        /** SQLite on older Android takes at most 999 values in one query. */
        const val QUERY_IDS = 900

        /** Every removal of a played episode (episode, queue, reason) is logged under this tag. */
        const val PLAYED_TAG = "PlayedEpisodes"

        const val HOST_UNKNOWN = "not known yet whether it is a podcast-feed episode"
    }
}
