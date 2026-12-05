package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.ui.graphics.toArgb
import com.sasch.cameragps.sharednew.ui.theme.BackdropMotion
import com.sasch.cameragps.sharednew.ui.theme.BackdropRibbon
import com.sasch.cameragps.sharednew.ui.theme.DarkAlphaColors
import com.sasch.cameragps.sharednew.ui.theme.LightAlphaColors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BackdropMotionTest {
    private val themes = listOf(LightAlphaColors, DarkAlphaColors)

    @Test
    fun wholeTurnsMatchTheStaticMasterExactly() {
        for (colors in themes) {
            for ((width, height) in listOf(390f to 844f, 844f to 390f)) {
                for (ribbon in colors.ribbons) {
                    val static = ribbonGeometry(BackdropRibbon(ribbon.path, ribbon.stops), width, height)
                    for (phase in listOf(0.0, 1.0, -1.0, 2.0)) {
                        val frame = ribbonGeometry(ribbon, width, height, phase, colors.inkRing)
                        assertContentEquals(static.path, frame.path)
                        assertEquals(static.start, frame.start)
                        assertEquals(static.end, frame.end)
                        assertEquals(static.stops, frame.stops)
                    }
                }
                colors.orbs.forEachIndexed { index, orb ->
                    val static = orbGeometry(orb, width, height)
                    for (phase in listOf(0.0, 1.0, -1.0, 2.0)) {
                        assertEquals(static, orbGeometry(orb, width, height, phase, colors.orbOrbits[index]))
                    }
                }
            }
        }
    }

    @Test
    fun controlPointsAndOrbsMeetAtTheLoopSeam() {
        val epsilon = 1e-8
        val short = 390.0
        for ((width, height) in listOf(390f to 844f, 844f to 390f)) {
            for (ribbon in LightAlphaColors.ribbons) {
                val motion = checkNotNull(ribbon.motion)
                val first = ribbonGeometry(ribbon, width, height).path
                val last = ribbonGeometry(ribbon, width, height, 1.0 - epsilon).path
                val source = ribbon.path
                val lastPoint = source.size - 2
                for (i in first.indices) {
                    val paired = lastPoint - (i / 2) * 2 + i % 2
                    val halfWidth = abs(source[i] - source[paired]) / 2.0
                    // Each sin difference is bounded by the change of its angle.
                    val perRadian = if (i % 2 == 0) {
                        width * halfWidth * abs(motion.breath) * BackdropMotion.BreathTurns
                    } else {
                        height * halfWidth * abs(motion.breath) * BackdropMotion.BreathTurns +
                            short * (motion.waveAmplitude * BackdropMotion.WaveTurns +
                                abs(motion.bend) * BackdropMotion.BendTurns)
                    }
                    val bound = 2 * PI * epsilon * perRadian + 1e-10
                    assertTrue(abs(last[i] - first[i]) <= bound, "coordinate $i exceeds seam bound $bound")
                }
                assertContentEquals(last, ribbonGeometry(ribbon, width, height, -epsilon).path)
            }
            LightAlphaColors.orbs.forEachIndexed { i, orb ->
                val orbit = LightAlphaColors.orbOrbits[i]
                val (first) = orbGeometry(orb, width, height)
                val (last) = orbGeometry(orb, width, height, 1.0 - epsilon, orbit)
                val angle = 2 * PI * epsilon * BackdropMotion.OrbTurns
                assertTrue(abs(last.x - first.x) <= short * orbit.ax * angle + 0.0001)
                assertTrue(abs(last.y - first.y) <= short * orbit.ay * angle + 0.0001)
            }
        }
    }

    @Test
    fun eachJoinTranslatesWithBothHandlesWhenTheWidthIsAtRest() {
        for (ribbon in LightAlphaColors.ribbons) {
            val master = ribbonGeometry(ribbon, 844f, 390f).path
            // sin(2θ) is zero at one quarter turn, isolating the shared vertical translation.
            val moved = ribbonGeometry(ribbon, 844f, 390f, phase = 0.25).path
            for (joinY in listOf(7, 19)) {
                val translation = moved[joinY] - master[joinY]
                assertEquals(translation, moved[joinY - 2] - master[joinY - 2], 1e-10)
                assertEquals(translation, moved[joinY + 2] - master[joinY + 2], 1e-10)
            }
        }
    }

    @Test
    fun inkStopsFollowTheirSeedAndDirectionWithoutChangingAlphaOrPosition() {
        for (colors in themes) {
            val ring = colors.inkRing
            assertEquals(6, ring.size)
            assertEquals(5, ring.distinct().size)
            assertEquals(ring[2], ring[5])
            for (ribbon in colors.ribbons) {
                val motion = checkNotNull(ribbon.motion)
                for (step in 0..ring.size) {
                    val phase = step.toDouble() / ring.size
                    val frame = ribbonGeometry(ribbon, 390f, 844f, phase, ring)
                    ribbon.stops.forEachIndexed { i, original ->
                        val seed = motion.inkSeeds[i]
                        assertEquals(original.color, ring[seed])
                        val stop = frame.stops[i]
                        assertEquals(ring[(seed + step * motion.inkStep).mod(ring.size)], stop.color)
                        assertEquals(original.alpha, stop.alpha)
                        assertEquals(original.position, stop.position)
                    }
                }
            }
        }
    }

    @Test
    fun intermediateInkUsesRoundedSrgbChannelsAndTheAxisShiftsWithThePhase() {
        val colors = LightAlphaColors
        val phase = 1.0 / 12.0
        val shoulder = ribbonGeometry(colors.ribbons.first(), 390f, 844f, phase, colors.inkRing)
        // The first stop is halfway from teal (#2AA9BD) to violet (#9066DF).
        assertEquals(0x5D88CE, shoulder.stops.first().color.toArgb() and 0xffffff)
        assertEquals(17.55f, shoulder.start.x, 0.0001f)
        assertEquals(390f, shoulder.end.x - shoulder.start.x, 0.0001f)
    }

    @Test
    fun allPhasesStayInsideTheVisibleRibbonAndOrbEnvelopes() {
        // Published visible y envelopes, as fractions of the window height.
        assertEnvelopes(390f, 844f, listOf(0.0 to 0.2502, 0.6981 to 1.0, 0.3607 to 0.7271))
        assertEnvelopes(844f, 390f, listOf(0.0 to 0.2716, 0.6894 to 1.0, 0.3284 to 0.7598))
    }

    @Test
    fun zeroSizedCanvasHasOnlyTheBaseColorAtNonzeroPhase() {
        for (colors in themes) {
            assertEquals(colors.backdropBase, backdropColorAt(colors, 0f, 0f, 0f, 844f, phase = 0.5))
            assertEquals(colors.backdropBase, backdropColorAt(colors, 0f, 0f, 390f, 0f, phase = 0.5))
        }
    }

    private fun assertEnvelopes(width: Float, height: Float, envelopes: List<Pair<Double, Double>>) {
        val colors = LightAlphaColors
        colors.ribbons.forEachIndexed { index, ribbon ->
            var highest = height.toDouble()
            var lowest = 0.0
            val path = DoubleArray(ribbon.path.size)
            for (k in 0 until 1536) {
                ribbonGeometry(ribbon, width, height, k / 1536.0, path = path)
                // Include intersections with both vertical window edges before clipping y.
                visitVisibleEdge(path, width) { y ->
                    val visibleY = y.coerceIn(0.0, height.toDouble())
                    highest = minOf(highest, visibleY)
                    lowest = maxOf(lowest, visibleY)
                }
            }
            val (top, bottom) = envelopes[index]
            assertEquals(top * height, highest, 1.0, "ribbon $index top on ${width}×$height")
            assertEquals(bottom * height, lowest, 1.0, "ribbon $index bottom on ${width}×$height")
        }

        colors.orbs.forEachIndexed { i, orb ->
            val orbit = colors.orbOrbits[i]
            val (origin, radius) = orbGeometry(orb, width, height)
            val short = minOf(width, height)
            var maxX = 0.0
            var maxY = 0.0
            for (k in 0 until 1536) {
                val (center, movedRadius) = orbGeometry(orb, width, height, k / 1536.0, orbit)
                assertEquals(radius, movedRadius)
                maxX = maxOf(maxX, abs(center.x - origin.x).toDouble())
                maxY = maxOf(maxY, abs(center.y - origin.y).toDouble())
            }
            // An axis starts either at its extreme and sweeps a diameter, or at its midpoint.
            val startOnX = i % 2 == 0
            assertEquals(short * orbit.ax * (if (startOnX) 2 else 1), maxX, 0.001)
            assertEquals(short * orbit.ay * (if (startOnX) 1 else 2), maxY, 0.001)
        }
    }

    private fun visitVisibleEdge(path: DoubleArray, width: Float, point: (Double) -> Unit) {
        var previousX = path[0]
        var previousY = path[1]
        for (segment in 2 until path.size step 6) {
            for (step in 1..128) {
                val t = step / 128.0
                val s = 1.0 - t
                fun coordinate(offset: Int): Double =
                    s * s * s * path[segment - 2 + offset] +
                        3 * s * s * t * path[segment + offset] +
                        3 * s * t * t * path[segment + 2 + offset] +
                        t * t * t * path[segment + 4 + offset]

                val x = coordinate(0)
                val y = coordinate(1)
                if (x >= 0.0 && x <= width) point(y)
                if ((previousX < 0.0) != (x < 0.0)) {
                    point(previousY + (y - previousY) * -previousX / (x - previousX))
                }
                if ((previousX > width) != (x > width)) {
                    point(previousY + (y - previousY) * (width - previousX) / (x - previousX))
                }
                previousX = x
                previousY = y
            }
        }
    }
}
