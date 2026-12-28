/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import com.metrolist.music.R
import com.metrolist.music.ui.screens.library.singlesCaption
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
        val list = if (muted || added) chosen(row.id to if (muted) Choice.MUTED else Choice.ALWAYS) else ReleaseList()
        return of(listOf(row), songs, list).artists.single()
    }

    private fun of(rows: List<AlertArtistRow>, songs: List<PlaylistArtistSong>, list: ReleaseList = ReleaseList()) =
        AlertArtists.of(AlertLibrary(rows, PLAYLIST, songs), list)

    private fun chosen(vararg choices: Pair<String, Choice>) =
        choices.fold(ReleaseList()) { list, (id, choice) ->
            list.changed(ListChange("change-$id", ListChange.CHOICE, choice.wire, 1, id, "Named $id"))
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
        val artists = of(listOf(row("UCa"), row("UCb")), both)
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
        val artists = of(emptyList(), emptyList(), chosen("UCm" to Choice.MUTED, "UCn" to Choice.ALWAYS))
        assertEquals(AlertState.ON, artists["UCn"]!!.state)
        assertEquals("Named UCm", artists["UCm"]!!.artist.name)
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
        val artists = of(rows, songs)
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

    @Test
    fun `the shared list gives the same reasons on a device with nothing in its library`() {
        val shared =
            ReleaseList(
                cursor = 5,
                artists =
                    listOf(ListArtist("UCa", "Paper Harbour", followed = true, songs = 7), ListArtist("UCb", "Tin Comet", songs = 2, podcast = true))
                        .associateBy { it.id },
                devices = listOf(ListDevice("d1", "Phone", reportedAt = 3, playlist = PLAYLIST), ListDevice("d2", "Tablet")),
            )
        val empty = AlertArtists.of(AlertLibrary(emptyList(), null, emptyList()), shared)
        assertEquals("You follow them. 7 songs in Songs I like.", empty["UCa"]!!.reason(EnglishTexts, empty.playlist))
        assertFalse(empty["UCb"]!!.checkable)
        // And one whose library is behind.
        val behind = of(listOf(row("UCa")), songs("UCa", 1), shared)
        assertEquals("You follow them. 7 songs in Songs I like.", behind["UCa"]!!.text())
    }

    @Test
    fun `an artist without a photo gets the check's or another device's, and it is passed on`() {
        val rows = listOf(row("UCa"), row("UCb"), row("UCc").copy(thumbnailUrl = "own"), row("UCd"))
        val library = AlertLibrary(rows, PLAYLIST, songs("UCa", 3)).withPhotos(mapOf("UCa" to "checked", "UCc" to "checked", "UCe" to "checked"))
        val shared =
            ReleaseList(
                cursor = 5,
                artists = listOf(ListArtist("UCb", "B", "shared"), ListArtist("UCe", "E"), ListArtist("UCf", "F", "shared")).associateBy { it.id },
            )
        val photos = AlertArtists.of(library, shared).artists.associate { it.id to it.artist.thumbnailUrl }
        assertEquals(mapOf("UCa" to "checked", "UCb" to "shared", "UCc" to "own", "UCd" to null, "UCe" to "checked", "UCf" to "shared"), photos)
        assertEquals(listOf("checked"), library.report().artists.map { it.thumbnail })
    }

    @Test
    fun `the line under Include singles says what the switch says`() {
        assertTrue(EnglishTexts.string(singlesCaption(true)).startsWith("On: "))
        assertTrue(EnglishTexts.string(singlesCaption(false)).startsWith("Off: "))
    }

    @Test
    fun `he can lower the number of songs needed`() {
        val two = of(listOf(row("UCa")), songs("UCa", 2), ReleaseList(settings = ListSettings(minSongs = 2)))["UCa"]!!
        assertEquals(AlertState.ON, two.state)
        assertEquals("Not followed. 2 songs in Songs I like (2 needed).", two.text())
    }

    @Test
    fun `the report leaves out what other devices cannot use, and is empty for an empty library`() {
        val rows = listOf(row("UCa", followed = true), row("UCb"), row("UCnone"), row("LAx"), row("UCfile", isLocal = true))
        val songs = songs("UCb", 2) + songs("LAx", 4) + songs("UCfile", 4)
        val report = AlertLibrary(rows, PLAYLIST, songs).report()
        assertEquals(listOf("UCa" to 0, "UCb" to 2), report.artists.map { it.id to it.songs })
        assertTrue(AlertLibrary(rows.takeLast(3), PLAYLIST, emptyList()).report().artists.isEmpty())
    }

    private fun album(id: String, artistId: String, liked: Boolean = false, songCount: Int = 0, artistName: String = "Artist $artistId") =
        AlbumArtistRow(id, "Album $id", liked, songCount, artistId, artistName)

    private fun withAlbums(
        albums: List<AlbumArtistRow>,
        songs: List<PlaylistArtistSong> = emptyList(),
        tracks: List<AlbumTrack> = emptyList(),
        rows: List<AlertArtistRow> = albums.map { row(it.artistId) }.distinct(),
        list: ReleaseList = ReleaseList(),
    ) = AlertArtists.of(AlertLibrary(rows, PLAYLIST, songs, albums, tracks), list)

    @Test
    fun `a liked album is enough, however many songs are needed, unless muted`() {
        val strict = ReleaseList(settings = ListSettings(minSongs = 20))
        val liked = listOf(album("1", "UCa", liked = true))
        val alert = withAlbums(liked, songs("UCa", 1), list = strict)["UCa"]!!
        assertEquals(AlertState.ON, alert.state)
        assertEquals("Not followed. You liked the album Album 1. 1 song in Songs I like.", alert.text())
        val muted = withAlbums(liked, list = chosen("UCa" to Choice.MUTED))["UCa"]!!
        assertEquals(AlertState.MUTED, muted.state)
        assertEquals("Muted by you: no alerts. Not followed. You liked the album Album 1. No songs in Songs I like.", muted.text())
        assertEquals("taken back", AlertState.OFF, withAlbums(listOf(album("1", "UCa")))["UCa"]!!.state)
        assertEquals("but not his own choice", AlertState.ON, withAlbums(listOf(album("1", "UCa")), list = chosen("UCa" to Choice.ALWAYS))["UCa"]!!.state)
    }

    @Test
    fun `many liked albums are counted, with a few names`() {
        val alert = withAlbums((1..7).map { album("$it", "UCa", liked = true) })["UCa"]!!
        assertTrue(alert.text().contains("You liked 7 albums: Album 1, Album 2, Album 3, Album 4, Album 5 and 2 more."))
    }

    @Test
    fun `an album whose every song is in the playlist counts, once all its songs are known`() {
        fun tracks(count: Int) = List(count) { AlbumTrack("1", "UCa-$it", "Song $it") }
        fun state(songCount: Int, known: Int, inPlaylist: Int) =
            withAlbums(
                listOf(album("1", "UCa", songCount = songCount)), songs("UCa", inPlaylist), tracks(known),
                list = ReleaseList(settings = ListSettings(minSongs = 20)),
            )["UCa"]!!
        assertEquals("Not followed. Every song of Album 1 is in Songs I like. 2 songs in Songs I like.", state(2, 2, 2).text())
        assertEquals(AlertState.ON, state(2, 2, 2).state)
        assertEquals("one missing", AlertState.OFF, state(3, 3, 2).state)
        assertEquals("a single", AlertState.OFF, state(1, 1, 1).state)
        assertEquals("a list never read", AlertState.OFF, state(0, 2, 2).state)
        assertEquals("a list half read", AlertState.OFF, state(5, 2, 2).state)
        val asVideo = listOf(PlaylistArtistSong("UCa", "video", "song 0"), PlaylistArtistSong("UCa", "UCa-1", "Song 1"))
        assertEquals(1, withAlbums(listOf(album("1", "UCa", songCount = 2)), asVideo, tracks(2))["UCa"]!!.albums.whole)
    }

    @Test
    fun `a track list read for an album completes it, also for an artist not in the library`() {
        val songs = List(2) { PlaylistArtistSong("UCa", "s$it", "Song $it") }
        // Known by one song only, as the library has it.
        val library =
            AlertLibrary(
                listOf(row("UCa")), PLAYLIST, songs,
                listOf(album("1", "UCa", songCount = 2)), listOf(AlbumTrack("1", "s0", "Song 0")), listOf("1", "2"),
            )
        assertEquals(listOf("1", "2"), library.unread)
        fun list(vararg titles: String) =
            AlbumList("Night Bus", listOf(ReleaseArtist("UCn", "Newcomer")), titles.map { ListedTrack(it.replace("Song ", "s"), it) }, 1)
        fun whole(vararg lists: Pair<String, AlbumList>) =
            AlertArtists.of(library.with(AlbumLists(mapOf(*lists))), ReleaseList()).artists.associate { it.id to it.albums.whole }
        assertEquals(1, whole("1" to list("Song 0", "Song 1"))["UCn"])
        assertEquals("one he does not have", 0, whole("1" to list("Song 0", "Song 1", "Song 2"))["UCn"] ?: 0)
        assertEquals("could not be read", mapOf("UCa" to 0), whole("1" to list()))
        assertTrue("known completely", library.copy(albumTracks = List(2) { AlbumTrack("1", "s$it", "Song $it") }, albumsInPlaylist = listOf("1")).unread.isEmpty())
        assertTrue("saved anyway", library.copy(albumArtists = listOf(album("1", "UCa", liked = true)), albumsInPlaylist = listOf("1")).unread.isEmpty())
    }

    @Test
    fun `a compilation puts nobody on the list, and a guest on a track is not the album's artist`() {
        val rows = listOf(row("UCva"), row("UCa"), row("UCb"))
        val compilation = listOf(album("1", "UCva", liked = true, songCount = 2, artistName = "Various Artists"))
        val tracks = listOf(AlbumTrack("1", "UCa-0", "Song 0"), AlbumTrack("1", "UCb-0", "Song 0"))
        val list = withAlbums(compilation, songs("UCa", 1) + songs("UCb", 1), tracks, rows)
        assertTrue(list.artists.none { it.albums.any || it.state == AlertState.ON })
        val withGuest = withAlbums(listOf(album("2", "UCa", liked = true)), songs("UCb", 1), listOf(AlbumTrack("2", "UCb-0", "Song 0")), rows)
        assertEquals(listOf("UCa"), withGuest.artists.filter { it.state == AlertState.ON }.map { it.id })
    }

    @Test
    fun `albums are reported, and shown on a device without them`() {
        val report = AlertLibrary(listOf(row("UCa")), PLAYLIST, emptyList(), listOf(album("1", "UCa", liked = true))).report()
        assertEquals(ArtistAlbums(liked = 1, likedNames = listOf("Album 1")), report.artists.single().albums)
        val shared = ReleaseList(artists = mapOf("UCa" to ListArtist("UCa", "A", albums = ArtistAlbums(whole = 1, wholeNames = listOf("Night Bus")))))
        val alert = AlertArtists.of(AlertLibrary(emptyList(), PLAYLIST, emptyList()), shared)["UCa"]!!
        assertEquals(AlertState.ON, alert.state)
        assertTrue(alert.text().contains("Every song of Night Bus is in Songs I like."))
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
