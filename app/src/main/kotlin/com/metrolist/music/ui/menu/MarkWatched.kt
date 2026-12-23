/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.menu

import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.metrolist.music.LocalDatabase
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.R
import com.metrolist.music.playback.PlayerConnection
import com.metrolist.music.ui.component.Material3MenuItemData
import com.metrolist.music.utils.EpisodeProgress
import com.metrolist.music.utils.EpisodeResumeHints
import com.metrolist.music.utils.episodeProgress
import kotlinx.coroutines.flow.collectLatest

/**
 * FletchTunes (row 252): "Mark watched" for the long-press menu of a podcast episode. It does what
 * finishing the episode does. Null for a song, and for an episode that is already played.
 */
@Composable
fun markWatchedMenuItem(
    id: String,
    isEpisode: Boolean,
    onDismiss: () -> Unit,
    youtubePercent: Int? = null,
): Material3MenuItemData? {
    if (!isEpisode) return null
    val playerConnection = LocalPlayerConnection.current ?: return null
    val database = LocalDatabase.current
    val progressFlow =
        remember(id, youtubePercent) {
            database.episodeProgress(
                listOf(EpisodeProgress.Ref(id, youtubePercent ?: EpisodeResumeHints.youtubePercent(id), null)),
            )
        }
    val progress by progressFlow.collectAsStateWithLifecycle(emptyMap())
    if (EpisodeProgress.isPlayed(progress[id])) return null
    return Material3MenuItemData(
        title = { Text(text = stringResource(R.string.mark_watched)) },
        description = { Text(text = stringResource(R.string.mark_watched_desc)) },
        icon = {
            Icon(
                painter = painterResource(R.drawable.done),
                contentDescription = null,
            )
        },
        onClick = {
            onDismiss()
            playerConnection.markWatched(id)
        },
    )
}

/** The "Marked watched" confirmation, with Undo, over whatever screen it was done from. */
@Composable
fun MarkWatchedSnackbar(
    playerConnection: PlayerConnection?,
    modifier: Modifier = Modifier,
) {
    val hostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    LaunchedEffect(playerConnection) {
        playerConnection?.service?.markedWatched?.collectLatest { undo ->
            val result =
                hostState.showSnackbar(
                    message = context.getString(R.string.marked_watched),
                    actionLabel = context.getString(R.string.undo),
                    duration = SnackbarDuration.Long,
                )
            if (result == SnackbarResult.ActionPerformed) playerConnection.undoMarkWatched(undo)
        }
    }
    SnackbarHost(hostState = hostState, modifier = modifier)
}
