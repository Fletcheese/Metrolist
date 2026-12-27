/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import android.content.Context
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.metrolist.music.R
import com.metrolist.music.newreleases.AlertArtistRow
import com.metrolist.music.newreleases.AlertState
import com.metrolist.music.newreleases.ArtistAlert
import com.metrolist.music.newreleases.NewReleases
import com.metrolist.music.newreleases.ResourceTexts
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
interface NewReleasesEntryPoint {
    fun newReleases(): NewReleases
}

private fun newReleasesOf(context: Context): NewReleases =
    EntryPointAccessors.fromApplication(context.applicationContext, NewReleasesEntryPoint::class.java).newReleases()

@Composable
fun rememberNewReleases(): NewReleases {
    val context = LocalContext.current
    return remember(context) { newReleasesOf(context) }
}

@Composable
fun rememberReleaseAlertsOn(artistId: String): Boolean {
    val artists = rememberNewReleases().artists.collectAsStateWithLifecycle()
    val on by remember(artistId) { derivedStateOf { artists.value?.get(artistId)?.state == AlertState.ON } }
    return on
}

/** Marks an artist whose new releases raise an alert. */
@Composable
fun ReleaseAlertBadge() {
    Icon(
        painter = painterResource(R.drawable.notifications_filled),
        contentDescription = stringResource(R.string.release_alerts_on),
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(18.dp).padding(end = 2.dp),
    )
}

@Composable
fun ArtistAlert.reasonText(playlist: String?): String = reason(ResourceTexts(LocalResources.current), playlist)

/** Whether the bell turns alerts off. An artist who cannot be checked can be muted too, to take them off the list. */
val ArtistAlert.isOnList get() = state == AlertState.ON || state == AlertState.NOT_CHECKABLE

@Composable
fun ReleaseAlertToggle(
    alert: ArtistAlert,
    onChange: (Boolean) -> Unit,
) {
    // Adding one who cannot be checked would only move them to another list.
    if (!alert.isOnList && !alert.checkable && !alert.muted) return
    IconButton(onClick = { onChange(!alert.isOnList) }) {
        Icon(
            painter =
                painterResource(
                    when (alert.state) {
                        AlertState.ON -> R.drawable.notifications_filled
                        AlertState.OFF -> R.drawable.notification
                        AlertState.MUTED, AlertState.NOT_CHECKABLE -> R.drawable.notifications_off
                    },
                ),
            contentDescription = stringResource(if (alert.isOnList) R.string.release_alerts_turn_off else R.string.release_alerts_turn_on),
            tint = if (alert.state == AlertState.ON) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The bell on an artist's page. It also works for one who is not in the library yet. */
@Composable
fun ReleaseAlertButton(
    artistId: String,
    artistName: String?,
) {
    if (artistName == null) return
    val newReleases = rememberNewReleases()
    val artists by newReleases.artists.collectAsStateWithLifecycle()
    val alert =
        artists?.let {
            it[artistId]
                ?: ArtistAlert(AlertArtistRow(artistId, artistName, null, followed = false, isLocal = false, isPodcastChannel = false))
        } ?: return
    ReleaseAlertToggle(alert) { newReleases.setAlerts(alert, it) }
}

@Composable
fun releaseAlertMenuItem(
    alert: ArtistAlert,
    playlist: String?,
    onChange: (Boolean) -> Unit,
) = Material3MenuItemData(
    title = { Text(stringResource(if (alert.isOnList) R.string.release_alerts_turn_off else R.string.release_alerts_turn_on)) },
    description = { Text(alert.reasonText(playlist)) },
    icon = {
        Icon(
            painter = painterResource(if (alert.isOnList) R.drawable.notifications_off else R.drawable.notification),
            contentDescription = null,
        )
    },
    onClick = { onChange(!alert.isOnList) },
)
