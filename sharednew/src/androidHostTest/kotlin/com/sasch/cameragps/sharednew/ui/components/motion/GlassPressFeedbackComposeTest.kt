package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w320dp-h480dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlassPressFeedbackComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(effectContext = durationScale))

    @Test
    fun pureHelpersMatchHighlightAlphaRadiusAndClampedCenterGeometry() {
        assertEquals(0.085f, pressHighlightPeakAlpha(darkTheme = false, viewer = false), 0.0001f)
        assertEquals(0.055f, pressHighlightPeakAlpha(darkTheme = true, viewer = false), 0.0001f)
        assertEquals(0.035f, pressHighlightPeakAlpha(darkTheme = false, viewer = true), 0.0001f)
        assertEquals(0.035f, pressHighlightPeakAlpha(darkTheme = true, viewer = true), 0.0001f)

        val rect = Size(200f, 80f)
        assertEquals(52f, pressHighlightRadius(rect), 0.001f)

        assertEquals(Offset.Zero, normalizedPressOffset(null, rect))
        assertEquals(Offset.Zero, normalizedPressOffset(Offset.Unspecified, rect))
        assertEquals(Offset(100f, 40f), pressHighlightCenter(rect, null, maxOffsetPx = 4f))

        val cornerOffset = normalizedPressOffset(Offset(0f, 0f), rect)
        assertTrue("Expected corner offset length <= 1, got ${cornerOffset.getDistance()}", cornerOffset.getDistance() <= 1.0001f)
        assertTrue(cornerOffset.x < 0f && cornerOffset.y < 0f)

        val rightEdge = pressHighlightCenter(rect, Offset(200f, 40f), maxOffsetPx = 4f)
        assertEquals(Offset(104f, 40f), rightEdge)
    }

    @Test
    fun pressReleaseAndCancelDriveDirectionalHighlightWithoutRecomposingPerFrame() {
        val interaction = MutableInteractionSource()
        var recompositions = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                CameraGpsTheme(darkTheme = false, glassRenderMode = GlassRenderMode.Solid) {
                    SideEffect { recompositions++ }
                    Box(
                        Modifier
                            .size(100.dp)
                            .background(Color(0xFF303030))
                            .glassPressFeedback(interaction, enabled = true, viewer = false)
                            .testTag("surface"),
                    )
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        val baseline = pixels()
        val initialRecompositions = recompositions

        val press = PressInteraction.Press(Offset(0f, 50f))
        commit { assertTrue(interaction.tryEmit(press)) }
        startTransition()
        compose.mainClock.advanceTimeBy(MotionTokens.ShortMs.toLong())
        val pressedMap = pixels()
        // Left side shifts brighter than right side.
        val leftDelta = pressedMap[38, 50].red - baseline[38, 50].red
        val rightDelta = pressedMap[62, 50].red - baseline[62, 50].red
        assertTrue("Expected highlight shifted toward press (left=$leftDelta, right=$rightDelta)", leftDelta > rightDelta)
        assertTrue("Expected no excessive per-frame recomposition", recompositions - initialRecompositions <= 2)

        // Release returns smoothly to baseline.
        commit { assertTrue(interaction.tryEmit(PressInteraction.Release(press))) }
        startTransition()
        compose.mainClock.advanceTimeBy(MotionTokens.ShortMs.toLong())
        assertEquals(baseline[50, 50].red, pixels()[50, 50].red, 0.004f)

        // Cancel also clears back to baseline.
        val secondPress = PressInteraction.Press(Offset(100f, 50f))
        commit { assertTrue(interaction.tryEmit(secondPress)) }
        startTransition()
        compose.mainClock.advanceTimeBy(MotionTokens.ShortMs.toLong())
        assertTrue(pixels()[50, 50].red > baseline[50, 50].red)
        commit { assertTrue(interaction.tryEmit(PressInteraction.Cancel(secondPress))) }
        startTransition()
        compose.mainClock.advanceTimeBy(MotionTokens.ShortMs.toLong())
        assertEquals(baseline[50, 50].red, pixels()[50, 50].red, 0.004f)
    }

    @Test
    fun unspecifiedPressFallsBackToCenterAndDisabledClearsImmediately() {
        val interaction = MutableInteractionSource()
        var enabled by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                CameraGpsTheme(darkTheme = true, glassRenderMode = GlassRenderMode.Solid) {
                    Box(
                        Modifier
                            .size(100.dp)
                            .background(Color(0xFF202020))
                            .glassPressFeedback(interaction, enabled = enabled, viewer = false)
                            .testTag("surface"),
                    )
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        val baseline = pixels()

        val centerPress = PressInteraction.Press(Offset.Unspecified)
        commit { assertTrue(interaction.tryEmit(centerPress)) }
        startTransition()
        compose.mainClock.advanceTimeBy(MotionTokens.ShortMs.toLong())
        val pressedMap = pixels()
        assertEquals(pressedMap[35, 50].red, pressedMap[65, 50].red, 0.005f)
        assertEquals(pressedMap[50, 35].red, pressedMap[50, 65].red, 0.005f)
        assertTrue(pressedMap[50, 50].red > baseline[50, 50].red)

        // Disabling while pressed clears immediately without waiting for animation.
        commit { enabled = false }
        assertEquals(baseline[50, 50].red, pixels()[50, 50].red, 0.004f)
    }

    @Test
    fun zeroingAnimationScaleMidPressSnapsToTargetAndKeepsClickWorking() {
        val interaction = MutableInteractionSource()
        var clicks = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                CameraGpsTheme(darkTheme = false, glassRenderMode = GlassRenderMode.Solid) {
                    Box(
                        Modifier
                            .size(100.dp)
                            .background(Color(0xFF303030))
                            .clickable(interactionSource = interaction, indication = null) { clicks++ }
                            .glassPressFeedback(interaction, enabled = true, viewer = true)
                            .testTag("surface"),
                    )
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        val baseline = pixels()

        compose.onNodeWithTag("surface").performTouchInput { down(Offset(50f, 50f)) }
        startTransition()
        compose.mainClock.advanceTimeBy(MotionTokens.ShortMs.toLong() / 2)
        val midRed = pixels()[50, 50].red
        assertTrue("Expected highlight ramping in", midRed > baseline[50, 50].red)

        commit { durationScale.scaleFactor = 0f }
        val snappedRed = pixels()[50, 50].red
        assertTrue("Expected immediate snap to viewer peak (mid=$midRed, snapped=$snappedRed)", snappedRed >= midRed)
        assertTrue(abs(snappedRed - baseline[50, 50].red) > 0.01f)

        compose.onNodeWithTag("surface").performTouchInput { up() }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1, clicks)
        assertEquals(baseline[50, 50].red, pixels()[50, 50].red, 0.004f)
    }

    private fun pixels(): PixelMap = compose.onNodeWithTag("surface").captureToImage().toPixelMap()

    private fun commit(change: () -> Unit) {
        compose.runOnIdle {
            change()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun startTransition() {
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
    }
}
