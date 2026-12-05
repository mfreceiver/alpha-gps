package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.sasch.cameragps.sharednew.ui.theme.AlphaColors
import com.sasch.cameragps.sharednew.ui.theme.BackdropMotion
import com.sasch.cameragps.sharednew.ui.theme.BackdropOrb
import com.sasch.cameragps.sharednew.ui.theme.BackdropRibbon
import com.sasch.cameragps.sharednew.ui.theme.OrbOrbit
import com.sasch.cameragps.sharednew.ui.theme.RibbonMotion
import com.sasch.cameragps.sharednew.ui.theme.RibbonStop
import com.sasch.cameragps.sharednew.ui.theme.tintOver
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

private const val FULL_TURN = 2.0 * PI

internal fun normalizedBackdropPhase(phase: Double): Double = phase - floor(phase)

/** Centre and radius in px of [orb] on a canvas of [width] × [height]. */
fun orbGeometry(
    orb: BackdropOrb,
    width: Float,
    height: Float,
    phase: Double = 0.0,
    orbit: OrbOrbit? = null,
): Pair<Offset, Float> {
    val shortSide = minOf(width, height)
    val center = Offset(width * orb.x, height * orb.y)
    val p = normalizedBackdropPhase(phase)
    val radius = orb.radius * shortSide
    if (p == 0.0 || orbit == null) return center to radius

    val start = FULL_TURN * orbit.startTurns
    val angle = start + FULL_TURN * p * BackdropMotion.OrbTurns
    val dx = shortSide * orbit.ax * (cos(angle) - cos(start))
    val dy = shortSide * orbit.ay * (sin(angle) - sin(start))
    return Offset((center.x + dx).toFloat(), (center.y + dy).toFloat()) to radius
}

/** Radial stop of an orb's soft body … */
internal const val ORB_BODY_STOP = 0.45f

/** … and its relative opacity there. */
internal const val ORB_BODY_ALPHA = 0.55f

/**
 * Pure radial profile of an orb: relative opacity at [distance] (fraction of the radius) — 1 at the
 * centre, [ORB_BODY_ALPHA] at [ORB_BODY_STOP], 0 at and beyond the edge. Mirrors the gradient stops
 * drawn in the G0 backdrop.
 */
fun orbIntensity(distance: Float): Float = when {
    distance.isNaN() || distance >= 1f -> 0f
    distance <= 0f -> 1f
    distance < ORB_BODY_STOP -> 1f + (ORB_BODY_ALPHA - 1f) * distance / ORB_BODY_STOP
    else -> ORB_BODY_ALPHA * (1f - (distance - ORB_BODY_STOP) / (1f - ORB_BODY_STOP))
}

internal class RibbonGeometry(
    val path: DoubleArray,
    val start: Offset,
    val end: Offset,
    val stops: List<RibbonStop>,
)

/** Resolves the shared path and gradient in canvas pixels. The drawing cache can reuse [path]. */
internal fun ribbonGeometry(
    ribbon: BackdropRibbon,
    width: Float,
    height: Float,
    phase: Double = 0.0,
    inkRing: List<Color> = emptyList(),
    path: DoubleArray = DoubleArray(ribbon.path.size),
): RibbonGeometry {
    val p = normalizedBackdropPhase(phase)
    val motion = ribbon.motion
    if (p == 0.0 || motion == null) {
        for (i in path.indices) {
            path[i] = ribbon.path[i] * if (i % 2 == 0) width else height
        }
        return RibbonGeometry(path, Offset.Zero, Offset(width, 0f), ribbon.stops)
    }

    val theta = FULL_TURN * p
    val shortSide = minOf(width, height)
    val breath = motion.breath * sin(theta * BackdropMotion.BreathTurns)
    val bend = motion.bend * sin(theta * BackdropMotion.BendTurns)
    val wave = theta * BackdropMotion.WaveTurns
    val points = ribbon.path
    val tip = points.size / 4
    val lastPoint = tip * 2

    // Pair the outgoing edge with the reversed returning edge, ending at their common tip.
    for (point in 0..tip) {
        val front = 2 * point
        val back = 2 * (lastPoint - point)
        val sample = if (motion.preserveJoinTangents) joinSample(point, tip) else point
        val xi = (points[2 * sample] + points[2 * (lastPoint - sample)]) / 2.0
        val start = FULL_TURN * (motion.waveOffset - motion.direction * xi / motion.waveLength)
        val shiftY = shortSide * (
            motion.waveAmplitude * (sin(start + wave) - sin(start)) +
                bend * sin(FULL_TURN * (xi + motion.bendOffset))
            )
        val dx = (points[front] - points[back]) * breath / 2.0
        val dy = (points[front + 1] - points[back + 1]) * breath / 2.0
        path[front] = (points[front] + dx) * width
        path[back] = (points[back] - dx) * width
        path[front + 1] = (points[front + 1] + dy) * height + shiftY
        path[back + 1] = (points[back + 1] - dy) * height + shiftY
    }

    val axisLeft = width * motion.axisShift * sin(theta * BackdropMotion.GradientAxisTurns)
    val stops = if (inkRing.isEmpty()) ribbon.stops else rotatingStops(ribbon.stops, motion, inkRing, p)
    return RibbonGeometry(
        path, Offset(axisLeft.toFloat(), 0f), Offset((axisLeft + width).toFloat(), 0f), stops,
    )
}

// A cubic join and the handles on either side take the same vertical translation.
private fun joinSample(point: Int, tip: Int): Int = when {
    point % 3 == 2 && point + 1 < tip -> point + 1
    point % 3 == 1 && point > 1 -> point - 1
    else -> point
}

