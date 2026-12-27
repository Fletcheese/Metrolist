/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import kotlinx.serialization.Serializable
import java.text.Normalizer

/** Why a release that is new on YouTube is not new music, and so raises no alert. */
@Serializable
enum class LeftOut { REISSUE, LIVE, REUPLOAD }

/** A song of the artist that is in his library. [year] is its album's, if known. */
data class LibrarySong(val title: String, val albumId: String?, val year: Int?)

/**
 * FletchTunes (row 280): tells old music that was put up again from new music. YouTube gives such
 * a release this year's date, so only its words and what else the artist has out can tell.
 * Anything unclear counts as new: one alert too many is better than a missed album.
 *
 * "Wording" is what stands in brackets or after a dash, or a set phrase, never a word of the name
 * itself: an album called "Live Wire" or "Anniversary" is new. "Older" is two calendar years or more.
 *
 *  - LIVE: worded as live ("(Live)", "[Live in Oslo]", "Live at ...", "Unplugged", "In Concert"),
 *    a single too; an album named after another one plus "Live"; or most of its tracks are.
 *  - REISSUE: worded as remastered, reissued or an anniversary edition, or most of its tracks are
 *    remastered; or worded as deluxe, expanded and the like, with the album itself older. A deluxe
 *    edition of last year's album is new.
 *  - REUPLOAD: a single with the title of an older one, or of a song in his library from an older
 *    album, with nothing added but words like demo, take 2, mono, radio edit; a demo or outtake
 *    dated years ago; or an album all of whose tracks are such songs.
 *
 * Always new: "(Someone's Version)", re-recorded, reimagined, and remixes, acoustic versions and
 * features of old songs. Collections of old songs are too, unless every track is known here.
 */
object OldMusic {
    /** By its title. [others] are the artist's releases, [songs] those of theirs in his library. */
    fun byTitle(release: ListedRelease, others: List<ListedRelease>, songs: List<LibrarySong>): LeftOut? {
        val year = release.year ?: return null
        val title = Title(release.title)
        val old = Old(year, others.filter { it.id != release.id }, songs)
        return when {
            title.isNewRecording -> null
            title.isLive || (!release.single && old.hasStudioAlbumOf(title)) -> LeftOut.LIVE
            title.isReissue -> LeftOut.REISSUE
            title.isDeluxe && !release.single && old.hasAlbum(title) -> LeftOut.REISSUE
            title.isDatedRecording(year) -> LeftOut.REUPLOAD
            release.single && old.hasSong(title) -> LeftOut.REUPLOAD
            else -> null
        }
    }

    /** By its [tracks], for an album or EP whose title says nothing. */
    fun byTracks(release: ListedRelease, tracks: List<String>, others: List<ListedRelease>, songs: List<LibrarySong>): LeftOut? {
        val year = release.year ?: return null
        if (tracks.size < 2 || Title(release.title).isNewRecording) return null
        val titles = tracks.map(::Title)
        val old = Old(year, others.filter { it.id != release.id }, songs)
        return when {
            titles.any { it.isNewRecording } -> null
            titles.count { it.isLive } * 2 > titles.size -> LeftOut.LIVE
            titles.count { it.isReissue } * 2 > titles.size -> LeftOut.REISSUE
            titles.all(old::hasSong) -> LeftOut.REUPLOAD
            else -> null
        }
    }

    private class Old(private val year: Int, private val others: List<ListedRelease>, songs: List<LibrarySong>) {
        private val yearOf = others.associate { it.id to it.year }
        private val albums = others.filter { !it.single && isOld(it.year) }.map { Title(it.title) }
        private val songTitles =
            others.filter { it.single && isOld(it.year) }.map { Title(it.title) } +
                songs.filter { isOld(it.year ?: yearOf[it.albumId]) }.map { Title(it.title) }

        private fun isOld(other: Int?) = other != null && other <= year - OLD_YEARS

        fun hasAlbum(title: Title) = title.name.isNotEmpty() && albums.any { it.name == title.name }

        /** "Night Bus Live", where there is a "Night Bus". */
        fun hasStudioAlbumOf(title: Title): Boolean {
            val studio = title.name.removeSuffix(" live")
            return studio != title.name && others.any { !it.single && Title(it.title).name == studio }
        }

        /** Both sides of "One / Two", each with nothing added that the old one did not have. */
        fun hasSong(title: Title): Boolean =
            title.sides.isNotEmpty() &&
                title.sides.all { side ->
                    val same = songTitles.filter { side in it.sides }
                    same.isNotEmpty() && title.wording.all { added -> isArchive(added) || same.any { added in it.wording } }
                }
    }

