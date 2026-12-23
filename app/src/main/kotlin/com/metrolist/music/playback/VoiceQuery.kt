/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

/**
 * FletchTunes: what a voice "play ..." request asks for, from the spoken query and the focus
 * extras Assistant sends with it (MediaStore.EXTRA_MEDIA_FOCUS and friends). Kept free of Android
 * types so it can be unit tested.
 */
data class VoiceQuery(
    val kind: Kind,
    /** The name to look for: a playlist or artist name, or the song query. */
    val name: String,
    /** "Shuffle my driving playlist" rather than "play". */
    val shuffle: Boolean = false,
) {
    /**
     * PODCAST names a show (its newest unfinished episode plays), EPISODE names one episode; both
     * play in the pinned Podcasts queue (FletchTunes 2026-12-13, design question 5). MY_MUSIC names
     * nothing in particular ("my music", "some music", a blank query): see [MyMusic].
     */
    enum class Kind { ANY, PLAYLIST, ARTIST, ALBUM, SONG, PODCAST, EPISODE, MY_MUSIC }

    companion object {
        const val EXTRA_FOCUS = "android.intent.extra.focus"
        const val EXTRA_ARTIST = "android.intent.extra.artist"
        const val EXTRA_ALBUM = "android.intent.extra.album"
        const val EXTRA_TITLE = "android.intent.extra.title"
        const val EXTRA_PLAYLIST = "android.intent.extra.playlist"
        const val EXTRA_GENRE = "android.intent.extra.genre"

        private const val FOCUS_PLAYLIST = "vnd.android.cursor.item/playlist"
        private const val FOCUS_ARTIST = "vnd.android.cursor.item/artist"
        private const val FOCUS_ALBUM = "vnd.android.cursor.item/album"
        private const val FOCUS_AUDIO = "vnd.android.cursor.item/audio"

        private val LEADING_PLAY = Regex("^(please\\s+)?(play|shuffle|put on|start)\\s+", RegexOption.IGNORE_CASE)
        private val TRAILING_APP = Regex("\\s+(on|in|with|using)\\s+fletch\\s*tunes$", RegexOption.IGNORE_CASE)
        private val PLAYLIST_SHAPE =
            Regex("^(my\\s+|the\\s+)?(.+?)\\s+(playlist|play list|mix)$", RegexOption.IGNORE_CASE)
        private val PLAYLIST_PREFIX = Regex("^(my\\s+)?(playlist|play list)\\s+(.+)$", RegexOption.IGNORE_CASE)
        // Podcasts: "the latest episode of Hard Fork", "podcast Hard Fork", "episode <title>",
        // "the Hard Fork episode", "the Hard Fork podcast". A show plays its newest unfinished episode.
        private val NEWEST_EPISODE_OF =
            Regex(
                "^(the\\s+)?(latest|newest|new|last|most recent|next)\\s+(podcast\\s+)?episodes?\\s+(of|from)\\s+(the\\s+)?(.+?)(\\s+podcast)?$",
                RegexOption.IGNORE_CASE,
            )
        private val PODCAST_PREFIX = Regex("^(the\\s+)?podcast\\s+(.+)$", RegexOption.IGNORE_CASE)
        private val EPISODE_PREFIX = Regex("^(the\\s+)?(podcast\\s+)?episode\\s+(called\\s+|named\\s+)?(.+)$", RegexOption.IGNORE_CASE)
        private val SHOW_EPISODE_SHAPE =
            Regex("^(the\\s+)?(latest\\s+|newest\\s+)?(.+?)\\s+(podcast\\s+)?episode$", RegexOption.IGNORE_CASE)
        private val PODCAST_SHAPE = Regex("^(the\\s+)?(latest\\s+|newest\\s+)?(.+?)\\s+podcast$", RegexOption.IGNORE_CASE)
        private val ARTIST_PREFIX =
            Regex("^(the\\s+)?(artist|band|songs by|music by|some)\\s+(.+)$", RegexOption.IGNORE_CASE)

        /** Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY, kept here so this stays free of Android types. */
        const val FLAG_LAUNCHED_FROM_HISTORY = 0x00100000

        /**
         * Whether a MEDIA_PLAY_FROM_SEARCH intent is a new request. A real one always carries the
         * query extra (blank for "play some music"); a task relaunched after an app update or
         * from Recents repeats the action without it, or is flagged as from history.
         */
        fun isFreshRequest(hasQueryExtra: Boolean, intentFlags: Int): Boolean =
            hasQueryExtra && (intentFlags and FLAG_LAUNCHED_FROM_HISTORY) == 0

        fun parse(query: String, extras: Map<String, String?> = emptyMap()): VoiceQuery =
            parseCleaned(clean(query), extras).copy(shuffle = query.trim().startsWith("shuffle", ignoreCase = true))

        private fun parseCleaned(cleaned: String, extras: Map<String, String?>): VoiceQuery {
            val focus = extras[EXTRA_FOCUS]
            fun extra(key: String) = extras[key]?.trim()?.takeIf { it.isNotEmpty() }
            // A focus or genre extra that says podcast. MediaStore has no podcast focus, but an
            // assistant may send one; the episode title or show name then rides in the usual extras.
            val podcastHint =
                focus?.contains("podcast", ignoreCase = true) == true ||
                    extra(EXTRA_GENRE)?.contains("podcast", ignoreCase = true) == true
            if (podcastHint) {
                podcastQuery(cleaned)?.let { return it }
                extra(EXTRA_TITLE)?.let { return VoiceQuery(Kind.EPISODE, it) }
                return VoiceQuery(Kind.PODCAST, extra(EXTRA_ALBUM) ?: extra(EXTRA_ARTIST) ?: cleaned)
            }
            // An extra that names something else ("music" by Madonna) makes it a real title.
            val named = listOf(EXTRA_PLAYLIST, EXTRA_ARTIST, EXTRA_ALBUM, EXTRA_TITLE).mapNotNull(::extra)
            if ((cleaned.isEmpty() || MyMusic.isRequest(cleaned)) && named.all(MyMusic::isRequest)) {
                return VoiceQuery(Kind.MY_MUSIC, cleaned)
            }
            when (focus) {
                FOCUS_PLAYLIST -> return VoiceQuery(Kind.PLAYLIST, extra(EXTRA_PLAYLIST) ?: playlistName(cleaned))
                FOCUS_ARTIST -> return VoiceQuery(Kind.ARTIST, extra(EXTRA_ARTIST) ?: artistName(cleaned))
                FOCUS_ALBUM -> return VoiceQuery(Kind.ALBUM, extra(EXTRA_ALBUM) ?: cleaned)
            }
            // The words "podcast" or "episode" win over a song focus: "Hard Fork podcast" with an
            // audio focus is the show, not the song called "Hard Fork" (row 81 finding, 2026-12-13).
            podcastQuery(cleaned)?.let { return it }
            if (focus == FOCUS_AUDIO) return VoiceQuery(Kind.SONG, cleaned)
            PLAYLIST_PREFIX.find(cleaned)?.let { return VoiceQuery(Kind.PLAYLIST, it.groupValues[3].trim()) }
            PLAYLIST_SHAPE.find(cleaned)?.let { return VoiceQuery(Kind.PLAYLIST, it.groupValues[2].trim()) }
            ARTIST_PREFIX.find(cleaned)?.let { return VoiceQuery(Kind.ARTIST, it.groupValues[3].trim()) }
            return VoiceQuery(Kind.ANY, cleaned)
        }

        /** The podcast wordings, or null when the query says neither podcast nor episode. */
        private fun podcastQuery(cleaned: String): VoiceQuery? {
            NEWEST_EPISODE_OF.find(cleaned)?.let { return VoiceQuery(Kind.PODCAST, it.groupValues[6].trim()) }
            EPISODE_PREFIX.find(cleaned)?.let { return VoiceQuery(Kind.EPISODE, it.groupValues[4].trim()) }
            PODCAST_PREFIX.find(cleaned)?.let { return VoiceQuery(Kind.PODCAST, it.groupValues[2].trim()) }
            SHOW_EPISODE_SHAPE.find(cleaned)?.let { return VoiceQuery(Kind.PODCAST, it.groupValues[3].trim()) }
            PODCAST_SHAPE.find(cleaned)?.let { return VoiceQuery(Kind.PODCAST, it.groupValues[3].trim()) }
            return null
        }

        private fun clean(query: String) =
            query.trim().replace(LEADING_PLAY, "").replace(TRAILING_APP, "").trim()

        private fun playlistName(cleaned: String) =
            PLAYLIST_PREFIX.find(cleaned)?.groupValues?.get(3)?.trim()
                ?: PLAYLIST_SHAPE.find(cleaned)?.groupValues?.get(2)?.trim()
                ?: cleaned

        private fun artistName(cleaned: String) = ARTIST_PREFIX.find(cleaned)?.groupValues?.get(3)?.trim() ?: cleaned
    }
}

