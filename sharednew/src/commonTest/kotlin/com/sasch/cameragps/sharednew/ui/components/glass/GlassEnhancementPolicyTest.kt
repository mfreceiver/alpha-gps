package com.sasch.cameragps.sharednew.ui.components.glass

import com.sasch.cameragps.sharednew.ui.theme.GlassOpticalRole
import com.sasch.cameragps.sharednew.ui.theme.GlassTokens
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GlassEnhancementPolicyTest {
    private val capableApi33 = GlassCapabilities(
        sdkInt = 33,
        hardwareAccelerated = true,
        lowRam = false,
        powerSave = false,
    )
    private val token = GlassTokens.LightFloat

    @Test
    fun noiseSuppressedWhenBlurOffApiBelow33LowRamPowerSaveOrEnhanced() {
        assertEquals(0f, effectiveGlassNoise(token, blurActive = false, capabilities = capableApi33, enhanced = false))
        assertEquals(
            0f,
            effectiveGlassNoise(
                token = token,
                blurActive = true,
                capabilities = capableApi33.copy(sdkInt = 31),
                enhanced = false,
            ),
        )
        assertEquals(
            0f,
            effectiveGlassNoise(
                token = token,
                blurActive = true,
                capabilities = capableApi33.copy(sdkInt = 32),
                enhanced = false,
            ),
        )
        assertEquals(
            0f,
            effectiveGlassNoise(
                token = token,
                blurActive = true,
                capabilities = capableApi33.copy(lowRam = true),
                enhanced = false,
            ),
        )
        assertEquals(
            0f,
            effectiveGlassNoise(
                token = token,
                blurActive = true,
                capabilities = capableApi33.copy(powerSave = true),
                enhanced = false,
            ),
        )
        assertEquals(0f, effectiveGlassNoise(token, blurActive = true, capabilities = capableApi33, enhanced = true))
        assertEquals(token.noise, effectiveGlassNoise(token, blurActive = true, capabilities = capableApi33, enhanced = false))
    }

    @Test
    fun planEnablesOnlyForTopLevelCapablePolicyEnabledOpticalRole() {
        val enabled = resolveGlassOpticalPlan(
            token = token,
            role = GlassOpticalRole.TopBar,
            dark = false,
            blurActive = true,
            depth = 0,
            capabilities = capableApi33,
            policy = GlassEnhancementPolicy(refraction = true),
        )
        assertTrue(enabled.enabled)
        assertEquals(0f, enabled.noise)
        assertNotNull(enabled.token)

        val noRole = resolveGlassOpticalPlan(
            token = token,
            role = GlassOpticalRole.None,
            dark = false,
            blurActive = true,
            depth = 0,
            capabilities = capableApi33,
            policy = GlassEnhancementPolicy(),
        )
        assertFalse(noRole.enabled)
        assertEquals(token.noise, noRole.noise)
        assertNull(noRole.token)

        val nested = resolveGlassOpticalPlan(
            token = token,
            role = GlassOpticalRole.TopBar,
            dark = false,
            blurActive = true,
            depth = 1,
            capabilities = capableApi33,
            policy = GlassEnhancementPolicy(),
        )
        assertFalse(nested.enabled)
        assertNull(nested.token)

        val policyOff = resolveGlassOpticalPlan(
            token = token,
            role = GlassOpticalRole.FloatingBar,
            dark = false,
            blurActive = true,
            depth = 0,
            capabilities = capableApi33,
            policy = GlassEnhancementPolicy(refraction = false),
        )
        assertFalse(policyOff.enabled)
        assertEquals(token.noise, policyOff.noise)
        assertNull(policyOff.token)

        val api32 = resolveGlassOpticalPlan(
            token = token,
            role = GlassOpticalRole.FloatingBar,
            dark = false,
            blurActive = true,
            depth = 0,
            capabilities = capableApi33.copy(sdkInt = 32),
            policy = GlassEnhancementPolicy(),
        )
        assertFalse(api32.enabled)
        assertEquals(0f, api32.noise)
        assertNull(api32.token)

        val swRendered = resolveGlassOpticalPlan(
            token = token,
            role = GlassOpticalRole.IconButton,
            dark = true,
            blurActive = true,
            depth = 0,
            capabilities = capableApi33.copy(hardwareAccelerated = false),
            policy = GlassEnhancementPolicy(),
        )
        assertFalse(swRendered.enabled)
        assertEquals(token.noise, swRendered.noise)
        assertNull(swRendered.token)
    }
}
