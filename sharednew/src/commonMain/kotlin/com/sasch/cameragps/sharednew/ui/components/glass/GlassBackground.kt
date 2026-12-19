package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import com.sasch.cameragps.sharednew.ui.components.motion.LocalBackdropPhase
import com.sasch.cameragps.sharednew.ui.components.motion.LocalSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.ObserveSceneOverlay
import com.sasch.cameragps.sharednew.ui.components.motion.SceneTransitionLayer
import com.sasch.cameragps.sharednew.ui.components.motion.rememberSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.theme.AlphaColors
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.BackdropOrb
import com.sasch.cameragps.sharednew.ui.theme.BackdropRibbon
import com.sasch.cameragps.sharednew.ui.theme.OrbOrbit

/** A moving navigation viewport samples only the backdrop layer (G0). */
val LocalGlassNavigationInProgress = compositionLocalOf { false }

/** When navigation retains an old page visually, the target page owns input. */
val LocalGlassNavigationTarget = compositionLocalOf { true }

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
 * @param phase Explicit G0 phase in turns. Defaults to the shared phase or zero without a clock.
 */
@Composable
fun GlassBackground(
    modifier: Modifier = Modifier,
    contentIsBackdropSource: Boolean = true,
    phase: (() -> Double)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val parentScene = LocalSceneTransitionHost.current
    if (parentScene != null) {
        // Legacy screen wrappers still choose whether their content is sampled.
        // The window owns the backdrop drawing, scene layer and overlay layer.
        OverlayPageScope {
            Box(
                modifier.fillMaxSize()
                    .navigationInputGate(LocalGlassNavigationTarget.current)
                    .glassContentSource(contentIsBackdropSource),
                content = content,
            )
        }
        return
    }
    val backdrop = rememberGlassBackdrop()
    val overlayHost = remember { GlassOverlayHost() }
    val sceneHost = rememberSceneTransitionHost()
    ObserveSceneOverlay(sceneHost, overlayHost)
    val colors = AlphaTheme.colors
    val sharedPhase = LocalBackdropPhase.current
    val sceneInProgress = sceneHost.active.value != null || sceneHost.pending.value != null
    val navigationInProgress =
        LocalGlassNavigationInProgress.current || overlayHost.hasActiveNavigationTransition || sceneInProgress
    val navigationTarget = LocalGlassNavigationTarget.current
    val drawPhase = phase ?: remember(sharedPhase) { { sharedPhase?.value ?: 0.0 } }
    val backdropDrawing = remember(colors, drawPhase) { Modifier.drawGlassBackdrop(colors, drawPhase) }
    CompositionLocalProvider(
        LocalGlassBackdrop provides backdrop,
        LocalGlassOverlayHost provides overlayHost,
        LocalSceneTransitionHost provides sceneHost,
    ) {
        Box(modifier = modifier.fillMaxSize().navigationInputGate(navigationTarget)) {
            Box(
                Modifier.fillMaxSize()
                    .glassSource(backdrop, zIndex = 0f)
                    .then(backdropDrawing),
            )
            val sourceModifier = if (contentIsBackdropSource && !navigationInProgress) {
                Modifier.glassSource(backdrop, zIndex = 1f)
            } else Modifier
            val localDepthEligible = LocalPageDepthEligible.current
            val isOwnerEligible: (Any?) -> Boolean = { owner -> overlayHost.isPageDepthEligible(owner) }
            val depthBudget = LocalModalDepthBudget.current
            val capabilities = LocalGlassCapabilities.current
            val enhancementPolicy = LocalGlassEnhancementPolicy.current
            val layerBudgetAvailable = isModalDepthBudgetAvailable(
                renderMode = AlphaTheme.glassRenderMode,
                lowRam = depthBudget.lowRam || capabilities.lowRam,
                powerSave = depthBudget.powerSave || capabilities.powerSave,
                budgetAvailable = depthBudget.layerBudgetAvailable && enhancementPolicy.modalDepth,
                navigationInProgress = navigationInProgress,
            )
            val hasLiveModalDepthEntry = overlayHost.entries.any { entry ->
                val ownerAllowed = if (entry.pageOwner != null) {
                    isOwnerEligible(entry.pageOwner)
                } else {
                    localDepthEligible
                }
                ownerAllowed && entry.modal && entry.depthRole == OverlayDepthRole.Modal
            }
            val depthActive = shouldShowModalDepth(
                entries = overlayHost.entries,
                pageEligible = localDepthEligible,
                layerBudgetAvailable = layerBudgetAvailable,
                isPageOwnerEligible = isOwnerEligible,
            )
            val depthProgress = rememberModalDepthProgress(
                active = depthActive,
                allowAnimation = layerBudgetAvailable,
                snapToZero = !hasLiveModalDepthEntry || navigationInProgress,
            )
            val maxDepthPx = with(LocalDensity.current) { resolveModalDepthRadiusDp().toPx() }
            // While a modal overlay is up, the page below is hidden from accessibility services and
            // refuses keyboard / D-pad focus — the same layer gate every covered overlay gets
            // (GlassOverlayFocus.kt); the top-most modal panel takes focus.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(sourceModifier)
                    .glassPageDepth { maxDepthPx * depthProgress.value }
                    .overlayLayerGate(overlayHost.pageFocus) { overlayHost.isCovered(null) },
                content = content,
            )
            SceneTransitionLayer(sceneHost)
            // A modal layer closed: focus back to what it covered, layer by layer (anchor / saved child).
            // Keyed on the modal overlays; settles against the ones live when it runs.
            val modalEntries = overlayHost.modalEntries()
            LaunchedEffect(modalEntries) { overlayHost.focusMemory.settle(overlayHost.modalEntries()) }
            GlassOverlayLayer(overlayHost)
        }
    }
}

