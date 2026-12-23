/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.content.Context
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.util.concurrent.ListenableFuture
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.queue.QueueBoard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Row 81: what the car's requests do, against a real (in-memory) database and QueueBoard. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CarRequestsTest {
    private lateinit var database: InternalDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var board: QueueBoard
    private lateinit var callback: MediaLibrarySessionCallback

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, InternalDatabase::class.java).build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        board = QueueBoard(database.queueDao, database.dao, scope, context)
        callback = MediaLibrarySessionCallback(context, MusicDatabase(database), bare(), board)
    }

    @After
    fun tearDown() {
        callback.release()
        scope.cancel()
        database.close()
    }

    @Test
    fun `an empty voice request never sets an empty queue`() {
        // "Play some music on FletchTunes" in the car: Media3 sends no media id and a blank query,
        // and puts whatever list comes back into the player. Only a failed request leaves the
        // player as it was.
        assertNull(songsSet(voiceRequest("")))
    }

    @Test
    fun `browsing still works after the app started a queue itself`() {
        val id = runBlocking { board.startQueue("list:Road", "Road", listOf(MediaMetadata("a", "a", emptyList(), 100))) }
        // Fails on purpose: Media3 is to leave the player to the app.
        assertNull(songsSet(MediaItem.Builder().setMediaId("$AA_QUEUES/$id").build()))
        val children = callback.onGetChildren(bare<MediaLibrarySession>(), bare(), MusicService.ROOT, 0, 100, null)
        assertTrue(await(children))
        assertFalse(children.isCancelled)
    }

    private fun voiceRequest(query: String) =
        MediaItem.Builder()
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery(query).build())
            .build()

    /** The songs Media3 would put in the player for [request], or null if it would leave the player alone. */
    private fun songsSet(request: MediaItem): List<String>? {
        val future = callback.onSetMediaItems(bare<MediaSession>(), bare(), mutableListOf(request), C.INDEX_UNSET, C.TIME_UNSET)
        assertTrue("the request never finished", await(future))
        return runCatching { future.get().mediaItems.map { it.mediaId } }.getOrNull()
    }

    /** Runs the main looper until [future] is done, which work handed to the main thread needs. */
    private fun await(future: ListenableFuture<*>): Boolean {
        val deadline = System.nanoTime() + 20_000_000_000L
        while (!future.isDone && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return future.isDone
    }

    /** An instance with nothing set up, for arguments that are only passed along. */
    private inline fun <reified T> bare(): T {
        val unsafe = Class.forName("sun.misc.Unsafe")
        val instance = unsafe.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return unsafe.getMethod("allocateInstance", Class::class.java).invoke(instance, T::class.java) as T
    }
}
