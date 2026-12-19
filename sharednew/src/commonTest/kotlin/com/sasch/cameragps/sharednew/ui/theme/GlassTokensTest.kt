package com.sasch.cameragps.sharednew.ui.theme

import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.components.glass.dialogButtonRoles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class GlassTokensTest {
    @Test
    fun levelsMapToThemeTokens() {
        assertSame(GlassTokens.LightCard, GlassTokens.of(GlassLevel.Card, dark = false))
        assertSame(GlassTokens.DarkCard, GlassTokens.of(GlassLevel.Card, dark = true))
        assertSame(GlassTokens.LightFloat, GlassTokens.of(GlassLevel.Float, dark = false))
        assertSame(GlassTokens.DarkModal, GlassTokens.of(GlassLevel.Modal, dark = true))
        // The photo viewer chrome is always dark.
        assertSame(GlassTokens.Viewer, GlassTokens.of(GlassLevel.Viewer, dark = false))
        assertSame(GlassTokens.Viewer, GlassTokens.of(GlassLevel.Viewer, dark = true))
    }

    @Test
    fun blurRadiiFollowDesign() {
        assertEquals(20.dp, GlassTokens.LightCard.blurRadius)
        assertEquals(28.dp, GlassTokens.DarkFloat.blurRadius)
        assertEquals(32.dp, GlassTokens.LightModal.blurRadius)
    }

    @Test
    fun higherLevelsAreMoreOpaqueAndSolidFallbackIsNearOpaque() {
        listOf(false, true).forEach { dark ->
            val card = GlassTokens.of(GlassLevel.Card, dark)
            val float = GlassTokens.of(GlassLevel.Float, dark)
            val modal = GlassTokens.of(GlassLevel.Modal, dark)
            assertTrue(card.fill.alpha < float.fill.alpha)
            assertTrue(float.fill.alpha <= modal.fill.alpha)
            GlassLevel.entries.forEach { level ->
                val token = GlassTokens.of(level, dark)
                assertTrue(token.solidFill.alpha >= 0.94f, "$level solid fill too transparent")
                assertTrue(token.rimTop >= token.rimBottom, "$level rim must fade downwards")
            }
        }
    }

    @Test
    fun blurOnlyWithModeAndBackdrop() {
        assertTrue(glassBlurActive(GlassRenderMode.Blur, hasBackdrop = true))
        assertFalse(glassBlurActive(GlassRenderMode.Blur, hasBackdrop = false))
        assertFalse(glassBlurActive(GlassRenderMode.Solid, hasBackdrop = true))
        assertFalse(glassBlurActive(GlassRenderMode.Solid, hasBackdrop = false))
    }

    @Test
    fun resolvedFillFallsBackToSolid() {
        val token = GlassTokens.LightModal
        assertEquals(token.fill, token.resolvedFill(blurActive = true))
        assertEquals(token.solidFill, token.resolvedFill(blurActive = false))
    }

    @Test
    fun dialogButtonsCancelLeftConfirmRight() {
        assertEquals(
            listOf(CapsuleRole.Secondary, CapsuleRole.Primary),
            dialogButtonRoles(hasDismiss = true, hasConfirm = true, destructive = false),
        )
        assertEquals(
            listOf(CapsuleRole.Secondary, CapsuleRole.Danger),
            dialogButtonRoles(hasDismiss = true, hasConfirm = true, destructive = true),
        )
        assertEquals(listOf(CapsuleRole.Primary), dialogButtonRoles(false, true, false))
        assertEquals(listOf(CapsuleRole.Danger), dialogButtonRoles(false, true, true))
        assertEquals(listOf(CapsuleRole.Secondary), dialogButtonRoles(true, false, true))
        assertEquals(emptyList(), dialogButtonRoles(false, false, false))
    }

    @Test
    fun touchTargetsMeetGuidelines() {
        assertTrue(AlphaDimens.minTouchTarget >= 48.dp)
        assertTrue(AlphaDimens.minDenseTouchTarget >= 40.dp)
        assertEquals(318.dp, AlphaDimens.dialogWidth)
    }

    @Test
    fun opticalAndScrollEdgeAndDepthTokensFollowSpec() {
        assertEquals(0.68f, GlassTokens.scrollEdge.peakAlpha, 0.0001f)
        assertEquals(0.92f, GlassTokens.scrollEdge.midAlphaFactor, 0.0001f)
        assertEquals(0.78f, GlassTokens.scrollEdge.lowAlphaFactor, 0.0001f)
        assertEquals(6.dp, GlassTokens.modalDepth.radius)

        assertNull(GlassTokens.optics(GlassOpticalRole.None, dark = false))
        assertNull(GlassTokens.optics(GlassOpticalRole.None, dark = true))

        val lightTop = GlassTokens.optics(GlassOpticalRole.TopBar, dark = false)!!
        val darkTop = GlassTokens.optics(GlassOpticalRole.TopBar, dark = true)!!
        assertEquals(8.dp, lightTop.rim)
        assertEquals(6.dp, lightTop.bend)
        assertEquals(10.dp, lightTop.preBlur)
        assertEquals(1.10f, lightTop.saturation, 0.0001f)
        assertEquals(0.065f, lightTop.fresnel, 0.0001f)
        assertEquals(0.075f, lightTop.specular, 0.0001f)
        assertEquals(0.075f * 0.75f, darkTop.specular, 0.0001f)
        assertEquals(0.65f, lightTop.existingRimScale, 0.0001f)

        val floating = GlassTokens.optics(GlassOpticalRole.FloatingBar, dark = false)!!
        assertEquals(9.dp, floating.rim)
        assertEquals(7.dp, floating.bend)
        assertEquals(12.dp, floating.preBlur)
        assertEquals(1.08f, floating.saturation, 0.0001f)
        assertEquals(0.055f, floating.fresnel, 0.0001f)
        assertEquals(0.065f, floating.specular, 0.0001f)
        assertEquals(0.065f * 0.75f, GlassTokens.optics(GlassOpticalRole.FloatingBar, dark = true)!!.specular, 0.0001f)

        val icon = GlassTokens.optics(GlassOpticalRole.IconButton, dark = false)!!
        assertEquals(7.dp, icon.rim)
        assertEquals(5.dp, icon.bend)
        assertEquals(8.dp, icon.preBlur)
        assertEquals(1.08f, icon.saturation, 0.0001f)
        assertEquals(0.060f, icon.fresnel, 0.0001f)
        assertEquals(0.080f, icon.specular, 0.0001f)
        assertEquals(0.080f * 0.75f, GlassTokens.optics(GlassOpticalRole.IconButton, dark = true)!!.specular, 0.0001f)

        val segmented = GlassTokens.optics(GlassOpticalRole.SegmentedThumb, dark = false)!!
        assertEquals(6.dp, segmented.rim)
        assertEquals(4.dp, segmented.bend)
        assertEquals(8.dp, segmented.preBlur)
        assertEquals(1.06f, segmented.saturation, 0.0001f)
        assertEquals(0.045f, segmented.fresnel, 0.0001f)
        assertEquals(0.055f, segmented.specular, 0.0001f)
        assertEquals(0.055f * 0.75f, GlassTokens.optics(GlassOpticalRole.SegmentedThumb, dark = true)!!.specular, 0.0001f)

        val viewerLight = GlassTokens.optics(GlassOpticalRole.ViewerChrome, dark = false)!!
        val viewerDark = GlassTokens.optics(GlassOpticalRole.ViewerChrome, dark = true)!!
        assertEquals(viewerDark, viewerLight)
        assertEquals(8.dp, viewerDark.rim)
        assertEquals(5.dp, viewerDark.bend)
        assertEquals(14.dp, viewerDark.preBlur)
        assertEquals(1.00f, viewerDark.saturation, 0.0001f)
        assertEquals(0.035f, viewerDark.fresnel, 0.0001f)
        assertEquals(0.045f * 0.75f, viewerDark.specular, 0.0001f)
        assertEquals(0.65f, viewerDark.existingRimScale, 0.0001f)
    }
}