/**
 * Input gate for a page that navigation keeps on screen while it is no longer the target: touch
 * is consumed before any control sees it, focus cannot enter, and accessibility services do not
 * read it. Root page backgrounds and every navigation entry apply it, so a page without a
 * [GlassBackground] is covered as well.
 */
fun Modifier.navigationInputGate(active: Boolean): Modifier = if (active) this else this
    .focusProperties { onEnter = { cancelFocusChange() } }
    .focusGroup()
    .clearAndSetSemantics { hideFromAccessibility() }
    .pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }
    }

private class OrbDrawing(
    val orb: BackdropOrb,
    val orbit: OrbOrbit?,
    val center: Offset,
    val radius: Float,
) {
    val brush = Brush.radialGradient(
        0f to orb.color,
        ORB_BODY_STOP to orb.color.copy(alpha = ORB_BODY_ALPHA),
        1f to orb.color.copy(alpha = 0f),
        center = center,
        radius = radius,
    )
    var shift = Offset.Zero
}

private class RibbonDrawing(
    val ribbon: BackdropRibbon,
    private val width: Float,
    private val height: Float,
    private val inkRing: List<Color>,
) {
    val path = Path().apply { fillType = PathFillType.EvenOdd }
    private val points = DoubleArray(ribbon.path.size)
    var brush = resolve(0.0)
        private set

    fun update(phase: Double) {
        if (ribbon.motion != null) brush = resolve(phase)
    }

    private fun resolve(phase: Double): Brush {
        val geometry = ribbonGeometry(ribbon, width, height, phase, inkRing, points)
        path.rewind()
        path.moveTo(points[0].toFloat(), points[1].toFloat())
        for (i in 2 until points.size step 6) {
            path.cubicTo(
                points[i].toFloat(), points[i + 1].toFloat(),
                points[i + 2].toFloat(), points[i + 3].toFloat(),
                points[i + 4].toFloat(), points[i + 5].toFloat(),
            )
        }
        path.close()
        val stops = geometry.stops.map { it.position to it.color.copy(alpha = it.alpha) }
        return Brush.linearGradient(*stops.toTypedArray(), start = geometry.start, end = geometry.end)
    }
}

/** Caches paths, buffers and orb brushes by drawing size. A new phase updates them in place. */
private fun Modifier.drawGlassBackdrop(colors: AlphaColors, phase: () -> Double): Modifier = drawWithCache {
    val width = size.width
    val height = size.height
    if (width <= 0f || height <= 0f) {
        return@drawWithCache onDrawBehind {}
    }

    val orbs = colors.orbs.mapIndexedNotNull { i, orb ->
        val (center, radius) = orbGeometry(orb, width, height)
        if (radius <= 0f || orb.alpha <= 0f) return@mapIndexedNotNull null
        OrbDrawing(orb, colors.orbOrbits.getOrNull(i), center, radius)
    }
    val ribbons = colors.ribbons.map { RibbonDrawing(it, width, height, colors.inkRing) }
    var drawnPhase = 0.0

    onDrawBehind {
        val p = normalizedBackdropPhase(phase())
        if (p != drawnPhase) {
            for (i in orbs.indices) {
                val orb = orbs[i]
                val (center, _) = orbGeometry(orb.orb, width, height, p, orb.orbit)
                orb.shift = center - orb.center
            }
            for (i in ribbons.indices) ribbons[i].update(p)
            drawnPhase = p
        }

        drawRect(colors.backdropBase)
        for (i in orbs.indices) {
            val orb = orbs[i]
            translate(orb.shift.x, orb.shift.y) {
                drawCircle(brush = orb.brush, radius = orb.radius, center = orb.center, alpha = orb.orb.alpha)
            }
        }
        for (i in ribbons.indices) {
            val ribbon = ribbons[i]
            drawPath(ribbon.path, ribbon.brush)
        }
    }
}

/** Records this route against the surrounding [GlassBackground]'s G0 and overlay host. */
@Composable
fun Modifier.glassContentSource(enabled: Boolean = true): Modifier {
    val backdrop = LocalGlassBackdrop.current
    return if (enabled && backdrop != null && !LocalGlassNavigationInProgress.current) {
        glassSource(backdrop, zIndex = 1f)
    } else this
}