private fun rotatingStops(
    stops: List<RibbonStop>,
    motion: RibbonMotion,
    ring: List<Color>,
    phase: Double,
): List<RibbonStop> {
    val position = ring.size * phase
    val step = floor(position).toInt()
    val weight = (1.0 - cos(PI * (position - step))) / 2.0
    return stops.mapIndexed { i, stop ->
        val index = motion.inkSeeds[i] + motion.inkStep * step
        val from = ring[index.mod(ring.size)]
        val to = ring[(index + motion.inkStep).mod(ring.size)]
        RibbonStop(stop.position, mixRingInks(from, to, weight), stop.alpha)
    }
}

private fun mixRingInks(from: Color, to: Color, weight: Double): Color {
    if (weight == 0.0) return from
    val a = from.toArgb()
    val b = to.toArgb()
    fun channel(shift: Int): Int {
        val start = a ushr shift and 0xff
        val end = b ushr shift and 0xff
        return (start + (end - start) * weight).roundToInt()
    }
    return Color(channel(16), channel(8), channel(0))
}

private const val CUBIC_STEPS = 128

private fun crossesScanline(x: Double, y: Double, x0: Double, y0: Double, x1: Double, y1: Double): Boolean =
    (y0 > y) != (y1 > y) && x >= x0 + (x1 - x0) * (y - y0) / (y1 - y0)

/** Subdivides the cubics and applies a half-open even-odd test, including the closing edge. */
internal fun RibbonGeometry.contains(x: Double, y: Double): Boolean {
    var inside = false
    for (i in 2 until path.size step 6) {
        val x0 = path[i - 2]
        val y0 = path[i - 1]
        val x1 = path[i]
        val y1 = path[i + 1]
        val x2 = path[i + 2]
        val y2 = path[i + 3]
        val x3 = path[i + 4]
        val y3 = path[i + 5]
        if (y < minOf(y0, y1, y2, y3) || y >= maxOf(y0, y1, y2, y3)) continue
        var previousX = x0
        var previousY = y0
        for (step in 1..CUBIC_STEPS) {
            val t = step.toDouble() / CUBIC_STEPS
            val s = 1.0 - t
            val a = s * s * s
            val b = 3.0 * s * s * t
            val c = 3.0 * s * t * t
            val d = t * t * t
            val nextX = a * x0 + b * x1 + c * x2 + d * x3
            val nextY = a * y0 + b * y1 + c * y2 + d * y3
            if (crossesScanline(x, y, previousX, previousY, nextX, nextY)) inside = !inside
            previousX = nextX
            previousY = nextY
        }
    }
    if (crossesScanline(x, y, path[path.size - 2], path.last(), path[0], path[1])) inside = !inside
    return inside
}

/** The ribbon's sRGB ink at a canvas pixel, or null outside its fill. */
internal fun ribbonColorAt(
    ribbon: BackdropRibbon,
    x: Float,
    y: Float,
    width: Float,
    height: Float,
    phase: Double = 0.0,
    inkRing: List<Color> = emptyList(),
): Color? {
    if (width <= 0f || height <= 0f) return null
    return ribbonGeometry(ribbon, width, height, phase, inkRing).colorAt(x, y)
}

private fun RibbonGeometry.colorAt(x: Float, y: Float): Color? {
    if (!contains(x.toDouble(), y.toDouble())) return null
    val position = (x - start.x) / (end.x - start.x)
    val first = stops.first()
    if (position <= first.position) return first.color.copy(alpha = first.alpha)
    for (i in 1 until stops.size) {
        val to = stops[i]
        if (position > to.position) continue
        val from = stops[i - 1]
        val fraction = (position - from.position) / (to.position - from.position)
        fun mix(a: Float, b: Float) = a + (b - a) * fraction
        return Color(
            red = mix(from.color.red, to.color.red),
            green = mix(from.color.green, to.color.green),
            blue = mix(from.color.blue, to.color.blue),
            alpha = mix(from.alpha, to.alpha),
        )
    }
    val last = stops.last()
    return last.color.copy(alpha = last.alpha)
}

/** Pure G0 colour at ([x], [y]) px, compositing orbs and ribbons in drawing order. */
fun backdropColorAt(
    colors: AlphaColors,
    x: Float,
    y: Float,
    width: Float,
    height: Float,
    phase: Double = 0.0,
): Color = BackdropSampler(colors, width, height, phase).colorAt(x, y)

/** Resolves one frame once for callers sampling multiple points on the same canvas. */
internal class BackdropSampler(colors: AlphaColors, width: Float, height: Float, phase: Double) {
    private class OrbSample(val center: Offset, val radius: Float, val orb: BackdropOrb)

    private val base = colors.backdropBase
    private val hasArea = width > 0f && height > 0f
    private val orbs = if (hasArea) {
        colors.orbs.mapIndexedNotNull { i, orb ->
            val (center, radius) = orbGeometry(orb, width, height, phase, colors.orbOrbits.getOrNull(i))
            if (radius > 0f && orb.alpha > 0f) OrbSample(center, radius, orb) else null
        }
    } else emptyList()
    private val ribbons = if (hasArea) {
        colors.ribbons.map { ribbonGeometry(it, width, height, phase, colors.inkRing) }
    } else emptyList()

    fun colorAt(x: Float, y: Float): Color {
        val point = Offset(x, y)
        var color = base
        for (orb in orbs) {
            val distance = (point - orb.center).getDistance() / orb.radius
            val alpha = orb.orb.alpha * orbIntensity(distance)
            if (alpha > 0f) color = tintOver(orb.orb.color.copy(alpha = alpha), color)
        }
        for (ribbon in ribbons) {
            val ink = ribbon.colorAt(x, y) ?: continue
            color = tintOver(ink, color)
        }
        return color
    }
}
