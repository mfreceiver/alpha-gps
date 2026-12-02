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

/** Records this route against the surrounding [GlassBackground]'s G0 and overlay host. */
@Composable
fun Modifier.glassContentSource(enabled: Boolean = true): Modifier {
    val backdrop = LocalGlassBackdrop.current
    return if (enabled && backdrop != null) glassSource(backdrop, zIndex = 1f) else this
}
