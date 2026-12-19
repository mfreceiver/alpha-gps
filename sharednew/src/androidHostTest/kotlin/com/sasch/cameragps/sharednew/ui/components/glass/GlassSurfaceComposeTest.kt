package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassHighlight
import com.sasch.cameragps.sharednew.ui.theme.GlassOpticalRole
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.GlassTokens
import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlassSurfaceComposeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun topLevelSurfaceBlursTheBackdrop() {
        render()
        val spread = surfacePixels().spread
        assertTrue("Blurred checkerboard spread: $spread", spread < 8.0)
    }

    @Test
    fun nestedSurfaceKeepsTheParentContentVisibleThroughItsFill() {
        render(nested = true)
        val spread = surfacePixels().spread
        assertTrue("Translucent checkerboard spread: $spread", spread > 35.0)
    }

    @Test
    fun solidSurfacePaintsTheNearOpaqueFallback() {
        render(mode = GlassRenderMode.Solid)
        val (mean, spread) = surfacePixels()
        val expected = luma(GlassTokens.LightCard.solidFill.compositeOver(Color(0.5f, 0.5f, 0.5f)))
        assertTrue("Solid fill luminance: $mean, expected $expected", abs(mean - expected) < 4.0)
        assertTrue("Solid fill checkerboard spread: $spread", spread < 10.0)
    }

    @Test
    fun opticalRoleSurfaceBlursTopLevel() {
        render(
            opticalRole = GlassOpticalRole.TopBar,
            capabilitiesOverride = GlassCapabilities(
                sdkInt = 35,
                hardwareAccelerated = true,
                lowRam = false,
                powerSave = false,
            ),
        )
        compose.waitForIdle()
        val topSpread = surfacePixels().spread
        assertTrue("Optical top-level checkerboard spread: $topSpread", topSpread < 12.0)
    }

    @Test
    fun opticalRoleSurfaceStaysUnblurredWhenNested() {
        render(
            nested = true,
            opticalRole = GlassOpticalRole.TopBar,
            capabilitiesOverride = GlassCapabilities(
                sdkInt = 35,
                hardwareAccelerated = true,
                lowRam = false,
                powerSave = false,
            ),
        )
        compose.waitForIdle()
        val nestedSpread = surfacePixels().spread
        assertTrue("Optical nested checkerboard spread: $nestedSpread", nestedSpread > 35.0)
    }

    private fun render(
        mode: GlassRenderMode = GlassRenderMode.Blur,
        nested: Boolean = false,
        opticalRole: GlassOpticalRole = GlassOpticalRole.None,
        capabilitiesOverride: GlassCapabilities? = null,
    ) {
        compose.setContent {
            CameraGpsTheme(darkTheme = false, glassRenderMode = mode) {
                val backdrop = rememberGlassBackdrop()
                val caps = capabilitiesOverride ?: LocalGlassCapabilities.current
                CompositionLocalProvider(
                    LocalGlassBackdrop provides backdrop,
                    LocalGlassCapabilities provides caps,
                ) {
                    Box(Modifier.size(192.dp), contentAlignment = Alignment.Center) {
                        Checkerboard(Modifier.fillMaxSize().glassSource(backdrop, zIndex = 0f))
                        if (nested) {
                            GlassSurface(Modifier.size(160.dp), contentAlignment = Alignment.Center) {
                                Checkerboard(Modifier.fillMaxSize())
                                TestSurface(opticalRole)
                            }
                        } else {
                            TestSurface(opticalRole)
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun TestSurface(opticalRole: GlassOpticalRole = GlassOpticalRole.None) {
        val sizeModifier = if (opticalRole == GlassOpticalRole.None) {
            Modifier.size(120.dp)
        } else {
            Modifier.size(120.dp, 64.dp)
        }
        GlassSurface(
            modifier = sizeModifier.testTag("glass_surface"),
            opticalRole = opticalRole,
        ) {}
    }

    @Composable
    private fun Checkerboard(modifier: Modifier) {
        Canvas(modifier) {
            val tile = 6.dp.toPx()
            drawRect(GlassHighlight)
            for (row in 0 until (size.height / tile).toInt()) {
                for (column in row % 2 until (size.width / tile).toInt() step 2) {
                    drawRect(Color.Black, Offset(column * tile, row * tile), Size(tile, tile))
                }
            }
        }
    }

    private fun surfacePixels(): LumaStats =
        centerLuma(compose.onNodeWithTag("glass_surface").captureToImage())

    private fun centerLuma(bitmap: ImageBitmap): LumaStats {
        val pixels = bitmap.toPixelMap()
        // Stay away from the top sheen, rounded corners and inner edge bands.
        val samples = buildList {
            for (y in bitmap.height * 3 / 5 until bitmap.height * 4 / 5) {
                for (x in bitmap.width / 4 until bitmap.width * 3 / 4) {
                    add(luma(pixels[x, y]))
                }
            }
        }
        val mean = samples.average()
        return LumaStats(mean, sqrt(samples.map { (it - mean) * (it - mean) }.average()))
    }

    private fun luma(color: Color): Double =
        255 * (0.2126 * color.red + 0.7152 * color.green + 0.0722 * color.blue)

    private data class LumaStats(val mean: Double, val spread: Double)
}
