package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
class BackdropMotionComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }
    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(effectContext = durationScale))

    private var resident by mutableStateOf(false)
    private var requests = 0
    private var frames = 0
    private var lastFrameNanos = 0L
    private var pageCompositions = 0
    private val clock = BackdropClock(
        // Keep pacing deterministic with the Compose test clock's manual frame advances.
        monotonicNanos = { compose.mainClock.currentTime * 100_000_000L },
        withFrame = { draw ->
            requests++
            withFrameNanos { time ->
                frames++
                lastFrameNanos = time * 10
                draw(lastFrameNanos)
            }
        },
    ).apply {
        setForeground(true)
        setFocused(true)
    }

    @Test
    fun firstCompositionOfAResidentPageNeverRequestsFrames() {
        resident = true
        show()
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle {
            assertEquals(setOf("viewer"), clock.playback.value.pausedBy)
            assertEquals(0, requests)
            assertEquals(0, frames)
            assertEquals(0.0, clock.phase.value, 0.0)
        }

        commit { resident = false }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle {
            assertTrue(clock.playback.value.pausedBy.isEmpty())
            assertTrue(frames > 1)
            assertTrue(clock.phase.value > 0)
        }
    }

    @Test
    fun defaultBackgroundRedrawsWithoutRecompositionAndFreezesWhileResident() {
        show()
        compose.mainClock.advanceTimeByFrame()
        val first = backdropPixels()
        val compositions = compose.runOnIdle { pageCompositions }

        compose.mainClock.advanceTimeBy(160)
        val moving = backdropPixels()
        assertFalse(first.contentEquals(moving))
        compose.runOnIdle { assertEquals(compositions, pageCompositions) }

        commit { resident = true }
        val frozen = backdropPixels()
        val counts = compose.runOnIdle { Triple(requests, frames, clock.phase.value) }
        compose.mainClock.advanceTimeBy(500)
        assertTrue(frozen.contentEquals(backdropPixels()))
        compose.runOnIdle { assertEquals(counts, Triple(requests, frames, clock.phase.value)) }
    }

    @Test
    fun platformZeroScaleStopsAndWakesWithoutPollingFrames() {
        durationScale.scaleFactor = 0f
        show()
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle {
            assertEquals(setOf("animator_scale"), clock.playback.value.deniedBy)
            assertEquals(0, requests)
        }

        commit { durationScale.scaleFactor = 2f }
        compose.mainClock.advanceTimeBy(160)
        compose.runOnIdle { assertTrue(clock.phase.value > 0) }

        commit { durationScale.scaleFactor = 0f }
        val held = compose.runOnIdle { Triple(requests, frames, clock.phase.value) }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle { assertEquals(held, Triple(requests, frames, clock.phase.value)) }
    }

    @Test
    fun positiveScaleChangesThePhaseRateWithoutRestartingTheLoop() {
        show()
        compose.mainClock.advanceTimeBy(160)
        val (startTime, startPhase) = compose.runOnIdle { lastFrameNanos to clock.phase.value }
        compose.mainClock.advanceTimeBy(160)
        val (normalTime, normalPhase) = compose.runOnIdle { lastFrameNanos to clock.phase.value }
        compose.runOnIdle { durationScale.scaleFactor = 2f }
        compose.mainClock.advanceTimeBy(160)
        val (slowTime, slowPhase) = compose.runOnIdle { lastFrameNanos to clock.phase.value }

        assertTrue(normalPhase > startPhase && slowPhase > normalPhase)
        val normalRate = (normalPhase - startPhase) / (normalTime - startTime)
        val slowRate = (slowPhase - normalPhase) / (slowTime - normalTime)
        assertEquals(normalRate / 2, slowRate, normalRate * 1e-6)
    }

    @Test
    fun stopAndResumeInOneCompositionFrameRestartsTheCancelledLoop() {
        show()
        compose.mainClock.advanceTimeBy(160)
        val held = compose.runOnIdle { clock.phase.value }
        assertTrue(held > 0)

        commit {
            clock.pause(BackdropPauseReason.Viewer)
            clock.resume(BackdropPauseReason.Viewer)
        }
        compose.mainClock.advanceTimeBy(160)
        compose.runOnIdle { assertTrue(clock.phase.value > held) }
    }

    @Test
    fun nullProviderAndPauseHaveNoClockAndDrawTheStaticPhase() {
        resident = true
        show(clock = null)
        val first = backdropPixels()
        compose.mainClock.advanceTimeBy(500)

        assertTrue(first.contentEquals(backdropPixels()))
        compose.runOnIdle {
            assertEquals(0, requests)
            assertEquals(0, frames)
        }
    }

    private fun show(clock: BackdropClock? = this.clock) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CameraGpsTheme(darkTheme = false) {
                ProvideAlphaMotion(visible = true, platformScale = 1f) {
                    ProvideBackdropMotion(clock) {
                        if (clock == null) {
                            assertNull(LocalBackdropClock.current)
                            assertNull(LocalBackdropPhase.current)
                        }
                        if (resident) BackdropPause(BackdropPauseReason.Viewer)
                        GlassBackground(Modifier.testTag("backdrop"), contentIsBackdropSource = false) {
                            SideEffect { pageCompositions++ }
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun commit(change: () -> Unit) {
        compose.runOnIdle {
            change()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun backdropPixels(): IntArray {
        val pixels = compose.onNodeWithTag("backdrop").captureToImage().toPixelMap()
        return IntArray(pixels.width * pixels.height) { index -> pixels.buffer[index] }
    }
}
