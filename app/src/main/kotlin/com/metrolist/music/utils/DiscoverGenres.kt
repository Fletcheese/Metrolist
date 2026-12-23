/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.content.Context
import android.widget.Toast
import androidx.navigation.NavController
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.BrowseEndpoint
import com.metrolist.innertube.models.PlaylistItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.pages.BrowseResult
import com.metrolist.innertube.pages.MoodAndGenres
import com.metrolist.innertube.pages.PlaylistPage
import com.metrolist.music.R
import com.metrolist.music.playback.PlayerConnection
import com.metrolist.music.playback.queue.PlaylistLink
import com.metrolist.music.playback.queues.YouTubePlaylistQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * FletchTunes "Discover" group: one row per genre and mood Fletcher likes, each opening one of
 * YouTube Music's own curated playlists. Nothing is stored: a row is resolved when it is tapped
 * (Library > Playlists) or browsed (Android Auto > Playlists > Discover), so it follows whatever
 * YouTube is featuring that day. A resolved id is kept in memory for [CACHE_MS] so a car browse
 * followed by a tap does not resolve twice.
 *
 * To add, remove or reorder a row, edit [DiscoverGenres.ROWS] and nothing else. Each row lists
 * its sources in order; the first one that yields a playlist wins:
 * - [DiscoverSource.Tile]: a tile on YouTube Music's "Moods & genres" page (matched by name), a
 *   shelf on that tile's page (e.g. "Featured playlists", or a mood shelf such as "Jazz focus";
 *   null means every shelf), and optional title keywords tried in order. With no keywords the
 *   shelf's first playlist is taken; with [DiscoverSource.Tile.requireMatch] a shelf without a
 *   keyword match counts as a miss rather than falling back to its first playlist.
 * - [DiscoverSource.Search]: a "featured playlists" search, first result. Every row ends with one,
 *   so a renamed tile or shelf still gives something.
 */
data class DiscoverRow(
    val id: String,
    val title: String,
    val sources: List<DiscoverSource>,
)

sealed interface DiscoverSource {
    data class Tile(
        val tile: String,
        val shelf: String? = FEATURED,
        val prefer: List<String> = emptyList(),
        val requireMatch: Boolean = false,
    ) : DiscoverSource

    data class Search(val query: String) : DiscoverSource

    companion object {
        const val FEATURED = "Featured playlists"
    }
}

