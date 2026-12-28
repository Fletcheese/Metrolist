/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens

import android.content.Intent
import android.provider.Settings
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.R
import com.metrolist.music.constants.ListThumbnailSize
import com.metrolist.music.newreleases.AlertArtists
import com.metrolist.music.newreleases.AlertState
import com.metrolist.music.newreleases.FoundRelease
import com.metrolist.music.newreleases.LeftOut
import com.metrolist.music.newreleases.NewReleaseState
import com.metrolist.music.newreleases.ReleaseList
import com.metrolist.music.newreleases.artistNames
import com.metrolist.music.ui.component.IconButton
import com.metrolist.music.ui.component.ListItem
import com.metrolist.music.ui.component.rememberNewReleases
import com.metrolist.music.ui.utils.backToMain
import com.metrolist.music.ui.utils.resize
import kotlinx.coroutines.launch

/** FletchTunes (row 280): what the daily check found, newest first, and how that check is going. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistReleasesScreen(navController: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val newReleases = rememberNewReleases()
    val state by newReleases.state.collectAsStateWithLifecycle()
    val artists by newReleases.artists.collectAsStateWithLifecycle()
    val list by newReleases.list.collectAsStateWithLifecycle()
    var canNotify by remember { mutableStateOf(true) }

    LifecycleResumeEffect(Unit) {
        canNotify = newReleases.canNotify()
        newReleases.syncSoon()
        onPauseOrDispose {}
    }
    // Also for what a check finds while the list is open.
    LaunchedEffect(state?.releases?.size) { newReleases.markSeen() }

    LazyColumn(
        contentPadding = LocalPlayerAwareWindowInsets.current.asPaddingValues(),
        modifier = Modifier.fillMaxSize(),
    ) {
        // Where another device alerts, this one's notifications do not matter.
        if (!canNotify && list?.let { it.isShared && it.alertDevice != null && it.alertDevice != it.deviceId } != true) {
            item(key = "notifications_off") {
                Text(
                    text = stringResource(R.string.new_releases_notifications_off),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                context.startActivity(
                                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                                )
                            }.padding(16.dp),
                )
            }
        }

        val loaded = state ?: return@LazyColumn
        item(key = "status") {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                CheckStatus(loaded, artists, list)
                TextButton(
                    onClick = {
                        scope.launch {
                            val text =
                                if (newReleases.checkNow()) R.string.new_releases_check_started else R.string.new_releases_check_not_needed
                            Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
                        }
                    },
                ) { Text(stringResource(R.string.new_releases_check_now)) }
            }
        }

        if (loaded.releases.isEmpty()) {
            item(key = "empty") {
                Text(
                    text = stringResource(R.string.new_releases_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }

        items(items = loaded.releases, key = { it.id }) { release ->
            ListItem(
                title = release.title,
                subtitle =
                    listOfNotNull(release.artistNames(), release.kind, release.year, timeAgo(release.foundAt), release.status())
                        .joinToString(" • "),
                thumbnailContent = {
                    AsyncImage(
                        model = release.thumbnail?.resize(144, 144),
                        contentDescription = null,
                        modifier = Modifier.size(ListThumbnailSize).clip(RoundedCornerShape(4.dp)),
                    )
                },
                modifier =
                    Modifier.clickable {
                        newReleases.markOpened(release.id)
                        navController.navigate("album/${release.id}")
                    },
            )
        }
    }

    TopAppBar(
        title = { Text(stringResource(R.string.new_releases)) },
        navigationIcon = {
            IconButton(
                onClick = navController::navigateUp,
                onLongClick = navController::backToMain,
            ) {
                Icon(painterResource(R.drawable.arrow_back), contentDescription = null)
            }
        },
    )
}

@Composable
private fun CheckStatus(
    state: NewReleaseState,
    artists: AlertArtists?,
    list: ReleaseList?,
) {
    val onList = remember(artists) { artists?.artists?.filter { it.state == AlertState.ON }?.map { it.id } } ?: return
    val lastCheck = state.artists.values.maxOfOrNull { it.checkedAt } ?: 0L
    val failed = onList.count { (state.artists[it]?.failures ?: 0) > 0 }
    val lines =
        buildList {
            if (state.roundOpen) {
                val done = onList.count { (state.artists[it]?.triedAt ?: 0L) >= state.roundStartedAt }
                add(stringResource(R.string.new_releases_checking, done, onList.size))
                val holder = list?.check?.takeIf { list.isShared && it.open && it.holder != list.deviceId }?.holderName
                if (holder != null) add(stringResource(R.string.new_releases_checking_on, holder))
            } else if (lastCheck == 0L) {
                add(stringResource(R.string.new_releases_not_checked))
            } else {
                add(stringResource(R.string.new_releases_checked, timeAgo(lastCheck)))
            }
            if (list?.problem != null) add(stringResource(R.string.release_list_unreachable, list.problem))
            else if (state.retryAt > System.currentTimeMillis()) add(stringResource(R.string.new_releases_stopped, timeAgo(state.retryAt)))
            if (failed > 0) add(pluralStringResource(R.plurals.new_releases_failed, failed, failed))
        }
    lines.forEach {
        Text(text = it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.secondary)
    }
}

/** What became of it, for the list. */
@Composable
fun FoundRelease.status(): String? =
    when {
        leftOut != null ->
            stringResource(
                when (leftOut) {
                    LeftOut.REISSUE -> R.string.new_releases_left_out_reissue
                    LeftOut.LIVE -> R.string.new_releases_left_out_live
                    LeftOut.REUPLOAD -> R.string.new_releases_left_out_reupload
                },
            )
        openedAt > 0 -> stringResource(R.string.new_releases_opened)
        dismissedAt > 0 -> stringResource(R.string.new_releases_dismissed)
        notifiedAt > 0 && notifiedBy != null -> stringResource(R.string.new_releases_alerted_on, notifiedBy)
        quiet -> stringResource(R.string.new_releases_quiet)
        else -> null
    }

/** "3 hours ago", or "in 30 minutes" for a time to come. */
fun timeAgo(at: Long): String =
    DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
