/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queue

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The player tells where an episode was left just before it says that another item is loaded. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class EpisodeLeftAtTest {
    private val kept = mutableListOf<Long>()
    private var leftAt: Long? = null
    private var lastPause = 0L
    private val player =
        ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build().apply {
            addListener(
                object : Player.Listener {
                    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                        placeLeft(oldPosition, newPosition)?.let { leftAt = it }
                    }

                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        if (lastPause > 0) kept += placeToKeep(leftAt, lastPause)
                        leftAt = null
                    }
                },
            )
        }

    private fun items(vararg ids: String) = ids.map { MediaItem.Builder().setMediaId(it).setUri("https://example.com/$it").build() }

    @After
    fun release() = player.release()

    @Test
    fun `an episode moved while paused keeps its new place when another queue opens`() {
        player.setMediaItems(items("episode1", "episode2"), 0, 90_000)
        lastPause = 90_000
        player.seekTo(77_000)
        assertEquals("still on it", null, leftAt)

        player.setMediaItems(items("song1"), 0, 5_000)
        assertEquals(listOf(77_000L), kept)
    }

    @Test
    fun `also when another episode of the same queue is picked`() {
        player.setMediaItems(items("episode1", "episode2"), 0, 90_000)
        lastPause = 90_000
        player.seekTo(120_000)
        player.seekTo(1, 0)
        assertEquals(listOf(120_000L), kept)
    }

    @Test
    fun `without a word from the player the last known place is kept`() {
        assertEquals(90_000L, placeToKeep(null, 90_000))
    }
}