object DiscoverGenres {
    /** The genre and mood rows, in display order. YouTube has no Piano or Classic rock tile: Piano reads Classical, Classic rock reads Rock. */
    val ROWS: List<DiscoverRow> = listOf(
        row("indie", "Indie",
            DiscoverSource.Tile("Indie & alternative"),
            DiscoverSource.Search("indie hits")),
        row("indie_chill", "Indie chill",
            DiscoverSource.Tile("Chill", shelf = "Mellow indie & alt"),
            DiscoverSource.Tile("Indie & alternative", prefer = listOf("coffee shop", "chill", "mellow", "acoustic"), requireMatch = true),
            DiscoverSource.Search("chill indie")),
        row("indie_upbeat", "Indie upbeat",
            DiscoverSource.Tile("Energize", shelf = "Indie & alt anthems"),
            DiscoverSource.Tile("Indie & alternative", prefer = listOf("anthems"), requireMatch = true),
            DiscoverSource.Search("indie anthems")),
        row("jazz", "Jazz",
            DiscoverSource.Tile("Jazz"),
            DiscoverSource.Search("jazz")),
        row("jazz_focus", "Jazz focus",
            DiscoverSource.Tile("Focus", shelf = "Jazz focus"),
            DiscoverSource.Tile("Jazz", prefer = listOf("focus", "studies", "study"), requireMatch = true),
            DiscoverSource.Search("jazz focus")),
        row("jazz_evening", "Jazz evening",
            DiscoverSource.Tile("Jazz", prefer = listOf("late night", "cozy", "muted", "mellow"), requireMatch = true),
            DiscoverSource.Tile("Chill", shelf = "Muted jazz"),
            DiscoverSource.Search("late night jazz")),
        row("metal", "Metal",
            DiscoverSource.Tile("Metal"),
            DiscoverSource.Search("metal")),
        row("metal_workout", "Metal workout",
            DiscoverSource.Tile("Energize", shelf = "Metal moshpit"),
            DiscoverSource.Tile("Metal", prefer = listOf("running", "moshpit", "workout"), requireMatch = true),
            DiscoverSource.Search("metal workout")),
        row("rock", "Rock",
            DiscoverSource.Tile("Rock", prefer = listOf("rock hits", "rock anthems"), requireMatch = true),
            DiscoverSource.Search("rock hits")),
        row("classic_rock", "Classic rock",
            DiscoverSource.Tile("Rock", prefer = listOf("classic rock's greatest hits", "classic rock"), requireMatch = true),
            DiscoverSource.Tile("Commute", shelf = "Classic hits", prefer = listOf("classic rock"), requireMatch = true),
            DiscoverSource.Search("classic rock")),
        row("classic_rock_party", "Classic rock party",
            DiscoverSource.Tile("Energize", shelf = "Rock & Punk anthems", prefer = listOf("classic rock"), requireMatch = true),
            DiscoverSource.Tile("Rock", prefer = listOf("classic rock party", "feel-good classic rock"), requireMatch = true),
            DiscoverSource.Search("classic rock party")),
        row("classic_rock_easy", "Classic rock easy",
            DiscoverSource.Tile("Chill", shelf = null, prefer = listOf("classic easy rock", "soft rock"), requireMatch = true),
            DiscoverSource.Tile("Rock", prefer = listOf("take it easy", "soft rock"), requireMatch = true),
            DiscoverSource.Search("soft classic rock")),
        row("piano", "Piano",
            DiscoverSource.Tile("Classical", prefer = listOf("classical solo piano", "solo piano", "piano"), requireMatch = true),
            DiscoverSource.Search("solo piano")),
        row("piano_calm", "Piano calm",
            DiscoverSource.Tile("Chill", shelf = null, prefer = listOf("mellow solo piano", "solo piano bliss", "gentle piano"), requireMatch = true),
            DiscoverSource.Tile("Classical", prefer = listOf("gentle piano", "piano"), requireMatch = true),
            DiscoverSource.Search("calm piano")),
        row("piano_focus", "Piano focus",
            DiscoverSource.Tile("Focus", shelf = "Classical focus", prefer = listOf("piano"), requireMatch = true),
            DiscoverSource.Search("piano focus")),
    )

    const val ROUTE_PREFIX = "discover_genre/"

    private const val TAG = "DiscoverGenres"

    private fun row(id: String, title: String, vararg sources: DiscoverSource) = DiscoverRow(id, title, sources.toList())

    fun row(id: String): DiscoverRow? = ROWS.firstOrNull { it.id == id }

    fun routeOf(row: DiscoverRow) = ROUTE_PREFIX + row.id

    private val resolver by lazy { DiscoverResolver(YouTubeDiscoverCatalog) }

    /** The row's playlist id right now, or null when no source gave one (offline, or YouTube changed). */
    suspend fun playlistId(rowId: String): String? {
        val row = row(rowId) ?: return null
        return withContext(Dispatchers.IO) { resolver.resolve(row) }?.playlist?.id
    }

    /** The row's playlist and its first page of songs, ready to play (Library tap, car tap). */
    suspend fun start(rowId: String): DiscoverStart {
        val row = row(rowId) ?: return DiscoverStart.NotFound
        return withContext(Dispatchers.IO) { resolver.start(row) }
    }

