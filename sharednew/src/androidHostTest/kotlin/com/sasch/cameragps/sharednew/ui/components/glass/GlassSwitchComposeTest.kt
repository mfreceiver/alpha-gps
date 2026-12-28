package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What a caller and a user actually get from a [GlassSwitch], read from the semantics tree and the
 * drawn pixels rather than from its constants (N1: a 52 × 32 track with a 24 dp thumb 4 dp inside
 * its ends, in a 64 × 48 target).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlassSwitchComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(effectContext = durationScale))
    private var checked by mutableStateOf(false)
    private var enabled by mutableStateOf(true)
    private val changes = mutableListOf<Boolean>()

    @Test
    fun anOffSwitchReadsAsOffAndTurnsOnFromAnywhereOnItsTarget() {
        render()
        val switch = compose.onNode(isToggleable())
        assertReads(switch.fetchSemanticsNode().config[SemanticsProperties.ToggleableState], ToggleableState.Off)

        // The whole centred box answers, not only the track drawn inside it.
        val target = switch.fetchSemanticsNode().boundsInRoot
        assertTrue("target $target must be at least 48 dp in both directions", target.width >= 48f && target.height >= 48f)
        val image = switch.captureToImage().toPixelMap()
        assertEquals("drawn track, inside the 64 x 48 target", Rect(6f, 8f, 58f, 40f), image.trackBounds())
        assertCentre("thumb while off: 6 + 4 + 12", Offset(22f, 24f), image.thumbCentre())

        switch.performTouchInput { click(Offset(2f, 2f)) }
        assertEquals(listOf(true), changes)
        settle()
        val on = compose.onNode(isToggleable())
        assertReads(on.fetchSemanticsNode().config[SemanticsProperties.ToggleableState], ToggleableState.On)
        assertCentre("thumb while on: 6 + 52 - 4 - 12", Offset(42f, 24f), on.captureToImage().toPixelMap().thumbCentre())
    }

    @Test
    fun anOnSwitchReadsAsOnAndTurnsOffFromItsCentre() {
        checked = true
        render()
        val switch = compose.onNode(isToggleable())
        assertReads(switch.fetchSemanticsNode().config[SemanticsProperties.ToggleableState], ToggleableState.On)
        assertCentre("thumb while on", Offset(42f, 24f), switch.captureToImage().toPixelMap().thumbCentre())

        switch.performClick()
        assertEquals(listOf(false), changes)
        settle()
        val off = compose.onNode(isToggleable())
        assertReads(off.fetchSemanticsNode().config[SemanticsProperties.ToggleableState], ToggleableState.Off)
        assertCentre("thumb while off", Offset(22f, 24f), off.captureToImage().toPixelMap().thumbCentre())
    }

    @Test
    fun aDisabledSwitchKeepsItsStateAndSwallowsClicks() {
        checked = true
        enabled = false
        render()
        val switch = compose.onNode(isToggleable())
        switch.assertIsNotEnabled()
        assertReads(switch.fetchSemanticsNode().config[SemanticsProperties.ToggleableState], ToggleableState.On)

        switch.performClick()
        assertEquals(emptyList<Boolean>(), changes)
        settle()
        assertReads(compose.onNode(isToggleable()).fetchSemanticsNode().config[SemanticsProperties.ToggleableState], ToggleableState.On)
    }

    @Test
    fun aSwitchWithoutACallbackDrawsButIsNotItsOwnToggleButton() {
        render(onCheckedChange = null)
        compose.onNode(isToggleable()).assertDoesNotExist()
        val track = compose.onRoot().captureToImage().toPixelMap().trackBounds()
        assertEquals("drawn track width", 52f, track.width, 1f)
        assertEquals("drawn track height", 32f, track.height, 1f)
    }

    private fun assertCentre(note: String, expected: Offset, actual: Offset) {
        assertEquals(note, expected.x, actual.x, 0.5f)
        assertEquals(note, expected.y, actual.y, 0.5f)
    }

    private fun assertReads(actual: ToggleableState, expected: ToggleableState) {
        assertEquals(expected, actual)
        val config = compose.onNode(isToggleable()).fetchSemanticsNode().config
        assertEquals(Role.Switch, config[SemanticsProperties.Role])
        assertTrue("a switch is one toggle button", config.contains(SemanticsActions.OnClick))
    }

    private fun render(onCheckedChange: ((Boolean) -> Unit)? = { value ->
        changes += value
        checked = value
    }) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(true, platformScale = 1f) {
                CameraGpsTheme(darkTheme = false, glassRenderMode = GlassRenderMode.Solid) {
                    Box(Modifier.size(100.dp).background(Color.Gray)) {
                        GlassSwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        settle()
    }

    private fun settle() {
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong())
        compose.mainClock.advanceTimeByFrame()
    }

    /** Bounds of everything drawn over the page (sampled in the empty top-left corner). */
    private fun PixelMap.trackBounds(): Rect {
        val page = this[0, 0]
        var left = width
        var top = height
        var right = -1
        var bottom = -1
        for (y in 0 until height) {
            for (x in 0 until width) {
                val c = this[x, y]
                if (abs(c.red - page.red) + abs(c.green - page.green) + abs(c.blue - page.blue) > 0.03f) {
                    left = minOf(left, x)
                    top = minOf(top, y)
                    right = maxOf(right, x)
                    bottom = maxOf(bottom, y)
                }
            }
        }
        assertTrue("nothing drawn over the page", right >= left && bottom >= top)
        return Rect(left.toFloat(), top.toFloat(), right + 1f, bottom + 1f)
    }

    /** Centre of the white thumb, the only near-white pixels of the control. */
    private fun PixelMap.thumbCentre(): Offset {
        val xs = mutableListOf<Float>()
        val ys = mutableListOf<Float>()
        for (y in 0 until height) {
            for (x in 0 until width) {
                val c = this[x, y]
                if (c.red > 0.9f && c.green > 0.9f && c.blue > 0.9f) {
                    xs += x + 0.5f
                    ys += y + 0.5f
                }
            }
        }
        assertTrue("visible white thumb", xs.isNotEmpty())
        // A 24 dp disc covers ~ 450 px.
        assertTrue("thumb size ${xs.size}", xs.size in 380..480)
        return Offset(xs.average().toFloat(), ys.average().toFloat())
    }
}