    /** A title taken apart: the [name], and the [wording] in brackets or after a dash. */
    private class Title(raw: String) {
        private val all = plain(raw)
        val isNewRecording = VERSION_OF.containsMatchIn(raw) || NEW_RECORDING.containsMatchIn(all)

        private val outside = BRACKETS.replace(raw, " ").split(DASH)
        private val nameText = outside.first().ifBlank { raw }
        val name = plain(nameText)
        val sides = nameText.split(" / ").map(::plain).filter { it.isNotEmpty() }
        val wording = (BRACKETS.findAll(raw).map { it.groupValues[1] } + outside.drop(1)).map(::plain).filter { it.isNotEmpty() }.toList()

        // "(From the 20th Anniversary Special)" and "(feat. ...)" are about something else.
        private val ownWording = wording.filterNot { ELSEWHERE.containsMatchIn(it) }

        val isLive = ownWording.any { LIVE.containsMatchIn(it) } || LIVE_TITLE.containsMatchIn(all)
        val isReissue = ownWording.any { REISSUE.containsMatchIn(it) } || REISSUE_TITLE.containsMatchIn(all)
        val isDeluxe = ownWording.any { DELUXE.containsMatchIn(it) }

        fun isDatedRecording(year: Int) =
            ownWording.any { words ->
                isArchive(words) && YEAR.findAll(words).any { it.value.toInt() <= year - OLD_YEARS }
            }
    }

    /** Another cut of the same recording session, not something made since. */
    private fun isArchive(wording: String) = ARCHIVE.containsMatchIn(wording) && !REMIX.containsMatchIn(wording)

    private fun plain(text: String) =
        Normalizer.normalize(text, Normalizer.Form.NFKD).lowercase()
            .replace(MARKS, "").replace(NOT_WORDS, " ").trim()

    private const val OLD_YEARS = 2

    private val BRACKETS = Regex("[(\\[]([^()\\[\\]]*)[)\\]]")
    private val DASH = Regex("\\s[-\u2013\u2014]\\s")
    private val MARKS = Regex("[\\p{M}'\u2019]")
    private val NOT_WORDS = Regex("[^\\p{L}\\p{N}]+")
    private val YEAR = Regex("\\b(19|20)\\d\\d\\b")

    private val VERSION_OF = Regex("['\u2019]s? version", RegexOption.IGNORE_CASE)
    private val NEW_RECORDING = Regex("\\b(re ?record(ed|ings?)|re ?imagined)\\b")
    private val ELSEWHERE = Regex("^(music )?(from|feat|ft|featuring|with)\\b")
    private val LIVE =
        Regex(
            "^live( (at|from|in|on|version|sessions?|recording|acoustic|video|edit|performance|bonus|deluxe|\\d.*)\\b|$)|" +
                "\\blive$|\\b(recorded )?live (at|from)\\b|\\bunplugged\\b|\\bconcerts?\\b",
        )
    private val LIVE_TITLE = Regex("^live (at|from) \\w|\\bunplugged$|\\blive in concert\\b")
    private val REISSUE =
        Regex(
            "\\bremaster(ed|s)?\\b|\\breissued?\\b|\\bre issued?\\b|\\b\\d+(st|nd|rd|th)? (years? )?anniversary\\b|" +
                "\\banniversary (edition|deluxe|version|remaster|reissue|mix|collection)\\b",
        )
    private val REISSUE_TITLE = Regex("\\w \\d*\\w* ?anniversary edition\\b|\\w remastered( \\d+)?$")
    private val DELUXE =
        Regex(
            "\\bdeluxe\\b|\\bexpanded\\b|\\bbox set\\b|" +
                "\\b(special|collectors|legacy|limited|definitive|complete|extended|bonus)( tracks?)? (edition|version)\\b",
        )
    private val ARCHIVE =
        Regex(
            "\\bdemos?\\b|\\btakes? \\d+\\b|\\bouttakes?\\b|\\balternat(e|ive)\\b|\\bearly\\b|\\brough mix\\b|\\bwork tape\\b|" +
                "\\bmono\\b|\\bstereo\\b|\\boriginal\\b|\\b(radio|single|album) (edit|version|mix)\\b|\\bremaster(ed)?\\b",
        )
    private val REMIX = Regex("\\bremix\\b")
}