    /**
     * Library tap (row 236): resolve the row and start playing its playlist straight away, from
     * the top in playlist order, as a new queue exactly as the playlist page's Play button does
     * (so the "keep shuffle across queues" setting decides shuffle). True when it started.
     */
    suspend fun play(
        context: Context,
        playerConnection: PlayerConnection,
        rowId: String,
    ): Boolean {
        val row = row(rowId) ?: return false
        val start = start(rowId)
        if (start !is DiscoverStart.Ready) {
            val message = if (start is DiscoverStart.NotFound) R.string.discover_genre_not_found else R.string.discover_genre_load_failed
            Toast.makeText(context, context.getString(message, row.title), Toast.LENGTH_LONG).show()
            return false
        }
        Timber.tag(TAG).d("play %s -> %s (%s), %d songs", row.id, start.title, start.playlistId, start.songs.size)
        playerConnection.playPlaylist(
            PlaylistLink.online(start.playlistId, start.title),
            YouTubePlaylistQueue(
                playlistId = start.playlistId,
                playlistTitle = start.title,
                initialSongs = start.songs,
                initialContinuation = start.continuation,
            ),
        )
        return true
    }

    /** Library long-press: resolve the row and open its playlist page without playing it. */
    suspend fun open(
        context: Context,
        navController: NavController,
        rowId: String,
    ) {
        val row = row(rowId) ?: return
        if (!resolver.isCached(row)) {
            Toast.makeText(context, context.getString(R.string.discover_genre_finding, row.title), Toast.LENGTH_SHORT).show()
        }
        val resolution = withContext(Dispatchers.IO) { resolver.resolve(row) }
        if (resolution == null) {
            Toast.makeText(context, context.getString(R.string.discover_genre_not_found, row.title), Toast.LENGTH_LONG).show()
            return
        }
        Timber.tag(TAG).d("%s -> %s (%s) via %s", row.id, resolution.playlist.title, resolution.playlist.id, resolution.source)
        navController.navigate("online_playlist/${resolution.playlist.id}")
    }
}

/** What a Discover row gives when it is played. */
sealed interface DiscoverStart {
    /** The resolved playlist and its first page of songs, in playlist order. */
    data class Ready(
        val playlistId: String,
        val title: String,
        val songs: List<SongItem>,
        val continuation: String?,
    ) : DiscoverStart

    /** No source gave a playlist (offline, or YouTube changed its tiles and search). */
    data object NotFound : DiscoverStart

    /** A playlist was found but its songs would not load, or it had none. */
    data object LoadFailed : DiscoverStart
}

/** What the resolver needs from YouTube Music, so the choice logic can be tested without a network. */
interface DiscoverCatalog {
    /** Every tile on the Moods & genres page, or null on failure. */
    suspend fun tiles(): List<MoodAndGenres.Item>?

    /** A tile's page, or null on failure. */
    suspend fun page(endpoint: BrowseEndpoint): BrowseResult?

    /** Featured-playlist search results, or null on failure. */
    suspend fun searchPlaylists(query: String): List<PlaylistItem>?

    /** A playlist's first page of songs, or null on failure. */
    suspend fun playlistPage(playlistId: String): PlaylistPage?
}

object YouTubeDiscoverCatalog : DiscoverCatalog {
    override suspend fun tiles(): List<MoodAndGenres.Item>? =
        YouTube.moodAndGenres().onFailure { reportException(it) }.getOrNull()?.flatMap { it.items }

    override suspend fun page(endpoint: BrowseEndpoint): BrowseResult? =
        YouTube.browse(endpoint.browseId, endpoint.params).onFailure { reportException(it) }.getOrNull()

    override suspend fun searchPlaylists(query: String): List<PlaylistItem>? =
        YouTube.search(query, YouTube.SearchFilter.FILTER_FEATURED_PLAYLIST)
            .onFailure { reportException(it) }
            .getOrNull()
            ?.items
            ?.filterIsInstance<PlaylistItem>()

    override suspend fun playlistPage(playlistId: String): PlaylistPage? =
        YouTube.playlist(playlistId).onFailure { reportException(it) }.getOrNull()
}

