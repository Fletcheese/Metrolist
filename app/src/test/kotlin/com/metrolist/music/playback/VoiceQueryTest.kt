/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import com.metrolist.music.playback.VoiceQuery.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceQueryTest {
    @Test
    fun `spoken playlist requests name the playlist`() {
        assertEquals(VoiceQuery(Kind.PLAYLIST, "running"), VoiceQuery.parse("play my running playlist"))
        assertEquals(VoiceQuery(Kind.PLAYLIST, "running"), VoiceQuery.parse("my running playlist"))
        assertEquals(VoiceQuery(Kind.PLAYLIST, "Road Trip"), VoiceQuery.parse("playlist Road Trip"))
        assertEquals(VoiceQuery(Kind.PLAYLIST, "discover"), VoiceQuery.parse("the discover mix on FletchTunes"))
    }

    @Test
    fun `spoken artist requests name the artist`() {
        assertEquals(VoiceQuery(Kind.ARTIST, "Fleetwood Mac"), VoiceQuery.parse("play artist Fleetwood Mac"))
        assertEquals(VoiceQuery(Kind.ARTIST, "Daft Punk"), VoiceQuery.parse("songs by Daft Punk"))
    }

    @Test
    fun `focus extras win over the wording`() {
        val playlist = VoiceQuery.parse(
            "running",
            mapOf(
                VoiceQuery.EXTRA_FOCUS to "vnd.android.cursor.item/playlist",
                VoiceQuery.EXTRA_PLAYLIST to "Running",
            ),
        )
        assertEquals(VoiceQuery(Kind.PLAYLIST, "Running"), playlist)

        val artist = VoiceQuery.parse(
            "adele",
            mapOf(VoiceQuery.EXTRA_FOCUS to "vnd.android.cursor.item/artist", VoiceQuery.EXTRA_ARTIST to "Adele"),
        )
        assertEquals(VoiceQuery(Kind.ARTIST, "Adele"), artist)

        val song = VoiceQuery.parse("hello my playlist", mapOf(VoiceQuery.EXTRA_FOCUS to "vnd.android.cursor.item/audio"))
        assertEquals(Kind.SONG, song.kind)
    }

    @Test
    fun `podcast wordings name the show`() {
        assertEquals(VoiceQuery(Kind.PODCAST, "Night Signal"), VoiceQuery.parse("Night Signal podcast"))
        assertEquals(VoiceQuery(Kind.PODCAST, "Night Signal"), VoiceQuery.parse("play the Night Signal podcast on FletchTunes"))
        assertEquals(VoiceQuery(Kind.PODCAST, "Night Signal"), VoiceQuery.parse("play podcast Night Signal"))
        assertEquals(VoiceQuery(Kind.PODCAST, "Night Signal"), VoiceQuery.parse("play the latest episode of Night Signal"))
        assertEquals(VoiceQuery(Kind.PODCAST, "Night Signal"), VoiceQuery.parse("the newest episode of the Night Signal podcast"))
        assertEquals(VoiceQuery(Kind.PODCAST, "Night Signal"), VoiceQuery.parse("play the latest Night Signal episode"))
    }

    @Test
    fun `episode wordings name the episode`() {
        assertEquals(VoiceQuery(Kind.EPISODE, "The Quiet Harbour"), VoiceQuery.parse("play episode The Quiet Harbour"))
        assertEquals(VoiceQuery(Kind.EPISODE, "The Quiet Harbour"), VoiceQuery.parse("the podcast episode called The Quiet Harbour"))
    }

    @Test
    fun `the word podcast wins over a song focus`() {
        // Row 81: "Night Signal podcast" played the song "Night Signal".
        val audio = mapOf(VoiceQuery.EXTRA_FOCUS to "vnd.android.cursor.item/audio")
        assertEquals(VoiceQuery(Kind.PODCAST, "Night Signal"), VoiceQuery.parse("Night Signal podcast", audio))
        assertEquals(Kind.SONG, VoiceQuery.parse("Night Signal", audio).kind)
    }

    @Test
    fun `a podcast focus or genre extra makes it a podcast request`() {
        val focus = mapOf(VoiceQuery.EXTRA_FOCUS to "vnd.android.cursor.item/podcast")
        assertEquals(VoiceQuery(Kind.PODCAST, "Night Signal"), VoiceQuery.parse("Night Signal", focus))
        val withTitle = mapOf(
            VoiceQuery.EXTRA_GENRE to "Podcasts",
            VoiceQuery.EXTRA_TITLE to "The Quiet Harbour",
            VoiceQuery.EXTRA_ALBUM to "Night Signal",
        )
        assertEquals(VoiceQuery(Kind.EPISODE, "The Quiet Harbour"), VoiceQuery.parse("The Quiet Harbour", withTitle))
        val showOnly = mapOf(VoiceQuery.EXTRA_GENRE to "podcast", VoiceQuery.EXTRA_ALBUM to "Night Signal")
        assertEquals(VoiceQuery(Kind.PODCAST, "Night Signal"), VoiceQuery.parse("night signal", showOnly))
    }

    @Test
    fun `a relaunched voice task does not play again`() {
        assertTrue(VoiceQuery.isFreshRequest(hasQueryExtra = true, intentFlags = 0x10000000))
        // After an app update the task restarts with the action but no query.
        assertFalse(VoiceQuery.isFreshRequest(hasQueryExtra = false, intentFlags = 0x8000))
        assertFalse(VoiceQuery.isFreshRequest(hasQueryExtra = true, intentFlags = VoiceQuery.FLAG_LAUNCHED_FROM_HISTORY))
    }

    @Test
    fun `music requests are unchanged`() {
        assertEquals(VoiceQuery(Kind.PLAYLIST, "running"), VoiceQuery.parse("play my running playlist"))
        assertEquals(VoiceQuery(Kind.ARTIST, "Daft Punk"), VoiceQuery.parse("songs by Daft Punk"))
        assertEquals(VoiceQuery(Kind.ANY, "Night Signal"), VoiceQuery.parse("play Night Signal"))
    }

    @Test
    fun `a request that names nothing is My music`() {
        listOf("", "  ", "my music", "play my music on FletchTunes", "play some music", "play my songs", "play songs I like")
            .forEach { assertEquals(it, Kind.MY_MUSIC, VoiceQuery.parse(it).kind) }
        val audio = mapOf(VoiceQuery.EXTRA_FOCUS to "vnd.android.cursor.item/audio", VoiceQuery.EXTRA_TITLE to "my music")
        assertEquals(Kind.MY_MUSIC, VoiceQuery.parse("my music", audio).kind)
        val playlist = mapOf(VoiceQuery.EXTRA_FOCUS to "vnd.android.cursor.item/playlist", VoiceQuery.EXTRA_PLAYLIST to "songs I like")
        assertEquals(Kind.MY_MUSIC, VoiceQuery.parse("songs I like playlist", playlist).kind)
        assertTrue(VoiceQuery.parse("shuffle my music").shuffle)
    }

    @Test
    fun `extras that name something keep the request specific`() {
        val song = mapOf(
            VoiceQuery.EXTRA_FOCUS to "vnd.android.cursor.item/audio",
            VoiceQuery.EXTRA_TITLE to "Music",
            VoiceQuery.EXTRA_ARTIST to "Madonna",
        )
        assertEquals(VoiceQuery(Kind.SONG, "music"), VoiceQuery.parse("play music", song))
        val show = mapOf(VoiceQuery.EXTRA_GENRE to "podcast", VoiceQuery.EXTRA_ALBUM to "Night Signal")
        assertEquals(VoiceQuery(Kind.PODCAST, "Night Signal"), VoiceQuery.parse("", show))
        assertEquals(Kind.PODCAST, VoiceQuery.parse("", mapOf(VoiceQuery.EXTRA_GENRE to "podcast")).kind)
    }

    @Test
    fun `anything else is an open query`() {
        assertEquals(VoiceQuery(Kind.ANY, "Hello by Adele"), VoiceQuery.parse("play Hello by Adele"))
    }

    @Test
    fun `shuffle is remembered`() {
        assertTrue(VoiceQuery.parse("shuffle my running playlist").shuffle)
        assertFalse(VoiceQuery.parse("play my running playlist").shuffle)
    }

    @Test
    fun `loose matching finds a playlist by part of its name`() {
        val playlists = listOf("Chill", "Running Mix 2026", "Gym")
        assertEquals(1, VoiceNameMatcher.bestIndex("running", playlists, strict = false))
        assertEquals(1, VoiceNameMatcher.bestIndex("runnin mix", playlists, strict = false))
        assertNull(VoiceNameMatcher.bestIndex("cooking", playlists, strict = false))
    }

    @Test
    fun `strict matching needs the whole name`() {
        val playlists = listOf("Hello Summer Hits", "Running")
        assertNull(VoiceNameMatcher.bestIndex("hello", playlists, strict = true))
        assertEquals(1, VoiceNameMatcher.bestIndex("running", playlists, strict = true))
        assertEquals(1, VoiceNameMatcher.bestIndex("my running playlist", playlists, strict = true))
    }

    @Test
    fun `liked songs aliases match`() {
        val names = listOf("Downloads", "Liked songs")
        assertEquals(1, VoiceNameMatcher.bestIndex("my likes", names, strict = true))
        assertEquals(1, VoiceNameMatcher.bestIndex("liked songs", names, strict = true))
    }
}
