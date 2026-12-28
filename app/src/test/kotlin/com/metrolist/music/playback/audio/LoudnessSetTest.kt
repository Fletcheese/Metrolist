/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoudnessSetTest {
    private val loudness = LoudnessSet<String>()

    @Test
    fun `the first opening of a song sets its loudness, the second one need not`() {
        assertFalse(loudness.isSet("player", "song1", -7.0, null, keepIfUnknown = true))
        loudness.put("player", "song1", -7.0, null)
        assertTrue(loudness.isSet("player", "song1", -7.0, null, keepIfUnknown = true))
    }

    @Test
    fun `another song, another player or another loudness is set again`() {
        loudness.put("player", "song1", -7.0, null)
        assertFalse(loudness.isSet("player", "song2", -7.0, null, keepIfUnknown = true))
        assertFalse(loudness.isSet("second player", "song1", -7.0, null, keepIfUnknown = true))
        assertFalse(loudness.isSet("player", "song1", -9.0, null, keepIfUnknown = true))
        assertFalse(loudness.isSet("player", "song1", -7.0, -8.0, keepIfUnknown = true))
    }

    @Test
    fun `coming back to a song after another one sets it again`() {
        loudness.put("player", "song1", -7.0, null)
        loudness.put("player", "song2", -5.0, null)
        assertFalse(loudness.isSet("player", "song1", -7.0, null, keepIfUnknown = true))
    }

    @Test
    fun `a loudness not stored yet does not undo the one the stream gave`() {
        loudness.put("player", "song1", -7.0, null)
        assertTrue(loudness.isSet("player", "song1", null, null, keepIfUnknown = true))
        assertFalse(loudness.isSet("player", "song1", null, null, keepIfUnknown = false))
    }

    @Test
    fun `after the volume step was switched off it is set again`() {
        loudness.put("player", "song1", -7.0, null)
        loudness.forget("player")
        assertFalse(loudness.isSet("player", "song1", -7.0, null, keepIfUnknown = true))
        loudness.put("player", "song1", -7.0, null)
        loudness.forgetAll()
        assertFalse(loudness.isSet("player", "song1", null, null, keepIfUnknown = true))
    }
}
