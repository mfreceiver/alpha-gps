package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import com.sasch.cameragps.sharednew.ui.theme.AlphaColors
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.BackdropOrb
import com.sasch.cameragps.sharednew.ui.theme.BackdropRibbon
import com.sasch.cameragps.sharednew.ui.theme.RibbonStop
import com.sasch.cameragps.sharednew.ui.theme.tintOver

/**
 * Screen root for the v3 look: draws the G0 backdrop (base colour, light orbs and ribbons), makes it —
 * and, unless [contentIsBackdropSource] is false, the page content — the blur source of every glass
 * surface below, and hosts in-tree overlays ([CapsuleDialog] and other G3 layers) above the content
 * so they can blur it.
 *
 * Put it at the root of a screen (inside [com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme]);
 * screens that use a Scaffold should give the Scaffold a transparent container colour.
 *
 * @param contentIsBackdropSource false for screens whose content must not be sampled (the photo
 *   grid, design page 4) — dialogs then blur only the G0 backdrop.
 */
@Composable
fun GlassBackground(
    modifier: Modifier = Modifier,
    contentIsBackdropSource: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val backdrop = rememberGlassBackdrop()
    val overlayHost = remember { GlassOverlayHost() }
    val colors = AlphaTheme.colors
    val backdropDrawing = remember(colors) { Modifier.drawGlassBackdrop(colors) }
    CompositionLocalProvider(
        LocalGlassBackdrop provides backdrop,
        LocalGlassOverlayHost provides overlayHost,
    ) {
        Box(modifier = modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxSize()
                    .glassSource(backdrop, zIndex = 0f)
                    .then(backdropDrawing),
            )
            val sourceModifier =
                if (contentIsBackdropSource) Modifier.glassSource(backdrop, zIndex = 1f) else Modifier
            // While a modal overlay is up, the page below is hidden from accessibility services and
            // refuses keyboard / D-pad focus — the same layer gate every covered overlay gets
            // (GlassOverlayFocus.kt); the top-most modal panel takes focus.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(sourceModifier)
                    .overlayLayerGate(overlayHost.pageFocus) { overlayHost.isCovered(null) },
                content = content,
            )
            // A modal layer closed: focus back to what it covered, layer by layer (anchor / saved child).
            // Keyed on the modal overlays; settles against the ones live when it runs.
            val modalEntries = overlayHost.modalEntries()
            LaunchedEffect(modalEntries) { overlayHost.focusMemory.settle(overlayHost.modalEntries()) }
            GlassOverlayLayer(overlayHost)
        }
    }
}

private class OrbDrawing(val center: Offset, val radius: Float, val brush: Brush, val alpha: Float)

/** Caches the G0 paths and brushes for this theme and drawing size. */
private fun Modifier.drawGlassBackdrop(colors: AlphaColors): Modifier = drawWithCache {
    val width = size.width
    val height = size.height
    if (width <= 0f || height <= 0f) {
        return@drawWithCache onDrawBehind {}
    }

    val orbs = colors.orbs.mapNotNull { orb ->
        val (center, radius) = orbGeometry(orb, width, height)
        if (radius <= 0f || orb.alpha <= 0f) return@mapNotNull null
        val brush = Brush.radialGradient(
            0f to orb.color,
            ORB_BODY_STOP to orb.color.copy(alpha = ORB_BODY_ALPHA),
            1f to orb.color.copy(alpha = 0f),
            center = center,
            radius = radius,
        )
        OrbDrawing(center, radius, brush, orb.alpha)
    }
    val ribbons = colors.ribbons.map { ribbon ->
        val geometry = ribbonGeometry(ribbon, width, height)
        val points = geometry.path
        val path = Path().apply {
            fillType = PathFillType.EvenOdd
            moveTo(points[0].toFloat(), points[1].toFloat())
            for (i in 2 until points.size step 6) {
                cubicTo(
                    points[i].toFloat(), points[i + 1].toFloat(),
                    points[i + 2].toFloat(), points[i + 3].toFloat(),
                    points[i + 4].toFloat(), points[i + 5].toFloat(),
                )
            }
            close()
        }
        val stops = geometry.stops.map { it.position to it.color.copy(alpha = it.alpha) }
        path to Brush.linearGradient(*stops.toTypedArray(), start = geometry.start, end = geometry.end)
    }

    onDrawBehind {
        drawRect(colors.background)
        for (i in orbs.indices) {
            val orb = orbs[i]
            drawCircle(brush = orb.brush, radius = orb.radius, center = orb.center, alpha = orb.alpha)
        }
        for (i in ribbons.indices) {
            val (path, brush) = ribbons[i]
            drawPath(path, brush)
        }
    }
}

