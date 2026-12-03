package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.animation.core.animate
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.TraversableNode
import androidx.compose.ui.node.traverseAncestors
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens.Pace
import kotlin.math.abs

/** One progress for a panel and its scrim, including direct drag and interrupted transitions. */
internal class OverlayMotion(animateOnOpen: Boolean) {
    var progress by mutableFloatStateOf(if (animateOnOpen) 0f else 1f)
        private set

    private enum class Target { Enter, Drag, Settle, Exit }

    private var target = Target.Enter
    private var revision by mutableIntStateOf(0)

    var exitStart by mutableFloatStateOf(1f)
        private set

    private var dragStart = 0f
    var dragDistance = 0f
        private set

    fun open() = moveTo(Target.Enter)
    fun close() {
        exitStart = progress
        moveTo(Target.Exit)
    }
    fun startDrag() {
        dragStart = progress
        dragDistance = 0f
        moveTo(Target.Drag)
    }

    fun settleDrag() {
        if (target == Target.Drag) moveTo(Target.Settle)
    }

    fun dragBy(delta: Float) {
        if (target != Target.Drag) return
        dragDistance += delta
        progress = (dragStart - dragDistance).coerceIn(0f, 1f)
    }

    private fun moveTo(next: Target) {
        target = next
        revision++
    }

    @Composable
    fun Run(animate: Boolean, tall: Boolean, onExitFinished: () -> Unit) {
        val generation = revision
        LaunchedEffect(generation, animate) {
            val motion = target
            if (motion == Target.Drag) return@LaunchedEffect
            val end = if (motion == Target.Exit) 0f else 1f
            val start = progress
            if (animate && start != end) {
                val pace = when (motion) {
                    Target.Exit -> if (tall) Pace.Medium else Pace.Short
                    Target.Enter -> if (tall) Pace.Long else Pace.Medium
                    else -> Pace.Medium
                }
                val easing = if (motion == Target.Exit) MotionTokens.Leaving else MotionTokens.Regular
                animate(start, end, animationSpec = MotionTokens.spec(pace, easing, abs(end - start))) { value, _ ->
                    if (generation == revision) progress = value
                }
            }
            if (generation == revision) {
                progress = end
                if (motion == Target.Exit) onExitFinished()
            }
        }
    }
}

internal data class OverlayPanelMotion(
    val origin: TransformOrigin = TransformOrigin.Center,
    val enterOffset: Offset = Offset.Zero,
    val exitOffset: Offset = enterOffset,
    val enterScale: Float = 1f,
    val exitScale: Float = enterScale,
    val opaqueAt: Float = 0f,
) {
    fun applyTo(layer: GraphicsLayerScope, motion: OverlayMotion, exiting: Boolean, fadeShell: Boolean = true) {
        val progress = motion.progress
        val start = if (exiting) motion.exitStart else progress
        val exit = if (exiting && start > 0f) (1f - progress / start).coerceIn(0f, 1f) else 0f
        val offset = enterOffset * ((1f - start) * (1f - exit)) + exitOffset * exit
        val scale = lerp(lerp(enterScale, 1f, start), exitScale, exit)
        val enterAlpha = if (opaqueAt == 0f) 1f else (start / opaqueAt).coerceAtMost(1f)
        with(layer) {
            transformOrigin = origin
            translationX = offset.x
            translationY = offset.y
            scaleX = scale
            scaleY = scale
            alpha = when {
                !exiting -> enterAlpha
                !fadeShell -> 1f
                opaqueAt == 0f -> progress
                else -> enterAlpha * (1f - exit)
            }
        }
    }
}

internal val PopoverEnterShift = 6.dp
internal val PopoverExitShift = 4.dp
internal val DialogShift = 10.dp
internal val DialogAnchorDistance = 12.dp

internal fun popoverPanelMotion(anchor: IntRect, panel: IntRect, direction: Float, enter: Float, exit: Float): OverlayPanelMotion {
    // Use the nearest horizontal point on the triggering edge. Vertical direction comes
    // from placement, including when a panel has flipped or been clamped.
    val panelEdge = if (direction < 0f) 0f else 1f
    val pivotX = ((anchor.center.x - panel.left) / panel.width.toFloat()).coerceIn(0f, 1f)
    return OverlayPanelMotion(
        origin = TransformOrigin(pivotX, panelEdge),
        enterOffset = Offset(0f, direction * enter),
        exitOffset = Offset(0f, direction * exit),
        enterScale = 0.92f,
        exitScale = 0.94f,
        opaqueAt = 0.60f,
    )
}

