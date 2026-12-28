package com.sasch.cameragps.sharednew.ui.components.glass

import android.graphics.RenderEffect
import android.graphics.Shader
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer

/**
 * Android implementation of [glassPageDepth]: uses API 31+ `RenderEffect.createBlurEffect` with
 * [Shader.TileMode.CLAMP] and clears the effect when the radius reaches zero.
 */
actual fun Modifier.glassPageDepth(radiusPx: () -> Float): Modifier {
    return graphicsLayer {
        val radius = radiusPx()
        renderEffect = if (radius.isFinite() && radius > 0f) {
            RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP).asComposeRenderEffect()
        } else {
            null
        }
    }
}
