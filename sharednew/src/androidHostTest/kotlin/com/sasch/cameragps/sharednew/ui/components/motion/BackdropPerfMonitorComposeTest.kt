package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropPerfPolicy.Reason
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropPerfPolicy.Tier
import kotlinx.coroutines.awaitCancellation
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
class BackdropPerfMonitorComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }
    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(effectContext = durationScale))

    private val source = FakeSource()
    private val changes = mutableListOf<BackdropPerfPolicy.Change>()
    private val clock = BackdropClock(withFrame = { awaitCancellation() }).apply {
        setForeground(true)
        setFocused(true)
    }
    private val monitor = BackdropPerfMonitor(clock, lowRam = false, { compose.mainClock.currentTime }) { change, _, _ ->
        changes += change
    }
    private val bad = BackdropPerfPolicy.Window(72, 1.2f, 0.1)
    private val good = BackdropPerfPolicy.Window(72, 0.75f, 0.0)
    private var resident by mutableStateOf(false)
    private var mounted by mutableStateOf(true)

    @Test
    fun residentAndUnmountedWindowsHaveNoListenerAndLateReportsAreIgnored() {
        resident = true
        show()
        compose.runOnIdle {
            assertFalse(clock.playback.value.running)
            assertEquals(0, source.sessions.size)
        }

        commit { resident = false }
        lateinit var old: FakeSource.Session
        compose.runOnIdle {
            old = source.sessions.single()
            assertTrue(old.active)
            clock.allow("power_saver", false)
            assertFalse(old.active)
        }

        commit { clock.allow("power_saver", true) }
        compose.runOnIdle {
            assertTrue(source.sessions.last().active)
            repeat(2) { old.emit(bad) }
            assertEquals(20, clock.playback.value.fpsCap)
            assertTrue(changes.isEmpty())
        }
        commit { resident = true }
        compose.runOnIdle {
            assertEquals(2, source.sessions.size)
            assertTrue(source.sessions.none { it.active })
        }
        commit { resident = false }
        compose.runOnIdle { assertTrue(source.sessions.last().active) }
        commit { mounted = false }
        compose.runOnIdle { assertTrue(source.sessions.none { it.active }) }
    }

    @Test
    fun initialZeroAnimationScaleDoesNotRegisterAListener() {
        durationScale.scaleFactor = 0f
        show()
        compose.runOnIdle {
            assertFalse(clock.playback.value.running)
            assertEquals(0, source.sessions.size)
        }

        commit { durationScale.scaleFactor = 1f }
        compose.runOnIdle { assertTrue(source.sessions.single().active) }
        commit { durationScale.scaleFactor = 0f }
        compose.runOnIdle { assertFalse(source.sessions.single().active) }
    }

    @Test
    fun windowReportsDegradeThenRecoverAndResidentTimeDoesNotCountTowardRetry() {
        show()
        freeze()
        compose.mainClock.advanceTimeBy(60_000)
        commit { resident = true }
        compose.mainClock.advanceTimeBy(120_000)
        compose.runOnIdle {
            assertEquals(0, clock.playback.value.fpsCap)
            assertEquals(2, source.sessions.size)
        }
        commit { resident = false }
        compose.mainClock.advanceTimeBy(59_000)
        assertCap(0)
        compose.mainClock.advanceTimeBy(2_000)
        assertCap(12)
        compose.runOnIdle { assertEquals(18_000L, source.sessions.last().limitMillis) }

        report(good, 7_000)
        report(good)
        compose.runOnIdle {
            assertEquals(Reason.RetryOk, changes.last().reason)
            assertEquals(null, source.sessions.last().limitMillis)
        }
        repeat(3) { report(good, 7_000) }
        assertCap(20)
        compose.runOnIdle {
            assertEquals(listOf(Tier.Reduced, Tier.Frozen, Tier.Trial, Tier.Reduced, Tier.Full), changes.map { it.to })
            assertEquals(1, source.sessions.count { it.active })
        }
    }

    @Test
    fun aPausedTrialResumesWithRemainingEvidenceTimeAndCanExpireOnAnIncompleteWindow() {
        show()
        freeze()
        compose.mainClock.advanceTimeBy(120_100)
        assertCap(12)
        compose.mainClock.advanceTimeBy(4_000)
        commit { resident = true }
        compose.mainClock.advanceTimeBy(50_000)
        commit { resident = false }

        compose.runOnIdle {
            val resumed = source.sessions.last()
            assertTrue(resumed.active)
            assertTrue(resumed.limitMillis!! in 14_800L..15_200L)
            resumed.emit(good)
            resumed.emit(bad.copy(reliable = false), endOfTrial = true)
            assertEquals(0, clock.playback.value.fpsCap)
            assertEquals(Reason.RetryFailed, changes.last().reason)
        }

        val registrations = compose.runOnIdle { source.sessions.size }
        compose.mainClock.advanceTimeBy(240_000)
        compose.runOnIdle {
            assertEquals(0, clock.playback.value.fpsCap)
            assertEquals(registrations, source.sessions.size)
        }
    }

    @Test
    fun aNewForegroundReevaluatesTheFrozenTierWhenPlaybackCanResume() {
        show()
        freeze()
        commit {
            clock.setForeground(false)
            monitor.markBackground()
            resident = true
        }
        commit { clock.setForeground(true) }
        compose.runOnIdle {
            assertEquals(0, clock.playback.value.fpsCap)
            assertEquals(2, changes.size)
            assertTrue(source.sessions.none { it.active })
        }
        commit { resident = false }
        compose.runOnIdle {
            assertEquals(20, clock.playback.value.fpsCap)
            assertEquals(Reason.NewForeground, changes.last().reason)
            assertTrue(source.sessions.last().active)
        }
    }

    private fun show() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                ProvideBackdropMotion(clock) {
                    if (resident) BackdropPause(BackdropPauseReason.Viewer)
                    if (mounted) BindBackdropFrameMetrics(monitor, source)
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

    private fun freeze() {
        report(bad, 7_000)
        report(bad)
        assertCap(12)
        report(bad, 7_000)
        report(bad)
        assertCap(0)
        compose.runOnIdle { assertTrue(source.sessions.none { it.active }) }
    }

    private fun report(window: BackdropPerfPolicy.Window, elapsedMillis: Long = 6_000) {
        compose.mainClock.advanceTimeBy(elapsedMillis)
        compose.runOnIdle {
            val session = source.sessions.last()
            assertTrue(session.active)
            session.emit(window)
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun assertCap(expected: Int) {
        compose.runOnIdle { assertEquals(expected, clock.playback.value.fpsCap) }
    }

    private class FakeSource : BackdropFrameSource {
        val sessions = mutableListOf<Session>()

        override fun currentBudget() = BackdropFrameBudget.fromRefreshRate(60f)

        override fun start(samplingLimitMillis: Long?, onWindow: (BackdropFrameReport) -> Unit): AutoCloseable {
            val session = Session(samplingLimitMillis, currentBudget(), onWindow)
            sessions += session
            return AutoCloseable {
                check(session.active)
                session.active = false
            }
        }

        class Session(
            val limitMillis: Long?,
            private val budget: BackdropFrameBudget,
            private val onWindow: (BackdropFrameReport) -> Unit,
        ) {
            var active = true

            fun emit(window: BackdropPerfPolicy.Window, endOfTrial: Boolean = false) {
                onWindow(BackdropFrameReport(window, budget, endOfTrial))
            }
        }
    }
}
