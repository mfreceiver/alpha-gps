package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.currentCompositionLocalContext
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
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.components.page.GlassPageScaffold
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class GlassModalDepthComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(effectContext = durationScale))

    @Test
    fun capsuleDialogActivatesDepthBlurAndReturnsToZeroOnClose() {
        var showDialog by mutableStateOf(false)
        lateinit var host: GlassOverlayHost
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                CameraGpsTheme(glassRenderMode = GlassRenderMode.Blur) {
                    CompositionLocalProvider(
                        LocalPageDepthEligible provides true,
                        LocalModalDepthBudget provides ModalDepthBudget(layerBudgetAvailable = true),
                    ) {
                        GlassBackground(Modifier.testTag("root")) {
                            host = checkNotNull(LocalGlassOverlayHost.current)
                            StripedBackdrop()
                            if (showDialog) {
                                CapsuleDialog(
                                    onDismissRequest = { showDialog = false },
                                    confirm = null,
                                    dismiss = DialogAction("Close", { showDialog = false }),
                                    title = "Depth",
                                ) {
                                    Text("Body", style = AlphaType.Body)
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        val baselineEdge = stripeEdgeContrast()

        commit { showDialog = true }
        startTransition()
        compose.runOnIdle {
            assertEquals(OverlayDepthRole.Modal, host.entries.single().depthRole)
            assertTrue(shouldShowModalDepth(host.entries, pageEligible = true, layerBudgetAvailable = true))
        }
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong())
        val blurredEdge = stripeEdgeContrast()
        assertTrue(
            "Expected modal depth to blur page stripes (baseline=$baselineEdge, blurred=$blurredEdge)",
            blurredEdge < baselineEdge * 0.85f,
        )

        commit { showDialog = false }
        compose.runOnIdle {
            assertFalse(shouldShowModalDepth(host.entries, pageEligible = true, layerBudgetAvailable = true))
        }
        startTransition()
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong() + 32L)
        compose.runOnIdle { assertTrue(host.entries.isEmpty()) }
        val restoredEdge = stripeEdgeContrast()
        assertEquals(baselineEdge, restoredEdge, 0.02f)
    }

    @Test
    fun opaqueSheetDoesNotRequestModalDepth() {
        var showSheet by mutableStateOf(false)
        lateinit var host: GlassOverlayHost
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                CameraGpsTheme(glassRenderMode = GlassRenderMode.Blur) {
                    CompositionLocalProvider(
                        LocalPageDepthEligible provides true,
                        LocalModalDepthBudget provides ModalDepthBudget(layerBudgetAvailable = true),
                    ) {
                        GlassBackground(Modifier.testTag("root")) {
                            host = checkNotNull(LocalGlassOverlayHost.current)
                            StripedBackdrop()
                            GlassBottomSheet(
                                visible = showSheet,
                                onDismissRequest = { showSheet = false },
                                title = "Details",
                                opaque = true,
                            ) {
                                Text("Opaque body", style = AlphaType.Body)
                            }
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        val baselineEdge = stripeEdgeContrast()

        commit { showSheet = true }
        startTransition()
        compose.mainClock.advanceTimeBy(MotionTokens.LongMs.toLong())
        compose.runOnIdle {
            assertEquals(OverlayDepthRole.None, host.entries.single().depthRole)
            assertFalse(shouldShowModalDepth(host.entries, pageEligible = true, layerBudgetAvailable = true))
        }
        // Opaque sheet leaves the top edge outside the scrim/sheet unblurred.
        val edgeWithSheet = stripeEdgeContrast()
        assertTrue(
            "Expected opaque sheet to keep edge sharp relative to scrim attenuation (baseline=$baselineEdge, actual=$edgeWithSheet)",
            edgeWithSheet > baselineEdge * 0.4f,
        )
    }

    @Test
    fun nonOpaqueSheetOptsIntoModalDepth() {
        var showSheet by mutableStateOf(false)
        lateinit var host: GlassOverlayHost
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                CameraGpsTheme(glassRenderMode = GlassRenderMode.Blur) {
                    CompositionLocalProvider(
                        LocalPageDepthEligible provides true,
                        LocalModalDepthBudget provides ModalDepthBudget(layerBudgetAvailable = true),
                    ) {
                        GlassBackground(Modifier.testTag("root")) {
                            host = checkNotNull(LocalGlassOverlayHost.current)
                            StripedBackdrop()
                            GlassBottomSheet(
                                visible = showSheet,
                                onDismissRequest = { showSheet = false },
                                title = "Sort",
                                opaque = false,
                            ) {
                                Text("Glass body", style = AlphaType.Body)
                            }
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        commit { showSheet = true }
        startTransition()
        compose.runOnIdle {
            assertEquals(OverlayDepthRole.Modal, host.entries.single().depthRole)
            assertTrue(shouldShowModalDepth(host.entries, pageEligible = true, layerBudgetAvailable = true))
        }
    }

    @Test
    fun disablingSystemAnimationsSnapsDepthImmediately() {
        var active by mutableStateOf(false)
        lateinit var progress: State<Float>
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                val state = rememberModalDepthProgress(active = active)
                SideEffect { progress = state }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(0f, compose.runOnIdle { progress.value }, 0.001f)

        // Animate halfway in, then turn system scale to 0 -> must snap straight to 1f.
        commit { active = true }
        startTransition()
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong() / 2)
        val midEnter = compose.runOnIdle { progress.value }
        assertTrue("Expected in-flight enter progress, got $midEnter", midEnter in 0.05f..0.95f)

        commit { durationScale.scaleFactor = 0f }
        assertEquals(1f, compose.runOnIdle { progress.value }, 0.001f)

        // Closing while scale is 0 -> must snap straight to 0f.
        commit { active = false }
        assertEquals(0f, compose.runOnIdle { progress.value }, 0.001f)

        // Re-enable animations, reopen mid-close reverses continuously from current value.
        commit { durationScale.scaleFactor = 1f }
        commit { active = true }
        startTransition()
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong())
        assertEquals(1f, compose.runOnIdle { progress.value }, 0.001f)

        commit { active = false }
        startTransition()
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong() / 2)
        val midExit = compose.runOnIdle { progress.value }
        assertTrue("Expected in-flight exit progress, got $midExit", midExit in 0.05f..0.95f)

        commit { active = true }
        // The exit gets the committing frame; reopening reverses continuously from that value.
        val atCommit = compose.runOnIdle { progress.value }
        assertTrue("Expected exit progress to remain continuous on commit ($midExit), got $atCommit", atCommit > 0f && atCommit <= midExit)
        startTransition()
        val reversed = compose.runOnIdle { progress.value }
        assertTrue("Expected reopen to rise continuously from $atCommit, got $reversed", reversed > atCommit && reversed < 1f)
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong())
        assertEquals(1f, compose.runOnIdle { progress.value }, 0.001f)
    }

    @Test
    fun pageEligibleFalseAndBudgetFlagsPreventBlurringLowerContent() {
        var showDialog by mutableStateOf(false)
        var pageEligible by mutableStateOf(false)
        var renderMode by mutableStateOf(GlassRenderMode.Blur)
        var budget by mutableStateOf(ModalDepthBudget())
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                CameraGpsTheme(glassRenderMode = renderMode) {
                    CompositionLocalProvider(
                        LocalPageDepthEligible provides pageEligible,
                        LocalModalDepthBudget provides budget,
                    ) {
                        GlassBackground(Modifier.testTag("root")) {
                            StripedBackdrop()
                            if (showDialog) {
                                CapsuleDialog(
                                    onDismissRequest = { showDialog = false },
                                    confirm = null,
                                    dismiss = DialogAction("Close", { showDialog = false }),
                                    title = "Depth",
                                ) {
                                    Text("Body", style = AlphaType.Body)
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        val baselineEdge = stripeEdgeContrast()

        commit { showDialog = true }
        startTransition()
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong())
        val ineligibleEdge = stripeEdgeContrast()
        assertTrue(
            "Expected pageEligible=false to stay unblurred (baseline=$baselineEdge, actual=$ineligibleEdge)",
            ineligibleEdge > baselineEdge * 0.4f,
        )

        // Enable pageEligible, then confirm Solid, lowRam and powerSave all keep stripes unblurred.
        commit {
            pageEligible = true
            renderMode = GlassRenderMode.Solid
        }
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong())
        val solidEdge = stripeEdgeContrast()
        assertEquals(ineligibleEdge, solidEdge, 0.02f)

        commit {
            renderMode = GlassRenderMode.Blur
            budget = ModalDepthBudget(lowRam = true)
        }
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong())
        assertEquals(ineligibleEdge, stripeEdgeContrast(), 0.02f)

        commit { budget = ModalDepthBudget(powerSave = true) }
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong())
        assertEquals(ineligibleEdge, stripeEdgeContrast(), 0.02f)
    }

    @Test
    fun pageScaffoldRegistersDepthEligibilityWhileTargetAndClearsOnDispose() {
        var showScaffold by mutableStateOf(true)
        var showDialog by mutableStateOf(false)
        var innerEligible by mutableStateOf(false)
        lateinit var host: GlassOverlayHost
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                CameraGpsTheme(glassRenderMode = GlassRenderMode.Blur) {
                    GlassBackground {
                        host = checkNotNull(LocalGlassOverlayHost.current)
                        if (showScaffold) {
                            GlassPageScaffold("Settings", onBackClick = {}) {
                                val eligible = LocalPageDepthEligible.current
                                SideEffect { innerEligible = eligible }
                                if (showDialog) {
                                    CapsuleDialog(
                                        onDismissRequest = { showDialog = false },
                                        confirm = null,
                                        dismiss = DialogAction("Close", { showDialog = false }),
                                        title = "Depth",
                                    ) {
                                        Text("Body", style = AlphaType.Body)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertTrue(innerEligible)
            assertTrue(host.hasDepthEligiblePage)
        }

        commit { showDialog = true }
        startTransition()
        compose.runOnIdle {
            val dialogEntry = host.entries.single()
            assertTrue(
                "GlassPageScaffold must register the same pageOwner used by its overlays",
                host.isPageDepthEligible(dialogEntry.pageOwner),
            )
            assertTrue(
                shouldShowModalDepth(
                    entries = host.entries,
                    pageEligible = false,
                    layerBudgetAvailable = true,
                    isPageOwnerEligible = host::isPageDepthEligible,
                ),
            )
        }

        commit { showScaffold = false }
        compose.runOnIdle {
            assertFalse(host.hasDepthEligiblePage)
            assertTrue(host.entries.isEmpty())
        }
    }

    @Test
    fun hostShowReusesExitingEntryAndSyncsDepthRole() {
        lateinit var host: GlassOverlayHost
        lateinit var locals: CompositionLocalContext
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                CameraGpsTheme(glassRenderMode = GlassRenderMode.Blur) {
                    GlassBackground {
                        host = checkNotNull(LocalGlassOverlayHost.current)
                        val currentLocals = currentCompositionLocalContext
                        SideEffect { locals = currentLocals }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()

        compose.runOnIdle {
            val key = Any()
            val first = host.show(
                key = key,
                lease = Any(),
                modal = true,
                tall = false,
                animate = true,
                scrim = Color.Transparent,
                returnFocus = null,
                locals = locals,
                content = {},
                depthRole = OverlayDepthRole.Modal,
            )
            first.shell = OverlayShell(
                androidx.compose.ui.unit.IntRect(0, 0, 100, 100),
                androidx.compose.ui.graphics.RectangleShape,
                10f,
            )
            assertTrue(shouldShowModalDepth(host.entries, pageEligible = true, layerBudgetAvailable = true))

            host.beginClose(first)
            assertFalse(shouldShowModalDepth(host.entries, pageEligible = true, layerBudgetAvailable = true))

            val reopenedOpaque = host.show(
                key = key,
                lease = Any(),
                modal = true,
                tall = false,
                animate = true,
                scrim = Color.Transparent,
                returnFocus = null,
                locals = locals,
                content = {},
                depthRole = OverlayDepthRole.None,
            )
            assertEquals(first, reopenedOpaque)
            assertEquals(OverlayPhase.Showing, reopenedOpaque.phase)
            assertEquals(OverlayDepthRole.None, reopenedOpaque.depthRole)
            assertFalse(shouldShowModalDepth(host.entries, pageEligible = true, layerBudgetAvailable = true))
        }
    }

    @androidx.compose.runtime.Composable
    private fun StripedBackdrop() {
        // High-contrast vertical stripes in the top band (above the centered dialog / bottom sheet).
        Canvas(Modifier.fillMaxSize()) {
            val stripeWidth = 8f
            var x = 0f
            var dark = true
            while (x < size.width) {
                drawRect(
                    color = if (dark) Color.Black else Color.White,
                    topLeft = Offset(x, 0f),
                    size = Size(stripeWidth, size.height),
                )
                x += stripeWidth
                dark = !dark
            }
        }
    }

    private fun stripeEdgeContrast(): Float {
        val pixels: PixelMap = compose.onNodeWithTag("root").captureToImage().toPixelMap()
        val y = 24
        var maxDelta = 0f
        for (x in 1 until pixels.width - 1) {
            val delta = abs(pixels[x, y].red - pixels[x - 1, y].red)
            if (delta > maxDelta) maxDelta = delta
        }
        return maxDelta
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
}
