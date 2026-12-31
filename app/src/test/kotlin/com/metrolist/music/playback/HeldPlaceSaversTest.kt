/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * One saver that writes the player's real place is enough to lose an episode's held place, here and on
 * the other devices. The service cannot run in a test, so this reads its code.
 */
class HeldPlaceSaversTest {
    private val service = File("src/main/kotlin/com/metrolist/music/playback/MusicService.kt").readText().replace("\r\n", "\n")

    /** The code of function [name], up to its closing brace. */
    private fun body(name: String): String {
        val start = Regex("\n    (private |override )*fun $name\\(").find(service)?.range?.first ?: error("No function $name")
        return service.substring(start, service.indexOf("\n    }\n", start))
    }

    @Test
    fun `everything that saves where the player is asks for the held place`() {
        val savers =
            mapOf(
                "saveEpisodePosition" to "heldPlace.toSave(",
                "recordActiveQueuePlayback" to "heldPlace.toSave(",
                "syncActiveQueueToBoard" to "heldPlace.toSave(",
                "markWatched" to "heldPlace.toSave(",
                "onDestroy" to "heldPlace.of(",
                "saveQueueToDisk" to "playerPlaceToSave()",
                "savePlayerStateToDisk" to "playerPlaceToSave()",
            )
        assertEquals(emptyList<String>(), savers.filter { (name, asks) -> asks !in body(name) }.keys.toList())
    }

    @Test
    fun `a new way of saving a place has to be looked at here`() {
        fun lastArguments(call: String) = Regex("$call\\((.*)\\)").findAll(service).map { it.groupValues[1] }.toList()
        assertEquals(
            listOf("episodeId, placeMs", "episodeId, playerDurationMs", "episodeId, undo.positionMs", "currentMetadata.id, placeMs"),
            lastArguments("database\\.updatePlaybackPosition").map { it.substringBefore(") }") },
        )
        assertEquals(2, lastArguments("queueBoard\\.recordPlaybackState").size)
        assertEquals(2, lastArguments("queueBoard\\.recordQueueEdit").size)
        listOf("saveQueueToDisk", "savePlayerStateToDisk").forEach { assertTrue(it, "player.currentPosition" !in body(it)) }
    }
}