internal fun dialogPanelMotion(anchor: Rect?, panel: IntRect, shift: Float, anchorDistance: Float): OverlayPanelMotion {
    var origin = TransformOrigin.Center
    var offset = Offset(0f, shift)
    if (anchor != null && !anchor.isEmpty) {
        val nearest = Offset(
            anchor.center.x.coerceIn(panel.left.toFloat(), panel.right.toFloat()),
            anchor.center.y.coerceIn(panel.top.toFloat(), panel.bottom.toFloat()),
        )
        val onAnchor = Offset(
            nearest.x.coerceIn(anchor.left, anchor.right),
            nearest.y.coerceIn(anchor.top, anchor.bottom),
        )
        val delta = onAnchor - nearest
        val distance = delta.getDistance()
        if (distance > 0f && distance <= anchorDistance) {
            origin = TransformOrigin(
                (nearest.x - panel.left) / panel.width,
                (nearest.y - panel.top) / panel.height,
            )
            offset = delta * (shift / distance)
        }
    }
    return OverlayPanelMotion(origin, offset, enterScale = 0.96f)
}


internal class OverlayPressSource {
    private var positionedBy: Any? = null
    var bounds by mutableStateOf<Rect?>(null)
    var overlays by mutableIntStateOf(0)
        private set

    fun position(owner: Any, rect: Rect) {
        positionedBy = owner
        bounds = rect
    }

    fun detach(owner: Any) {
        if (positionedBy === owner) {
            positionedBy = null
            bounds = null
        }
    }

    @Composable
    fun HandOff() {
        DisposableEffect(this) {
            overlays++
            onDispose { overlays-- }
        }
    }
}

private object OverlayPressAnchorKey

internal fun Modifier.overlayPressAnchor(source: OverlayPressSource): Modifier =
    this.then(OverlayPressAnchorElement(source))

private data class OverlayPressAnchorElement(val source: OverlayPressSource) : ModifierNodeElement<OverlayPressAnchorNode>() {
    override fun create() = OverlayPressAnchorNode(source)
    override fun update(node: OverlayPressAnchorNode) { node.source = source }
    override fun InspectorInfo.inspectableProperties() { name = "overlayPressAnchor" }
}

private class OverlayPressAnchorNode(source: OverlayPressSource) :
    Modifier.Node(), TraversableNode, GlobalPositionAwareModifierNode {
    override val traverseKey: Any get() = OverlayPressAnchorKey

    var source = source
        set(value) {
            if (field === value) return
            field.detach(this)
            field = value
        }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        source.position(this, coordinates.boundsInRoot())
    }

    override fun onDetach() = source.detach(this)
    override fun onReset() = source.detach(this)
}

/** The shared buttons own mutable interaction sources, so their press layer can hand off to a popover. */
@Composable
internal fun Modifier.motionPress(interaction: MutableInteractionSource, enabled: Boolean): Modifier {
    if (!enabled) return this
    val pressed by interaction.collectIsPressedAsState()
    return then(OverlayPressLayerElement(rememberPressScale(pressed, enabled)))
}

private data class OverlayPressLayerElement(val scale: State<Float>) : ModifierNodeElement<OverlayPressLayerNode>() {
    override fun create() = OverlayPressLayerNode(scale)
    override fun update(node: OverlayPressLayerNode) { node.scale = scale }
    override fun InspectorInfo.inspectableProperties() { name = "overlayPressLayer" }
}

private class OverlayPressLayerNode(var scale: State<Float>) : Modifier.Node(), LayoutModifierNode {
    private var handedOff = false

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints) =
        measurable.measure(constraints).let { child ->
            layout(child.width, child.height) {
                child.placeWithLayer(0, 0) {
                    val current = scale.value
                    if (current == 1f) {
                        handedOff = false
                    } else if (!handedOff) {
                        traverseAncestors(OverlayPressAnchorKey) { node ->
                            handedOff = (node as OverlayPressAnchorNode).source.overlays > 0
                            !handedOff
                        }
                    }
                    val visualScale = if (handedOff) 1f else current
                    scaleX = visualScale
                    scaleY = visualScale
                }
            }
        }

    override fun onReset() { handedOff = false }
}
