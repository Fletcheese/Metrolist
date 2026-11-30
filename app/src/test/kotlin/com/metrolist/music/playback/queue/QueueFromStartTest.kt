package com.metrolist.music.playback.queue

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/** Row 218: "Play from beginning" on the Queues tab starts a queue's first song in play order at 0:00. */
class QueueFromStartTest {
    private class FakePlayer(
        var state: Int = Player.STATE_READY,
        var playWhenReady: Boolean = false,
        val count: Int = 6,
    ) {
        val writes = mutableListOf<String>()
        val player: Player =
            Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
                when (method.name) {
                    "getPlaybackState" -> state
                    "getPlayWhenReady" -> playWhenReady
                    "getMediaItemCount" -> count
                    "setPlayWhenReady" -> {
                        playWhenReady = args!![0] as Boolean
                        writes += "setPlayWhenReady($playWhenReady)"
                        null
                    }
                    "seekTo" -> {
                        writes += "seekTo(" + args!!.joinToString(", ") + ")"
                        null
                    }
                    "prepare" -> {
                        writes += "prepare"
                        state = Player.STATE_BUFFERING
                        null
                    }
                    else -> {
                        if (!method.name.startsWith("get") && !method.name.startsWith("is") && !method.name.startsWith("has")) {
                            writes += method.name
                        }
                        if (method.returnType == Boolean::class.javaPrimitiveType) false else null
                    }
                }
            } as Player
    }

    @Test
    fun `another queue is reloaded, the playing queue is seeked in place`() {
        assertTrue(fromStartReloads("a", loadedQueueId = "b", playerItemCount = 5))
        assertTrue(fromStartReloads("a", loadedQueueId = null, playerItemCount = 0))
        assertFalse(fromStartReloads("a", loadedQueueId = "a", playerItemCount = 5))
    }

    @Test
    fun `the loaded queue with an empty player is reloaded`() {
        assertTrue(fromStartReloads("a", loadedQueueId = "a", playerItemCount = 0))
    }

    @Test
    fun `unshuffled queue mid song seeks to its first song at zero and plays`() {
        val p = FakePlayer(playWhenReady = true)
        assertTrue(seekToQueueStart(p.player, listOf(0, 1, 2, 3, 4, 5)))
        assertEquals(listOf("seekTo(0, 0)", "setPlayWhenReady(true)"), p.writes)
    }

    @Test
    fun `shuffled queue starts the first song of its shuffle order, shuffle untouched`() {
        val p = FakePlayer()
        assertTrue(seekToQueueStart(p.player, listOf(2, 5, 0, 4, 1, 3)))
        assertEquals(listOf("seekTo(2, 0)", "setPlayWhenReady(true)"), p.writes)
        assertFalse(p.writes.any { it.contains("Shuffle") })
    }

    @Test
    fun `paused queue starts playing`() {
        val p = FakePlayer(playWhenReady = false)
        seekToQueueStart(p.player, listOf(3, 0, 1))
        assertTrue(p.playWhenReady)
    }

    @Test
    fun `idle player is prepared before the seek`() {
        val p = FakePlayer(state = Player.STATE_IDLE)
        seekToQueueStart(p.player, listOf(1, 0))
        assertEquals(listOf("prepare", "seekTo(1, 0)", "setPlayWhenReady(true)"), p.writes)
    }

    @Test
    fun `nothing to play does nothing`() {
        val p = FakePlayer(count = 0)
        assertFalse(seekToQueueStart(p.player, emptyList()))
        assertFalse(seekToQueueStart(p.player, listOf(0)))
        assertTrue(p.writes.isEmpty())
    }

    @Test
    fun `no playlist edits, only one seek and one play`() {
        val p = FakePlayer()
        seekToQueueStart(p.player, listOf(4, 0, 1, 2, 3))
        assertFalse(p.writes.any { it.contains("MediaItem") })
        assertEquals(1, p.writes.count { it.startsWith("seekTo") })
    }
}
