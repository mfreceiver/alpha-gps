package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.sasch.cameragps.sharednew.remote.wifi.CameraPropertiesState
import com.sasch.cameragps.sharednew.remote.wifi.CameraPropertyOption
import com.sasch.cameragps.sharednew.remote.wifi.CameraShootingProperty
import com.sasch.cameragps.sharednew.remote.wifi.CameraShootingPropertyKey
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.Contrast
import com.sasch.cameragps.sharednew.ui.theme.DarkAlphaColors
import com.sasch.cameragps.sharednew.ui.theme.LightAlphaColors
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RemoteParametersGlassComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private val readOnlyMode = CameraShootingProperty(
        key = CameraShootingPropertyKey.ExposureProgram,
        dataType = 0x0006,
        rawValue = 0x48000L,
        displayValue = "Auto",
        writable = false,
    )

    private val writableDrive = CameraShootingProperty(
        key = CameraShootingPropertyKey.DriveMode,
        dataType = 0x0006,
        rawValue = 0x00001L,
        displayValue = "Single",
        writable = true,
        options = listOf(
            CameraPropertyOption(0x00001L, "Single"),
            CameraPropertyOption(0x18010L, "Cont Hi"),
            CameraPropertyOption(0x38005L, "Self 2s"),
        ),
    )

    private fun showDrawer(
        darkTheme: Boolean,
        writingKey: CameraShootingPropertyKey? = null,
        onSetProperty: (CameraShootingPropertyKey, Long) -> Unit = { _, _ -> },
    ) {
        val state = WifiRemoteState(
            phase = WifiRemotePhase.Ready,
            cameraProperties = CameraPropertiesState(
                properties = listOf(readOnlyMode, writableDrive),
                canWrite = true,
                loading = false,
                writingKey = writingKey,
            ),
        )
        compose.setContent {
            CameraGpsTheme(darkTheme = darkTheme) {
                GlassBackground {
                    RemoteMoreSettingsDrawer(
                        visible = true,
                        state = state,
                        onSetProperty = onSetProperty,
                        onRefresh = {},
                        onProbe = null,
                        onDismiss = {},
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(600)
        if (writingKey == null) compose.waitForIdle()
    }

    private fun sampleMedianColor(bitmap: ImageBitmap, x: Int, y: Int): Color {
        val map = bitmap.toPixelMap()
        val rs = mutableListOf<Float>()
        val gs = mutableListOf<Float>()
        val bs = mutableListOf<Float>()
        for (dy in -1..1) {
            for (dx in -1..1) {
                val px = (x + dx).coerceIn(0, map.width - 1)
                val py = (y + dy).coerceIn(0, map.height - 1)
                val c = map[px, py]
                rs += c.red
                gs += c.green
                bs += c.blue
            }
        }
        rs.sort()
        gs.sort()
        bs.sort()
        return Color(rs[4], gs[4], bs[4], 1f)
    }

    /** Sample inside the 14 dp top padding of the block that owns [labelBounds]. */
    private fun sampleBlockBackground(bitmap: ImageBitmap, labelBounds: Rect): Color {
        val insetPx = 8.dpToPx
        val x = (labelBounds.left + insetPx).toInt()
        val y = (labelBounds.top - insetPx).toInt()
        return sampleMedianColor(bitmap, x, y)
    }

    private val Int.dpToPx: Float
        get() = with(compose.density) { this@dpToPx * density }

    private fun assertDrawerContrast(darkTheme: Boolean) {
        val colors = if (darkTheme) DarkAlphaColors else LightAlphaColors
        showDrawer(darkTheme = darkTheme)
        val image = compose.onRoot().captureToImage()

        val modeLabel = compose.onNodeWithText("Mode").fetchSemanticsNode().boundsInRoot
        val readOnlyBg = sampleBlockBackground(image, modeLabel)
        val readOnlyOnPhoto = Contrast.ratio(Contrast.over(colors.onPhoto, readOnlyBg), readOnlyBg)
        val readOnlySecondary = Contrast.ratio(Contrast.over(colors.onPhotoSecondary, readOnlyBg), readOnlyBg)
        assertTrue(
            "dark=$darkTheme read-only block bg=$readOnlyBg onPhoto contrast=$readOnlyOnPhoto < 4.5",
            readOnlyOnPhoto >= Contrast.AA_TEXT,
        )
        assertTrue(
            "dark=$darkTheme read-only block bg=$readOnlyBg onPhotoSecondary contrast=$readOnlySecondary < 4.5",
            readOnlySecondary >= Contrast.AA_TEXT,
        )

        val driveLabel = compose.onNodeWithText("Drive").fetchSemanticsNode().boundsInRoot
        val writableBg = sampleBlockBackground(image, driveLabel)
        val writableOnPhoto = Contrast.ratio(Contrast.over(colors.onPhoto, writableBg), writableBg)
        assertTrue(
            "dark=$darkTheme writable block bg=$writableBg onPhoto contrast=$writableOnPhoto < 4.5",
            writableOnPhoto >= Contrast.AA_TEXT,
        )

        // Check selected option chip ("Single" appears both as current value and as option button).
        val selectedChipBounds = compose.onAllNodes(
            androidx.compose.ui.test.hasText("Single") and androidx.compose.ui.test.isSelected(),
        )[0].fetchSemanticsNode().boundsInRoot
        val selectedBg = sampleMedianColor(
            image,
            (selectedChipBounds.left + 6.dpToPx).toInt(),
            selectedChipBounds.center.y.toInt(),
        )
        val selectedContrast = Contrast.ratio(Contrast.over(colors.onPhoto, selectedBg), selectedBg)
        assertTrue(
            "dark=$darkTheme selected option bg=$selectedBg onPhoto contrast=$selectedContrast < 4.5",
            selectedContrast >= Contrast.AA_TEXT,
        )

        val unselectedChipBounds = compose.onNodeWithText("Cont Hi").fetchSemanticsNode().boundsInRoot
        val unselectedBg = sampleMedianColor(
            image,
            (unselectedChipBounds.left + 6.dpToPx).toInt(),
            unselectedChipBounds.center.y.toInt(),
        )
        val unselectedContrast = Contrast.ratio(Contrast.over(colors.onPhotoSecondary, unselectedBg), unselectedBg)
        assertTrue(
            "dark=$darkTheme unselected option bg=$unselectedBg onPhotoSecondary contrast=$unselectedContrast < 4.5",
            unselectedContrast >= Contrast.AA_TEXT,
        )

        // Ensure the block stays visually dark in both light and dark modes (no light Card leak).
        assertTrue(
            "dark=$darkTheme block bg=$writableBg luminance=${Contrast.luminance(writableBg)} should stay dark",
            Contrast.luminance(writableBg) < 0.08,
        )
        assertTrue(
            "dark=$darkTheme read-only and writable block backgrounds should match",
            abs(Contrast.luminance(readOnlyBg) - Contrast.luminance(writableBg)) < 0.02,
        )
    }

    @Test
    fun lightThemePropertyBlocksAndOptionsStayDarkWithAaContrast() {
        assertDrawerContrast(darkTheme = false)
    }

    @Test
    fun darkThemePropertyBlocksAndOptionsStayDarkWithAaContrast() {
        assertDrawerContrast(darkTheme = true)
    }

    @Test
    fun writableOptionsKeepSelectionAndBusyDisableSemantics() {
        val picked = mutableListOf<Pair<CameraShootingPropertyKey, Long>>()
        showDrawer(darkTheme = false, writingKey = null) { key, raw -> picked += key to raw }

        compose.onNodeWithText("Read-only").assertExists()
        compose.onAllNodes(
            androidx.compose.ui.test.hasText("Single") and androidx.compose.ui.test.isSelected(),
        )[0].assertIsNotEnabled()
        compose.onNodeWithText("Cont Hi").assertIsEnabled().performClick()
        assertEquals(listOf(CameraShootingPropertyKey.DriveMode to 0x18010L), picked)
    }

    @Test
    fun writingStateDisablesOptionsAndRefreshAndKeepsContrast() {
        compose.mainClock.autoAdvance = false
        showDrawer(darkTheme = false, writingKey = CameraShootingPropertyKey.DriveMode)
        compose.mainClock.advanceTimeByFrame()

        compose.onNodeWithText("Cont Hi").assertIsNotEnabled()
        compose.onNodeWithText("Refresh").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Close").assertIsEnabled()

        val colors = LightAlphaColors
        val image = compose.onRoot().captureToImage()
        val driveLabel = compose.onNodeWithText("Drive").fetchSemanticsNode().boundsInRoot
        val writableBg = sampleBlockBackground(image, driveLabel)
        val ratio = Contrast.ratio(Contrast.over(colors.onPhoto, writableBg), writableBg)
        assertTrue(
            "writing state block bg=$writableBg onPhoto contrast=$ratio < 4.5",
            ratio >= Contrast.AA_TEXT,
        )
    }
}
