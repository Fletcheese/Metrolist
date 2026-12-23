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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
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
import kotlin.math.roundToInt

// FletchTunes (row 261): how far an episode has been played, drawn on its artwork. The played part,
// from the left edge, is greyscale and dimmed; a thin line marks where it ends, so it also reads on
// grey or black artwork; a bar runs along the foot. Everything is done while drawing (a colour
// filter and a clip), so no bitmap is made, and artwork without progress costs nothing.
// Artwork that is not the shape of its box (16:9 video stills in a square) is fitted inside it, so
// all three are placed on the fitted picture and not on the box.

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

/**
 * Where artwork of [artSize] sits in a box of [box] when fitted and centred, in whole pixels as the
 * image is laid out. The whole box while the size is unknown, or when the artwork is cropped to it.
 */
internal fun fittedPicture(
    box: Size,
    artSize: Size,
): Rect {
    val whole = Rect(Offset.Zero, box)
    if (artSize == Size.Unspecified || artSize.isEmpty() || box.isEmpty()) return whole
    if (!artSize.width.isFinite() || !artSize.height.isFinite()) return whole
    val scale = minOf(box.width / artSize.width, box.height / artSize.height)
    val width = (artSize.width * scale).roundToInt().toFloat().coerceIn(1f, box.width)
    val height = (artSize.height * scale).roundToInt().toFloat().coerceIn(1f, box.height)
    val left = ((box.width - width) / 2).roundToInt().toFloat()
    val top = ((box.height - height) / 2).roundToInt().toFloat()
    return Rect(Offset(left, top), Size(width, height))
}

/** For the artwork itself. [artSize] is the loaded image's own size, read while drawing. */
fun Modifier.episodeProgressArt(
    percent: Int?,
    artSize: () -> Size,
): Modifier {
    val fraction = EpisodeProgress.fraction(percent)
    if (fraction <= 0f) return this
    return drawWithContent { drawEpisodeArt(fraction, fittedPicture(size, artSize())) { drawContent() } }
}

/** For the box around the artwork: the bar and the edge line, above the "now playing" overlay. */
fun Modifier.episodeProgressBar(
    percent: Int?,
    color: Color,
    shape: Shape,
    artSize: () -> Size,
): Modifier {
    val fraction = EpisodeProgress.fraction(percent)
    if (fraction <= 0f) return this
    return drawWithContent {
        drawContent()
        drawEpisodeBar(fraction, color, fittedPicture(size, artSize()), shape)
    }
}

internal fun DrawScope.drawEpisodeArt(
    fraction: Float,
    picture: Rect,
    drawArt: () -> Unit,
) {
    val edge = picture.left + picture.width * fraction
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
    picture: Rect,
    shape: Shape,
) {
    // The box's own clip rounds a full-height picture; a shorter one has its own rounded corners.
    if (picture.height < size.height) {
        val corners = Path().apply { addOutline(shape.createOutline(picture.size, layoutDirection, this@drawEpisodeBar)) }
        corners.translate(picture.topLeft)
        clipPath(corners) { drawBarAndEdge(fraction, color, picture) }
    } else {
        drawBarAndEdge(fraction, color, picture)
    }
}

private fun DrawScope.drawBarAndEdge(
    fraction: Float,
    color: Color,
    picture: Rect,
) {
    val edge = picture.left + picture.width * fraction
    val barHeight = BarHeight.toPx()
    val barTop = picture.bottom - barHeight
    if (fraction < 1f) {
        val edgeWidth = EdgeWidth.toPx()
        drawRect(Color.White.copy(alpha = 0.8f), Offset(edge - edgeWidth / 2, picture.top), Size(edgeWidth, barTop - picture.top))
    }
    drawRect(Color.Black.copy(alpha = 0.45f), Offset(picture.left, barTop), Size(picture.width, barHeight))
    drawRect(color, Offset(picture.left, barTop), Size(edge - picture.left, barHeight))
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
