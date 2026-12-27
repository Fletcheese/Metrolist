/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import com.metrolist.innertube.models.PlaylistItem
import com.metrolist.innertube.pages.HomePage
import com.metrolist.music.utils.AccountMix.Lookup
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/** Finding the account's own mixes in the Home feed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AccountMixTest {
    private val realHomes = listOf(DiscoverMix, NewReleaseMix).associateWith { it.home }

    @After
    fun tearDown() = realHomes.forEach { (mix, home) -> mix.home = home }

    /** Home pages, each a list of playlist titles; null for one that cannot be read. A playlist's id is "PL-" and its title. */
    private fun find(mix: AccountMix, vararg pages: List<String>?): Lookup =
        runBlocking {
            mix.home = { continuation ->
                val index = continuation?.toInt() ?: 0
                val items = pages[index]?.map { PlaylistItem("PL-$it", it, null, null, null, null, null, null) }
                if (items == null) Result.failure(IOException("page $index")) else Result.success(HomePage(null, listOf(HomePage.Section("Mixed for you", null, null, null, items)), "${index + 1}".takeIf { index < pages.lastIndex }))
            }
            mix.find()
        }

    @Test
    fun `New Release Mix is found on a later page`() {
        assertEquals(Lookup.Found("PL-New Release Mix"), find(NewReleaseMix, listOf("Discover Mix"), listOf("My Mix 1", "New Release Mix")))
    }

    @Test
    fun `nothing stands in for New Release Mix`() {
        assertEquals(Lookup.NotOffered, find(NewReleaseMix, listOf("My Supermix", "Discover Mix", "New releases"), listOf("My Mix 1")))
    }

    @Test
    fun `a feed that could not be read is not called not offered`() {
        assertEquals(Lookup.Unreachable, find(NewReleaseMix, null))
        assertEquals(Lookup.Unreachable, find(NewReleaseMix, listOf("My Mix 1"), null))
    }

    @Test
    fun `Discover Mix still falls back to My Supermix`() {
        assertEquals(Lookup.Found("PL-Discover Mix"), find(DiscoverMix, listOf("My Supermix"), listOf("Discover Mix")))
        assertEquals(Lookup.Found("PL-My Supermix"), find(DiscoverMix, listOf("My Supermix"), listOf("My Mix 1")))
        assertEquals(Lookup.Found("PL-My Supermix"), find(DiscoverMix, listOf("My Supermix"), null))
        assertEquals(Lookup.NotOffered, find(DiscoverMix, listOf("My Mix 1")))
    }
}
