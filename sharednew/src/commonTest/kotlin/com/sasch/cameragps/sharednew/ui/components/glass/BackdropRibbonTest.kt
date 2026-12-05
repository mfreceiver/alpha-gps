package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import com.sasch.cameragps.sharednew.ui.theme.BackdropRibbon
import com.sasch.cameragps.sharednew.ui.theme.DarkAlphaColors
import com.sasch.cameragps.sharednew.ui.theme.LightAlphaColors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackdropRibbonTest {
    private val themes = listOf(LightAlphaColors, DarkAlphaColors)
    private val width = 390f
    private val height = 844f

    @Test
    fun masterRibbonsScaleTheirControlPointsAndCrossTheCanvasCentre() {
        themes.forEach { colors ->
            assertEquals(3, colors.ribbons.size)
            // The two edge bands stay clear of the canvas centre; the middle band is what reaches it.
            colors.ribbons.forEachIndexed { index, ribbon ->
                val geometry = ribbonGeometry(ribbon, width, height)
                assertEquals(2 + 4 * 6, geometry.path.size)
                geometry.path.forEachIndexed { coordinateIndex, coordinate ->
                    val scale = if (coordinateIndex % 2 == 0) width else height
                    assertEquals(ribbon.path[coordinateIndex] * scale, coordinate)
                }
                assertEquals(Offset.Zero, geometry.start)
                assertEquals(Offset(width, 0f), geometry.end)
                val centre = ribbonColorAt(ribbon, width / 2f, height / 2f, width, height)
                if (index < 2) assertNull(centre) else assertNotNull(centre)
            }
            val x = 60f
            val y = 95f
            assertTrue(colors.ribbons.any { ribbonColorAt(it, x, y, width, height) != null })
            val shoulder = backdropColorAt(colors, x, y, width, height)
            assertNotEquals(colors.backdropBase, shoulder)
            assertNotEquals(backdropColorAt(colors.copy(ribbons = emptyList()), x, y, width, height), shoulder)
        }
    }

    @Test
    fun zeroSizedCanvasHasOnlyTheBaseColor() {
        themes.forEach { colors ->
            listOf(0f to height, width to 0f).forEach { (w, h) ->
                colors.ribbons.forEach { assertNull(ribbonColorAt(it, 0f, 0f, w, h)) }
                assertEquals(colors.backdropBase, backdropColorAt(colors, 0f, 0f, w, h))
            }
        }
    }

    @Test
    fun gradientsAreMonotonicBetweenStopsAndClampBeyondTheWindow() {
        // A test band spans the gradient axis and both ends, independent of the master outlines.
        val rectangle = doubleArrayOf(
            -0.25, 0.25,
            0.25, 0.25, 0.75, 0.25, 1.25, 0.25,
            1.25, 0.4, 1.25, 0.6, 1.25, 0.75,
            0.75, 0.75, 0.25, 0.75, -0.25, 0.75,
        )
        val channels = listOf(Color::red, Color::green, Color::blue, Color::alpha)
        themes.flatMap { it.ribbons }.forEach { ribbon ->
            val band = BackdropRibbon(rectangle, ribbon.stops)
            fun sample(position: Float): Color =
                assertNotNull(ribbonColorAt(band, position * width, height / 2f, width, height))

            val first = ribbon.stops.first()
            val last = ribbon.stops.last()
            assertEquals(first.color.copy(alpha = first.alpha), sample(-0.1f))
            assertEquals(last.color.copy(alpha = last.alpha), sample(1.1f))
            ribbon.stops.zipWithNext().forEach { (from, to) ->
                val samples = (0..16).map { sample(from.position + (to.position - from.position) * it / 16f) }
                assertEquals(from.color.copy(alpha = from.alpha), samples.first())
                assertEquals(to.color.copy(alpha = to.alpha), samples.last())
                channels.forEach { channel ->
                    val values = samples.map(channel)
                    val sorted = if (values.first() <= values.last()) values.sorted() else values.sortedDescending()
                    assertEquals(sorted, values)
                }
            }
        }
    }
}
