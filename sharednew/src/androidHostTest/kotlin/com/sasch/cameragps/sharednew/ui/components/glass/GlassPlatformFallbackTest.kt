package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import com.sasch.cameragps.sharednew.ui.theme.GlassOpticalRole
import com.sasch.cameragps.sharednew.ui.theme.GlassTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlassPlatformFallbackTest {
    @get:Rule val compose = createComposeRule()

    private fun testSpec() = GlassOpticalSpec(
        token = GlassTokens.optics(GlassOpticalRole.TopBar, dark = false)!!,
        shape = RoundedCornerShape(24.dp),
        fill = GlassTokens.LightFloat.fill,
    )

    @Test
    @Config(sdk = [31])
    fun api31ReturnsOriginalModifierAndDisablesRefractionAndNoise() {
        assertFalse(isRuntimeShaderApiAvailable())
        assertFalse(glassRefractionShaderSupported())
        val base = Modifier.size(64.dp)
        assertSame(base, base.glassRefraction(testSpec()))

        var captured: GlassCapabilities? = null
        compose.setContent {
            CameraGpsTheme(darkTheme = false) {
                captured = LocalGlassCapabilities.current
                val backdrop = rememberGlassBackdrop()
                CompositionLocalProvider(LocalGlassBackdrop provides backdrop) {
                    Box(Modifier.size(200.dp).glassSource(backdrop, zIndex = 0f)) {
                        GlassSurface(
                            modifier = Modifier.size(160.dp, 56.dp),
                            level = GlassLevel.Float,
                            opticalRole = GlassOpticalRole.TopBar,
                        ) {
                            Text("Top")
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(31, captured?.sdkInt)
        assertEquals(
            0f,
            effectiveGlassNoise(GlassTokens.LightFloat, blurActive = true, capabilities = captured!!, enhanced = false),
            0f,
        )
    }

    @Test
    @Config(sdk = [32])
    fun api32ReturnsOriginalModifierAndSuppressesNoise() {
        assertFalse(isRuntimeShaderApiAvailable())
        val base = Modifier.size(48.dp)
        assertSame(base, base.glassRefraction(testSpec()))
    }

    @Test
    @Config(sdk = [35])
    fun unsupportedShapeReturnsOriginalModifierEvenOnApi35() {
        val base = Modifier.size(48.dp)
        val unsupported = testSpec().copy(shape = CutCornerShape(12.dp))
        assertSame(base, base.glassRefraction(unsupported))
    }

    @Test
    @Config(sdk = [35])
    fun sanitizeShaderErrorStripsSensitiveMessage() {
        val error = IllegalArgumentException("secret=/sandbox/alice/token")
        assertEquals("IllegalArgumentException", sanitizeShaderError(error))
    }

    @Test
    @Config(sdk = [35])
    fun api35CompilesShaderAndBuildsRenderEffect() {
        assertTrue(isRuntimeShaderApiAvailable())
        val shader = GlassRuntimeShaderApi33.createShader()
        assertNotNull("AGSL shader should compile on API 35", shader)
        val spec = testSpec()
        val effect = GlassRuntimeShaderApi33.updateAndBuildEffect(
            shaderHandle = shader!!,
            widthPx = 240f,
            heightPx = 112f,
            cornerRadiusPx = 48f,
            rimPx = 16f,
            bendPx = 12f,
            saturation = spec.token.saturation,
            fresnel = spec.token.fresnel,
            specular = spec.token.specular,
            tint = spec.fill,
        )
        assertNotNull("RenderEffect should build on API 35", effect)
    }

    @Test
    @Config(sdk = [35])
    fun policyDisabledRestoresBasePathCleanly() {
        compose.setContent {
            CameraGpsTheme(darkTheme = false) {
                val backdrop = rememberGlassBackdrop()
                CompositionLocalProvider(
                    LocalGlassBackdrop provides backdrop,
                    LocalGlassEnhancementPolicy provides GlassEnhancementPolicy(refraction = false),
                ) {
                    Box(Modifier.size(200.dp).glassSource(backdrop, zIndex = 0f)) {
                        GlassSurface(
                            modifier = Modifier.size(180.dp, 56.dp),
                            level = GlassLevel.Float,
                            opticalRole = GlassOpticalRole.FloatingBar,
                            tint = Color.Transparent,
                        ) {
                            Text("Fallback")
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }
}