data class DiscoverResolution(
    val playlist: PlaylistItem,
    val source: DiscoverSource,
)

class DiscoverResolver(
    private val catalog: DiscoverCatalog,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var tiles: List<MoodAndGenres.Item>? = null
    private val cache = mutableMapOf<String, Pair<DiscoverResolution, Long>>()

    @Synchronized
    fun isCached(row: DiscoverRow): Boolean = cache[row.id]?.let { clock() - it.second < CACHE_MS } == true

    suspend fun resolve(row: DiscoverRow): DiscoverResolution? {
        synchronized(this) {
            cache[row.id]?.let { (resolution, at) -> if (clock() - at < CACHE_MS) return resolution }
        }
        val pages = mutableMapOf<String, BrowseResult?>()
        for (source in row.sources) {
            val playlist = when (source) {
                is DiscoverSource.Tile -> {
                    val tile = pickTile(tiles() ?: continue, source.tile) ?: continue
                    val key = "${tile.endpoint.browseId}|${tile.endpoint.params}"
                    val page = if (key in pages) pages[key] else catalog.page(tile.endpoint).also { pages[key] = it }
                    pickPlaylist(page ?: continue, source)
                }
                is DiscoverSource.Search -> catalog.searchPlaylists(source.query)?.firstOrNull { !it.isPodcast }
            } ?: continue
            val resolution = DiscoverResolution(playlist, source)
            synchronized(this) { cache[row.id] = resolution to clock() }
            return resolution
        }
        return null
    }

    /**
     * The row's playlist with its first page of songs, in playlist order. A playlist that will
     * not load or is empty is dropped from the cache, so the next tap resolves the row afresh.
     */
    suspend fun start(row: DiscoverRow): DiscoverStart {
        val resolution = resolve(row) ?: return DiscoverStart.NotFound
        val page = catalog.playlistPage(resolution.playlist.id)
        if (page == null || page.songs.isEmpty()) {
            synchronized(this) { cache.remove(row.id) }
            return DiscoverStart.LoadFailed
        }
        return DiscoverStart.Ready(
            playlistId = resolution.playlist.id,
            title = page.playlist.title.ifBlank { resolution.playlist.title },
            songs = page.songs,
            continuation = page.songsContinuation,
        )
    }

    /** Tiles are kept for the process: their params do not change, only the playlists behind them. */
    private suspend fun tiles(): List<MoodAndGenres.Item>? {
        synchronized(this) { tiles?.let { return it } }
        val fetched = catalog.tiles()?.takeIf { it.isNotEmpty() } ?: return null
        synchronized(this) { tiles = fetched }
        return fetched
    }

    companion object {
        const val CACHE_MS = 30 * 60 * 1000L

        /** The tile with this name, else the first whose name starts with it ("Indie" finds "Indie & alternative"). */
        fun pickTile(tiles: List<MoodAndGenres.Item>, name: String): MoodAndGenres.Item? =
            tiles.firstOrNull { it.title.equals(name, ignoreCase = true) }
                ?: tiles.firstOrNull { it.title.startsWith(name, ignoreCase = true) }

        /** The playlist a tile source chooses from a tile page, or null when its shelf or keyword is missing. */
        fun pickPlaylist(page: BrowseResult, source: DiscoverSource.Tile): PlaylistItem? {
            val shelves = if (source.shelf == null) {
                page.items
            } else {
                page.items.filter { it.title?.trim().equals(source.shelf, ignoreCase = true) }
            }
            val playlists = shelves
                .flatMap { it.items }
                .filterIsInstance<PlaylistItem>()
                .filterNot { it.isPodcast }
                .distinctBy { it.id }
            if (playlists.isEmpty()) return null
            for (keyword in source.prefer) {
                playlists.firstOrNull { it.title.contains(keyword, ignoreCase = true) }?.let { return it }
            }
            return if (source.prefer.isNotEmpty() && source.requireMatch) null else playlists.first()
        }
    }
}
