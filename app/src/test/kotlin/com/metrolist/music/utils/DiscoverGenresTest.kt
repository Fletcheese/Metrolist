/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import com.metrolist.innertube.models.BrowseEndpoint
import com.metrolist.innertube.models.PlaylistItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.pages.BrowseResult
import com.metrolist.innertube.pages.MoodAndGenres
import com.metrolist.innertube.pages.PlaylistPage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverGenresTest {
    private fun tile(title: String) = MoodAndGenres.Item(title, 0xFF000000, BrowseEndpoint("FEmusic_moods_and_genres_category", "p-$title"))

    private fun playlist(title: String, id: String = "RDCLAK_${title.replace(' ', '_')}", podcast: Boolean = false) =
        PlaylistItem(
            id = id,
            title = title,
            author = null,
            songCountText = null,
            thumbnail = null,
            playEndpoint = null,
            shuffleEndpoint = null,
            radioEndpoint = null,
            isPodcast = podcast,
        )

    private val song = SongItem(id = "v1", title = "A song", artists = emptyList(), thumbnail = "t")

    private fun page(vararg shelves: Pair<String?, List<Any>>) =
        BrowseResult(
            title = null,
            items = shelves.map { (title, items) ->
                BrowseResult.Item(title, items.map { if (it is String) playlist(it) else it as com.metrolist.innertube.models.YTItem })
            },
        )

    private class FakeCatalog(
        var tiles: List<MoodAndGenres.Item>? = emptyList(),
        val pages: Map<String, BrowseResult?> = emptyMap(),
        val search: Map<String, List<PlaylistItem>?> = emptyMap(),
    ) : DiscoverCatalog {
        var tileCalls = 0
        var pageCalls = 0
        val searches = mutableListOf<String>()

        override suspend fun tiles(): List<MoodAndGenres.Item>? {
            tileCalls++
            return tiles
        }

        override suspend fun page(endpoint: BrowseEndpoint): BrowseResult? {
            pageCalls++
            return pages[endpoint.params!!.removePrefix("p-")]
        }

        override suspend fun searchPlaylists(query: String): List<PlaylistItem>? {
            searches += query
            return search[query]
        }

        var playlistPages: Map<String, PlaylistPage?> = emptyMap()
        val playlistCalls = mutableListOf<String>()

        override suspend fun playlistPage(playlistId: String): PlaylistPage? {
            playlistCalls += playlistId
            return playlistPages[playlistId]
        }
    }

    private fun songs(vararg ids: String) = ids.map { SongItem(id = it, title = "Song $it", artists = emptyList(), thumbnail = "t") }

    private fun playlistPage(title: String, songs: List<SongItem>, continuation: String? = null) =
        PlaylistPage(playlist = playlist(title), songs = songs, songsContinuation = continuation, continuation = null)

    private val jazzPage = page(
        "Songs" to listOf(song),
        "Featured playlists" to listOf("Muted Jazz", "Jazz Hotlist", "Cozy Jazz", "Late Night Jazz", "Jazz Focus"),
        "Community playlists" to listOf(playlist("sleep jazz", id = "PL1")),
    )

    // pickPlaylist: tile page -> playlist choice

    @Test
    fun `no keywords takes the first playlist on the named shelf`() {
        val chosen = DiscoverResolver.pickPlaylist(jazzPage, DiscoverSource.Tile("Jazz"))
        assertEquals("Muted Jazz", chosen?.title)
    }

    @Test
    fun `keywords are tried in their own order, not the shelf's`() {
        val source = DiscoverSource.Tile("Jazz", prefer = listOf("late night", "cozy"), requireMatch = true)
        assertEquals("Late Night Jazz", DiscoverResolver.pickPlaylist(jazzPage, source)?.title)
    }

    @Test
    fun `keywords match case-insensitively`() {
        val source = DiscoverSource.Tile("Jazz", prefer = listOf("FOCUS"))
        assertEquals("Jazz Focus", DiscoverResolver.pickPlaylist(jazzPage, source)?.title)
    }

    @Test
    fun `no keyword match falls back to the first playlist unless a match is required`() {
        val loose = DiscoverSource.Tile("Jazz", prefer = listOf("bebop"))
        val strict = loose.copy(requireMatch = true)
        assertEquals("Muted Jazz", DiscoverResolver.pickPlaylist(jazzPage, loose)?.title)
        assertNull(DiscoverResolver.pickPlaylist(jazzPage, strict))
    }

    @Test
    fun `a missing shelf is a miss`() {
        assertNull(DiscoverResolver.pickPlaylist(jazzPage, DiscoverSource.Tile("Focus", shelf = "Jazz focus")))
    }

    @Test
    fun `shelf names match ignoring case and padding`() {
        val focus = page(" Jazz Focus " to listOf("Jazz Focus", "Jazzhop Studies"))
        assertEquals("Jazz Focus", DiscoverResolver.pickPlaylist(focus, DiscoverSource.Tile("Focus", shelf = "jazz focus"))?.title)
    }

    @Test
    fun `a null shelf searches every shelf on the page`() {
        val chill = page(
            "Coffee shop blends" to listOf("Coffee Shop Blend"),
            "Unwind + explore" to listOf("Pop Gold", "Mellow Solo Piano"),
        )
        val source = DiscoverSource.Tile("Chill", shelf = null, prefer = listOf("mellow solo piano"), requireMatch = true)
        assertEquals("Mellow Solo Piano", DiscoverResolver.pickPlaylist(chill, source)?.title)
    }

    @Test
    fun `songs and podcasts on a shelf are never chosen`() {
        val mixed = page("Featured playlists" to listOf(song, playlist("A show", podcast = true), playlist("Real one")))
        assertEquals("Real one", DiscoverResolver.pickPlaylist(mixed, DiscoverSource.Tile("X"))?.title)
        val onlySongs = page("Featured playlists" to listOf(song))
        assertNull(DiscoverResolver.pickPlaylist(onlySongs, DiscoverSource.Tile("X")))
    }

    @Test
    fun `tile is matched exactly first, then by prefix`() {
        val tiles = listOf(tile("Indie & alternative"), tile("Rock & roll"), tile("Rock"))
        assertEquals("Rock", DiscoverResolver.pickTile(tiles, "rock")?.title)
        assertEquals("Indie & alternative", DiscoverResolver.pickTile(tiles, "Indie")?.title)
        assertNull(DiscoverResolver.pickTile(tiles, "Piano"))
    }

    // resolve: fallbacks across sources

    private val focusRow = DiscoverRow(
        "jazz_focus",
        "Jazz focus",
        listOf(
            DiscoverSource.Tile("Focus", shelf = "Jazz focus"),
            DiscoverSource.Tile("Jazz", prefer = listOf("focus"), requireMatch = true),
            DiscoverSource.Search("jazz focus"),
        ),
    )

    @Test
    fun `first source that yields a playlist wins`() = runBlocking {
        val catalog = FakeCatalog(
            tiles = listOf(tile("Focus"), tile("Jazz")),
            pages = mapOf("Focus" to page("Jazz focus" to listOf("Jazz Focus"))),
        )
        val resolution = DiscoverResolver(catalog).resolve(focusRow)
        assertEquals("Jazz Focus", resolution?.playlist?.title)
        assertEquals(focusRow.sources[0], resolution?.source)
        assertEquals(1, catalog.pageCalls)
        assertTrue(catalog.searches.isEmpty())
    }

    @Test
    fun `a missing tile moves on to the next source`() = runBlocking {
        val catalog = FakeCatalog(tiles = listOf(tile("Jazz")), pages = mapOf("Jazz" to jazzPage))
        val resolution = DiscoverResolver(catalog).resolve(focusRow)
        assertEquals("Jazz Focus", resolution?.playlist?.title)
        assertEquals(focusRow.sources[1], resolution?.source)
    }

    @Test
    fun `a missing shelf moves on to the next source`() = runBlocking {
        val catalog = FakeCatalog(
            tiles = listOf(tile("Focus"), tile("Jazz")),
            pages = mapOf("Focus" to page("Flow state" to listOf("Deep Focus")), "Jazz" to jazzPage),
        )
        assertEquals(focusRow.sources[1], DiscoverResolver(catalog).resolve(focusRow)?.source)
    }

    @Test
    fun `a failed page fetch moves on to the next source`() = runBlocking {
        val catalog = FakeCatalog(tiles = listOf(tile("Focus"), tile("Jazz")), pages = mapOf("Focus" to null, "Jazz" to jazzPage))
        assertEquals(focusRow.sources[1], DiscoverResolver(catalog).resolve(focusRow)?.source)
    }

    @Test
    fun `no tiles at all falls back to search, skipping podcasts`() = runBlocking {
        val catalog = FakeCatalog(
            tiles = null,
            search = mapOf("jazz focus" to listOf(playlist("Jazz pod", podcast = true), playlist("Search Jazz Focus"))),
        )
        val resolution = DiscoverResolver(catalog).resolve(focusRow)
        assertEquals("Search Jazz Focus", resolution?.playlist?.title)
        assertEquals(DiscoverSource.Search("jazz focus"), resolution?.source)
        assertEquals(0, catalog.pageCalls)
    }

    @Test
    fun `nothing anywhere gives null`() = runBlocking {
        val catalog = FakeCatalog(tiles = listOf(tile("Jazz")), pages = mapOf("Jazz" to page()), search = mapOf("jazz focus" to emptyList()))
        assertNull(DiscoverResolver(catalog).resolve(focusRow))
        assertEquals(listOf("jazz focus"), catalog.searches)
    }

    @Test
    fun `two sources on the same tile fetch its page once`() = runBlocking {
        val row = DiscoverRow(
            "r",
            "R",
            listOf(
                DiscoverSource.Tile("Jazz", prefer = listOf("bebop"), requireMatch = true),
                DiscoverSource.Tile("Jazz", prefer = listOf("cozy"), requireMatch = true),
            ),
        )
        val catalog = FakeCatalog(tiles = listOf(tile("Jazz")), pages = mapOf("Jazz" to jazzPage))
        assertEquals("Cozy Jazz", DiscoverResolver(catalog).resolve(row)?.playlist?.title)
        assertEquals(1, catalog.pageCalls)
    }

    @Test
    fun `a resolution is reused for half an hour, then resolved again`() = runBlocking {
        var now = 0L
        val catalog = FakeCatalog(tiles = listOf(tile("Jazz")), pages = mapOf("Jazz" to jazzPage))
        val resolver = DiscoverResolver(catalog) { now }
        val row = DiscoverRow("jazz", "Jazz", listOf(DiscoverSource.Tile("Jazz")))
        resolver.resolve(row)
        now = DiscoverResolver.CACHE_MS - 1
        assertTrue(resolver.isCached(row))
        resolver.resolve(row)
        assertEquals(1, catalog.pageCalls)
        now = DiscoverResolver.CACHE_MS
        resolver.resolve(row)
        assertEquals(2, catalog.pageCalls)
        // The tile list itself is fetched once per process.
        assertEquals(1, catalog.tileCalls)
    }

    @Test
    fun `a failed tile fetch is retried on the next resolve`() = runBlocking {
        val catalog = FakeCatalog(tiles = null, pages = mapOf("Jazz" to jazzPage))
        val resolver = DiscoverResolver(catalog)
        val row = DiscoverRow("jazz", "Jazz", listOf(DiscoverSource.Tile("Jazz")))
        assertNull(resolver.resolve(row))
        catalog.tiles = listOf(tile("Jazz"))
        assertEquals("Muted Jazz", resolver.resolve(row)?.playlist?.title)
        assertEquals(2, catalog.tileCalls)
    }

    // start: what a tap plays (row 236)

    private val jazzRow = DiscoverRow("jazz", "Jazz", listOf(DiscoverSource.Tile("Jazz")))

    @Test
    fun `a tap plays the resolved playlist's songs in playlist order, with its continuation`() = runBlocking {
        val catalog = FakeCatalog(tiles = listOf(tile("Jazz")), pages = mapOf("Jazz" to jazzPage))
        catalog.playlistPages = mapOf("RDCLAK_Muted_Jazz" to playlistPage("Muted Jazz", songs("a", "b", "c"), continuation = "next"))
        val start = DiscoverResolver(catalog).start(jazzRow)
        assertTrue(start is DiscoverStart.Ready)
        start as DiscoverStart.Ready
        assertEquals("RDCLAK_Muted_Jazz", start.playlistId)
        assertEquals("Muted Jazz", start.title)
        assertEquals(listOf("a", "b", "c"), start.songs.map { it.id })
        assertEquals("next", start.continuation)
    }

    @Test
    fun `nothing resolved is NotFound and no playlist is fetched`() = runBlocking {
        val catalog = FakeCatalog(tiles = listOf(tile("Jazz")), pages = mapOf("Jazz" to page()))
        assertEquals(DiscoverStart.NotFound, DiscoverResolver(catalog).start(jazzRow))
        assertTrue(catalog.playlistCalls.isEmpty())
    }

    @Test
    fun `a playlist that fails or is empty is LoadFailed and the next tap resolves again`() = runBlocking {
        val catalog = FakeCatalog(tiles = listOf(tile("Jazz")), pages = mapOf("Jazz" to jazzPage))
        val resolver = DiscoverResolver(catalog)
        assertEquals(DiscoverStart.LoadFailed, resolver.start(jazzRow))
        assertFalse(resolver.isCached(jazzRow))
        catalog.playlistPages = mapOf("RDCLAK_Muted_Jazz" to playlistPage("Muted Jazz", emptyList()))
        assertEquals(DiscoverStart.LoadFailed, resolver.start(jazzRow))
        assertEquals(2, catalog.pageCalls)
        catalog.playlistPages = mapOf("RDCLAK_Muted_Jazz" to playlistPage("Muted Jazz", songs("a")))
        assertTrue(resolver.start(jazzRow) is DiscoverStart.Ready)
        assertTrue(resolver.isCached(jazzRow))
    }

    @Test
    fun `a blank page title falls back to the resolved playlist's title`() = runBlocking {
        val catalog = FakeCatalog(tiles = listOf(tile("Jazz")), pages = mapOf("Jazz" to jazzPage))
        catalog.playlistPages = mapOf("RDCLAK_Muted_Jazz" to playlistPage("", songs("a")))
        assertEquals("Muted Jazz", (DiscoverResolver(catalog).start(jazzRow) as DiscoverStart.Ready).title)
    }

    // The row list itself

    @Test
    fun `rows have unique ids and every row ends with a search fallback`() {
        val rows = DiscoverGenres.ROWS
        assertEquals(rows.size, rows.map { it.id }.toSet().size)
        rows.forEach { assertTrue(it.id, it.sources.last() is DiscoverSource.Search) }
    }

    @Test
    fun `rows cover the genres Fletcher asked for`() {
        val titles = DiscoverGenres.ROWS.map { it.title }
        listOf("Indie", "Jazz", "Metal", "Rock", "Classic rock", "Piano", "Jazz focus", "Indie chill").forEach {
            assertTrue(it, it in titles)
        }
    }

    @Test
    fun `piano reads the Classical tile and classic rock reads the Rock tile`() {
        val piano = DiscoverGenres.row("piano")!!.sources.first() as DiscoverSource.Tile
        val classicRock = DiscoverGenres.row("classic_rock")!!.sources.first() as DiscoverSource.Tile
        assertEquals("Classical", piano.tile)
        assertEquals("Rock", classicRock.tile)
        assertTrue(classicRock.requireMatch)
    }

    @Test
    fun `classic rock picks the classic-rock playlist from a Rock page like today's`() {
        val rock = page(
            "Featured playlists" to listOf(
                "El Aparato: Latin Rock",
                "Feel-Good Classic Rock",
                "Classic Rock's Greatest Hits",
                "Maximum Decibels: Today's Rock Hits",
            ),
        )
        val classicRock = DiscoverGenres.row("classic_rock")!!.sources.first() as DiscoverSource.Tile
        val plainRock = DiscoverGenres.row("rock")!!.sources.first() as DiscoverSource.Tile
        assertEquals("Classic Rock's Greatest Hits", DiscoverResolver.pickPlaylist(rock, classicRock)?.title)
        assertEquals("Maximum Decibels: Today's Rock Hits", DiscoverResolver.pickPlaylist(rock, plainRock)?.title)
    }
}
