package com.metrolist.music.utils

import com.metrolist.music.db.entities.EpisodePosition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeProgressTest {
    @Test
    fun noDataIsNull() {
        assertNull(EpisodeProgress.percent(null, null, 3600))
        assertNull(EpisodeProgress.percent(null, 0L, 3600))
        assertNull(EpisodeProgress.percent(null, 60_000L, null))
        assertFalse(EpisodeProgress.isPlayed(null))
    }

    @Test
    fun localPositionGivesPercent() {
        assertEquals(25, EpisodeProgress.percent(null, 900_000L, 3600))
    }

    @Test
    fun furthestSourceWins() {
        assertEquals(40, EpisodeProgress.percent(40, 900_000L, 3600))
        assertEquals(25, EpisodeProgress.percent(10, 900_000L, 3600))
    }

    @Test
    fun youtubePlayedCountsAsPlayed() {
        val p = EpisodeProgress.percent(100, null, 3600)
        assertEquals(100, p)
        assertTrue(EpisodeProgress.isPlayed(p))
    }

    /** YouTube showed Lex #507 as played though he was 16:27 into its 2:40:26. */
    @Test
    fun youtubePlayedDoesNotOutrankAPartWayPosition() {
        assertEquals(10, EpisodeProgress.percent(100, 987_000L, 9626))
        assertFalse(EpisodeProgress.isPlayed(EpisodeProgress.percent(100, 987_000L, 9626)))
        // Its length not known: nothing to show, but not played either.
        assertNull(EpisodeProgress.percent(100, 987_000L, -1))
        assertNull(EpisodeProgress.percent(100, 987_000L, null))
        // In its last seconds here too, or never really started here: YouTube is believed.
        assertEquals(100, EpisodeProgress.percent(100, 9_622_000L, 9626))
        assertEquals(100, EpisodeProgress.percent(100, 2_000L, 9626))
        assertEquals(100, EpisodeProgress.percent(100, 0L, null))
        // Short of played, the furthest still wins.
        assertEquals(60, EpisodeProgress.percent(60, 987_000L, 9626))
    }

    /** "Whichever is further along", for a video YouTube holds: its "Played" is right. */
    @Test
    fun youtubePlayedOutranksAPartWayPositionForItsOwnVideos() {
        assertEquals(100, EpisodeProgress.percent(100, 987_000L, 9626, onYouTube = true))
        assertEquals(100, EpisodeProgress.percent(100, 987_000L, -1, onYouTube = true))
        assertEquals(60, EpisodeProgress.percent(60, 987_000L, 9626, onYouTube = true))
        // Started again since it was played.
        assertEquals(10, EpisodeProgress.percent(100, 987_000L, 9626, EpisodeMarks.State.KEPT, onYouTube = true))
        val rows = listOf(EpisodePosition("feed", 987_000L, 9626), EpisodePosition("video", 987_000L, 9626))
        val refs = rows.map { EpisodeProgress.Ref(it.id, 100, null) }
        assertEquals(mapOf("feed" to 10, "video" to 100), EpisodeProgress.merge(refs, rows, mark = { null }, onYouTube = { it == "video" }))
    }

    @Test
    fun partWayIsStartedAndNotInTheLastSeconds() {
        assertFalse(EpisodeProgress.isPartWay(null, 3600))
        assertFalse(EpisodeProgress.isPartWay(2_999L, 3600))
        assertTrue(EpisodeProgress.isPartWay(3_000L, 3600))
        assertTrue(EpisodeProgress.isPartWay(3_594_999L, 3600))
        assertFalse(EpisodeProgress.isPartWay(3_595_000L, 3600))
        assertTrue(EpisodeProgress.isPartWay(3_595_000L, -1))
    }

    @Test
    fun partPlayedIsNeverPlayedHoweverFarAlong() {
        assertEquals(98, EpisodeProgress.percent(null, 3_550_000L, 3600))
        assertEquals(99, EpisodeProgress.percent(null, 3_599_999L, 3600))
        assertFalse(EpisodeProgress.isPlayed(99))
        // Audio that runs past the stored (whole seconds) length.
        assertEquals(99, EpisodeProgress.percent(null, 3_600_400L, 3600))
    }

    @Test
    fun savedAtItsFullLengthIsPlayed() {
        // What DatabaseDao.markEpisodeFinished saves, before and since there were marks.
        assertTrue(EpisodeProgress.isPlayed(EpisodeProgress.percent(null, 3_600_000L, 3600)))
    }

    @Test
    fun shortClipNeedsRealProgress() {
        // 90 s clip, 40 s in: not played just because less than a minute is left.
        assertEquals(44, EpisodeProgress.percent(null, 40_000L, 90))
        assertFalse(EpisodeProgress.isPlayed(44))
    }

    @Test
    fun youtubePercentIsClamped() {
        assertEquals(100, EpisodeProgress.percent(140, null, null))
    }

    @Test
    fun mergeUsesLocalRowsAndSkipsEpisodesWithNoProgress() {
        val episodes =
            listOf(
                EpisodeProgress.Ref("yt", 100, 3600),
                EpisodeProgress.Ref("local", null, 4199),
                EpisodeProgress.Ref("localDuration", null, null),
                EpisodeProgress.Ref("none", null, 3600),
            )
        val local =
            listOf(
                EpisodePosition("local", 4_192_000L, -1),
                EpisodePosition("localDuration", 900_000L, 3600),
            )
        assertEquals(mapOf("yt" to 100, "local" to 99, "localDuration" to 25), EpisodeProgress.merge(episodes, local))
    }

    @Test
    fun unplayedKeepsThePlayingEpisode() {
        val progress = mapOf("a" to 100, "b" to 40, "c" to 100)
        assertEquals(listOf("b", "c", "d"), EpisodeProgress.unplayed(listOf("a", "b", "c", "d"), progress, "c") { it })
    }

    // Row 252: another device's position, arriving with the synced queue.

    @Test
    fun syncedPositionIsSavedWhenNothingLocal() {
        // The 12-16 case: never played on this device, stopped part-way on the other.
        assertEquals(1_800_000L, EpisodeProgress.syncedPositionToSave(null, 1_800_000L))
        assertEquals(1_800_000L, EpisodeProgress.syncedPositionToSave(0L, 1_800_000L))
    }

    @Test
    fun syncedPositionFurthestWins() {
        assertEquals(1_800_000L, EpisodeProgress.syncedPositionToSave(600_000L, 1_800_000L))
        assertNull(EpisodeProgress.syncedPositionToSave(2_400_000L, 1_800_000L))
        assertNull(EpisodeProgress.syncedPositionToSave(1_800_000L, 1_800_000L))
    }

    @Test
    fun syncedPositionNeverUnfinishesAnEpisode() {
        // Finished here (saved at its full length): a part-way position from elsewhere is not taken.
        assertNull(EpisodeProgress.syncedPositionToSave(3_932_000L, 2_000_000L))
    }

    @Test
    fun syncedPositionTooShortOrMissingIsIgnored() {
        assertNull(EpisodeProgress.syncedPositionToSave(null, null))
        assertNull(EpisodeProgress.syncedPositionToSave(null, 0L))
        assertNull(EpisodeProgress.syncedPositionToSave(null, 2_999L))
        assertEquals(3_000L, EpisodeProgress.syncedPositionToSave(null, 3_000L))
    }
}
