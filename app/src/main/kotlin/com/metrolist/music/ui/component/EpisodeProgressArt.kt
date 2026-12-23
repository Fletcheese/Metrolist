/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.metrolist.music.playback.PlayerConnection
import com.metrolist.music.utils.EpisodeProgress
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

// FletchTunes (row 261): how far an episode has been played, drawn on its artwork. The played part,
// from the left edge, is greyscale and dimmed; a thin line marks where it ends, so it also reads on
// grey or black artwork; a bar runs along the foot. Everything is done while drawing (a colour
// filter and a clip), so no bitmap is made, and artwork without progress costs nothing.

private const val PLAYED_BRIGHTNESS = 0.6f
private val BarHeight = 4.dp
private val EdgeWidth = 1.dp

private val playedPaint =
    Paint().apply {
        colorFilter =
            ColorFilter.colorMatrix(
                ColorMatrix().apply {
                    setToSaturation(0f)
                    // Dim the grey: scale the red, green and blue rows, leave alpha.
                    for (row in 0..2) for (column in 0..2) this[row, column] = this[row, column] * PLAYED_BRIGHTNESS
                },
            )
    }

/** For the artwork itself. */
fun Modifier.episodeProgressArt(percent: Int?): Modifier {
    val fraction = EpisodeProgress.fraction(percent)
    if (fraction <= 0f) return this
    return drawWithContent { drawEpisodeArt(fraction) { drawContent() } }
}

/** For the box around the artwork: the bar and the edge line, above the "now playing" overlay. */
fun Modifier.episodeProgressBar(
    percent: Int?,
    color: Color,
): Modifier {
    val fraction = EpisodeProgress.fraction(percent)
    if (fraction <= 0f) return this
    return drawWithContent {
        drawContent()
        drawEpisodeBar(fraction, color)
    }
}

internal fun DrawScope.drawEpisodeArt(
    fraction: Float,
    drawArt: () -> Unit,
) {
    val edge = size.width * fraction
    if (fraction < 1f) clipRect(left = edge) { drawArt() }
    clipRect(right = edge) {
        drawIntoCanvas { canvas ->
            canvas.saveLayer(Rect(0f, 0f, edge, size.height), playedPaint)
            drawArt()
            canvas.restore()
        }
    }
}

internal fun DrawScope.drawEpisodeBar(
    fraction: Float,
    color: Color,
) {
    val edge = size.width * fraction
    val barHeight = BarHeight.toPx()
    val barTop = size.height - barHeight
    if (fraction < 1f) {
        val edgeWidth = EdgeWidth.toPx()
        drawRect(Color.White.copy(alpha = 0.8f), Offset(edge - edgeWidth / 2, 0f), Size(edgeWidth, barTop))
    }
    drawRect(Color.Black.copy(alpha = 0.45f), Offset(0f, barTop), Size(size.width, barHeight))
    drawRect(color, Offset(0f, barTop), Size(edge, barHeight))
}

/**
 * The playing episode's live progress, read from the player once a second while the screen is
 * showing. The value only changes when the whole percentage does, so a reader redraws rarely.
 */
@Composable
fun rememberPlayingEpisodeProgress(playerConnection: PlayerConnection): State<EpisodeProgress.Playing?> {
    val lifecycleOwner = LocalLifecycleOwner.current
    val playing = remember(playerConnection) { mutableStateOf<EpisodeProgress.Playing?>(null) }
    LaunchedEffect(playerConnection, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                playing.value = playerConnection.service.playingEpisodeProgress()
                delay(1_000)
            }
        }
    }
    return playing
}
