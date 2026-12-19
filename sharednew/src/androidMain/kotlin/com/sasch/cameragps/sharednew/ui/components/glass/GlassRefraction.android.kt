package com.sasch.cameragps.sharednew.ui.components.glass

import android.os.Build
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect as ComposeRenderEffect
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints

actual fun Modifier.glassRefraction(spec: GlassOpticalSpec): Modifier =
    this.glassRefractionInternal(spec = spec, onFailure = null)

internal actual fun glassRefractionShaderSupported(): Boolean =
    isRuntimeShaderApiAvailable()

internal actual fun Modifier.glassRefractionInternal(
    spec: GlassOpticalSpec,
    onFailure: (() -> Unit)?,
): Modifier {
    if (!isRuntimeShaderApiAvailable() || !isSupportedOpticalShape(spec.shape)) {
        return this
    }
    return this.then(GlassRefractionElement(spec = spec, onFailure = onFailure))
}

private data class GlassRefractionElement(
    val spec: GlassOpticalSpec,
    val onFailure: (() -> Unit)?,
) : ModifierNodeElement<GlassRefractionNode>() {
    override fun create(): GlassRefractionNode = GlassRefractionNode(spec, onFailure)

    override fun update(node: GlassRefractionNode) {
        node.updateSpec(spec, onFailure)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "glassRefraction"
        properties["spec"] = spec
    }
}

private class GlassRefractionNode(
    private var spec: GlassOpticalSpec,
    private var onFailure: (() -> Unit)?,
) : Modifier.Node(), LayoutModifierNode {
    private var shaderHandle: Any? = null
    private var cachedEffect: ComposeRenderEffect? = null
    private var failed: Boolean = false

    private var lastWidthPx: Float = Float.NaN
    private var lastHeightPx: Float = Float.NaN
    private var lastCornerRadiusPx: Float = Float.NaN
    private var lastRimPx: Float = Float.NaN
    private var lastBendPx: Float = Float.NaN
    private var lastSaturation: Float = Float.NaN
    private var lastFresnel: Float = Float.NaN
    private var lastSpecular: Float = Float.NaN
    private var lastTint: Color = Color.Unspecified

    fun updateSpec(newSpec: GlassOpticalSpec, newOnFailure: (() -> Unit)?) {
        val changed = newSpec != spec
        spec = newSpec
        onFailure = newOnFailure
        if (changed) {
            invalidateMeasurement()
        }
    }

    override fun onDetach() {
        shaderHandle = null
        cachedEffect = null
        lastWidthPx = Float.NaN
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        val widthPx = placeable.width.toFloat()
        val heightPx = placeable.height.toFloat()
        val effect = resolveEffect(widthPx, heightPx)
        return layout(placeable.width, placeable.height) {
            if (effect != null) {
                placeable.placeWithLayer(0, 0) {
                    renderEffect = effect
                }
            } else {
                placeable.place(0, 0)
            }
        }
    }

    private fun MeasureScope.resolveEffect(widthPx: Float, heightPx: Float): ComposeRenderEffect? {
        if (failed) return null
        if (!isRuntimeShaderApiAvailable()) {
            failed = true
            onFailure?.invoke()
            return null
        }
        if (widthPx <= 0f || heightPx <= 0f) return null
        val density = this
        val cornerRadiusPx = resolveUniformCornerRadiusPx(
            shape = spec.shape,
            size = Size(widthPx, heightPx),
            density = density,
        ) ?: return null

        val token = spec.token
        val rimPx = with(density) { token.rim.toPx() }
        val bendPx = with(density) { token.bend.toPx() }
        val saturation = token.saturation
        val fresnel = token.fresnel
        val specular = token.specular
        val tint = spec.fill

        val unchanged = cachedEffect != null &&
            widthPx == lastWidthPx &&
            heightPx == lastHeightPx &&
            cornerRadiusPx == lastCornerRadiusPx &&
            rimPx == lastRimPx &&
            bendPx == lastBendPx &&
            saturation == lastSaturation &&
            fresnel == lastFresnel &&
            specular == lastSpecular &&
            tint == lastTint
        if (unchanged) return cachedEffect

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val handle = shaderHandle ?: GlassRuntimeShaderApi33.createShader().also {
            shaderHandle = it
        }
        if (handle == null) {
            failed = true
            onFailure?.invoke()
            return null
        }

        val effect = GlassRuntimeShaderApi33.updateAndBuildEffect(
            shaderHandle = handle,
            widthPx = widthPx,
            heightPx = heightPx,
            cornerRadiusPx = cornerRadiusPx,
            rimPx = rimPx,
            bendPx = bendPx,
            saturation = saturation,
            fresnel = fresnel,
            specular = specular,
            tint = tint,
        )
        if (effect == null) {
            failed = true
            shaderHandle = null
            cachedEffect = null
            onFailure?.invoke()
            return null
        }

        cachedEffect = effect
        lastWidthPx = widthPx
        lastHeightPx = heightPx
        lastCornerRadiusPx = cornerRadiusPx
        lastRimPx = rimPx
        lastBendPx = bendPx
        lastSaturation = saturation
        lastFresnel = fresnel
        lastSpecular = specular
        lastTint = tint
        return effect
    }
}
