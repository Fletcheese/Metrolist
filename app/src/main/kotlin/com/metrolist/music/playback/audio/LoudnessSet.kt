/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.audio

import java.util.concurrent.ConcurrentHashMap

/**
 * FletchTunes: which song's loudness each player's volume step is set for. A start in the middle of
 * a song opens its file twice, the beginning and then the place. Setting the loudness waits for the
 * main thread, which is busy just then, so the second opening skips it when nothing would change.
 * Any thread.
 */
class LoudnessSet<P : Any> {
    private data class Values(val song: String, val loudnessDb: Double?, val perceptualLoudnessDb: Double?)

    private val set = ConcurrentHashMap<P, Values>()

    fun put(processor: P, song: String, loudnessDb: Double?, perceptualLoudnessDb: Double?) {
        set[processor] = Values(song, loudnessDb, perceptualLoudnessDb)
    }

    /** The volume step was changed in another way, or its player is gone. */
    fun forget(processor: P) {
        set.remove(processor)
    }

    fun forgetAll() = set.clear()

    /** [keepIfUnknown]: with no loudness given, whatever is set for the song stays. */
    fun isSet(processor: P, song: String, loudnessDb: Double?, perceptualLoudnessDb: Double?, keepIfUnknown: Boolean): Boolean {
        val now = set[processor]?.takeIf { it.song == song } ?: return false
        if (keepIfUnknown && loudnessDb == null && perceptualLoudnessDb == null) return true
        return now.loudnessDb == loudnessDb && now.perceptualLoudnessDb == perceptualLoudnessDb
    }
}
