/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.metrolist.music.R
import com.metrolist.music.newreleases.AlertTrouble
import com.metrolist.music.newreleases.ArtistAlert
import com.metrolist.music.newreleases.Choice
import com.metrolist.music.newreleases.FoundRelease
import com.metrolist.music.newreleases.ListDevice
import com.metrolist.music.newreleases.PastChange
import com.metrolist.music.newreleases.ReleaseList
import com.metrolist.music.newreleases.wire
import com.metrolist.music.playback.MyMusic
import com.metrolist.music.ui.screens.status
import com.metrolist.music.ui.screens.timeAgo

private const val MAX_FINDS = 10
private const val MAX_CHANGES = 5

/** Under an artist's row when it is tapped: his choice, where the numbers come from, and what was found. */
@Composable
fun ArtistAlertDetails(
    alert: ArtistAlert,
    list: ReleaseList,
    finds: List<FoundRelease>,
    onChoose: (Choice) -> Unit,
    onOpenArtist: () -> Unit,
    onOpenRelease: (FoundRelease) -> Unit,
) {
    val changes = list.changesOf(alert.id, stringResource(R.string.release_this_device))
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice.entries.forEach { choice ->
                FilterChip(
                    selected = alert.choice == choice,
                    onClick = { if (alert.choice != choice) onChoose(choice) },
                    // Always alerting is not possible without a page to check.
                    enabled = choice != Choice.ALWAYS || alert.checkable,
                    label = { Text(choice.label()) },
                )
            }
        }

        val source = list.artists[alert.id]?.reasonsBy?.let(list::device)
        if (source != null) Detail(stringResource(R.string.release_reasons_by, source.name, timeAgo(source.reportedAt)))

        if (finds.isEmpty()) Detail(stringResource(R.string.release_alert_no_finds))
        finds.take(MAX_FINDS).forEach { release ->
            Text(
                text = listOfNotNull(release.title, release.kind, release.year, timeAgo(release.foundAt), release.status()).joinToString(" • "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.fillMaxWidth().clickable { onOpenRelease(release) }.padding(vertical = 8.dp),
            )
        }

        if (changes.isNotEmpty()) {
            Text(
                text = stringResource(R.string.release_alert_changes),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(top = 8.dp),
            )
            changes.take(MAX_CHANGES).forEach { Detail(it.text()) }
        }
        TextButton(onClick = onOpenArtist) { Text(stringResource(R.string.release_alert_open_artist)) }
    }
}

@Composable
private fun Detail(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.secondary,
        modifier = Modifier.padding(vertical = 2.dp),
    )
}

@Composable
private fun PastChange.text(): String {
    val choice = (Choice.entries.firstOrNull { it.wire == to } ?: Choice.AUTO).label()
    val text =
        when {
            imported -> R.string.release_choice_made_before
            applied -> R.string.release_choice_made
            else -> R.string.release_choice_late
        }
    return stringResource(text, choice, device, timeAgo(at))
}

@Composable
private fun Choice.label() =
    stringResource(
        when (this) {
            Choice.AUTO -> R.string.release_choice_auto
            Choice.ALWAYS -> R.string.release_choice_always
            Choice.MUTED -> R.string.release_choice_muted
        },
    )

/** Which device alerts and whether that works, or why there is no shared list now. */
@Composable
fun ListState(
    list: ReleaseList,
    onPickDevice: () -> Unit,
) {
    if (list.isShared) {
        val trouble = list.alertTrouble()
        Column(Modifier.fillMaxWidth().clickable(onClick = onPickDevice).padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(stringResource(R.string.release_alert_on), style = MaterialTheme.typography.bodyLarge)
            list.device(list.alertDevice)?.let { Text(it.label(list), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary) }
            if (trouble != null) {
                Text(trouble.text(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
    val problem = list.problem
    val note =
        when {
            problem != null -> stringResource(R.string.release_list_unreachable, problem)
            list.alone -> stringResource(R.string.release_list_alone)
            else -> return
        }
    Text(
        text = note,
        style = MaterialTheme.typography.bodySmall,
        color = if (problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

@Composable
private fun AlertTrouble.text() =
    when (this) {
        AlertTrouble.NoDevice -> stringResource(R.string.release_alert_on_nobody)
        is AlertTrouble.NotAllowed -> stringResource(R.string.release_alert_on_not_allowed, device.name)
        is AlertTrouble.Quiet -> pluralStringResource(R.plurals.release_alert_on_quiet, days, device.name, days)
    }

@Composable
private fun ListDevice.label(list: ReleaseList) =
    if (id == list.deviceId) stringResource(R.string.release_alert_on_this, name) else name

/** How many songs put an artist on the list, for all devices. */
@Composable
fun SongsNeededRow(
    songs: Int,
    playlist: String?,
    onChange: (Int) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.release_songs_needed), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(R.string.release_songs_needed_desc, playlist ?: MyMusic.DEFAULT_NAME),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary,
            )
        }
        TextButton(onClick = { onChange(songs - 1) }, enabled = songs > 1) { Text(stringResource(R.string.release_songs_fewer)) }
        Text(songs.toString(), style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = { onChange(songs + 1) }, enabled = songs < ReleaseList.MAX_SONGS_NEEDED) {
            Text(stringResource(R.string.release_songs_more))
        }
    }
}

internal fun singlesCaption(on: Boolean): Int = if (on) R.string.release_singles_on else R.string.release_singles_off

/** Whether singles alert as well as albums and EPs, for all devices. */
@Composable
fun IncludeSinglesRow(
    on: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.release_singles), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(singlesCaption(on)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary,
            )
        }
        Switch(checked = on, onCheckedChange = null)
    }
}

@Composable
fun AlertDeviceDialog(
    list: ReleaseList,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.release_alert_on)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                list.devices.forEach { device ->
                    val pick = {
                        onPick(device.id)
                        onDismiss()
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable(onClick = pick).padding(vertical = 4.dp),
                    ) {
                        RadioButton(selected = device.id == list.alertDevice, onClick = pick)
                        Column {
                            Text(device.label(list), style = MaterialTheme.typography.bodyLarge)
                            Detail(stringResource(R.string.release_device_seen, timeAgo(device.lastSeenAt)))
                            if (!device.canNotify) Detail(stringResource(R.string.release_device_no_notifications))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}
