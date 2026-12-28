package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MotionPolicyComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(effectContext = durationScale))

    private var pressed by mutableStateOf(false)
    private var visible by mutableStateOf(true)
    private lateinit var pressScale: State<Float>
    private var label by mutableStateOf("first")
    private var replacement: State<Float>? = null

    @Test
    fun zoomProgressUsesTheMediumPaceAndReachesTheTarget() {
        compose.mainClock.autoAdvance = false
        val fractions = mutableListOf<Float>()
        compose.setContent {
            LaunchedEffect(Unit) { animateZoomProgress { fractions += it } }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong() / 2)
        compose.runOnIdle {
            assertEquals(0f, fractions.first())
            assertTrue(fractions.last() in 0f..1f && fractions.last() != 1f)
        }
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong() / 2)
        compose.runOnIdle {
            assertEquals(1f, fractions.last())
            assertTrue(fractions.zipWithNext().all { (before, after) -> before <= after })
        }
    }

    @Test
    fun defaultPolicyAppliesTheTargetOnTheFirstFrame() {
        showPress(providePolicy = false)
        commit { pressed = true }
        assertEquals(MotionTokens.PressedScale, scale())

        commit { pressed = false }
        assertEquals(1f, scale())
    }

    @Test
    fun initialZeroScaleTakesPrecedenceOverTheHostFallback() {
        durationScale.scaleFactor = 0f
        showPress(platformScale = 1f)
        commit { pressed = true }
        assertEquals(MotionTokens.PressedScale, scale())
    }

    @Test
    fun changingScaleToZeroFinishesAnActivePress() {
        showPress()
        startPress()
        compose.mainClock.advanceTimeBy(48)
        assertPressInProgress()

        commit { durationScale.scaleFactor = 0f }
        assertEquals(MotionTokens.PressedScale, scale())
    }

    @Test
    fun positiveScaleSlowsThePressAndReleaseOnce() {
        durationScale.scaleFactor = 2f
        showPress(platformScale = 0f)
        startPress()
        compose.mainClock.advanceTimeBy(128)
        assertPressInProgress()
        compose.mainClock.advanceTimeBy(96)
        assertPressInProgress()
        compose.mainClock.advanceTimeByFrame()
        assertEquals(MotionTokens.PressedScale, scale())

        changePress(false)
        compose.mainClock.advanceTimeBy(224)
        assertPressInProgress()
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1f, scale())
    }

    @Test
    fun becomingInvisibleFinishesAnActivePressAndStopsAnimationUpdates() {
        showPress()
        startPress()
        compose.mainClock.advanceTimeBy(48)
        assertPressInProgress()
        val running = compose.runOnIdle { pressScale }

        commit { visible = false }
        assertEquals(MotionTokens.PressedScale, scale())
        val lastAnimatedScale = compose.runOnIdle { running.value }

        commit { pressed = false }
        assertEquals(1f, scale())
        compose.mainClock.advanceTimeBy(240)
        assertEquals(1f, scale())
        assertEquals(lastAnimatedScale, compose.runOnIdle { running.value })
    }

    @Test
    fun replacementAndHostedWrapperLandWhenScaleDrops() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible, platformScale = 1f) {
                ObserveReplacement(label)
                Box(Modifier.size(120.dp, 60.dp).background(Color.White).testTag("host")) {
                    // The tag sits outside the layer, so its bounds show layout only.
                    Column(Modifier.padding(top = 8.dp).testTag("replacement").hostedContentReplacement(label)) {
                        Box(Modifier.size(60.dp, 10.dp).background(Color.Black))
                        Text(label, color = Color.Black)
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        assertNull(observed()) // The first composition draws at its own place.
        val rest = blockTop()
        val bounds = bounds()

        commit { label = "second" }
        compose.onNodeWithText("first").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(32)
        assertTrue(inFlight(observed()))
        assertTrue(blockTop() > rest)
        compose.onNodeWithText("second").assertExists()
        assertEquals(bounds, bounds())

        // Removing the motion lands a running replacement on the committing frame.
        commit { durationScale.scaleFactor = 0f }
        assertNull(observed())
        assertEquals(rest, blockTop())
        assertEquals(bounds, bounds())
        compose.onNodeWithText("second").assertExists()

        // The same content does not enter again once the motion returns...
        commit { durationScale.scaleFactor = 1f }
        assertNull(observed())
        assertEquals(rest, blockTop())

        // ...and a second change lands at once while the first is still running.
        commit { label = "third" }
        compose.mainClock.advanceTimeBy(32)
        assertTrue(inFlight(observed()))
        assertTrue(blockTop() > rest)
        commit { label = "fourth" }
        compose.onNodeWithText("third").assertDoesNotExist()
        assertNull(observed())
        assertEquals(rest, blockTop())
        assertEquals(bounds, bounds())
        compose.onNodeWithText("fourth").assertExists()
    }

    @Composable
    private fun ObserveReplacement(contentKey: Any?) {
        val progress = rememberReplacementProgress(contentKey)
        SideEffect { replacement = progress }
    }

    private fun inFlight(progress: State<Float>?): Boolean = progress != null && progress.value > 0f && progress.value < 1f

    private fun observed(): State<Float>? = compose.runOnIdle { replacement }

    /** The first dark row of the block, which the replacement shifts down while it runs. */
    private fun blockTop(): Int {
        val image = compose.onNodeWithTag("host").captureToImage().toPixelMap()
        return (0 until image.height).first { image[30, it].red < 0.5f }
    }

    private fun bounds() = compose.onNodeWithTag("replacement").fetchSemanticsNode().boundsInRoot

    private fun showPress(providePolicy: Boolean = true, platformScale: Float = 1f) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            if (providePolicy) {
                ProvideAlphaMotion(visible, platformScale) { ObservePressScale() }
            } else {
                ObservePressScale()
            }
        }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1f, scale())
    }

    @Composable
    private fun ObservePressScale() {
        val state = rememberPressScale(pressed, enabled = true)
        SideEffect { pressScale = state }
    }

    private fun startPress() = changePress(true)

    private fun changePress(pressed: Boolean) {
        commit { this.pressed = pressed }
        compose.mainClock.advanceTimeByFrame() // Start animation play time at zero.
    }

    private fun commit(change: () -> Unit) {
        compose.runOnIdle {
            change()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun scale(): Float = compose.runOnIdle { pressScale.value }

    private fun assertPressInProgress() {
        val current = scale()
        assertTrue("Expected an intermediate scale, got $current", current > MotionTokens.PressedScale && current < 1f)
    }
}
