/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.R
import com.metrolist.music.constants.CONTENT_TYPE_ARTIST
import com.metrolist.music.constants.CONTENT_TYPE_HEADER
import com.metrolist.music.constants.ListThumbnailSize
import com.metrolist.music.newreleases.AlertState
import com.metrolist.music.newreleases.ArtistAlert
import com.metrolist.music.newreleases.ArtistRecord
import com.metrolist.music.newreleases.FoundRelease
import com.metrolist.music.ui.component.LibrarySearchEmptyPlaceholder
import com.metrolist.music.ui.component.LibrarySearchHeader
import com.metrolist.music.ui.component.ReleaseAlertToggle
import com.metrolist.music.ui.component.reasonText
import com.metrolist.music.ui.component.rememberNewReleases
import com.metrolist.music.ui.utils.resize
import com.metrolist.music.utils.ArtistNameAliases

/** FletchTunes (row 280): the Artists pill's "Release alerts" list, each artist with the reasons and a bell. */
@Composable
fun ArtistAlertsList(
    navController: NavController,
    filterContent: @Composable () -> Unit,
    listState: LazyListState,
    isSearchActive: Boolean,
    onSearchActiveChange: (Boolean) -> Unit,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
) {
    val newReleases = rememberNewReleases()
    val artists by newReleases.artists.collectAsStateWithLifecycle()
    val state by newReleases.state.collectAsStateWithLifecycle()
    val sharedList by newReleases.list.collectAsStateWithLifecycle()
    val finds =
        remember(state?.releases) {
            state?.releases.orEmpty().flatMap { release -> release.artists.map { it.id to release } }.groupBy({ it.first }, { it.second })
        }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var pickingDevice by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        newReleases.syncSoon()
        onPauseOrDispose {}
    }
    val sections = remember(artists, searchQuery) { artists?.sections(searchQuery) }
    val onCount = remember(artists) { artists?.artists?.count { it.state == AlertState.ON } ?: 0 }

    LazyColumn(
        state = listState,
        contentPadding = LocalPlayerAwareWindowInsets.current.asPaddingValues(),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(key = "filter", contentType = CONTENT_TYPE_HEADER) { filterContent() }

        item(key = "header", contentType = CONTENT_TYPE_HEADER) {
            LibrarySearchHeader(
                isSearchActive = isSearchActive,
                searchQuery = searchQuery,
                onSearchQueryChange = onSearchQueryChange,
                onBack = {
                    onSearchActiveChange(false)
                    onSearchQueryChange("")
                },
                keyboardController = LocalSoftwareKeyboardController.current,
                modifier = Modifier.padding(start = 16.dp),
            ) {
                Text(
                    text = "${stringResource(R.string.release_alerts_on)}: ${pluralStringResource(R.plurals.n_artist, onCount, onCount)}",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
                Spacer(Modifier.weight(1f))
                IconButton(
                    onClick = { onSearchActiveChange(true) },
                    modifier = Modifier.padding(end = 8.dp).size(40.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.search),
                        contentDescription = stringResource(R.string.search),
                    )
                }
            }
        }

        val shown = sections ?: return@LazyColumn

        if (searchQuery.isBlank()) {
            item(key = "new_releases", contentType = CONTENT_TYPE_HEADER) {
                NewReleasesRow { navController.navigate("artist_releases") }
            }
            sharedList?.let { shared ->
                item(key = "list_state") {
                    ListState(shared, onPickDevice = { pickingDevice = true })
                }
                item(key = "songs_needed") {
                    SongsNeededRow(shared.minSongs, artists?.playlist, newReleases::setMinSongs)
                }
                item(key = "singles") {
                    IncludeSinglesRow(shared.singles, newReleases::setSingles)
                }
            }
            if (artists?.playlist == null) {
                item(key = "no_playlist") { Note(stringResource(R.string.release_alerts_no_playlist)) }
            }
        } else if (shown.isEmpty()) {
            item(key = "empty_placeholder") {
                LibrarySearchEmptyPlaceholder(icon = R.drawable.search, text = stringResource(R.string.no_results_found))
            }
        }

        shown.forEach { (alertState, list) ->
            item(key = "section_$alertState", contentType = CONTENT_TYPE_HEADER) {
                Text(
                    text = "${stringResource(alertState.heading())} (${list.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                )
            }
            items(items = list, key = { it.id }, contentType = { CONTENT_TYPE_ARTIST }) { alert ->
                ArtistAlertRow(
                    alert = alert,
                    playlist = artists?.playlist,
                    // Null until the file is read, which must not look like "not checked".
                    record = state?.let { it.artists[alert.id] ?: ArtistRecord() },
                    finds = finds[alert.id].orEmpty(),
                    onChange = { newReleases.setAlerts(alert, it) },
                    onClick = { open = if (open == alert.id) null else alert.id },
                    details =
                        sharedList?.takeIf { open == alert.id }?.let { shared ->
                            {
                                ArtistAlertDetails(
                                    alert = alert,
                                    list = shared,
                                    finds = finds[alert.id].orEmpty(),
                                    onChoose = { newReleases.choose(alert, it) },
                                    onOpenArtist = { navController.navigate("artist/${alert.id}") },
                                    onOpenRelease = {
                                        newReleases.markOpened(it.id)
                                        navController.navigate("album/${it.id}")
                                    },
                                )
                            }
                        },
                    modifier = Modifier.animateItem(),
                )
            }
        }

        if (searchQuery.isBlank()) {
            item(key = "search_hint") { Note(stringResource(R.string.release_alerts_search_hint)) }
        }
    }

    val shared = sharedList
    if (pickingDevice && shared != null) {
        AlertDeviceDialog(shared, onPick = newReleases::setAlertDevice, onDismiss = { pickingDevice = false })
    }
}

