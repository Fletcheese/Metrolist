/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The app calls itself FletchTunes everywhere; "Metrolist" on screen means the project it is built on. */
class AppNameTest {
    // What still says Metrolist: thanks, the project's own pages, and the updates it publishes.
    private val stringsAboutMetrolist =
        setOf("wrapped_special_thanks", "github_releases_url", "update_available_message", "kmp_upgrade_title", "kmp_upgrade_warning")

    // Folders and file names in use, what web services are told, and the project's own pages.
    private val codeAboutMetrolist =
        setOf(
            "LastFM.kt",
            "OpenRouterService.kt",
            "OpenRouterStreamingService.kt",
            "Paxsenix.kt",
            "DiscordDefaults.kt",
            "AboutScreen.kt",
            "Updater.kt",
            "ListenTogetherClient.kt",
            "ComposeToImage.kt",
            "PlaylistExporter.kt",
        )

    @Test
    fun `no text in any language calls the app Metrolist`() {
        val text = Regex("<(?:string|item)\\b([^>]*)>(.*?)</(?:string|item)>", RegexOption.DOT_MATCHES_ALL)
        val files = File("src/main/res").walk().filter { it.extension == "xml" && it.parentFile.name.startsWith("values") && it.name != "styles.xml" }.toList()
        assertTrue(files.size > 50)
        val wrong =
            files.flatMap { file ->
                text.findAll(file.readText())
                    .filter { it.groupValues[2].contains("metrolist", ignoreCase = true) }
                    .map { it.groupValues[1].substringAfter("name=\"").substringBefore('"') }
                    .filter { it !in stringsAboutMetrolist }
                    .map { "${file.parentFile.name}: $it" }
            }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun `no text in the code calls the app Metrolist`() {
        val literal = Regex("\"[^\"\\n]*Metrolist[^\"\\n]*\"")
        val files = File("src/main/kotlin").walk().filter { it.extension == "kt" }.toList()
        assertTrue(files.size > 100)
        assertEquals(emptyList<String>(), files.filter { it.name !in codeAboutMetrolist && literal.containsMatchIn(it.readText()) }.map { it.name })
    }

    @Test
    fun `Metrolist's own releases are never offered as updates`() {
        assertFalse(BuildConfig.UPDATER_AVAILABLE)
    }
}
