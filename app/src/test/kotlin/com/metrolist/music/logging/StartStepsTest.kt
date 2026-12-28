/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.logging

import androidx.media3.exoplayer.audio.AudioSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.lang.reflect.Proxy

class StartStepsTest {
    private val events = mutableListOf<Pair<String, Map<String, Any?>>>()
    private var clock = 1_000L
    private val starts =
        StartTracker({ name, fields -> events += name to fields.toMap() }, { true }, { clock }, { _, _ -> }, { emptyList() })

    @Test
    fun `the player still hears everything its speaker output says`() {
        val heard = mutableListOf<String>()
        val player =
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AudioSink.Listener::class.java)) { _, method, _ ->
                heard += method.name
                null
            } as AudioSink.Listener
        var given: AudioSink.Listener? = null
        val real =
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
                if (method.name == "setListener") given = args[0] as AudioSink.Listener
                null
            } as AudioSink
        StartSink(real, starts).setListener(player)

        val sid = starts.request("app", "song")
        starts.ready(sid, "song1")
        clock += 70
        val all = AudioSink.Listener::class.java.methods.sortedBy { it.name }
        all.forEach { method ->
            val args =
                method.parameterTypes.map<Class<*>, Any?> { type ->
                    when (type) {
                        Boolean::class.javaPrimitiveType -> false
                        Int::class.javaPrimitiveType -> 0
                        Long::class.javaPrimitiveType -> 0L
                        else -> null
                    }
                }
            method.invoke(given, *args.toTypedArray<Any?>())
        }
        assertEquals(all.map { it.name }, heard)
        starts.playing("song1")
        assertEquals("start.steps", events.last().first)
        assertEquals(70L, events.last().second["output_ms"])
        assertEquals(70L, events.last().second["output_runs_ms"])
    }

    @Test
    fun `an error of the player's comes through as it was`() {
        val error = IllegalStateException("made up")
        var given: AudioSink.Listener? = null
        val real =
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AudioSink::class.java)) { _, _, args ->
                given = args[0] as AudioSink.Listener
                null
            } as AudioSink
        StartSink(real, starts).setListener(
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AudioSink.Listener::class.java)) { _, _, _ -> throw error } as AudioSink.Listener,
        )
        assertSame(error, runCatching { given!!.onPositionDiscontinuity() }.exceptionOrNull())
    }
}
