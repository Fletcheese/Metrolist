package com.metrolist.music.logging

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlTrackerTest {
    private val events = mutableListOf<Pair<String, Map<String, Any?>>>()
    private val timers = mutableListOf<() -> Unit>()
    private var clock = 1_000L
    private val controls =
        ControlTracker(
            log = { name, fields -> events += name to fields.toMap().filterValues { it != null } },
            enabled = { true },
            clock = { clock },
            later = { _, action -> timers += action },
        )

    private val car = Caller("car", "some.car.app")
    private val paused = PlayerMoment(playWhenReady = false, isPlaying = false, song = "song1", index = 0, positionMs = 50_000, shuffle = false, repeat = 0)
    private val playing = paused.copy(playWhenReady = true, isPlaying = true)

    private fun result() = events.last().second["result"]

    @Test
    fun `play is over once there is sound, and says how long that took`() {
        controls.pressed(car, "play_pause", paused, "projection")
        assertEquals(
            mapOf("cid" to 1, "from" to "car", "caller" to "some.car.app", "action" to "play_pause", "was" to "paused", "song" to "song1", "car" to "projection"),
            events.single().second,
        )
        controls.changed(paused.copy(playWhenReady = true))
        assertTrue(controls.waiting)
        clock += 1_500
        controls.changed(playing)
        assertEquals(mapOf("cid" to 1, "action" to "play_pause", "result" to "playing", "ms" to 1_500L), events.last().second)
        assertFalse(controls.waiting)
        timers.single()()
        assertEquals(2, events.size)
    }

    @Test
    fun `pause, next, previous, shuffle and repeat each say what they did`() {
        controls.pressed(car, "play_pause", playing, null)
        controls.changed(paused)
        assertEquals("paused", result())

        controls.pressed(car, "next", playing, null)
        controls.changed(playing.copy(song = "song2", index = 1, isPlaying = false))
        assertTrue("still loading", controls.waiting)
        controls.changed(playing.copy(song = "song2", index = 1, positionMs = 0))
        assertEquals("other_song", result())
        assertEquals("song2", events.last().second["song"])

        controls.pressed(car, "previous", playing, null)
        controls.changed(playing.copy(positionMs = 0))
        assertEquals("moved_within", result())

        controls.pressed(car, "shuffle", playing, null)
        controls.changed(playing.copy(shuffle = true))
        assertEquals("on", result())

        controls.pressed(car, "repeat", playing, null)
        controls.changed(playing.copy(repeat = 2))
        assertEquals("mode_2", result())
    }

    @Test
    fun `a press that changes nothing says so after a while`() {
        controls.pressed(car, "next", playing, null)
        clock += 1_000
        controls.changed(playing.copy(positionMs = 51_000))
        assertTrue("playing on is not a change", controls.waiting)
        timers.single()()
        assertEquals("no_change", result())

        controls.pressed(car, "play_pause", paused, null)
        controls.changed(paused.copy(playWhenReady = true))
        timers.last()()
        assertEquals("not_playing", result())
    }

    @Test
    fun `pressing again before the first turned out replaces it`() {
        controls.pressed(car, "next", playing, null)
        controls.pressed(car, "next", playing, null)
        assertEquals(listOf("control", "control.end", "control"), events.map { it.first })
        assertEquals("replaced", events[1].second["result"])
        controls.done()
        assertEquals("done", result())
    }

    @Test
    fun `who asked is told by package, and unsure stays unknown`() {
        val app = "example.app"

        fun kind(name: String) = Caller.of(name, app).kind
        assertEquals("car", kind("com.google.android.projection.gearhead"))
        assertEquals("bluetooth", kind("com.android.bluetooth"))
        assertEquals("bluetooth", kind("com.google.android.bluetooth"))
        assertEquals("assistant", kind("com.google.android.googlequicksearchbox"))
        assertEquals("system_controls", kind("com.android.systemui"))
        assertEquals("app", kind(app))
        assertEquals("unknown", kind("android"))
        assertEquals("unknown", kind("android.media.session.MediaController"))
        assertEquals("other_app", kind("example.remote"))
        assertEquals("notification", Caller.of(app, app, notification = true).kind)
    }

    @Test
    fun `only presses are controls`() {
        assertEquals("play_pause", controlAction(Player.COMMAND_PLAY_PAUSE))
        assertEquals("next", controlAction(Player.COMMAND_SEEK_TO_NEXT))
        assertEquals("previous", controlAction(Player.COMMAND_SEEK_TO_PREVIOUS))
        assertNull(controlAction(Player.COMMAND_GET_TIMELINE))
        assertNull(controlAction(Player.COMMAND_SET_MEDIA_ITEM))
    }

    @Test
    fun `starts that failed and the app's own events are urgent`() {
        assertTrue(AppLog.isUrgent("app.exit", emptyList()))
        assertTrue(AppLog.isUrgent("start.end", listOf("result" to "failed")))
        assertFalse(AppLog.isUrgent("start.end", listOf("result" to "paused")))
        assertFalse(AppLog.isUrgent("browse.screen", emptyList()))
    }
}