private fun AlertState.heading() =
    when (this) {
        AlertState.ON -> R.string.release_alerts_on
        AlertState.NOT_CHECKABLE -> R.string.release_alerts_not_checkable
        AlertState.MUTED -> R.string.release_alerts_muted
        AlertState.OFF -> R.string.release_alerts_off
    }

@Composable
private fun Note(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.secondary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

@Composable
private fun NewReleasesRow(onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Icon(painterResource(R.drawable.notification), contentDescription = null)
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.new_releases), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(R.string.new_releases_row_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary,
            )
        }
        Icon(painterResource(R.drawable.navigate_next), contentDescription = null)
    }
}

/** The photo, over an icon that stays where there is none or it cannot be loaded. */
@Composable
private fun ArtistPhoto(url: String?) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(ListThumbnailSize).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Icon(
            painter = painterResource(R.drawable.artist),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (url != null) {
            AsyncImage(
                model = url.resize(144, 144),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun ArtistAlertRow(
    alert: ArtistAlert,
    playlist: String?,
    record: ArtistRecord?,
    finds: List<FoundRelease>,
    onChange: (Boolean) -> Unit,
    onClick: () -> Unit,
    details: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) = Column(modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
    ) {
        ArtistPhoto(alert.artist.thumbnailUrl)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(
                text = ArtistNameAliases.resolve(alert.id, alert.artist.name),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = alert.reasonText(playlist),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary,
            )
            val new = finds.filter { it.leftOut == null && !it.quiet }
            if (new.isNotEmpty()) {
                Text(
                    text = pluralStringResource(R.plurals.release_alert_finds, new.size, new.size, new.first().title),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (alert.state == AlertState.ON && record != null) {
                if (record.failures > 0) {
                    Text(
                        text = stringResource(R.string.release_alert_check_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else if (record.checkedAt == 0L) {
                    Text(
                        text = stringResource(R.string.new_releases_not_checked),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
            }
        }
        ReleaseAlertToggle(alert, onChange)
    }
    details?.invoke()
}
