/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queue

import kotlinx.coroutines.CancellationException

/*
 * FletchTunes: the alarm carries on with its playlist's queue, as Play on the playlist does (row
 * 260), but it must always make sound. Rules kept apart from the player and unit-tested on their
 * own (AlarmStartTest); MusicService.handleAlarmTrigger applies them.
 */

enum class AlarmStart {
    /** The queue carries on at its saved song and position. */
    RESUME,

    /** The queue is on its last song, so it would soon fall silent: it plays from its first. */
    FROM_TOP,

    /** "Play a random song" is set for this alarm: a random song of the queue. */
    RANDOM_SONG,

    /** There is nothing to carry on with: the playlist itself plays. */
    PLAYLIST,
}

/** [songCount] and [currentIndex] (in play order) are the queue's. */
fun planAlarmStart(songCount: Int, currentIndex: Int, randomSong: Boolean): AlarmStart =
    when {
        songCount == 0 -> AlarmStart.PLAYLIST
        randomSong -> AlarmStart.RANDOM_SONG
        currentIndex >= songCount - 1 -> AlarmStart.FROM_TOP
        else -> AlarmStart.RESUME
    }

/**
 * The songs a random-song alarm picks from: the playlist's songs that are in the queue ([queueSongs],
 * in play order), so one taken out of the queue by hand does not come back. Not the queue's last
 * song unless there is no other, as nothing would follow it.
 */
fun alarmSongChoices(playlistSongs: List<String>, queueSongs: List<String>): List<String> {
    val inPlaylist = playlistSongs.toHashSet()
    return queueSongs.dropLast(1).filter { it in inPlaylist }
        .ifEmpty { queueSongs.filter { it in inPlaylist } }
        .ifEmpty { playlistSongs }
}

/**
 * True if a queue the alarm started never got going. One that was asked to play and is now paused
 * without an error was paused by the user, who is awake.
 */
fun alarmIsSilent(askedToPlay: Boolean, playWhenReady: Boolean, hasError: Boolean): Boolean =
    hasError || playWhenReady || !askedToPlay

/**
 * Runs [resumeQueue] and, unless it says it started the queue and [makesSound] agrees, [playPlaylist].
 * A failure in either of the first two counts as no sound.
 */
suspend fun startAlarm(
    resumeQueue: suspend () -> Boolean,
    makesSound: suspend () -> Boolean,
    onFailure: (Throwable) -> Unit = {},
    playPlaylist: () -> Unit,
) {
    val playing =
        try {
            resumeQueue() && makesSound()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            onFailure(t)
            false
        }
    if (!playing) playPlaylist()
}
