package com.metrolist.music.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** FletchTunes (row 235): when an album's Play next / Add to queue must fetch its songs first. */
class AlbumQueueSongsTest {
    @Test
    fun noRowNeedsFetch() {
        assertTrue(AlbumQueueSongs.needsFetch(songCount = null, linkedSongs = 0))
    }

    @Test
    fun stubRowNeedsFetch() {
        // The 6T's To Pimp A Butterfly and Mr. Morale rows: songCount 0, nothing mapped.
        assertTrue(AlbumQueueSongs.needsFetch(songCount = 0, linkedSongs = 0))
    }

    @Test
    fun stubRowWithOneMappedSongNeedsFetch() {
        assertTrue(AlbumQueueSongs.needsFetch(songCount = 0, linkedSongs = 1))
    }

    @Test
    fun partlyMappedAlbumNeedsFetch() {
        assertTrue(AlbumQueueSongs.needsFetch(songCount = 16, linkedSongs = 3))
    }

    @Test
    fun fullAlbumIsUsedAsIs() {
        assertFalse(AlbumQueueSongs.needsFetch(songCount = 16, linkedSongs = 16))
    }

    @Test
    fun localAlbumIsNeverFetched() {
        assertFalse(AlbumQueueSongs.needsFetch(songCount = 0, linkedSongs = 0, isLocal = true))
        assertFalse(AlbumQueueSongs.needsFetch(songCount = 12, linkedSongs = 4, isLocal = true))
    }
}
