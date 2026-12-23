/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Adapted from OuterTune's `QueueDao.kt` (GPL-3.0, https://github.com/OuterTune/OuterTune)
 * for FletchTunes' parallel-queue feature.
 */

package com.metrolist.music.db.daos

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.metrolist.music.db.entities.QueueEntity
import com.metrolist.music.db.entities.QueueSongMapEntity
import com.metrolist.music.db.entities.QueueSyncEntity
import kotlinx.coroutines.flow.Flow

data class QueueEpisodeCount(val queueId: String, val episodes: Int)

@Dao
interface QueueDao {
    @Query("SELECT * FROM queue WHERE archived = 0 ORDER BY lastPlayedAt DESC")
    fun getActiveQueues(): Flow<List<QueueEntity>>

    @Query("SELECT * FROM queue WHERE archived = 1 ORDER BY lastPlayedAt DESC")
    fun getArchivedQueues(): Flow<List<QueueEntity>>

    @Query("SELECT * FROM queue WHERE id = :id")
    fun getQueue(id: String): Flow<QueueEntity?>

    @Query("SELECT * FROM queue WHERE id = :id")
    suspend fun getQueueOnce(id: String): QueueEntity?

    @Query("SELECT * FROM queue WHERE sourceKey = :sourceKey AND archived = 0 ORDER BY lastPlayedAt DESC LIMIT 1")
    suspend fun findActiveBySourceKey(sourceKey: String): QueueEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertQueue(queue: QueueEntity)

    @Query("DELETE FROM queue WHERE id = :id")
    suspend fun deleteQueue(id: String)

    @Query("UPDATE queue SET archived = 1 WHERE id = :id")
    suspend fun archiveQueue(id: String)

    @Query("UPDATE queue SET archived = 0, lastPlayedAt = :now WHERE id = :id")
    suspend fun unarchiveQueue(id: String, now: Long)

    /** The auto-archive sweep: anything untouched for ARCHIVE_AFTER_MS gets hidden, not deleted. */
    @Query("UPDATE queue SET archived = 1 WHERE archived = 0 AND lastPlayedAt < :cutoff")
    suspend fun archiveStaleQueues(cutoff: Long)

    /** The sweep's candidates; QueueBoard leaves pinned queues out before archiving. */
    @Query("SELECT id FROM queue WHERE archived = 0 AND lastPlayedAt < :cutoff")
    suspend fun staleQueueIds(cutoff: Long): List<String>

    /** FletchTunes (row 187): how many of each queue's songs are podcast episodes, for its icon. */
    @Query(
        "SELECT queue_song_map.queueId AS queueId, SUM(CASE WHEN song.isEpisode = 1 THEN 1 ELSE 0 END) AS episodes " +
            "FROM queue_song_map JOIN song ON song.id = queue_song_map.songId GROUP BY queue_song_map.queueId",
    )
    fun episodeCounts(): Flow<List<QueueEpisodeCount>>

    @Query("UPDATE queue SET lastPlayedAt = :timestamp WHERE id = :id")
    suspend fun touch(id: String, timestamp: Long)

    @Query(
        "UPDATE queue SET currentIndex = :index, currentSongId = :songId, positionMs = :positionMs, " +
            "lastPlayedAt = :timestamp WHERE id = :id",
    )
    suspend fun updatePlaybackState(
        id: String,
        index: Int,
        songId: String?,
        positionMs: Long,
        timestamp: Long,
    )

    @Query(
        "UPDATE queue SET currentIndex = :index, currentSongId = :songId, positionMs = :positionMs " +
            "WHERE id = :id",
    )
    suspend fun updatePlaybackPosition(
        id: String,
        index: Int,
        songId: String?,
        positionMs: Long,
    )

    @Query("UPDATE queue SET shuffled = :shuffled WHERE id = :id")
    suspend fun updateShuffled(id: String, shuffled: Boolean)

    /** FletchTunes (row 260): links a queue to its playlist. */
    @Query("UPDATE queue SET sourceKey = :sourceKey WHERE id = :id")
    suspend fun updateSourceKey(id: String, sourceKey: String)

    @Query("UPDATE queue SET title = :title WHERE id = :id")
    suspend fun renameQueue(id: String, title: String)

    @Query("UPDATE queue SET songCount = :count WHERE id = :id")
    suspend fun updateSongCount(id: String, count: Int)

    @Query("SELECT * FROM queue_song_map WHERE queueId = :queueId ORDER BY position ASC")
    fun getSongMaps(queueId: String): Flow<List<QueueSongMapEntity>>

    @Query("SELECT * FROM queue_song_map WHERE queueId = :queueId ORDER BY position ASC")
    suspend fun getSongMapsOnce(queueId: String): List<QueueSongMapEntity>

    @Query("DELETE FROM queue_song_map WHERE queueId = :queueId")
    suspend fun clearSongMaps(queueId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSongMaps(maps: List<QueueSongMapEntity>)

    /**
     * Atomically replaces a queue's full song list. Room wraps this in a single transaction
     * (and the underlying DB is WAL-mode), so this is safe against a process kill mid-write —
     * either the whole replace lands or none of it does, unlike the old `ObjectOutputStream`
     * truncate-and-rewrite file format this is replacing.
     */
    @Transaction
    suspend fun replaceSongMaps(queueId: String, maps: List<QueueSongMapEntity>) {
        clearSongMaps(queueId)
        if (maps.isNotEmpty()) insertSongMaps(maps)
        updateSongCount(queueId, maps.size)
    }

    // FletchTunes queue sync (playback/queue/sync/): every queue, archived ones included, and
    // the per-queue sync state that outlives a deleted queue as its tombstone.
    @Query("SELECT * FROM queue")
    suspend fun allQueuesOnce(): List<QueueEntity>

    @Query("SELECT * FROM queue_sync WHERE queueId = :id")
    suspend fun getSyncState(id: String): QueueSyncEntity?

    @Query("SELECT * FROM queue_sync")
    suspend fun allSyncStates(): List<QueueSyncEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSyncState(state: QueueSyncEntity)
}