/** Centre and radius in px of [orb] on a canvas of [width] × [height] (pure, unit-tested). */
fun orbGeometry(orb: BackdropOrb, width: Float, height: Float): Pair<Offset, Float> =
    Offset(width * orb.x, height * orb.y) to orb.radius * minOf(width, height)

/** Radial stop of an orb's soft body … */
private const val ORB_BODY_STOP = 0.45f

/** … and its relative opacity there. */
private const val ORB_BODY_ALPHA = 0.55f

/**
 * Pure radial profile of an orb: relative opacity at [distance] (fraction of the radius) — 1 at the
 * centre, [ORB_BODY_ALPHA] at [ORB_BODY_STOP], 0 at and beyond the edge. Mirrors the gradient stops
 * drawn by [drawGlassBackdrop].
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

/** Resolves the shared path and horizontal gradient axis in canvas pixels. */
internal fun ribbonGeometry(ribbon: BackdropRibbon, width: Float, height: Float): RibbonGeometry {
    val path = DoubleArray(ribbon.path.size) { i ->
        ribbon.path[i] * if (i % 2 == 0) width else height
    }
    return RibbonGeometry(path, Offset.Zero, Offset(width, 0f), ribbon.stops)
}

private const val CUBIC_STEPS = 128

private fun crossesScanline(x: Double, y: Double, x0: Double, y0: Double, x1: Double, y1: Double): Boolean =
    (y0 > y) != (y1 > y) && x >= x0 + (x1 - x0) * (y - y0) / (y1 - y0)

/** Subdivides the cubics and applies a half-open even-odd test, including the closing edge. */
private fun RibbonGeometry.contains(x: Double, y: Double): Boolean {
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
internal fun ribbonColorAt(ribbon: BackdropRibbon, x: Float, y: Float, width: Float, height: Float): Color? {
    if (width <= 0f || height <= 0f) return null
    val geometry = ribbonGeometry(ribbon, width, height)
    if (!geometry.contains(x.toDouble(), y.toDouble())) return null
    val position = (x - geometry.start.x) / (geometry.end.x - geometry.start.x)
    val stops = geometry.stops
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
fun backdropColorAt(colors: AlphaColors, x: Float, y: Float, width: Float, height: Float): Color {
    if (width <= 0f || height <= 0f) return colors.background
    val withOrbs = colors.orbs.fold(colors.background) { acc, orb ->
        val (center, radius) = orbGeometry(orb, width, height)
        if (radius <= 0f) return@fold acc
        val d = (Offset(x, y) - center).getDistance() / radius
        tintOver(orb.color.copy(alpha = orb.alpha * orbIntensity(d)), acc)
    }
    return colors.ribbons.fold(withOrbs) { acc, ribbon ->
        val ink = ribbonColorAt(ribbon, x, y, width, height)
        if (ink == null) acc else tintOver(ink, acc)
    }
}

/** Records this route against the surrounding [GlassBackground]'s G0 and overlay host. */
@Composable
fun Modifier.glassContentSource(enabled: Boolean = true): Modifier {
    val backdrop = LocalGlassBackdrop.current
    return if (enabled && backdrop != null) glassSource(backdrop, zIndex = 1f) else this
}
