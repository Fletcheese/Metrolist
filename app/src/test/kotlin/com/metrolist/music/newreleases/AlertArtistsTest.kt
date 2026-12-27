/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import com.metrolist.music.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Row 280: who is on the list for release alerts, and the reasons shown. All artists are made up. */
class AlertArtistsTest {
    private fun row(
        id: String,
        followed: Boolean = false,
        isLocal: Boolean = false,
        isPodcastChannel: Boolean = false,
    ) = AlertArtistRow(id, "Artist $id", null, followed, isLocal, isPodcastChannel)

    private fun songs(artistId: String, count: Int) = List(count) { PlaylistArtistSong(artistId, "$artistId-$it", "Song $it") }

    private fun one(
        row: AlertArtistRow,
        songs: List<PlaylistArtistSong> = emptyList(),
        muted: Boolean = false,
        added: Boolean = false,
    ): ArtistAlert {
        fun choice(on: Boolean) = if (on) mapOf(row.id to row.name) else emptyMap()
        return AlertArtists.of(listOf(row), PLAYLIST, songs, choice(muted), choice(added)).artists.single()
    }

    private fun ArtistAlert.text() = reason(EnglishTexts, PLAYLIST)

    @Test
    fun `followed artists alert, whatever their songs`() {
        val alert = one(row("UCa", followed = true), songs("UCa", 7))
        assertEquals(AlertState.ON, alert.state)
        assertEquals("You follow them. 7 songs in Songs I like.", alert.text())
        assertEquals("You follow them. No songs in Songs I like.", one(row("UCa", followed = true)).text())
    }

    @Test
    fun `three songs are enough and two are not`() {
        val three = one(row("UCa"), songs("UCa", 3))
        assertEquals(AlertState.ON, three.state)
        assertEquals("Not followed. 3 songs in Songs I like (3 needed).", three.text())
        val one = one(row("UCa"), songs("UCa", 1))
        assertEquals(AlertState.OFF, one.state)
        assertEquals("Not followed. 1 song in Songs I like (3 needed).", one.text())
        assertEquals("Not followed. No songs in Songs I like (3 needed).", one(row("UCa")).text())
    }

    @Test
    fun `a song twice in the playlist, or as audio and video, counts once`() {
        val repeats =
            listOf(
                PlaylistArtistSong("UCa", "1", "Paper Kites"),
                PlaylistArtistSong("UCa", "1", "Paper Kites"),
                PlaylistArtistSong("UCa", "2", "paper kites "),
                PlaylistArtistSong("UCa", "3", "Slow Tram"),
            )
        assertEquals(2, one(row("UCa"), repeats).songs)
    }

    @Test
    fun `a song by two artists counts for each`() {
        val both = listOf("UCa", "UCb").flatMap { songs(it, 3) }
        val artists = AlertArtists.of(listOf(row("UCa"), row("UCb")), PLAYLIST, both, emptyMap(), emptyMap())
        assertEquals(listOf(3, 3), artists.artists.map { it.songs })
    }

    @Test
    fun `a muted artist stays listed with the reasons`() {
        val alert = one(row("UCa", followed = true), songs("UCa", 4), muted = true)
        assertEquals(AlertState.MUTED, alert.state)
        assertEquals("Muted by you: no alerts. You follow them. 4 songs in Songs I like.", alert.text())
    }

    @Test
    fun `an added artist alerts, also without a row in the library`() {
        val alert = one(row("UCa"), added = true)
        assertEquals(AlertState.ON, alert.state)
        assertEquals("You added them. No songs in Songs I like.", alert.text())
        val artists = AlertArtists.of(emptyList(), PLAYLIST, emptyList(), mapOf("UCm" to "Muted One"), mapOf("UCn" to "New One"))
        assertEquals(AlertState.ON, artists["UCn"]!!.state)
        assertEquals("Muted One", artists["UCm"]!!.artist.name)
        assertEquals(AlertState.MUTED, artists["UCm"]!!.state)
    }

    @Test
    fun `artists without a YouTube Music page are shown as not checkable`() {
        val noPage = "Can't be checked: no YouTube Music artist page."
        for (row in listOf(row("LAx1"), row("FEmusic_library_privately_owned_artistx"), row("UCx", isLocal = true))) {
            val alert = one(row, songs(row.id, 5))
            assertEquals(AlertState.NOT_CHECKABLE, alert.state)
            assertTrue(alert.text().endsWith(noPage))
        }
        val channel = one(row("UCp", followed = true, isPodcastChannel = true))
        assertEquals(AlertState.NOT_CHECKABLE, channel.state)
        assertTrue(channel.text().endsWith("a podcast channel, not an artist."))
    }

    @Test
    fun `without the playlist only the other reasons are given`() {
        assertEquals("You follow them.", one(row("UCa", followed = true)).reason(EnglishTexts, null))
    }

    @Test
    fun `the list leads with those that alert, and search finds everyone`() {
        val rows = listOf(row("UCnone"), row("UCtwo"), row("UCfive"), row("UCfan", followed = true), row("LAseven"))
        val songs = songs("UCtwo", 2) + songs("UCfive", 5) + songs("LAseven", 7)
        val artists = AlertArtists.of(rows, PLAYLIST, songs, emptyMap(), emptyMap())
        assertEquals(
            listOf(
                AlertState.ON to listOf("UCfive", "UCfan"),
                AlertState.NOT_CHECKABLE to listOf("LAseven"),
                AlertState.OFF to listOf("UCtwo"),
            ),
            artists.sections().map { (state, list) -> state to list.map { it.id } },
        )
        assertEquals(listOf("UCnone"), artists.sections("artist ucnone").flatMap { it.second }.map { it.id })
        assertFalse(artists.sections("nobody").isNotEmpty())
    }

    private companion object {
        const val PLAYLIST = "Songs I like"
    }
}

/** Unit tests are built without the app's resources, so this reads the English ones from the source. */
internal object EnglishTexts : Texts {
    private val root: Element by lazy {
        val file = listOf("src/main/res/values/metrolist_strings.xml", "app/src/main/res/values/metrolist_strings.xml").map(::File).first { it.exists() }
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
    }

    private fun name(type: Class<*>, id: Int) = type.fields.first { it.getInt(null) == id }.name

    private fun element(tag: String, name: String): Element {
        val all = root.getElementsByTagName(tag)
        return (0 until all.length).map { all.item(it) as Element }.first { it.getAttribute("name") == name }
    }

    private fun Element.text(args: Array<out Any>) = String.format(textContent.replace(BACKSLASH + "'", "'"), *args)

    override fun string(id: Int, vararg args: Any): String = element("string", name(R.string::class.java, id)).text(args)

    override fun plural(id: Int, count: Int, vararg args: Any): String {
        val items = element("plurals", name(R.plurals::class.java, id)).getElementsByTagName("item")
        val quantity = if (count == 1) "one" else "other"
        return (0 until items.length).map { items.item(it) as Element }.first { it.getAttribute("quantity") == quantity }.text(args)
    }

    private val BACKSLASH = 92.toChar().toString()
}
