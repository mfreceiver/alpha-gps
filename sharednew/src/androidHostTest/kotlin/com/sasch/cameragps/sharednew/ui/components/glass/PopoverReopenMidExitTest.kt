package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A popover dismissed and reopened on another trigger while its exit is still running must seed the
 * new entrance from the new trigger: the old shell may neither stay on screen for the re-show frame
 * nor be reused as the entrance geometry.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w390dp-h844dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PopoverReopenMidExitTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(effectContext = durationScale))

    private var expanded by mutableStateOf(false)
    private var onSecondTrigger by mutableStateOf(false)
    private lateinit var host: GlassOverlayHost
    private lateinit var probe: LayoutCoordinates
    private lateinit var first: GlassAnchorState
    private lateinit var second: GlassAnchorState

    @Test
    fun reopeningOnAnotherTriggerMidExitMeasuresTheNewPanelBeforeItDraws() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(true, 1f) {
                CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                    GlassBackground {
                        host = checkNotNull(LocalGlassOverlayHost.current)
                        val firstAnchor = rememberGlassAnchor()
                        val secondAnchor = rememberGlassAnchor()
                        first = firstAnchor
                        second = secondAnchor
                        Box(Modifier.size(390.dp, 844.dp)) {
                            Box(
                                Modifier.align(Alignment.TopStart).offset(16.dp, 16.dp).size(48.dp)
                                    .glassAnchor(firstAnchor).testTag("trigger_first"),
                            )
                            Box(
                                Modifier.align(Alignment.BottomEnd).offset((-16).dp, (-16).dp).size(48.dp)
                                    .glassAnchor(secondAnchor).testTag("trigger_second"),
                            )
                        }
                        GlassPopover(expanded, { expanded = false }, if (onSecondTrigger) secondAnchor else firstAnchor) {
                            Box(Modifier.size(40.dp).testTag("probe").onGloballyPositioned { probe = it })
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()

        open()
        advance(240)
        val entry = entry()
        val firstShell = checkNotNull(compose.runOnIdle { entry.shell })
        assertTrue("first panel opens under the top-start trigger: ${firstShell.bounds}", firstShell.bounds.left < 100)
        assertTrue(probePosition().x < 100f)

        commit { expanded = false }
        startTransition()
        compose.onNodeWithTag("probe").assertDoesNotExist()
        advance(64)
        assertEquals(OverlayPhase.Exiting, compose.runOnIdle { entry.phase })
        assertEquals(firstShell, compose.runOnIdle { entry.shell })

        commit {
            onSecondTrigger = true
            expanded = true
        }
        // The re-show frame: no shell of the previous trigger may survive into the new entrance.
        assertSame(entry, entry())
        assertEquals(OverlayPhase.Showing, compose.runOnIdle { entry.phase })
        assertNull("the exit shell belongs to the previous trigger", compose.runOnIdle { entry.shell })

        frame()
        val secondShell = checkNotNull(compose.runOnIdle { entry.shell })
        assertEquals(anchorRect(second.bounds), secondShell.anchor)
        assertTrue("the panel re-measures next to the new trigger: ${secondShell.bounds}", secondShell.bounds.left > 150)
        val pivot = (second.bounds!!.center.x - secondShell.bounds.left) / secondShell.bounds.width
        assertEquals(pivot, secondShell.motion.origin.pivotFractionX, 0.02f)
        assertTrue("the new pivot differs from the first one", secondShell.motion.origin.pivotFractionX > 0.5f)

        advance(240)
        assertEquals(1f, probeScale(), 0.001f)
        val settled = probePosition()
        assertTrue("the panel settles next to the new trigger: $settled", settled.x > 150f && settled.y > 600f)
        val finalShell = checkNotNull(compose.runOnIdle { entry.shell })
        assertEquals(secondShell.bounds, finalShell.bounds)
        assertEquals(1f, finalShell.motion.origin.pivotFractionY)

        commit { expanded = false }
        advance(240)
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertTrue(host.entries.isEmpty())
            assertEquals(0, host.focusMemory.depth)
        }
    }

    private fun open() {
        commit { expanded = true }
        startTransition()
    }

    private fun entry() = compose.runOnIdle { host.entries.single() }

    private fun probeScale() = compose.runOnIdle {
        val actual = probe.localToRoot(Offset(probe.size.width.toFloat(), 0f)).x - probe.localToRoot(Offset.Zero).x
        actual / probe.size.width
    }

    private fun probePosition() = compose.runOnIdle { probe.localToRoot(Offset.Zero) }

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

    private fun frame() = compose.mainClock.advanceTimeByFrame()

    private fun advance(millis: Long) = compose.mainClock.advanceTimeBy(millis)

    private fun anchorRect(bounds: Rect?): IntRect? = bounds?.let {
        IntRect(it.left.roundToInt(), it.top.roundToInt(), it.right.roundToInt(), it.bottom.roundToInt())
    }
}
