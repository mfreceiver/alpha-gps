package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GlassOpticalGeometryTest {
    private val density = Density(density = 2f)

    @Test
    fun sdfSignMatchesInsideEdgeAndOutside() {
        assertTrue(roundedRectSdf(0f, 0f, 50f, 30f, 10f) < 0f)
        assertEquals(0f, roundedRectSdf(50f, 0f, 50f, 30f, 10f), 0.001f)
        assertEquals(0f, roundedRectSdf(0f, 30f, 50f, 30f, 10f), 0.001f)
        assertTrue(roundedRectSdf(55f, 0f, 50f, 30f, 10f) > 0f)
        // Outer corner of a rounded box is strictly outside.
        assertTrue(roundedRectSdf(49f, 29f, 50f, 30f, 10f) > 0f)
    }

    @Test
    fun normalIsUnitLengthAndSafeAtDegeneratePoints() {
        val right = roundedRectNormal(50f, 0f, 50f, 30f, 10f)
        assertEquals(1f, right.x, 0.001f)
        assertEquals(0f, right.y, 0.001f)

        val top = roundedRectNormal(0f, -30f, 50f, 30f, 10f)
        assertEquals(0f, top.x, 0.001f)
        assertEquals(-1f, top.y, 0.001f)

        val corner = roundedRectNormal(48f, 28f, 50f, 30f, 10f)
        assertEquals(1f, hypot(corner.x, corner.y), 0.001f)
        assertTrue(corner.x > 0f && corner.y > 0f)

        val center = roundedRectNormal(0f, 0f, 0f, 0f, 0f)
        assertEquals(0f, center.x)
        assertEquals(0f, center.y)

        val nan = roundedRectNormal(Float.NaN, 0f, 50f, 30f, 10f)
        assertTrue(nan.x.isFinite() && nan.y.isFinite())
    }

    @Test
    fun maxBendIsCappedAtFortyFivePercentOfMinHalfExtent() {
        assertEquals(6f, computeMaxBendPx(6f, 100f, 40f), 0.001f)
        assertEquals(9f, computeMaxBendPx(20f, 100f, 20f), 0.001f)
        assertEquals(0f, computeMaxBendPx(5f, 0f, 20f), 0.001f)
        assertEquals(0f, computeMaxBendPx(-3f, 20f, 20f), 0.001f)
        assertEquals(0f, computeMaxBendPx(Float.NaN, 20f, 20f), 0.001f)
    }

    @Test
    fun refractionDisplacesInwardAndClampsInsideBounds() {
        // Right edge inside rim: inward displacement points left (-x).
        val edge = computeRefractionOffset(
            px = 49f, py = 0f, halfW = 50f, halfH = 30f, cornerRadius = 10f, rimPx = 12f, bendPx = 8f,
        )
        assertTrue(edge.x < 0f, "expected inward -x offset at right edge, got ${edge.x}")
        assertEquals(0f, edge.y, 0.001f)

        // Deep interior beyond rim: zero displacement.
        val interior = computeRefractionOffset(
            px = 0f, py = 0f, halfW = 50f, halfH = 30f, cornerRadius = 10f, rimPx = 12f, bendPx = 8f,
        )
        assertEquals(0f, interior.x, 0.001f)
        assertEquals(0f, interior.y, 0.001f)

        // Outside shape: zero displacement.
        val outside = computeRefractionOffset(
            px = 60f, py = 0f, halfW = 50f, halfH = 30f, cornerRadius = 10f, rimPx = 12f, bendPx = 8f,
        )
        assertEquals(0f, outside.x, 0.001f)
        assertEquals(0f, outside.y, 0.001f)

        // Tiny surface: clamped strictly inside [-halfW, halfW] x [-halfH, halfH].
        val tiny = computeRefractionOffset(
            px = 2f, py = 0f, halfW = 2f, halfH = 2f, cornerRadius = 0f, rimPx = 8f, bendPx = 100f,
        )
        assertTrue(2f + tiny.x in -2f..2f)
        assertTrue(tiny.y in -2f..2f)
    }

    @Test
    fun onlyUniformRoundedCircleCapsuleAndRectangleShapesAreSupported() {
        val size = Size(200f, 80f)
        assertEquals(0f, resolveUniformCornerRadiusPx(RectangleShape, size, density))
        assertEquals(40f, resolveUniformCornerRadiusPx(CircleShape, size, density))
        assertEquals(24f, resolveUniformCornerRadiusPx(RoundedCornerShape(12.dp), size, density))
        // Clamped to half of the shorter side.
        assertEquals(40f, resolveUniformCornerRadiusPx(RoundedCornerShape(100.dp), size, density))

        // Asymmetric corners fall back.
        assertNull(resolveUniformCornerRadiusPx(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp), size, density))
        assertNull(resolveUniformCornerRadiusPx(CutCornerShape(12.dp), size, density))
        assertNull(resolveUniformCornerRadiusPx(GenericShape { _, _ -> }, size, density))
        assertFalse(isSupportedOpticalShape(CutCornerShape(12.dp)))
        assertFalse(isSupportedOpticalShape(GenericShape { _, _ -> }))
        assertNotNull(resolveUniformCornerRadiusPx(RoundedCornerShape(percent = 50), size, density))
        assertNull(resolveUniformCornerRadiusPx(CircleShape, Size(0f, 80f), density))
    }
}
