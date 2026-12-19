package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import com.sasch.cameragps.sharednew.ui.theme.GlassHighlight
import com.sasch.cameragps.sharednew.ui.theme.GlassToken
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur

/**
 * Pure background leaf node for enhanced [GlassSurface] instances.
 *
 * Isolates Haze pre-blur and API 33+ AGSL refraction from the surface's children so text and icons
 * are never distorted. When enhancement is disabled, ineligible, over budget, unsupported in shape,
 * or fails at runtime, renders the complete base Haze path (or solid fill when nested / blur off).
 */
@Composable
internal fun GlassMaterialLayer(
    modifier: Modifier,
    backdrop: GlassBackdrop?,
    token: GlassToken,
    paint: GlassPaint,
    baseColor: Color,
    solid: Color,
    shape: Shape,
    opticalPlan: GlassOpticalPlan,
    opticalKey: Any,
) {
    val optics = opticalPlan.token
    val candidate = opticalPlan.enabled &&
        optics != null &&
        paint.blur &&
        backdrop != null &&
        isSupportedOpticalShape(shape) &&
        glassRefractionShaderSupported()
    var shaderFailed by remember(optics) { mutableStateOf(false) }
    var measuredSize by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val budget = backdrop?.opticalBudget

    DisposableEffect(budget, opticalKey, candidate, measuredSize, density) {
        if (candidate && budget != null && measuredSize.width > 0 && measuredSize.height > 0) {
            val widthDp = with(density) { measuredSize.width.toDp().value }
            val heightDp = with(density) { measuredSize.height.toDp().value }
            budget.update(opticalKey, widthDp, heightDp)
        } else {
            budget?.release(opticalKey)
        }
        onDispose {
            budget?.release(opticalKey)
        }
    }

    val shapeSupportedAtSize = measuredSize.width > 0 &&
        measuredSize.height > 0 &&
        resolveUniformCornerRadiusPx(
            shape = shape,
            size = Size(measuredSize.width.toFloat(), measuredSize.height.toFloat()),
            density = density,
        ) != null
    val budgetAdmitted = budget?.isAdmitted(opticalKey) == true
    val useEnhanced = candidate && !shaderFailed && shapeSupportedAtSize && budgetAdmitted

    val input = remember(backdrop) { backdrop?.let { HazeInput.Sources(it.hazeState) } }

    Box(
        modifier = if (candidate) {
            modifier.onSizeChanged { measuredSize = it }
        } else {
            modifier
        },
    ) {
        if (useEnhanced && input != null) {
            val preBlurStyle = remember(optics, baseColor, solid) {
                HazeBlurStyle {
                    blurRadius(optics.preBlur)
                    noiseFactor(0f)
                    backgroundColor(baseColor)
                    colorEffects(emptyList())
                    fallbackColorEffect(HazeColorEffect.tint(solid))
                }
            }
            val opticalSpec = remember(optics, shape, paint.fill) {
                GlassOpticalSpec(token = optics, shape = shape, fill = paint.fill)
            }
            // Leaf 1: pure pre-blurred backdrop wrapped by the per-instance refraction shader.
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .glassRefractionInternal(
                        spec = opticalSpec,
                        onFailure = { shaderFailed = true },
                    )
                    .hazeBlur(input, preBlurStyle),
            )
            // Leaf 2: unrefracted sheen, inner bands, and scaled bi-directional rim.
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .glassHighlightsAndRim(token, shape, rimScale = optics.existingRimScale),
            )
        } else {
            val baseFillModifier = if (paint.blur && input != null) {
                val baseStyle = remember(token, baseColor, paint.fill, solid, opticalPlan.noise) {
                    HazeBlurStyle {
                        blurRadius(token.blurRadius)
                        noiseFactor(opticalPlan.noise)
                        backgroundColor(baseColor)
                        // One SrcOver tint lets Haze fuse noise + tint into a single shader pass (API 33+).
                        colorEffects(listOf(HazeColorEffect.tint(paint.fill)))
                        fallbackColorEffect(HazeColorEffect.tint(solid))
                    }
                }
                Modifier.hazeBlur(input, baseStyle)
            } else {
                Modifier.background(paint.fill)
            }
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .then(baseFillModifier)
                    .glassHighlightsAndRim(token, shape, rimScale = 1f),
            )
        }
    }
}

/** Draws vertical sheen, top inner highlight band, bottom inner shadow band, and rim border. */
internal fun Modifier.glassHighlightsAndRim(
    token: GlassToken,
    shape: Shape,
    rimScale: Float = 1f,
): Modifier = this
    .drawWithCache {
        val sheen = Brush.verticalGradient(
            0f to GlassHighlight.copy(alpha = token.sheen),
            0.55f to Color.Transparent,
        )
        val band = token.bandHeight.toPx().coerceAtMost(size.height * 0.3f)
        val highlight = Brush.verticalGradient(
            0f to token.innerHighlight,
            1f to Color.Transparent,
            startY = 0f,
            endY = band,
        )
        val innerShadow = Brush.verticalGradient(
            0f to Color.Transparent,
            1f to token.innerShadow,
            startY = size.height - band,
            endY = size.height,
        )
        onDrawBehind {
            drawRect(sheen)
            drawRect(highlight, size = Size(size.width, band))
            drawRect(innerShadow, topLeft = Offset(0f, size.height - band), size = Size(size.width, band))
        }
    }
    .border(width = token.rimWidth, brush = glassRimBrush(token, rimScale), shape = shape)
