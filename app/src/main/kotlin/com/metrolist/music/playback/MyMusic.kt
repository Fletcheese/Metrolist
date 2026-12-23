/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

/**
 * FletchTunes (row 81): "My music" in the car, by tap and by voice. It is one playlist, chosen in
 * Settings > Android Auto, else the one called "Songs I like". It carries on in that playlist's
 * queue, or starts a new shuffled one if it has none. Pure rules, unit-tested (MyMusicTest).
 */
object MyMusic {
    const val MEDIA_ID = "my_music"
    const val DEFAULT_NAME = "Songs I like"

    private val REQUEST =
        Regex("^((some|my|the|all my|(some|all) of my) )?(music|songs)( (that )?i like)?( (playlist|play list|queue))?( please)?$")

    /** True for "my music", "some music", "my songs", "songs I like" and close variants. */
    fun isRequest(spoken: String): Boolean = REQUEST.matches(words(spoken).joinToString(" "))

    /**
     * The playlist that is My music: [chosenId] if it still exists, else one named "Songs I like"
     * leaving aside a leading number and emoji ("3.🎸 Songs I like"), else one whose name has those
     * words in it. The first in the order given wins a tie. Null if there is none.
     */
    fun <T> choose(playlists: List<T>, chosenId: String?, id: (T) -> String, name: (T) -> String): T? {
        playlists.firstOrNull { id(it) == chosenId }?.let { return it }
        val wanted = words(DEFAULT_NAME)
        return playlists.firstOrNull { p -> words(name(p)).dropWhile { word -> word.all(Char::isDigit) } == wanted }
            ?: playlists.firstOrNull { wanted in words(name(it)).windowed(wanted.size) }
    }

    private fun words(text: String): List<String> =
        text.lowercase().split(NOT_A_WORD).filter { it.isNotEmpty() }

    private val NOT_A_WORD = Regex("[^\\p{L}\\p{N}]+")
}
