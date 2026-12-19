package com.sasch.cameragps.sharednew.ui.components.glass

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect as ComposeRenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import com.diamondedge.logging.logging

private const val LOG_TAG = "GlassRefraction"

@Volatile
private var runtimeShaderDisabled: Boolean = false

/** Safe API 31+ gate: never touches `RuntimeShader` or triggers API 33+ class loading. */
internal fun isRuntimeShaderApiAvailable(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !runtimeShaderDisabled

/** Returns only the exception class name so logs never leak messages, paths, or data. */
internal fun sanitizeShaderError(error: Throwable): String =
    error::class.simpleName ?: "Throwable"

internal fun markRuntimeShaderDisabled(stage: String, error: Throwable) {
    runtimeShaderDisabled = true
    logging(LOG_TAG).w { "Optical refraction disabled during $stage: ${sanitizeShaderError(error)}" }
}

/**
 * Isolated API 33+ container for `android.graphics.RuntimeShader` and
 * `RenderEffect.createRuntimeShaderEffect`. Never referenced on API 31/32.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal object GlassRuntimeShaderApi33 {
    private const val INPUT_SHADER_NAME = "content"

    private const val AGSL_SOURCE = """
        uniform shader content;
        uniform float2 uSize;
        uniform float uCornerRadius;
        uniform float uRimPx;
        uniform float uBendPx;
        uniform float uSaturation;
        uniform float uFresnel;
        uniform float uSpecular;
        uniform float4 uTint;

        half4 main(float2 coord) {
            if (uSize.x <= 0.0 || uSize.y <= 0.0) {
                return half4(0.0);
            }
            float2 halfSize = uSize * 0.5;
            float minHalf = min(halfSize.x, halfSize.y);
            float r = clamp(uCornerRadius, 0.0, minHalf);
            float2 p = coord - halfSize;
            float2 b = max(halfSize - float2(r), float2(0.0));
            float2 q = abs(p) - b;
            float dist = length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;

            float insideMask = dist <= 0.0 ? 1.0 : 0.0;
            float2 s = float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
            float2 n;
            if (q.x > 0.0 && q.y > 0.0) {
                float len = length(q);
                n = len > 0.0001 ? (q / len) * s : s * 0.70710677;
            } else if (q.x > q.y) {
                n = float2(s.x, 0.0);
            } else if (q.y > q.x) {
                n = float2(0.0, s.y);
            } else {
                n = s * 0.70710677;
            }

            float rim = max(uRimPx, 0.0001);
            float edgeT = clamp(1.0 - max(-dist, 0.0) / rim, 0.0, 1.0);
            float lens = edgeT * edgeT * (3.0 - 2.0 * edgeT);
            float maxBend = min(max(uBendPx, 0.0), minHalf * 0.45);
            float2 sampleCoord = coord - n * (maxBend * lens * insideMask);
            float2 maxCoord = max(uSize - float2(0.5), float2(0.5));
            sampleCoord = clamp(sampleCoord, float2(0.5), maxCoord);

            half4 src = content.eval(sampleCoord);
            float srcA = float(src.a);
            float tintA = clamp(uTint.a, 0.0, 1.0);
            if (srcA < 0.001 && tintA < 0.001) {
                return half4(0.0);
            }

            float3 rgb = srcA > 0.001 ? clamp(float3(src.rgb) / srcA, 0.0, 1.0) : float3(0.0);
            float luma = dot(rgb, float3(0.2126, 0.7152, 0.0722));
            float highlightProtect = 1.0 - smoothstep(0.65, 0.95, luma);
            float satAmount = mix(1.0, uSaturation, lens * insideMask * highlightProtect);
            rgb = clamp(mix(float3(luma), rgb, satAmount), 0.0, 1.0);

            // Single-pass SrcOver tint compositing.
            float outA = tintA + srcA * (1.0 - tintA);
            float3 tintRgb = clamp(uTint.rgb, 0.0, 1.0);
            float3 outRgb = outA > 0.0001
                ? (tintRgb * tintA + rgb * srcA * (1.0 - tintA)) / outA
                : float3(0.0);

            // Fresnel + directional specular from (-0.6, -0.8), strictly capped at 0.12.
            float2 lightDir = float2(-0.6, -0.8);
            float ndl = max(dot(n, lightDir), 0.0);
            float fresnelTerm = edgeT > 0.0001 ? pow(edgeT, 2.2) * max(uFresnel, 0.0) : 0.0;
            float specBase = ndl;
            float specTerm = specBase > 0.0001 ? pow(specBase, 4.0) * lens * max(uSpecular, 0.0) : 0.0;
            float highlight = clamp((fresnelTerm + specTerm) * insideMask, 0.0, 0.12);
            outRgb = clamp(outRgb + float3(highlight) * (1.0 - outRgb), 0.0, 1.0);
            outA = clamp(outA + highlight * (1.0 - outA), 0.0, 1.0);

            return half4(half3(outRgb * outA), half(outA));
        }
    """

    /** Compiles a fresh per-instance [RuntimeShader]. Never shared across surfaces. */
    fun createShader(): Any? = try {
        RuntimeShader(AGSL_SOURCE)
    } catch (error: Throwable) {
        markRuntimeShaderDisabled("compile", error)
        null
    }

    /** Updates uniforms on the per-instance shader and builds the Compose [ComposeRenderEffect]. */
    fun updateAndBuildEffect(
        shaderHandle: Any,
        widthPx: Float,
        heightPx: Float,
        cornerRadiusPx: Float,
        rimPx: Float,
        bendPx: Float,
        saturation: Float,
        fresnel: Float,
        specular: Float,
        tint: Color,
    ): ComposeRenderEffect? = try {
        val shader = shaderHandle as RuntimeShader
        shader.setFloatUniform("uSize", widthPx, heightPx)
        shader.setFloatUniform("uCornerRadius", cornerRadiusPx)
        shader.setFloatUniform("uRimPx", rimPx)
        shader.setFloatUniform("uBendPx", bendPx)
        shader.setFloatUniform("uSaturation", saturation)
        shader.setFloatUniform("uFresnel", fresnel)
        shader.setFloatUniform("uSpecular", specular)
        shader.setFloatUniform("uTint", tint.red, tint.green, tint.blue, tint.alpha)
        AndroidRenderEffect.createRuntimeShaderEffect(shader, INPUT_SHADER_NAME).asComposeRenderEffect()
    } catch (error: Throwable) {
        markRuntimeShaderDisabled("effect", error)
        null
    }
}
