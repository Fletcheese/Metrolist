package com.metrolist.music.ui.component

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.metrolist.music.utils.EpisodeProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import android.graphics.Color as AndroidColor

/** Row 261: draws the real artwork code into a bitmap and checks pixels; also writes a sample sheet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EpisodeProgressArtTest {
    private val side = 200
    private val bar = Color(0xFF63B880)

    private fun draw(
        width: Int,
        height: Int,
        density: Float,
        block: DrawScope.() -> Unit,
    ): Bitmap {
        val image = ImageBitmap(width, height)
        CanvasDrawScope().draw(
            Density(density),
            LayoutDirection.Ltr,
            Canvas(image),
            Size(width.toFloat(), height.toFloat()),
            block,
        )
        return image.asAndroidBitmap()
    }

    private fun DrawScope.art(
        percent: Int?,
        artwork: DrawScope.() -> Unit,
    ) {
        val fraction = EpisodeProgress.fraction(percent)
        if (fraction <= 0f) return artwork()
        drawEpisodeArt(fraction) { artwork() }
        drawEpisodeBar(fraction, bar)
    }

    private fun Bitmap.isGrey(
        x: Int,
        y: Int,
    ): Boolean = getPixel(x, y).let { maxOf(red(it), green(it), blue(it)) - minOf(red(it), green(it), blue(it)) <= 3 }

    private fun red(c: Int) = AndroidColor.red(c)

    private fun green(c: Int) = AndroidColor.green(c)

    private fun blue(c: Int) = AndroidColor.blue(c)

    @Test
    fun playedPartIsGreyAndTheRestKeepsItsColour() {
        val bitmap = draw(side, side, 1f) { art(40) { drawRect(Color.Red) } }
        assertTrue(bitmap.isGrey(5, 100))
        assertTrue(bitmap.isGrey(75, 100))
        assertEquals(AndroidColor.RED, bitmap.getPixel(85, 100))
        assertEquals(AndroidColor.RED, bitmap.getPixel(195, 100))
    }

    @Test
    fun greyArtworkIsDimmedInThePlayedPart() {
        val bitmap = draw(side, side, 1f) { art(50) { drawRect(Color(0xFF808080)) } }
        assertTrue(red(bitmap.getPixel(50, 100)) < 90)
        assertEquals(0x80, red(bitmap.getPixel(150, 100)))
    }

    @Test
    fun edgeLineShowsOnBlackArtwork() {
        val bitmap = draw(side, side, 2f) { art(50) { drawRect(Color.Black) } }
        assertTrue(red(bitmap.getPixel(100, 100)) > 150)
        assertEquals(0, red(bitmap.getPixel(90, 100)))
        assertEquals(0, red(bitmap.getPixel(110, 100)))
    }

    @Test
    fun playedEpisodeIsWhollyGrey() {
        val bitmap = draw(side, side, 1f) { art(100) { drawRect(Color.Red) } }
        assertTrue(bitmap.isGrey(5, 100))
        assertTrue(bitmap.isGrey(199, 100))
    }

    @Test
    fun nearlyPlayedEpisodeKeepsItsLastPartInColour() {
        val bitmap = draw(side, side, 1f) { art(96) { drawRect(Color.Red) } }
        assertTrue(bitmap.isGrey(185, 100))
        assertEquals(AndroidColor.RED, bitmap.getPixel(198, 100))
    }

    @Test
    fun barRunsAlongTheFootToTheSamePlace() {
        val bitmap = draw(side, side, 1f) { art(40) { drawRect(Color.Red) } }
        assertEquals(0xB8, green(bitmap.getPixel(20, 198)))
        assertEquals(0, green(bitmap.getPixel(120, 198)))
    }

    @Test
    fun noProgressLeavesTheArtworkAlone() {
        val bitmap = draw(side, side, 1f) { art(null) { drawRect(Color.Red) } }
        for (x in listOf(0, 100, 199)) for (y in listOf(0, 100, 199)) assertEquals(AndroidColor.RED, bitmap.getPixel(x, y))
    }

    /** Colourful, grey and black artwork at 0, 10, 40, 75 and 100%, for a look; kept with the test reports. */
    @Test
    fun sampleSheet() {
        val gap = 16
        val colourful: DrawScope.() -> Unit = {
            drawRect(Brush.linearGradient(listOf(Color(0xFFFF7043), Color(0xFFFFCA28), Color(0xFF26A69A), Color(0xFF5C6BC0))))
            drawCircle(Color(0xFFD81B60), radius = side * 0.28f, center = Offset(side / 2f, side / 2f))
        }
        val grey: DrawScope.() -> Unit = {
            drawRect(Color(0xFF9E9E9E))
            drawCircle(Color(0xFF616161), radius = side * 0.28f, center = Offset(side / 2f, side / 2f))
        }
        val black: DrawScope.() -> Unit = { drawRect(Color(0xFF050505)) }
        val percents = listOf(null, 10, 40, 75, 100)
        val rows = listOf(colourful, grey, black)
        val sheet =
            draw((side + gap) * percents.size + gap, (side + gap) * rows.size + gap, side / 48f) {
                drawRect(Color(0xFF1C1B1F))
                rows.forEachIndexed { row, artwork ->
                    percents.forEachIndexed { column, percent ->
                        translate((gap + column * (side + gap)).toFloat(), (gap + row * (side + gap)).toFloat()) {
                            val cell = this
                            CanvasDrawScope().draw(cell, LayoutDirection.Ltr, cell.drawContext.canvas, Size(side.toFloat(), side.toFloat())) {
                                art(percent, artwork)
                            }
                        }
                    }
                }
            }
        val file = File("build/reports/tests/episode-progress-art.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { assertTrue(sheet.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}
