/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.content.Context
import android.widget.Toast
import androidx.datastore.preferences.core.Preferences
import androidx.navigation.NavController
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.PlaylistItem
import com.metrolist.innertube.pages.HomePage
import com.metrolist.music.R
import com.metrolist.music.constants.DiscoverMixPlaylistIdKey
import com.metrolist.music.constants.NewReleaseMixPlaylistIdKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * A playlist YouTube Music makes for the account, opened as a normal online playlist. YouTube Music
 * has no endpoint for one on its own, so the first tap reads the Home feed (a few pages at most) to
 * find its playlist id, which is then remembered. Nothing runs until the entry is tapped.
 */
open class AccountMix internal constructor(
    val route: String,
    private val title: String,
    /** Opened when the feed has no [title]; null to say so instead. */
    private val fallbackTitle: String?,
    private val key: Preferences.Key<String>,
    private val finding: Int,
    val notOffered: Int,
) {
    sealed interface Lookup {
        data class Found(val playlistId: String) : Lookup

        /** The feed was read and does not have it. */
        data object NotOffered : Lookup

        /** The feed, or part of it, could not be read. */
        data object Unreachable : Lookup
    }

    suspend fun open(
        context: Context,
        navController: NavController,
    ) {
        if (remembered(context) == null) Toast.makeText(context, finding, Toast.LENGTH_SHORT).show()
        when (val found = lookup(context)) {
            is Lookup.Found -> navController.navigate("online_playlist/${found.playlistId}")
            Lookup.NotOffered -> Toast.makeText(context, notOffered, Toast.LENGTH_LONG).show()
            Lookup.Unreachable -> Toast.makeText(context, R.string.account_mix_unreachable, Toast.LENGTH_LONG).show()
        }
    }

    /** The playlist id without any UI (Android Auto): the remembered one, else found and remembered. */
    suspend fun lookup(context: Context): Lookup {
        remembered(context)?.let { return Lookup.Found(it) }
        val found = withContext(Dispatchers.IO) { find() }
        if (found is Lookup.Found) context.safeDataStoreEdit { it[key] = found.playlistId }
        return found
    }

    suspend fun playlistId(context: Context): String? = (lookup(context) as? Lookup.Found)?.playlistId

    private suspend fun remembered(context: Context): String? =
        context.dataStore.data.first()[key]?.takeIf { it.isNotBlank() }

    /** Reads a page of the Home feed, given the continuation of the one before. Tests put their own here. */
    internal var home: suspend (continuation: String?) -> Result<HomePage> = { YouTube.home(continuation = it) }

    internal suspend fun find(): Lookup {
        var fallback: PlaylistItem? = null
        var continuation: String? = null
        for (pageIndex in 0..MAX_MORE_PAGES) {
            val page =
                home(continuation).onFailure { if (pageIndex == 0) reportException(it) }.getOrNull()
                    ?: return fallback.orElse(Lookup.Unreachable)
            val playlists = page.sections.flatMap { it.items }.filterIsInstance<PlaylistItem>()
            playlists.firstOrNull { it.title.equals(title, ignoreCase = true) }?.let {
                Timber.tag(TAG).d("Found %s (%s) on home page %d", it.title, it.id, pageIndex)
                return Lookup.Found(it.id)
            }
            if (fallback == null && fallbackTitle != null) {
                fallback = playlists.firstOrNull { it.title.equals(fallbackTitle, ignoreCase = true) }
            }
            continuation = page.continuation ?: break
        }
        Timber.tag(TAG).d("No %s in the home feed; fallback=%s", title, fallback?.id)
        return fallback.orElse(Lookup.NotOffered)
    }

    private fun PlaylistItem?.orElse(other: Lookup): Lookup = this?.let { Lookup.Found(it.id) } ?: other

    private companion object {
        const val TAG = "AccountMix"
        const val MAX_MORE_PAGES = 6
    }
}

/** FletchTunes keeps one discovery surface: the account's "Discover Mix", or My Supermix when the feed offers none. */
object DiscoverMix : AccountMix(
    route = "discover_mix",
    title = "Discover Mix",
    fallbackTitle = "My Supermix",
    key = DiscoverMixPlaylistIdKey,
    finding = R.string.discover_mix_finding,
    notOffered = R.string.discover_mix_not_found,
)

/** FletchTunes (row 280): YouTube's own playlist of new releases for the account. Nothing stands in for it. */
object NewReleaseMix : AccountMix(
    route = "new_release_mix",
    title = "New Release Mix",
    fallbackTitle = null,
    key = NewReleaseMixPlaylistIdKey,
    finding = R.string.new_release_mix_finding,
    notOffered = R.string.new_release_mix_not_found,
)
