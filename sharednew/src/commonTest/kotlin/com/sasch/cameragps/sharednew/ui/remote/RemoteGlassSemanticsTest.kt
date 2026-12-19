package com.sasch.cameragps.sharednew.ui.remote

import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferStatus
import com.sasch.cameragps.sharednew.ui.components.glass.BackdropSampler
import com.sasch.cameragps.sharednew.ui.components.glass.IconEmphasis
import com.sasch.cameragps.sharednew.ui.components.glass.iconButtonTint
import com.sasch.cameragps.sharednew.ui.components.glass.resolveGlassPaint
import com.sasch.cameragps.sharednew.ui.theme.AlphaColors
import com.sasch.cameragps.sharednew.ui.theme.Contrast
import com.sasch.cameragps.sharednew.ui.theme.DarkAlphaColors
import com.sasch.cameragps.sharednew.ui.theme.GlassHighlight
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.GlassTintRole
import com.sasch.cameragps.sharednew.ui.theme.GlassTints
import com.sasch.cameragps.sharednew.ui.theme.GlassTokens
import com.sasch.cameragps.sharednew.ui.theme.LightAlphaColors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Pure contract tests for remote parameter blocks and the photo browser transfer floating bar:
 * - [LowFreqPropertyBlockLevel] stays on the dark [GlassLevel.Viewer] tier inside the opaque
 *   [AlphaColors.viewerSheet] so `onPhoto*` roles meet WCAG contrast in both themes.
 * - Selected/unselected option chips with [GlassTintRole.Accent] / [GlassTintRole.Neutral] keep
 *   readable `onPhoto` / `onPhotoSecondary` contrast in both themes.
 * - [TransferFloatingBarLevel] stays on [GlassLevel.Float] (never jumping to [GlassLevel.Viewer])
 *   and every [transferStatusColor] mapping meets WCAG contrast on that glass tier.
 */
class RemoteGlassSemanticsTest {
    private val themes = listOf(LightAlphaColors, DarkAlphaColors)

    @Test
    fun lowFreqPropertyBlockUsesViewerLevelAndMeetsOnPhotoContrast() {
        assertEquals(GlassLevel.Viewer, LowFreqPropertyBlockLevel)
        for (colors in themes) {
            val token = GlassTokens.of(LowFreqPropertyBlockLevel, colors.isDark)
            // Inside GlassBottomSheet(opaque = true): backdrop = null, depth = 1.
            val paint = resolveGlassPaint(token, GlassRenderMode.Blur, hasBackdrop = false, depth = 1)
            val plainBg = Contrast.over(paint.fill, colors.viewerSheet)
            val sheenBg = Contrast.over(GlassHighlight.copy(alpha = token.sheen), plainBg)
            for ((name, bg) in listOf("plain" to plainBg, "sheen" to sheenBg)) {
                val onPhotoRatio = Contrast.ratio(Contrast.over(colors.onPhoto, bg), bg)
                val secondaryRatio = Contrast.ratio(Contrast.over(colors.onPhotoSecondary, bg), bg)
                val mutedRatio = Contrast.ratio(Contrast.over(colors.onPhotoMuted, bg), bg)
                assertTrue(
                    onPhotoRatio >= Contrast.AA_TEXT,
                    "dark=${colors.isDark} $name bg=$bg onPhoto contrast=$onPhotoRatio < 4.5",
                )
                assertTrue(
                    secondaryRatio >= Contrast.AA_TEXT,
                    "dark=${colors.isDark} $name bg=$bg onPhotoSecondary contrast=$secondaryRatio < 4.5",
                )
                assertTrue(
                    mutedRatio >= Contrast.AA_LARGE,
                    "dark=${colors.isDark} $name bg=$bg onPhotoMuted contrast=$mutedRatio < 3.0",
                )
            }
        }
    }

