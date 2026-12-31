/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/** The songs and places are made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class NextSongErrorsTest {
    private fun badRange(key: String) =
        IOException(
            HttpDataSource.InvalidResponseCodeException(
                416,
                "made up",
                null,
                emptyMap(),
                DataSpec.Builder().setUri("https://example.com/audio").setKey(key).setPosition(9_000).build(),
                ByteArray(0),
            ),
        )

    @Test
    fun `an error is the next song's when it names neither this song nor its upload`() {
        assertEquals("song2", otherSongIn(badRange("song2"), "song1", "upload1"))
        assertEquals("song2", otherSongIn(IOException(FileChangedException("song2")), "song1", null))
        assertNull(otherSongIn(badRange("song1"), "song1", null))
        assertNull(otherSongIn(badRange("upload1"), "song1", "upload1"))
        assertNull(otherSongIn(IOException("names no song"), "song1", null))
    }

    @Test
    fun `at the end of this song the next one is tried a few times, and then it is its turn`() {
        val errors = NextSongErrors(limit = 3)
        assertEquals(listOf(false, false, false, true), List(4) { errors.moveOn("song2", placeMs = 200_000, leftMs = 0) })
        errors.clear()
        assertFalse(errors.moveOn("song2", placeMs = 1_000, leftMs = 0))
    }

    @Test
    fun `this song is played to its end first, for as long as it gets further`() {
        val errors = NextSongErrors(limit = 1)
        assertFalse(errors.moveOn("song2", placeMs = 100_000, leftMs = 100_000))
        assertFalse(errors.moveOn("song2", placeMs = 150_000, leftMs = 50_000))
        assertTrue("stuck", errors.moveOn("song2", placeMs = 150_000, leftMs = 50_000))
        assertFalse(errors.moveOn("song2", placeMs = 180_000, leftMs = null))
        assertTrue("at its end", errors.moveOn("song2", placeMs = 199_500, leftMs = 500))
    }

    /** The service cannot run in a test, so this reads its code. */
    @Test
    fun `the next song is looked at before anything that blames or stops this one`() {
        val service = File("src/main/kotlin/com/metrolist/music/playback/MusicService.kt").readText()
        val start = service.lastIndexOf("override fun onPlayerError(")
        val next = service.indexOf("otherSongIn(error", start)
        assertTrue(next > 0)
        listOf("handleAdFreeUploadError(mediaId", "fileChanges.again(", "hasExceededRetryLimit(mediaId", "stopOnError()").forEach {
            assertTrue(it, service.indexOf(it, start) > next)
        }
        val handler = service.substring(service.indexOf("private fun handleNextSongError(")).substringBefore("private fun performAggressiveCacheClear(")
        listOf("stopOnError", "handleFinalFailure", "markSongAsFailed", "incrementRetryCount", "pause()").forEach { assertFalse(it, it in handler) }
    }
}
