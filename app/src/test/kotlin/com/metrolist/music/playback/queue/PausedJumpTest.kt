/*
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

/** A jump within the song while paused changes nothing else in the player, so it has to be saved by itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PausedJumpTest {
    private val saved = mutableListOf<Long>()
    private val others = mutableListOf<Int>()
    private val player =
        ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build().apply {
            addListener(
                object : Player.Listener {
                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo,
                        newPosition: Player.PositionInfo,
                        reason: Int,
                    ) {
                        if (jumpedWhilePaused(reason, playWhenReady, oldPosition, newPosition)) saved += currentPosition
                    }

                    override fun onEvents(player: Player, events: Player.Events) {
                        for (event in listOf(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_TIMELINE_CHANGED)) {
                            if (events.contains(event)) others += event
                        }
                    }
                },
            )
        }

    @After
    fun release() = player.release()

    @Test
    fun `it is saved at the new place, and only then`() {
        player.setMediaItems(listOf("a", "b").map { MediaItem.Builder().setMediaId(it).setUri("https://example.com/$it").build() }, 0, 90_000)
        assertEquals("opening a queue at its place is not a jump", emptyList<Long>(), saved)
        others.clear()

        player.seekTo(77_000)
        assertEquals(listOf(77_000L), saved)
        assertEquals("none of the events that saved the place until now", emptyList<Int>(), others)

        player.seekTo(77_000)
        player.seekTo(1, 5_000)
        assertEquals("the same place, and another song, which is saved as a song change", listOf(77_000L), saved)

        player.playWhenReady = true
        player.seekTo(9_000)
        assertEquals("while playing the timer saves it", listOf(77_000L), saved)
    }
}
