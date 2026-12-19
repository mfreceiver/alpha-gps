package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassHighlight
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens.Pace
import kotlin.math.abs
import kotlin.math.min

/** Maximum radial highlight drift from the surface center during a press. */
internal val PressHighlightMaxOffset: Dp = 4.dp

/** Highlight radius as a fraction of the surface's shorter side. */
internal const val PressHighlightRadiusFraction: Float = 0.65f

internal const val PressHighlightLightAlpha: Float = 0.085f
internal const val PressHighlightDarkAlpha: Float = 0.055f
internal const val PressHighlightViewerAlpha: Float = 0.035f

internal fun pressHighlightPeakAlpha(darkTheme: Boolean, viewer: Boolean): Float = when {
    viewer -> PressHighlightViewerAlpha
    darkTheme -> PressHighlightDarkAlpha
    else -> PressHighlightLightAlpha
}

/**
 * Normalizes [pressPosition] within [size] to a unit-length-clamped offset vector in `[-1, 1]`.
 * Falls back to [Offset.Zero] (center) when coordinates are missing or [size] is empty.
 */
internal fun normalizedPressOffset(pressPosition: Offset?, size: Size): Offset {
    if (pressPosition == null || !pressPosition.isSpecified || size.width <= 0f || size.height <= 0f) {
        return Offset.Zero
    }
    val nx = ((pressPosition.x / size.width) * 2f - 1f).coerceIn(-1f, 1f)
    val ny = ((pressPosition.y / size.height) * 2f - 1f).coerceIn(-1f, 1f)
    val vector = Offset(nx, ny)
    val length = vector.getDistance()
    return if (length > 1f) vector / length else vector
}

internal fun pressHighlightCenter(size: Size, pressPosition: Offset?, maxOffsetPx: Float): Offset {
    val center = Offset(size.width * 0.5f, size.height * 0.5f)
    return center + normalizedPressOffset(pressPosition, size) * maxOffsetPx
}

internal fun pressHighlightRadius(size: Size): Float =
    min(size.width, size.height) * PressHighlightRadiusFraction

/**
 * Adds a press-position radial highlight driven solely by [interaction]'s
 * [PressInteraction] stream (no extra `pointerInput`, so gestures are never intercepted).
 *
 * - Peak alpha follows the surface role: light `0.085f`, dark `0.055f`, viewer `0.035f`.
 * - Offset drifts at most [PressHighlightMaxOffset] (`4.dp`) toward the press point and falls
 *   back to center when no coordinates are provided (keyboard / screen reader).
 * - Radius is `min(width, height) * 0.65f`.
 * - Progress and position are read only inside the draw phase to avoid per-frame recomposition.
 * - Clears promptly when disabled or cancelled, and snaps when system animations are removed.
 */
@Composable
internal fun Modifier.glassPressFeedback(
    interaction: MutableInteractionSource,
    enabled: Boolean,
    viewer: Boolean = false,
): Modifier {
    val animate = LocalMotionPolicy.current.animate
    val peakAlpha = pressHighlightPeakAlpha(darkTheme = AlphaTheme.colors.isDark, viewer = viewer)
    var pressed by remember(interaction) { mutableStateOf(false) }
    val pressPositionState = remember(interaction) { mutableStateOf<Offset?>(null) }
    val progress = remember(interaction) { Animatable(0f) }

    LaunchedEffect(interaction, enabled) {
        if (!enabled) {
            pressed = false
            pressPositionState.value = null
            return@LaunchedEffect
        }
        val activePresses = mutableListOf<PressInteraction.Press>()
        interaction.interactions.collect { event ->
            when (event) {
                is PressInteraction.Press -> {
                    activePresses.add(event)
                    pressPositionState.value = event.pressPosition.takeIf { it.isSpecified }
                    pressed = true
                }
                is PressInteraction.Release -> {
                    activePresses.remove(event.press)
                    if (activePresses.isEmpty()) {
                        pressed = false
                    } else {
                        pressPositionState.value = activePresses.last().pressPosition.takeIf { it.isSpecified }
                    }
                }
                is PressInteraction.Cancel -> {
                    activePresses.remove(event.press)
                    if (activePresses.isEmpty()) {
                        pressed = false
                    } else {
                        pressPositionState.value = activePresses.last().pressPosition.takeIf { it.isSpecified }
                    }
                }
            }
        }
    }

    LaunchedEffect(interaction, enabled, pressed, animate) {
        if (!enabled) {
            pressed = false
            pressPositionState.value = null
            progress.snapTo(0f)
            return@LaunchedEffect
        }
        val target = if (pressed) 1f else 0f
        if (!animate) {
            progress.snapTo(target)
            if (!pressed) pressPositionState.value = null
            return@LaunchedEffect
        }
        if (progress.value != target) {
            val remaining = abs(target - progress.value)
            val easing = if (pressed) MotionTokens.Regular else MotionTokens.Leaving
            progress.animateTo(
                targetValue = target,
                animationSpec = MotionTokens.spec(Pace.Short, easing, remaining),
            )
        }
        if (!pressed) pressPositionState.value = null
    }

    return drawWithCache {
        val maxOffsetPx = PressHighlightMaxOffset.toPx()
        val radius = pressHighlightRadius(size)
        var cachedCenter: Offset? = null
        var cachedAlpha = -1f
        var cachedBrush: Brush? = null
        onDrawWithContent {
            drawContent()
            if (!enabled) return@onDrawWithContent
            val p = progress.value
            if (p <= 0f || radius <= 0f) return@onDrawWithContent
            val center = pressHighlightCenter(size, pressPositionState.value, maxOffsetPx)
            val existing = cachedBrush
            val brush = if (existing != null && cachedCenter == center && cachedAlpha == peakAlpha) {
                existing
            } else {
                Brush.radialGradient(
                    0f to GlassHighlight.copy(alpha = peakAlpha),
                    1f to Color.Transparent,
                    center = center,
                    radius = radius,
                ).also {
                    cachedCenter = center
                    cachedAlpha = peakAlpha
                    cachedBrush = it
                }
            }
            drawRect(brush = brush, alpha = p)
        }
    }
}