/**
 * FletchTunes: looser name matching for voice requests ("driving" finds "Driving Mix 2026",
 * "my likes" finds "Liked songs"). Returns the index of the best candidate, or null.
 *
 * [strict] (used when the query did not say it was a playlist or an artist) only accepts a
 * name whose words are all spoken, so "play hello" does not hijack a playlist called
 * "Hello Summer Hits".
 */
object VoiceNameMatcher {
    private val FILLER = setOf("my", "the", "a", "playlist", "play", "list", "songs", "music")

    fun score(query: String, candidate: String): Double {
        val q = words(query)
        val c = words(candidate)
        if (q.isEmpty() || c.isEmpty()) return 0.0
        if (q == c) return 1.0
        val matchedQuery = q.count { qt -> c.any { similar(qt, it) } }
        val matchedCandidate = c.count { ct -> q.any { similar(it, ct) } }
        if (matchedQuery == 0) return 0.0
        val queryCoverage = matchedQuery.toDouble() / q.size
        val candidateCoverage = matchedCandidate.toDouble() / c.size
        // Every spoken word found weighs more than covering the whole name.
        return 0.7 * queryCoverage + 0.3 * candidateCoverage
    }

    fun bestIndex(query: String, candidates: List<String>, strict: Boolean): Int? {
        val threshold = if (strict) 0.99 else 0.7
        return candidates
            .mapIndexed { index, name -> index to score(query, name) }
            .filter { (_, s) -> s >= threshold }
            .maxByOrNull { (_, s) -> s }
            ?.first
    }

    internal fun words(text: String): Set<String> {
        val all = VoiceSearchMatcher.tokenize(text)
        return (all - FILLER).ifEmpty { all }
    }

    private fun similar(a: String, b: String) =
        a == b || (a.length >= 4 && b.length >= 4 && VoiceSearchMatcher.jaroWinkler(a, b) >= VoiceSearchMatcher.FUZZY_THRESHOLD)
}
