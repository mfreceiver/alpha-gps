package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MotionEnterComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(effectContext = durationScale))

    private lateinit var progress: State<Float>
    private val current: Float get() = compose.runOnIdle { progress.value }

    @Test
    fun contentOfANewCompositionRestsAtOnce() {
        showEnter(settled = false)
        compose.mainClock.advanceTimeBy(600)
        assertEquals(1f, current)
    }

    @Test
    fun lateContentEntersOverTheMediumPace() {
        showEnter(settled = true)
        assertEquals(0f, current)

        compose.mainClock.advanceTimeBy(96)
        assertTrue(current > 0f && current < 1f)

        compose.mainClock.advanceTimeBy(104)
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1f, current)
    }

    @Test
    fun defaultPolicyRestsAtOnce() {
        showEnter(settled = true, providePolicy = false)
        compose.mainClock.advanceTimeBy(600)
        assertEquals(1f, current)
    }

    @Test
    fun removedAnimationsShowTheFinalStateAtOnce() {
        durationScale.scaleFactor = 0f
        showEnter(settled = true)
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1f, current)
    }

    @Test
    fun removingAnimationsMidEntranceFinishesIt() {
        showEnter(settled = true)
        compose.mainClock.advanceTimeBy(48)
        assertTrue(current > 0f && current < 1f)

        durationScale.scaleFactor = 0f
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1f, current)
    }

    @Test
    fun aCompositionIsOnlyUnsettledWhileItsFirstFrameApplies() {
        val seen = mutableListOf<Boolean>()
        compose.setContent {
            seen += rememberCompositionSettled()
        }
        compose.mainClock.advanceTimeByFrame()

        assertFalse(seen.first())
        assertEquals(true, seen.last())
        assertTrue(seen.size >= 2)
    }

    private fun showEnter(settled: Boolean, providePolicy: Boolean = true) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val content: @Composable () -> Unit = { ObserveEnter(settled) }
            if (providePolicy) ProvideAlphaMotion(visible = true, platformScale = 1f, content) else content()
        }
        compose.mainClock.advanceTimeByFrame()
    }

    @Composable
    private fun ObserveEnter(settled: Boolean) {
        val state = rememberEnterProgress(settled)
        SideEffect { progress = state }
    }

    private fun value(): Float = compose.runOnIdle { progress.value }
}
