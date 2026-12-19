package com.sasch.cameragps.sharednew.ui.components.glass

import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer

/**
 * Android implementation of [glassPageDepth]: uses API 31+ `RenderEffect.createBlurEffect` with
 * [Shader.TileMode.CLAMP] and clears the effect when the radius reaches zero.
 */
actual fun Modifier.glassPageDepth(radiusPx: () -> Float): Modifier {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return this
    return graphicsLayer {
        val radius = radiusPx()
        renderEffect = if (radius.isFinite() && radius > 0f) {
            RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP).asComposeRenderEffect()
        } else {
            null
        }
    }
}
