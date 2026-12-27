/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Row 280: old music put up again, and what only looks like it. All artists and releases are made up. */
class OldMusicTest {
    private fun album(title: String, year: Int? = 2026) = ListedRelease("A-$title-$year", title, "Albums", year, null)

    private fun ep(title: String, year: Int? = 2026) = ListedRelease("E-$title-$year", title, "Singles & EPs", year, null)

    private fun single(title: String, year: Int? = 2026) = ListedRelease("S-$title-$year", title, "Singles & EPs", year, null, single = true)

    private val others =
        listOf(album("Glass Rivers", 1976), album("Slow Tram", 2025), album("Night Bus", 2026), single("Low Tide", 2011), single("Copper Sky", 2025))
    private val songs = listOf(LibrarySong("Paper Kites", "A-Glass Rivers-1976", null), LibrarySong("Harbour Lights", null, 1999), LibrarySong("Tin Roof", null, null))

    private fun reason(release: ListedRelease) = OldMusic.byTitle(release, others + release, songs)

    private fun assertNew(vararg releases: ListedRelease) = releases.forEach { assertNull(it.title, reason(it)) }

    private fun assertLeftOut(reason: LeftOut, vararg releases: ListedRelease) = releases.forEach { assertEquals(it.title, reason, reason(it)) }

    @Test
    fun `live recordings are left out, singles too`() {
        assertLeftOut(
            LeftOut.LIVE,
            album("Lanterns (Live)"), album("Lanterns [Live in Oslo, 2025]"), album("Live at the Tin Hall"), album("LIVE FROM TIN HALL"),
            album("Lanterns - Live"), album("The Quiet Concert (In Concert)"), album("Lanterns (Unplugged)"), ep("Live at Canal Fest"),
            album("Night Bus Live"), single("Low Tide (Live at Tin Hall, 5/6/1975)"), single("Copper Sky - Film Soundtrack (Live in Oslo)"),
        )
    }

    @Test
    fun `live as a word of the name is not`() {
        assertNew(
            album("Live Wire"), album("Live"), album("LIVE! Laugh Again"), album("Long Live the Tram"), album("How We Live"), single("Live Forever"),
            single("Alive (Extended)"), single("Copper Sky (Live Forever Remix)"), album("Where I Live Now"), album("Songs to Live By (Songs We Live For)"),
        )
    }

    @Test
    fun `reissues are left out`() {
        assertLeftOut(
            LeftOut.REISSUE,
            album("Glass Rivers (50th Anniversary Edition)"), album("Glass Rivers (25 Year Anniversary Edition)"), album("Glass Rivers (10th Anniversary)"),
            album("Glass Rivers (Remastered 2026)"), album("Glass Rivers - 2026 Remaster"), album("Glass Rivers Remastered"),
            album("Glass Rivers (Super Deluxe)"), album("Glass Rivers [Expanded Edition]"), single("Tin Roof (Remastered)"),
        )
    }

    @Test
    fun `a deluxe edition of a recent album, or of none known, is new`() {
        assertNew(
            album("Night Bus (Deluxe)"), album("Slow Tram (Deluxe Edition)"), album("Unheard Of (Deluxe)"), album("Anniversary"),
            album("The Anniversary Party"), album("Deluxe"), single("Tin Roof (From the 20th Anniversary Special)"),
        )
    }

    @Test
    fun `new recordings of old songs are new`() {
        assertNew(
            album("Glass Rivers (Mara's Version)"), album("Glass Rivers (Mara’s Version) [Deluxe]"), album("Glass Rivers (Re-Recorded)"), single("Low Tide (Reimagined)"),
            single("Low Tide (Tin Comet Remix)"), single("Low Tide (Acoustic)"), single("Low Tide (feat. Tin Comet)"), single("Low Tide (Original Remix)"),
        )
    }

    @Test
    fun `an old song put up again is left out`() {
        assertLeftOut(
            LeftOut.REUPLOAD,
            single("Low Tide"), single("LOW TIDE!"), single("Low Tide (Radio Edit)"), single("Paper Kites"), single("Harbour Lights (Mono)"),
            single("Low Tide / Paper Kites"), single("Unknown Song (Demo, June 12, 1975)"),
        )
        assertNew(single("Copper Sky"), single("Tin Roof"), single("Low Tide / Brand New"), album("Low Tide"), ep("Low Tide"), single("Unknown Song (Demo)"), single("Low"))
    }

    @Test
    fun `an album of old, live or remastered tracks is left out, and a mixed one is new`() {
        fun of(vararg tracks: String) = OldMusic.byTracks(album("Collected"), tracks.toList(), others, songs)
        assertEquals(LeftOut.REUPLOAD, of("Low Tide", "Paper Kites", "Harbour Lights"))
        assertEquals(LeftOut.LIVE, of("One (Live)", "Two (Live)", "Three"))
        assertEquals(LeftOut.REISSUE, of("One (2026 Remaster)", "Two - Remastered"))
        assertNull(of("Low Tide", "Paper Kites", "Brand New"))
        assertNull(of("One", "Two (Live)"))
        assertNull(of("Low Tide"))
        assertNull(of("Low Tide (Mara's Version)", "Paper Kites (Mara's Version)"))
    }

    @Test
    fun `other scripts and a missing year do no harm`() {
        assertNew(single("夜行バス"), album("Glass Rivers (Remastered)", year = null), single("()"), album("..."))
    }
}
