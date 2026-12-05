package com.sasch.cameragps.sharednew.ui.components.glass

import com.sasch.cameragps.sharednew.ui.components.motion.BackdropPauseReason
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.LocalBackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The opt-in backdrop pause of an overlay entry (P2): declared at the call site with
 * [LocalOverlayBackdropPauseReason], held from registration through the exit shell and released
 * exactly once when the entry is really removed. Declarations without a reason stay side-effect
 * free, and nested overlays do not inherit the outer reason.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OverlayPauseLifetimeComposeTest {

    @get:Rule
    val compose = createComposeRule()

    private val firstClock = BackdropClock().apply {
        setForeground(true)
        setFocused(true)
    }
    private val secondClock = BackdropClock().apply {
        setForeground(true)
        setFocused(true)
    }

    private var show by mutableStateOf(true)
    private var reason by mutableStateOf<BackdropPauseReason?>(BackdropPauseReason.MoreSettings)
    private var clock by mutableStateOf(firstClock)
    private var platformScale by mutableFloatStateOf(1f)
    private var withShell by mutableStateOf(true)
    private var nested by mutableStateOf(false)
    private lateinit var host: GlassOverlayHost

    private fun pausedBy(which: BackdropClock = firstClock): Set<String> = which.playback.value.pausedBy

    private fun setContent() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalBackdropClock provides clock) {
                ProvideAlphaMotion(visible = true, platformScale = platformScale) {
                    CameraGpsTheme(darkTheme = false, glassRenderMode = GlassRenderMode.Solid) {
                        GlassBackground(contentIsBackdropSource = false) {
                            host = checkNotNull(LocalGlassOverlayHost.current)
                            if (show) {
                                CompositionLocalProvider(LocalOverlayBackdropPauseReason provides reason) {
                                    GlassOverlay(host) { entry ->
                                        if (withShell) {
                                            OverlayPanel(entry, RectangleShape) { modifier ->
                                                Box(modifier.size(120.dp, 60.dp))
                                            }
                                        } else {
                                            Text("no shell")
                                        }
                                        if (nested) {
                                            GlassOverlay(host) { inner ->
                                                OverlayPanel(inner, RectangleShape) { modifier ->
                                                    Box(modifier.size(80.dp, 40.dp))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        frame()
    }

    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun advance(millis: Long) {
        // A state write needs one frame to recompose and another to run the disposal effects;
        // the clock's own time is then added on top.
        frame()
        compose.mainClock.advanceTimeBy(millis)
        compose.waitForIdle()
    }

    private fun commit(change: () -> Unit) {
        compose.runOnIdle {
            change()
            Snapshot.sendApplyNotifications()
        }
        frame()
    }

    @Test
    fun declarationsWithoutAReasonLeaveTheBackdropAlone() {
        reason = null
        setContent()
        advance(400)
        assertTrue(pausedBy().isEmpty())
        assertEquals(OverlayPhase.Showing, host.entries.single().phase)
    }

    @Test
    fun theReasonIsHeldThroughTheExitShellAndReleasedAtRemoval() {
        setContent()
        advance(400)
        assertEquals(setOf("more_settings"), pausedBy())

        commit { show = false }
        assertEquals(OverlayPhase.Exiting, host.entries.single().phase)
        assertTrue("the exiting shell keeps the page still", "more_settings" in pausedBy())

        advance(200)
        assertTrue(host.entries.isEmpty())
        assertTrue("the last release happens at removal", pausedBy().isEmpty())
    }

    @Test
    fun zeroMotionScaleStillReleasesAtOnce() {
        platformScale = 0f
        setContent()
        advance(400)
        assertEquals(setOf("more_settings"), pausedBy())

        commit { show = false }
        advance(200)
        assertTrue(host.entries.isEmpty())
        assertTrue(pausedBy().isEmpty())
    }

    @Test
    fun anOverlayWithoutAShellReleasesImmediately() {
        withShell = false
        setContent()
        advance(400)
        assertEquals(setOf("more_settings"), pausedBy())

        commit { show = false }
        assertTrue(host.entries.isEmpty())
        assertTrue(pausedBy().isEmpty())
    }

    @Test
    fun aNestedOverlayDoesNotInheritTheOuterReason() {
        nested = true
        setContent()
        advance(400)
        assertEquals(2, host.entries.size)
        assertEquals(setOf("more_settings"), pausedBy())

        commit { nested = false }
        advance(200)
        assertEquals(1, host.entries.size)
        assertEquals(setOf("more_settings"), pausedBy())
    }

    @Test
    fun changingTheReasonBalancesTheOldOne() {
        setContent()
        advance(400)
        assertEquals(setOf("more_settings"), pausedBy())

        commit { reason = BackdropPauseReason.Viewer }
        assertEquals(setOf("viewer"), pausedBy())
    }

    @Test
    fun changingTheClockBalancesTheOldOne() {
        setContent()
        advance(400)
        assertEquals(setOf("more_settings"), pausedBy(firstClock))

        commit { clock = secondClock }
        assertTrue(pausedBy(firstClock).isEmpty())
        assertEquals(setOf("more_settings"), pausedBy(secondClock))
    }

    @Test
    fun reshowingAnExitingEntryDoesNotDoubleCount() {
        setContent()
        advance(400)
        assertEquals(setOf("more_settings"), pausedBy())

        commit { show = false }
        assertEquals(OverlayPhase.Exiting, host.entries.single().phase)

        commit { show = true }
        assertEquals(OverlayPhase.Showing, host.entries.single().phase)
        assertEquals(setOf("more_settings"), pausedBy())

        commit { show = false }
        advance(200)
        assertTrue(host.entries.isEmpty())
        assertTrue("a doubled ticket would leave the reason behind", pausedBy().isEmpty())
    }

    @Test
    fun disposingTheHostReleasesTheTicket() {
        setContent()
        advance(400)
        assertEquals(setOf("more_settings"), pausedBy())

        commit { show = false }
        compose.runOnIdle { host.dispose() }
        frame()
        assertTrue(pausedBy().isEmpty())
    }
}
