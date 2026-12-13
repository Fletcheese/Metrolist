package com.metrolist.music.playback.queue

import com.metrolist.music.db.entities.QueueEntity
import com.metrolist.music.playback.queue.sync.QueueContent
import com.metrolist.music.playback.queue.sync.SyncJson
import com.metrolist.music.playback.queue.sync.SyncSong
import com.metrolist.music.playback.queue.sync.hash
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class QueueFlagsTest {
    private fun queue(id: String) = QueueEntity(id = id, title = id, createdAt = 0L, lastPlayedAt = 0L)

    // --- Queues list order and the sweep ---

    @Test
    fun pinnedQueuesComeFirstKeepingTheirOrder() {
        val queues = listOf(queue("a"), queue("b"), queue("c"), queue("d"))
        assertEquals(listOf("b", "d", "a", "c"), pinnedFirst(queues, setOf("d", "b")).map { it.id })
    }

    @Test
    fun sweepNeverArchivesAPinnedQueue() {
        assertEquals(listOf("a", "c"), autoArchivable(listOf("a", "b", "c"), setOf("b", "z")))
    }

    // --- The id-set file ---

    @Test
    fun idSetPersistsAcrossInstances() {
        val dir = Files.createTempDirectory("queueflags").toFile()
        try {
            val file = File(dir, "queue_pinned_ids")
            val first = QueueIdSet(file)
            assertTrue(first.set("q1", true))
            assertFalse(first.set("q1", true)) // no change
            assertTrue(first.set("q2", true))
            assertTrue(first.set("q1", false))
            assertEquals(setOf("q2"), QueueIdSet(file).get())
            assertTrue("q2" in QueueIdSet(file))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun missingFileIsAnEmptySet() {
        assertEquals(emptySet<String>(), QueueIdSet(File("does-not-exist/nowhere")).get())
    }

    // --- Sync: the new fields stay compatible ---

    private val plain = QueueContent(title = "Mix", songs = listOf(SyncSong(id = "a"), SyncSong(id = "b")))

    @Test
    fun unsetOrFalseFlagsLeaveTheHashAsBefore() {
        // An older client's content (no flags) and a new client's unpinned, unarchived content
        // hash the same, so upgrading does not turn every queue into a local edit.
        assertEquals(plain.hash(), plain.copy(pinned = false, archived = false).hash())
    }

    @Test
    fun pinningOrArchivingChangesTheHash() {
        assertNotEquals(plain.hash(), plain.copy(pinned = true).hash())
        assertNotEquals(plain.hash(), plain.copy(archived = true).hash())
        assertNotEquals(plain.copy(pinned = true).hash(), plain.copy(archived = true).hash())
    }

    @Test
    fun olderClientJsonDecodesWithNoFlags() {
        val old = """{"title":"Mix","songs":[{"id":"a"}],"shuffled":false}"""
        val content = SyncJson.decodeFromString<QueueContent>(old)
        assertNull(content.pinned)
        assertNull(content.archived)
    }

    @Test
    fun flagsRoundTripAndOlderClientsIgnoreThem() {
        val json = SyncJson.encodeToString(plain.copy(pinned = true, archived = false))
        assertTrue(json.contains("\"pinned\":true"))
        val back = SyncJson.decodeFromString<QueueContent>(json)
        assertEquals(true, back.pinned)
        assertEquals(false, back.archived)
    }
}
