/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queue

import kotlinx.serialization.Serializable

/*
 * FletchTunes: Play on an album or playlist whose own songs have all played starts it again from
 * its first song, instead of carrying on in the Autoplay suggestions that followed it. A suggestion
 * joins the saved queue once it plays, so the queue has to remember which songs those were. The
 * rules are here, apart from the player and the database (SuggestedSongsTest); QueueBoard keeps a
 * [SuggestedSongs] per queue and MusicService.resumeLinkedPlaylist applies [planRestart].
 *
 * Every song that is not a suggestion is the queue's own, songs added to it by hand included.
 */

/**
 * The songs of a queue that got there as Autoplay suggestions: how many copies of each song id.
 * Where a queue has a song both as its own and as a suggestion, the suggestion is the later copy in
 * play order, as suggestions only ever start behind the queue's last song.
 *
 * [complete] is false for a queue that may hold suggestions nobody wrote down: one made before this
 * was kept, or last saved by a device that does not keep it.
 */
@Serializable
data class SuggestedSongs(
    val songs: Map<String, Int> = emptyMap(),
    val complete: Boolean = false,
) {
    /**
     * After an edit from [before] to [after]. [started]: suggestions that began to play since the
     * last save. [chosen]: songs put in the queue by hand since then, so no longer suggestions. If
     * a copy of a song goes, it is taken to be the suggestion, so an own song is never forgotten.
     */
    fun afterEdit(
        before: List<String>,
        after: List<String>,
        started: List<String> = emptyList(),
        chosen: Set<String> = emptySet(),
    ): SuggestedSongs {
        val kept = LinkedHashMap<String, Int>()
        for (id in songs.keys + started) {
            if (id in chosen) continue
            val was = before.count { it == id }
            val now = after.count { it == id }
            val marked = minOf(songs[id] ?: 0, was)
            val own = was - marked
            val ownNow = if (now > was) maxOf(own, now - marked - started.count { it == id }) else minOf(own, now)
            if (now > ownNow) kept[id] = now - ownNow
        }
        return copy(songs = kept)
    }
}

/**
 * The places in [songs] (play order) of the known suggestions. [listed]: the playlist's own songs.
 * One of those is never a suggestion unless the queue has a further copy of it: a suggestion he
 * then added to the playlist (or liked) belongs to it from there on.
 */
fun suggestionPlaces(songs: List<String>, suggested: SuggestedSongs?, listed: List<String> = emptyList()): Set<Int> {
    if (suggested == null || suggested.songs.isEmpty()) return emptySet()
    val listedCopies = listed.groupingBy { it }.eachCount()
    val places = HashSet<Int>()
    for ((id, marked) in suggested.songs) {
        val at = songs.indices.filter { songs[it] == id }
        places += at.takeLast(minOf(marked, at.size - minOf(at.size, listedCopies[id] ?: 0)).coerceAtLeast(0))
    }
    return places
}

/**
 * The place in [songs] (play order) of the queue's last own song, or null if that cannot be told.
 * When the suggestions were not all written down, the own songs are those of the album or playlist
 * itself ([listed]); with no list to go by there is no answer.
 */
fun lastOwnPlace(songs: List<String>, suggested: SuggestedSongs?, listed: List<String>): Int? {
    if (suggested?.complete == true) {
        val suggestions = suggestionPlaces(songs, suggested, listed)
        return songs.indices.lastOrNull { it !in suggestions }
    }
    val left = listed.groupingBy { it }.eachCount().toMutableMap()
    var last: Int? = null
    songs.forEachIndexed { index, id ->
        val copies = left[id] ?: 0
        if (copies > 0) {
            left[id] = copies - 1
            last = index
        }
    }
    return last
}

/**
 * What Play or Shuffle on an album or playlist does with its queue, now at [currentIndex] of [songs]
 * (play order), [positionMs] into the song. Null: it carries on there. Otherwise its own songs have
 * finished and it starts again from the first of the returned places, which leave out the
 * suggestions of the last run, so they do not pile up run after run. A queue already back at its
 * start with such suggestions behind it (it ran out, see QueueEnd.kt) sheds them the same way.
 */
fun planRestart(
    songs: List<String>,
    currentIndex: Int,
    positionMs: Long,
    suggested: SuggestedSongs?,
    listed: List<String>,
): List<Int>? {
    val lastOwn = lastOwnPlace(songs, suggested, listed) ?: return null
    val suggestions = suggestionPlaces(songs, suggested, listed)
    val backAtStart = currentIndex == 0 && positionMs == 0L && suggestions.isNotEmpty()
    if (currentIndex <= lastOwn && !backAtStart) return null
    return songs.indices.filter { it !in suggestions }.ifEmpty { null }
}
