/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import com.metrolist.music.db.entities.FormatEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RecentFormatsTest {
    private var clock = 1_000L
    private val formats = RecentFormats({ clock }, keepMs = 30_000, maxEntries = 2)

    private fun format(id: String, length: Long = 1_000) =
        FormatEntity(
            id = id,
            itag = 1,
            mimeType = "audio/webm",
            codecs = "opus",
            bitrate = 1,
            sampleRate = 48_000,
            contentLength = length,
            loudnessDb = 1.0,
            perceptualLoudnessDb = null,
            playbackUrl = null,
        )

    @Test
    fun `the second opening finds what the lookup before it did`() {
        formats.put(format("song1"))
        clock += 2_000
        assertEquals(format("song1"), formats["song1"])
        assertNull(formats["song2"])
    }

    @Test
    fun `later the database is asked again`() {
        formats.put(format("song1"))
        clock += 30_001
        assertNull(formats["song1"])
    }

    @Test
    fun `a newer lookup counts, also one that found no format`() {
        formats.put(format("song1", length = 1_000))
        formats.put(format("song1", length = 2_000))
        assertEquals(2_000L, formats["song1"]?.contentLength)
        formats.forget("song1")
        assertNull(formats["song1"])
    }

    @Test
    fun `only the last few are kept`() {
        listOf("song1", "song2", "song3").forEach { formats.put(format(it)) }
        assertNull(formats["song1"])
        assertEquals("song3", formats["song3"]?.id)
    }
}
