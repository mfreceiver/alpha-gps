package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** 2D float vector used by pure optical geometry helpers. */
data class OpticalVec2(val x: Float, val y: Float)

private const val MAX_BEND_HALF_RATIO = 0.45f
private const val CORNER_EQUALITY_TOLERANCE_PX = 0.5f
private const val MIN_NORMAL_LENGTH = 1e-4f
private const val EDGE_CLAMP_MARGIN_PX = 0.5f
private const val INV_SQRT_2 = 0.70710677f

/**
 * Signed distance from `(px, py)` (relative to shape centre) to a rounded rectangle with
 * half-extents `(halfW, halfH)` and uniform [cornerRadius]. Negative inside, positive outside.
 */
fun roundedRectSdf(
    px: Float,
    py: Float,
    halfW: Float,
    halfH: Float,
    cornerRadius: Float,
): Float {
    val hw = halfW.coerceAtLeast(0f)
    val hh = halfH.coerceAtLeast(0f)
    val r = cornerRadius.coerceIn(0f, min(hw, hh))
    val qx = abs(px) - (hw - r)
    val qy = abs(py) - (hh - r)
    val outside = hypot(max(qx, 0f), max(qy, 0f))
    val inside = min(max(qx, qy), 0f)
    return outside + inside - r
}

/**
 * Outward unit normal of the rounded rectangle SDF at `(px, py)`.
 * Safely avoids zero denominators at degenerate centres and corner singularities.
 */
fun roundedRectNormal(
    px: Float,
    py: Float,
    halfW: Float,
    halfH: Float,
    cornerRadius: Float,
): OpticalVec2 {
    if (!px.isFinite() || !py.isFinite() || !halfW.isFinite() || !halfH.isFinite() || !cornerRadius.isFinite()) {
        return OpticalVec2(0f, 0f)
    }
    val hw = halfW.coerceAtLeast(0f)
    val hh = halfH.coerceAtLeast(0f)
    if (hw <= 0f || hh <= 0f) return OpticalVec2(0f, 0f)

    val r = cornerRadius.coerceIn(0f, min(hw, hh))
    val qx = abs(px) - (hw - r)
    val qy = abs(py) - (hh - r)
    val sx = if (px < 0f) -1f else 1f
    val sy = if (py < 0f) -1f else 1f

    return when {
        qx > 0f && qy > 0f -> {
            val len = hypot(qx, qy)
            if (len > MIN_NORMAL_LENGTH) {
                OpticalVec2((qx / len) * sx, (qy / len) * sy)
            } else {
                OpticalVec2(sx * INV_SQRT_2, sy * INV_SQRT_2)
            }
        }
        qx > qy -> OpticalVec2(sx, 0f)
        qy > qx -> OpticalVec2(0f, sy)
        else -> OpticalVec2(sx * INV_SQRT_2, sy * INV_SQRT_2)
    }
}

/** Clamps refraction displacement to `min(bendPx, min(halfW, halfH) * 0.45f)`. */
fun computeMaxBendPx(bendPx: Float, halfW: Float, halfH: Float): Float {
    if (!bendPx.isFinite() || !halfW.isFinite() || !halfH.isFinite()) return 0f
    val minHalf = min(halfW, halfH)
    if (bendPx <= 0f || minHalf <= 0f) return 0f
    return min(bendPx, minHalf * MAX_BEND_HALF_RATIO)
}

/**
 * Computes the inward sampling offset for `(px, py)` (relative to shape centre) inside the rim band.
 * Samples are clamped strictly within the shape bounds so refraction never reads outside.
 */
fun computeRefractionOffset(
    px: Float,
    py: Float,
    halfW: Float,
    halfH: Float,
    cornerRadius: Float,
    rimPx: Float,
    bendPx: Float,
): OpticalVec2 {
    if (
        !px.isFinite() || !py.isFinite() ||
        !halfW.isFinite() || !halfH.isFinite() ||
        !cornerRadius.isFinite() || !rimPx.isFinite() || !bendPx.isFinite()
    ) {
        return OpticalVec2(0f, 0f)
    }
    if (halfW <= 0f || halfH <= 0f || rimPx <= 0f || bendPx <= 0f) {
        return OpticalVec2(0f, 0f)
    }
    val dist = roundedRectSdf(px, py, halfW, halfH, cornerRadius)
    if (dist > 0f || dist <= -rimPx) {
        return OpticalVec2(0f, 0f)
    }
    val edgeT = (1f - ((-dist) / rimPx)).coerceIn(0f, 1f)
    val lens = edgeT * edgeT * (3f - 2f * edgeT)
    val maxBend = computeMaxBendPx(bendPx, halfW, halfH)
    val normal = roundedRectNormal(px, py, halfW, halfH, cornerRadius)
    val rawDx = -normal.x * maxBend * lens
    val rawDy = -normal.y * maxBend * lens

    val limitX = (halfW - EDGE_CLAMP_MARGIN_PX).coerceAtLeast(0f)
    val limitY = (halfH - EDGE_CLAMP_MARGIN_PX).coerceAtLeast(0f)
    val clampedX = (px + rawDx).coerceIn(-limitX, limitX)
    val clampedY = (py + rawDy).coerceIn(-limitY, limitY)
    return OpticalVec2(clampedX - px, clampedY - py)
}

/**
 * Fast static check for shapes supported by the optical SDF shader:
 * rectangle, circle, capsule, and rounded rectangles. Arbitrary path shapes fall back.
 */
fun isSupportedOpticalShape(shape: Shape): Boolean =
    shape === RectangleShape || shape is RoundedCornerShape

/**
 * Resolves the uniform corner radius in pixels for [shape] at [size] and [density].
 * Returns null for asymmetric rounded corners, cut corners, arbitrary path shapes, or invalid sizes.
 */
fun resolveUniformCornerRadiusPx(
    shape: Shape,
    size: Size,
    density: Density,
): Float? {
    if (!size.width.isFinite() || !size.height.isFinite() || size.width <= 0f || size.height <= 0f) {
        return null
    }
    val maxRadius = min(size.width, size.height) * 0.5f
    if (shape === RectangleShape) return 0f
    if (shape !is RoundedCornerShape) return null

    val topStart = shape.topStart.toPx(size, density)
    val topEnd = shape.topEnd.toPx(size, density)
    val bottomEnd = shape.bottomEnd.toPx(size, density)
    val bottomStart = shape.bottomStart.toPx(size, density)
    if (!topStart.isFinite() || !topEnd.isFinite() || !bottomEnd.isFinite() || !bottomStart.isFinite()) {
        return null
    }
    if (topStart < 0f || topEnd < 0f || bottomEnd < 0f || bottomStart < 0f) {
        return null
    }
    val minCorner = min(min(topStart, topEnd), min(bottomEnd, bottomStart))
    val maxCorner = max(max(topStart, topEnd), max(bottomEnd, bottomStart))
    if (maxCorner - minCorner > CORNER_EQUALITY_TOLERANCE_PX) {
        return null
    }
    val avg = (topStart + topEnd + bottomEnd + bottomStart) * 0.25f
    return avg.coerceIn(0f, maxRadius)
}
