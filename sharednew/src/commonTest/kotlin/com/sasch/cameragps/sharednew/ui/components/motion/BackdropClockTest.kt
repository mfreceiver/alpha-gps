package com.sasch.cameragps.sharednew.ui.components.motion

import com.sasch.cameragps.sharednew.ui.theme.BackdropMotion

import kotlin.test.Test
import kotlin.math.ceil
import kotlin.math.roundToLong
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class BackdropClockTest {
    @Test
    fun startsAtZeroWithoutRequestingFramesUntilForegroundAndFocused() = runTest {
        val rig = Rig(this)
        rig.clock.setFocused(true)
        rig.start()
        rig.advance(3_000)

        assertFalse(rig.clock.playback.value.running)
        assertEquals(0, rig.requests)
        assertEquals(0.0, rig.clock.phase.value)
    }

    @Test
    fun frameCapsBoundRequestsAndPhaseUsesElapsedFrameTime() = runTest {
        for (limit in listOf(20, 12)) {
            val rig = Rig(this)
            rig.clock.setLowRam(limit == 12)
            rig.enable()
            val loop = rig.start()
            rig.advance(3_000)

            assertEquals(limit, rig.clock.playback.value.fpsCap)
            assertTrue(rig.requests in limit * 3..limit * 3 + 1)
            assertEquals(rig.requests, rig.frames.size)
            // Frames land on the panel grid, so a step may be a nanosecond under the nominal interval.
            val minimumInterval = 1_000_000_000L / limit
            assertTrue(rig.frames.zipWithNext().all { (first, second) -> second - first >= minimumInterval })
            assertEquals((rig.frames.last() - rig.frames.first()) / (BackdropMotion.PeriodSeconds * 1e9), rig.clock.phase.value, 1e-12)
            loop.cancel()
            runCurrent()
        }
    }

    @Test
    fun residencyCancelsAnAlreadyRequestedFrameAndKeepsTheLastPhase() = runTest {
        val rig = Rig(this, frameWaitMillis = 10)
        rig.enable()
        val loop = rig.start()
        rig.advance(123)
        assertEquals(3, rig.requests)
        assertEquals(2, rig.frames.size)
        val held = rig.clock.phase.value
        assertTrue(held > 0)

        rig.clock.pause(BackdropPauseReason.Viewer)
        rig.clock.pause(BackdropPauseReason.Viewer)
        assertEquals(setOf("viewer"), rig.clock.playback.value.pausedBy)
        rig.advance(3_000)
        assertTrue(loop.isCompleted)
        assertEquals(3, rig.requests)
        assertEquals(2, rig.frames.size)
        assertEquals(held, rig.clock.phase.value)

        rig.clock.resume(BackdropPauseReason.Viewer)
        assertFalse(rig.clock.playback.value.running)
        rig.start()
        rig.advance(200)
        assertEquals(3, rig.requests)

        rig.clock.resume(BackdropPauseReason.Viewer)
        rig.start()
        rig.advance(10)
        assertEquals(held, rig.clock.phase.value)
        rig.advance(70)
        // The first frame after a restart only re-anchors; the next one advances by its measured time.
        assertEquals(4, rig.frames.size)
        assertEquals(held + (rig.frames[3] - rig.frames[2]) / (BackdropMotion.PeriodSeconds * 1e9), rig.clock.phase.value, 1e-12)
    }

    @Test
    fun nestedLocksStopUntilBothHandlesClose() = runTest {
        val rig = Rig(this)
        rig.enable()
        rig.start()
        rig.advance(100)
        val held = rig.clock.phase.value
        val requests = rig.requests

        val outer = rig.clock.lockPhase()
        val inner = rig.clock.lockPhase()
        rig.advance(250)
        outer.close()
        outer.close()
        assertTrue(rig.clock.playback.value.locked)
        rig.start()
        rig.advance(250)
        assertEquals(requests, rig.requests)
        assertEquals(held, rig.clock.phase.value)

        inner.close()
        assertFalse(rig.clock.playback.value.locked)
        rig.start()
        rig.advance(50)
        assertEquals(held + 0.05 / BackdropMotion.PeriodSeconds, rig.clock.phase.value, 1e-12)
    }

    @Test
    fun eachForegroundFocusAndPermissionGateIndependentlyStopsAndResumes() = runTest {
        val rig = Rig(this)
        rig.enable()
        rig.start()
        rig.advance(100)

        val gates = listOf<(Boolean) -> Unit>(
            rig.clock::setForeground,
            rig.clock::setFocused,
            { rig.clock.allow("user", it) },
            { rig.clock.allow("power_saver", it) },
        )
        for (gate in gates) {
            val held = rig.clock.phase.value
            val requests = rig.requests
            gate(false)
            assertFalse(rig.clock.playback.value.running)
            rig.advance(500)
            assertEquals(requests, rig.requests)
            assertEquals(held, rig.clock.phase.value)

            gate(true)
            assertTrue(rig.clock.playback.value.running)
            rig.start()
            rig.advance(50)
            assertEquals(held + 0.05 / BackdropMotion.PeriodSeconds, rig.clock.phase.value, 1e-12)
        }
    }

    @Test
    fun changingScaleSlowsThePhaseAndZeroStopsIt() = runTest {
        val rig = Rig(this)
        rig.enable()
        rig.start()
        rig.advance(100)
        val normal = rig.clock.phase.value
        rig.scale = 2f
        rig.advance(100)
        val slowed = rig.clock.phase.value
        assertEquals(normal / 2, slowed - normal, 1e-12)

        rig.scale = 0f
        rig.advance(50)
        assertEquals(setOf("animator_scale"), rig.clock.playback.value.deniedBy)
        val requests = rig.requests
        rig.advance(1_000)
        assertEquals(requests, rig.requests)
        assertEquals(slowed, rig.clock.phase.value)

        rig.scale = 1f
        rig.clock.allow("animator_scale", true)
        rig.start()
        rig.advance(50)
        assertEquals(slowed + 0.05 / BackdropMotion.PeriodSeconds, rig.clock.phase.value, 1e-12)
    }

    @Test
    fun startingAtZeroScaleDoesNotRequestAFrame() = runTest {
        val rig = Rig(this)
        rig.enable()
        rig.scale = 0f
        rig.start()
        rig.advance(1_000)

        assertEquals(0, rig.requests)
        assertEquals(0.0, rig.clock.phase.value)
        assertFalse(rig.clock.playback.value.running)
    }

    @Test
    fun explicitCapCanFreezeAndResumeAtTwelveFps() = runTest {
        val rig = Rig(this)
        rig.enable()
        rig.start()
        rig.advance(100)
        val held = rig.clock.phase.value
        val requests = rig.requests

        rig.clock.setCap(0)
        assertEquals(0, rig.clock.playback.value.fpsCap)
        assertFalse(rig.clock.playback.value.running)
        rig.advance(3_000)
        assertEquals(requests, rig.requests)
        assertEquals(held, rig.clock.phase.value)

        rig.clock.setCap(12)
        rig.start()
        rig.advance(3_000)
        assertEquals(12, rig.clock.playback.value.fpsCap)
        assertTrue(rig.requests - requests in 36..37)
    }

    @Test
    fun aPanelFasterThanNominalKeepsTheCap() = runTest {
        // 62.5 Hz: three frames take 48 ms and five take 80 ms, both just under the nominal interval.
        for (limit in listOf(20, 12)) {
            val rig = Rig(this, panelHz = 62.5)
            rig.clock.setLowRam(limit == 12)
            rig.enable()
            val loop = rig.start()
            rig.advance(3_000)

            assertTrue(rig.frames.size >= limit * 3 - 1, "cap $limit published ${rig.frames.size} frames")
            assertEquals(rig.frames.size, rig.requests, "cap $limit wasted a wakeup")
            loop.cancel()
            runCurrent()
        }
    }

    @Test
    fun aScaleBelowOneKeepsTheNominalPeriod() = runTest {
        val rig = Rig(this)
        rig.enable()
        rig.scale = 0.5f
        rig.start()
        rig.advance(1_000)

        assertEquals(1_000.0 / (BackdropMotion.PeriodSeconds * 1_000.0), rig.clock.phase.value, 1e-12)
    }

    @Test
    fun phaseWrapsAfterOnePeriodOfActiveSeconds() = runTest {
        val rig = Rig(this)
        rig.enable()
        rig.start()
        rig.advance(BackdropMotion.PeriodSeconds * 1_000L + 1_000)

        assertEquals(1.0 / BackdropMotion.PeriodSeconds, rig.clock.phase.value, 1e-12)
    }

    @Test
    fun playbackCallbackReportsChangesOnly() {
        val changes = mutableListOf<BackdropPlayback>()
        val clock = BackdropClock(onPlaybackChange = changes::add)
        clock.setForeground(true)
        clock.setForeground(true)
        clock.setFocused(true)
        clock.pause(BackdropPauseReason.Viewer)
        clock.pause(BackdropPauseReason.Viewer)
        clock.resume(BackdropPauseReason.Viewer)
        clock.resume(BackdropPauseReason.Viewer)

        assertEquals(listOf(false, true, false, true), changes.map { it.running })
        assertEquals(setOf("viewer"), changes[2].pausedBy)
        assertEquals(emptySet(), changes[3].pausedBy)
    }

    private class Rig(
        private val scope: TestScope,
        frameWaitMillis: Long = 0,
        /** Frames arrive on this panel's vsync grid; 120 Hz keeps the 20 and 12 fps steps exact. */
        private val panelHz: Double = 120.0,
    ) {
        var requests = 0
            private set
        var scale = 1f
        val frames = mutableListOf<Long>()

        private fun nanos() = scope.testScheduler.currentTime * 1_000_000L

        val clock = BackdropClock(
            scaleFactor = { scale },
            monotonicNanos = ::nanos,
            withFrame = { draw ->
                requests++
                delay(frameWaitMillis)
                val at = nanos()
                val period = 1e9 / panelHz
                val now = (ceil(at / period - 1e-9) * period).roundToLong()
                if (now > at) delay((now - at).nanoseconds)
                frames += now
                draw(now)
            },
        )

        fun enable() {
            clock.setForeground(true)
            clock.setFocused(true)
        }

        fun start() = scope.backgroundScope.launch { clock.runLoop() }

        fun advance(millis: Long) {
            scope.advanceTimeBy(millis)
            scope.runCurrent()
        }
    }
}