    @Test
    fun lowFreqOptionTintsKeepContrastOverViewerBlock() {
        for (colors in themes) {
            val blockToken = GlassTokens.of(LowFreqPropertyBlockLevel, colors.isDark)
            val blockPaint = resolveGlassPaint(blockToken, GlassRenderMode.Blur, hasBackdrop = false, depth = 1)
            val blockBg = Contrast.over(blockPaint.fill, colors.viewerSheet)

            val chipToken = GlassTokens.of(GlassLevel.Viewer, colors.isDark)
            val accentTint = GlassTints.of(GlassTintRole.Accent, colors).tint
            val neutralTint = GlassTints.of(GlassTintRole.Neutral, colors).tint

            val selectedPaint = resolveGlassPaint(
                chipToken, GlassRenderMode.Blur, hasBackdrop = false, depth = 2, tint = accentTint,
            )
            val selectedBg = Contrast.over(selectedPaint.fill, blockBg)
            val selectedRatio = Contrast.ratio(Contrast.over(colors.onPhoto, selectedBg), selectedBg)
            assertTrue(
                selectedRatio >= Contrast.AA_TEXT,
                "dark=${colors.isDark} selected option bg=$selectedBg onPhoto contrast=$selectedRatio < 4.5",
            )

            val unselectedPaint = resolveGlassPaint(
                chipToken, GlassRenderMode.Blur, hasBackdrop = false, depth = 2, tint = neutralTint,
            )
            val unselectedBg = Contrast.over(unselectedPaint.fill, blockBg)
            val unselectedRatio = Contrast.ratio(Contrast.over(colors.onPhotoSecondary, unselectedBg), unselectedBg)
            assertTrue(
                unselectedRatio >= Contrast.AA_TEXT,
                "dark=${colors.isDark} unselected option bg=$unselectedBg onPhotoSecondary contrast=$unselectedRatio < 4.5",
            )
            assertNotEquals(selectedBg, unselectedBg, "dark=${colors.isDark} selected option must differ from neutral")
        }
    }

    @Test
    fun transferFloatingBarUsesFloatLevelConsistently() {
        assertEquals(GlassLevel.Float, TransferFloatingBarLevel)
        assertNotEquals(GlassLevel.Viewer, TransferFloatingBarLevel)
    }

    @Test
    fun transferStatusColorMappingsMatchSemanticRoles() {
        for (colors in themes) {
            assertEquals(colors.success, transferStatusColor(WifiImageTransferStatus.Saved, colors))
            assertEquals(colors.danger, transferStatusColor(WifiImageTransferStatus.Failed, colors))
            assertEquals(colors.danger, transferStatusColor(WifiImageTransferStatus.ConversionFailed, colors))
            assertEquals(colors.danger, transferStatusColor(WifiImageTransferStatus.PermissionDenied, colors))
            assertEquals(colors.textSecondary, transferStatusColor(WifiImageTransferStatus.Downloading, colors))
            assertEquals(colors.textSecondary, transferStatusColor(WifiImageTransferStatus.Converting, colors))
            assertEquals(colors.textSecondary, transferStatusColor(WifiImageTransferStatus.Cancelled, colors))
            assertEquals(colors.textSecondary, transferStatusColor(WifiImageTransferStatus.Idle, colors))
        }
    }

    @Test
    fun transferBarForegroundAndStatusesMeetContrastAcrossBackdrop() {
        for (colors in themes) {
            val token = GlassTokens.of(TransferFloatingBarLevel, colors.isDark)
            val sampler = BackdropSampler(colors, 1080f, 2400f, phase = 0.0)
            val samples = listOf(
                sampler.colorAt(180f, 2200f),
                sampler.colorAt(540f, 2200f),
                sampler.colorAt(900f, 2200f),
            )
            val dismissTint = iconButtonTint(
                IconEmphasis.Standard, colors, enabled = true, onViewer = false,
            )
            for (under in samples) {
                val scrimmed = Contrast.over(colors.scrim.copy(alpha = 0.28f), under)
                val barPlain = Contrast.over(token.fill, scrimmed)
                val barSolid = token.solidFill.copy(alpha = 1f)
                for ((mode, bg) in listOf("blur" to barPlain, "solid" to barSolid)) {
                    val primaryRatio = Contrast.ratio(Contrast.over(colors.textPrimary, bg), bg)
                    assertTrue(
                        primaryRatio >= Contrast.AA_TEXT,
                        "dark=${colors.isDark} $mode summary textPrimary on $bg contrast=$primaryRatio < 4.5",
                    )
                    val dismissRatio = Contrast.ratio(Contrast.over(dismissTint, bg), bg)
                    assertTrue(
                        dismissRatio >= Contrast.AA_LARGE,
                        "dark=${colors.isDark} $mode dismiss icon on $bg contrast=$dismissRatio < 3.0",
                    )
                    for (status in WifiImageTransferStatus.entries) {
                        val fg = transferStatusColor(status, colors)
                        val ratio = Contrast.ratio(Contrast.over(fg, bg), bg)
                        assertTrue(
                            ratio >= Contrast.AA_TEXT,
                            "dark=${colors.isDark} $mode status=$status on $bg contrast=$ratio < 4.5",
                        )
                    }
                }
            }
        }
    }
}
