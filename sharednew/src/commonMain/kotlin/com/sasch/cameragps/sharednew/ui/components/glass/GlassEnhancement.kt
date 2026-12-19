package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import com.sasch.cameragps.sharednew.ui.theme.GlassOpticalRole
import com.sasch.cameragps.sharednew.ui.theme.GlassOpticsToken
import com.sasch.cameragps.sharednew.ui.theme.GlassToken
import com.sasch.cameragps.sharednew.ui.theme.GlassTokens

/**
 * Runtime device capabilities used to decide whether optical glass enhancement and noise are active.
 * Collected once at the window root (`CameraGpsTheme`) and provided via [LocalGlassCapabilities].
 */
@Immutable
data class GlassCapabilities(
    val sdkInt: Int,
    val hardwareAccelerated: Boolean,
    val lowRam: Boolean,
    val powerSave: Boolean,
)

/** Feature toggles for progressive glass enhancement layers. */
@Immutable
data class GlassEnhancementPolicy(
    val refraction: Boolean = true,
    val modalDepth: Boolean = true,
    val pressHighlight: Boolean = true,
)

/**
 * Resolved optical plan for a single glass surface.
 *
 * @param enabled whether the API 33+ pre-blur + refraction path should run.
 * @param noise effective Haze noiseFactor (0f whenever blur is off, API < 33, low RAM, power save,
 *   or when the enhanced shader path is active).
 * @param token resolved [GlassOpticsToken] when [enabled], null otherwise.
 */
@Immutable
data class GlassOpticalPlan(
    val enabled: Boolean,
    val noise: Float,
    val token: GlassOpticsToken?,
)

/** Inputs for the platform optical refraction modifier. */
@Immutable
data class GlassOpticalSpec(
    val token: GlassOpticsToken,
    val shape: Shape,
    val fill: Color,
)

/** Window-level capabilities; conservative default avoids refraction/noise outside theme. */
val LocalGlassCapabilities = staticCompositionLocalOf {
    GlassCapabilities(
        sdkInt = 31,
        hardwareAccelerated = false,
        lowRam = false,
        powerSave = false,
    )
}

/** Policy switches controlling which glass enhancements are permitted. */
val LocalGlassEnhancementPolicy = staticCompositionLocalOf { GlassEnhancementPolicy() }

/**
 * Effective Haze `noiseFactor` for a surface.
 * Returns `0f` when blur is inactive, SDK < 33, low RAM, power save, or enhanced refraction is on.
 */
fun effectiveGlassNoise(
    token: GlassToken,
    blurActive: Boolean,
    capabilities: GlassCapabilities,
    enhanced: Boolean,
): Float = if (
    !blurActive ||
    capabilities.sdkInt < 33 ||
    capabilities.lowRam ||
    capabilities.powerSave ||
    enhanced
) {
    0f
} else {
    token.noise
}

/**
 * Pure policy resolution for a glass surface's optical enhancement plan and noise level.
 * Nested glass (`depth > 0`) never enables enhancement.
 */
fun resolveGlassOpticalPlan(
    token: GlassToken,
    role: GlassOpticalRole,
    dark: Boolean,
    blurActive: Boolean,
    depth: Int,
    capabilities: GlassCapabilities,
    policy: GlassEnhancementPolicy,
): GlassOpticalPlan {
    val optics = GlassTokens.optics(role, dark)
    val enabled = optics != null &&
        blurActive &&
        depth == 0 &&
        policy.refraction &&
        capabilities.sdkInt >= 33 &&
        capabilities.hardwareAccelerated &&
        !capabilities.lowRam &&
        !capabilities.powerSave
    val noise = effectiveGlassNoise(
        token = token,
        blurActive = blurActive,
        capabilities = capabilities,
        enhanced = enabled,
    )
    return GlassOpticalPlan(
        enabled = enabled,
        noise = noise,
        token = if (enabled) optics else null,
    )
}

/** Reads window-level device capabilities once per theme root. */
@Composable
expect fun rememberGlassCapabilities(): GlassCapabilities

/**
 * Applies per-instance API 33+ AGSL edge refraction and single-pass tinting to a pure backdrop
 * leaf node. Returns the receiver unchanged on API 31/32 or unsupported shapes.
 */
expect fun Modifier.glassRefraction(spec: GlassOpticalSpec): Modifier

internal expect fun glassRefractionShaderSupported(): Boolean

internal expect fun Modifier.glassRefractionInternal(
    spec: GlassOpticalSpec,
    onFailure: (() -> Unit)?,
): Modifier
