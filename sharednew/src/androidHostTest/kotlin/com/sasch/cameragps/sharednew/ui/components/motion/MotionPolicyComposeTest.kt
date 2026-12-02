package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MotionPolicyComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule val compose = createComposeRule(effectContext = durationScale)

    private var pressed by mutableStateOf(false)
    private var visible by mutableStateOf(true)
    private lateinit var pressScale: State<Float>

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
