/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.logging

import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class StreamFilesTest {
    private fun refused(code: Int, headers: Map<String, List<String>>) =
        HttpDataSource.InvalidResponseCodeException(
            code,
            "made up",
            null,
            headers,
            DataSpec.Builder().setUri(Uri.parse("https://example.com/audio?sig=madeupsecret")).setKey("song1").setPosition(9_000).build(),
            ByteArray(0),
        )

    @Test
    fun `a 416 tells the byte, the song and the server's length, and no address`() {
        val error = IllegalStateException(IOException(refused(416, mapOf("content-range" to listOf("bytes */5000")))))
        val range = rangeErrorOf(error)
        assertEquals(RangeError("song1", 9_000, 5_000), range)
        assertFalse("example" in range.toString() || "madeupsecret" in range.toString())
    }

    @Test
    fun `without the server's length it is unknown, and other errors are not a 416`() {
        assertEquals(RangeError("song1", 9_000, null), rangeErrorOf(refused(416, emptyMap())))
        assertNull(rangeErrorOf(refused(403, emptyMap())))
        assertNull(rangeErrorOf(IOException("made up")))
        assertNull(rangeErrorOf(null))
    }

    @Test
    fun `a file is told by format, bare type and length`() {
        val fields = streamFile(1, "audio/mp4; codecs=\"made.up\"", 5_000, hadLength = -1).toMap().filterValues { it != null }
        assertEquals(mapOf("itag" to 1, "type" to "audio/mp4", "len" to 5_000L), fields)
    }
}
