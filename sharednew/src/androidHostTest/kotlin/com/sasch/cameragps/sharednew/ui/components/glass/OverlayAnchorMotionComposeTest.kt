package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.components.motion.dialogPanelMotion
import com.sasch.cameragps.sharednew.ui.components.motion.motionPress
import com.sasch.cameragps.sharednew.ui.help.SharedFaqRow
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w390dp-h700dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OverlayAnchorMotionComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(effectContext = durationScale))
    private var expanded by mutableStateOf(false)
    private lateinit var host: GlassOverlayHost
    private lateinit var probe: LayoutCoordinates

    @Test
    fun flippedPopoverUsesTheTriggerEdgeAndKeepsItForExit() {
        showPopover(placeAnchor = true)
        open()
        val entry = entry()
        val initial = compose.runOnIdle { checkNotNull(entry.shell) }
        val geometry = initial.motion
        assertEquals(1f, geometry.origin.pivotFractionY)
        assertTrue(geometry.origin.pivotFractionX > 0.8f)
        assertEquals(6f, geometry.enterOffset.y, 0.01f)
        assertEquals(4f, geometry.exitOffset.y, 0.01f)
        assertEquals(0.94f, geometry.exitScale, 0.001f)
        assertEquals(0.92f, probeScale(), 0.01f)
        val start = probePosition()

        advance(96)
        assertTrue(probeScale() in 0.92f..<1f)
        val middle = probePosition()
        advance(104)
        val final = probePosition()
        assertTrue(middle.y in final.y..<start.y)
        assertEquals(1f, probeScale(), 0.001f)
        assertEquals(initial.bounds, compose.runOnIdle { checkNotNull(entry.shell).bounds })

        commit { expanded = false }
        startTransition()
        compose.onNodeWithTag("probe").assertDoesNotExist()
        advance(96)
        assertEquals(geometry, compose.runOnIdle { checkNotNull(entry.shell).motion })
        assertTrue(compose.runOnIdle { entry.motion.progress } in 0f..<1f)
        advance(32)
        assertTrue(compose.runOnIdle { host.entries.isEmpty() })
    }

    @Test
    fun aPressedTriggerHandsItsScaleOffOnTheFirstPopoverFrame() {
        val interaction = MutableInteractionSource()
        lateinit var trigger: LayoutCoordinates
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(true, 1f) {
                CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                    GlassBackground {
                        val anchor = rememberGlassAnchor()
                        val tooltipAnchor = rememberGlassAnchor()
                        Box(
                            Modifier.glassAnchor(anchor).glassAnchor(tooltipAnchor).motionPress(interaction, enabled = true),
                        ) {
                            Box(Modifier.size(48.dp).onGloballyPositioned { trigger = it })
                        }
                        GlassPopover(expanded, { expanded = false }, anchor) { Box(probeModifier()) }
                    }
                }
            }
        }
        advance(32)
        val press = PressInteraction.Press(Offset(10f, 10f))
        commit { assertTrue(interaction.tryEmit(press)) }
        startTransition()
        advance(128)
        fun triggerScale() = compose.runOnIdle {
            val width = trigger.size.width.toFloat()
            (trigger.localToRoot(Offset(width, 0f)).x - trigger.localToRoot(Offset.Zero).x) / width
        }
        assertEquals(0.97f, triggerScale(), 0.001f)

        open()
        assertEquals(1f, triggerScale(), 0.001f)
        assertEquals(0.92f, probeScale(), 0.01f)
        commit { assertTrue(interaction.tryEmit(PressInteraction.Release(press))) }
        advance(200)
        assertEquals(1f, probeScale(), 0.001f)
        assertEquals(1f, triggerScale(), 0.001f)
    }

    @Test
    fun missingAnchorUsesTheDefaultCenteredSlide() {
        showPopover(placeAnchor = false)
        open()
        val geometry = compose.runOnIdle { checkNotNull(host.entries.single().shell).motion }
        assertEquals(TransformOrigin.Center, geometry.origin)
        assertEquals(MotionTokens.PanelShift.value, geometry.enterOffset.y, 0.01f)
        assertEquals(1f, probeScale(), 0.001f)
        val start = probePosition()
        advance(200)
        assertEquals(12f, start.y - probePosition().y, 0.01f)
    }

    @Test
    fun ordinaryAndDangerousDialogsUseTheSameCenteredEntrance() {
        compose.mainClock.autoAdvance = false
        var destructive by mutableStateOf(false)
        compose.setContent {
            ProvideAlphaMotion(true, 1f) {
                CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                    GlassBackground {
                        host = checkNotNull(LocalGlassOverlayHost.current)
                        if (expanded) CapsuleDialog(
                            onDismissRequest = { expanded = false },
                            confirm = null,
                            dismiss = null,
                            destructive = destructive,
                        ) {
                            Box(probeModifier())
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()

        repeat(2) {
            open()
            val shell = compose.runOnIdle { checkNotNull(host.entries.single().shell) }
            assertEquals(TransformOrigin.Center, shell.motion.origin)
            assertEquals(10f, shell.motion.enterOffset.y, 0.01f)
            assertEquals(0.96f, probeScale(), 0.01f)
            advance(200)
            assertEquals(1f, probeScale(), 0.001f)
            commit { expanded = false }
            startTransition()
            advance(128)
            commit { destructive = true }
        }
    }

    @Test
    fun onlyANearbyDialogAnchorProvidesAnEntryEdge() {
        val panel = IntRect(50, 50, 250, 150)
        val near = Rect(65f, 20f, 105f, 42f)
        val far = near.translate(Offset(0f, -20f))
        val nearbyMotion = dialogPanelMotion(near, panel, 10f, 12f)
        val farMotion = dialogPanelMotion(far, panel, 10f, 12f)
        assertEquals(TransformOrigin(0.175f, 0f), nearbyMotion.origin)
        assertEquals(Offset(0f, -10f), nearbyMotion.enterOffset)
        assertEquals(TransformOrigin.Center, farMotion.origin)
        assertEquals(Offset(0f, 10f), farMotion.enterOffset)
    }

    @Test
    fun removingMotionWhilePopoverIsOpeningImmediatelySettlesItsDrawLayer() {
        showPopover(placeAnchor = true)
        open()
        advance(48)
        assertTrue(probeScale() < 1f)
        commit { durationScale.scaleFactor = 0f }
        assertEquals(1f, probeScale(), 0.001f)
        val settled = probePosition()
        advance(200)
        assertEquals(settled, probePosition())
    }

    @Test
    fun faqMovesOnlyTheAnswerPixelsAndSettlesInTheSameSlot() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(true, 1f) {
                CameraGpsTheme(darkTheme = true, glassRenderMode = GlassRenderMode.Solid) {
                    Box(Modifier.size(300.dp, 240.dp).testTag("faq_canvas")) {
                        SharedFaqRow("Question", null, initiallyExpanded = false) {
                            Box(Modifier.size(100.dp, 50.dp).background(Color.Red).testTag("answer"))
                        }
                    }
                }
            }
        }
        advance(32)
        compose.onNodeWithText("Question").performClick()
        startTransition()
        val answer = compose.onNodeWithTag("answer", useUnmergedTree = true)
        val bounds = answer.fetchSemanticsNode().boundsInRoot
        assertEquals(50f, bounds.height, 0.01f)
        val canvas = compose.onNodeWithTag("faq_canvas")
        val canvasBounds = canvas.fetchSemanticsNode().boundsInRoot
        val x = (bounds.center.x - canvasBounds.left).toInt()
        val top = (bounds.top - canvasBounds.top).toInt()
        advance(48)
        val early = canvas.captureToImage().toPixelMap()
        val firstColoredRow = (0..10).firstOrNull { early[x, top + it].red > early[x, top].red + 0.03f }
        assertTrue("The answer edge should be about 4 px below its layout: $firstColoredRow", firstColoredRow in 3..4)
        advance(184)
        assertEquals(bounds, answer.fetchSemanticsNode().boundsInRoot)
        assertEquals(Color.Red, canvas.captureToImage().toPixelMap()[x, top])
    }

    private fun showPopover(placeAnchor: Boolean) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(true, 1f) {
                CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                    GlassBackground {
                        host = checkNotNull(LocalGlassOverlayHost.current)
                        val anchor = rememberGlassAnchor()
                        Box(Modifier.size(390.dp, 700.dp)) {
                            if (placeAnchor) Box(Modifier.align(Alignment.BottomEnd).size(48.dp).glassAnchor(anchor))
                        }
                        GlassPopover(expanded, { expanded = false }, anchor) { Box(probeModifier()) }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun probeModifier() = Modifier.size(40.dp).testTag("probe").onGloballyPositioned { probe = it }

    private fun probeScale() = compose.runOnIdle {
        val actual = probe.localToRoot(Offset(probe.size.width.toFloat(), 0f)).x - probe.localToRoot(Offset.Zero).x
        actual / probe.size.width
    }

    private fun probePosition() = compose.runOnIdle { probe.localToRoot(Offset.Zero) }
    private fun entry() = compose.runOnIdle { host.entries.single() }

    private fun open() {
        commit { expanded = true }
        startTransition()
    }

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

    private fun advance(millis: Long) = compose.mainClock.advanceTimeBy(millis)
}
