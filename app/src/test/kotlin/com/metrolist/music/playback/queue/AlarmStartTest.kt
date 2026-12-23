package com.metrolist.music.playback.queue

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The alarm carries on with its playlist's queue, and always makes sound. */
class AlarmStartTest {
    @Test
    fun aQueuePartWayThroughCarriesOn() {
        assertEquals(AlarmStart.RESUME, planAlarmStart(songCount = 3, currentIndex = 1, randomSong = false))
        assertEquals(AlarmStart.RESUME, planAlarmStart(songCount = 3, currentIndex = 0, randomSong = false))
    }

    @Test
    fun aFinishedQueueStartsAgainAndAnEmptyOneGivesWayToThePlaylist() {
        assertEquals(AlarmStart.FROM_TOP, planAlarmStart(songCount = 3, currentIndex = 2, randomSong = false))
        assertEquals(AlarmStart.FROM_TOP, planAlarmStart(songCount = 1, currentIndex = 0, randomSong = false))
        assertEquals(AlarmStart.PLAYLIST, planAlarmStart(songCount = 0, currentIndex = 0, randomSong = false))
        assertEquals(AlarmStart.PLAYLIST, planAlarmStart(songCount = 0, currentIndex = 0, randomSong = true))
    }

    @Test
    fun theRandomSongSettingIsKept() {
        assertEquals(AlarmStart.RANDOM_SONG, planAlarmStart(songCount = 3, currentIndex = 1, randomSong = true))
        // "c" was taken out of the queue by hand, "x" is not the playlist's, "d" is last.
        assertEquals(listOf("b", "a"), alarmSongChoices(listOf("a", "b", "c", "d"), listOf("b", "x", "a", "d")))
        assertEquals(listOf("a"), alarmSongChoices(listOf("a", "b"), listOf("a")))
        assertEquals(listOf("a", "b"), alarmSongChoices(listOf("a", "b"), listOf("x", "y")))
    }

    @Test
    fun aQueueThatNeverGotGoingIsSilentButOneTheUserPausedIsNot() {
        assertTrue(alarmIsSilent(askedToPlay = true, playWhenReady = true, hasError = false))
        assertTrue(alarmIsSilent(askedToPlay = true, playWhenReady = false, hasError = true))
        assertTrue(alarmIsSilent(askedToPlay = false, playWhenReady = false, hasError = false))
        assertFalse(alarmIsSilent(askedToPlay = true, playWhenReady = false, hasError = false))
    }

    private fun playsPlaylist(resume: suspend () -> Boolean, sound: suspend () -> Boolean): Int {
        var played = 0
        runBlocking { startAlarm(resume, sound) { played++ } }
        return played
    }

    @Test
    fun thePlaylistPlaysOnlyWhenTheQueueDoesNot() {
        assertEquals(0, playsPlaylist({ true }, { true }))
        assertEquals(1, playsPlaylist({ false }, { error("not asked") }))
        assertEquals(1, playsPlaylist({ true }, { false }))
        assertEquals(1, playsPlaylist({ error("cannot load") }, { true }))
        assertEquals(1, playsPlaylist({ true }, { error("player gone") }))
    }

    @Test
    fun aServiceShuttingDownStartsNothing() {
        var played = 0
        try {
            runBlocking { startAlarm({ throw CancellationException() }, { true }) { played++ } }
            fail("cancellation must pass through")
        } catch (_: CancellationException) {
        }
        assertEquals(0, played)
    }
}
