package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import com.diamondedge.logging.FixedLogLevel
import com.diamondedge.logging.KmLogging
import com.diamondedge.logging.PlatformLogger
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MotionOverlayInterruptionTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(effectContext = durationScale))

    private var first by mutableStateOf(false)
    private var second by mutableStateOf(false)
    private var showOwner by mutableStateOf(true)
    private var showHost by mutableStateOf(true)
    private lateinit var host: GlassOverlayHost
    private var contentDisposals = 0
    private var dismissals = 0

    @Test
    fun disposingTheCallerLeavesOnlyTheShellAndHoldsTheGateUntilTheLastFrame() {
        show()
        val background = pixel()
        openFirst()
        val firstEntry = entry()

        commit { showOwner = false }
        startTransition()
        compose.mainClock.advanceTimeBy(64)
        compose.onNodeWithText("Private first content").assertDoesNotExist()
        compose.onNode(pane("First")).assertDoesNotExist()
        compose.onNodeWithTag("opener").assertDoesNotExist()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.IsTraversalGroup, true)).assertExists()
        val middle = pixel()
        assertTrue("The closing scrim is still drawn", middle != background)
        compose.runOnIdle {
            assertSame(firstEntry, host.entries.single())
            assertEquals(OverlayPhase.Exiting, firstEntry.phase)
            assertEquals(1, contentDisposals)
            assertTrue(firstEntry.motion.progress in 0f..1f && firstEntry.motion.progress < 1f)
        }

        compose.mainClock.advanceTimeBy(48)
        compose.onNodeWithTag("opener").assertDoesNotExist() // 112 ms of the 120 ms exit.
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame() // Apply the end-of-animation state to the focus tree.
        compose.onNodeWithTag("opener").assertIsFocused()
        assertEquals(background, pixel())
        compose.runOnIdle { assertTrue(host.entries.isEmpty()) }
    }

    @Test
    fun reopeningReversesFromTheCurrentProgressAndKeepsTheOriginalFocusPath() {
        show()
        openFirst()
        val original = entry()
        commit { first = false }
        startTransition()
        compose.mainClock.advanceTimeBy(48)
        val middle = compose.runOnIdle { original.motion.progress }
        assertTrue(middle > 0f && middle < 1f)

        commit { first = true }
        assertSame(original, entry())
        // The exit gets the committing frame. The new direction starts from that frame's progress.
        val atCommit = compose.runOnIdle { original.motion.progress }
        assertTrue(atCommit > 0f && atCommit <= middle)
        startTransition()
        assertEquals(atCommit, compose.runOnIdle { original.motion.progress })
        compose.onNode(pane("First")).assertIsFocused()
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong())
        compose.runOnIdle {
            assertEquals(1f, original.motion.progress)
            assertEquals(1, host.focusMemory.depth)
        }

        commit { first = false }
        startTransition()
        compose.mainClock.advanceTimeBy(MotionTokens.ShortMs.toLong())
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("opener").assertIsFocused()
    }

    @Test
    fun replacementStartsAsTheFormerShellExitsAndLateActionsCannotCloseIt() {
        show()
        openFirst()
        val former = entry()
        val lateAction = compose.runOnIdle { host.guardAction(former) { second = false } }
        commit {
            first = false
            second = true
        }
        compose.runOnIdle {
            assertEquals(OverlayPhase.Exiting, former.phase)
            val incoming = host.entries.last()
            assertEquals(OverlayPhase.Showing, incoming.phase)
            assertEquals(0f, incoming.motion.progress)
            lateAction()
            assertTrue(second)
        }
        startTransition()
        compose.onNode(pane("Second")).assertIsFocused()
        compose.onNodeWithText("Private first content").assertDoesNotExist()
        compose.onNodeWithTag("opener").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(48)
        compose.runOnIdle {
            assertTrue(former.motion.progress < 1f)
            assertTrue(host.entries.last().motion.progress > 0f)
        }

        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong())
        commit { second = false }
        startTransition()
        compose.mainClock.advanceTimeBy(MotionTokens.ShortMs.toLong())
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("opener").assertIsFocused()
    }

    @Test
    fun zeroScaleClosesWithoutAnExitAndZeroingAnExitSettlesFocus() {
        durationScale.scaleFactor = 0f
        show()
        commit { first = true }
        startTransition()
        compose.onNode(pane("First")).assertIsFocused()
        assertEquals(1f, compose.runOnIdle { host.entries.single().motion.progress })
        commit { first = false }
        startTransition()
        compose.onNodeWithTag("opener").assertIsFocused()
        compose.runOnIdle { assertTrue(host.entries.isEmpty()) }

        commit { durationScale.scaleFactor = 1f }
        openFirst()
        commit { first = false }
        startTransition()
        compose.mainClock.advanceTimeBy(48)
        commit { durationScale.scaleFactor = 0f }
        startTransition()
        compose.onNodeWithTag("opener").assertIsFocused()
        compose.runOnIdle { assertTrue(host.entries.isEmpty()) }
    }

    @Test
    fun zeroingDuringEnterKeepsOnlyTheEnteredPanel() {
        show()
        commit { first = true }
        startTransition()
        compose.mainClock.advanceTimeBy(64)
        val entered = entry()
        val middle = compose.runOnIdle { entered.motion.progress }
        assertTrue("Expected an enter in progress, got $middle", middle > 0f && middle < 1f)

        commit { durationScale.scaleFactor = 0f }
        compose.onAllNodes(pane("First")).assertCountEquals(1)
        compose.runOnIdle {
            assertSame(entered, host.entries.single())
            assertEquals(OverlayPhase.Showing, entered.phase)
            assertEquals(1f, entered.motion.progress)
        }
        compose.onNode(pane("First")).assertIsFocused()
        // The page under the modal is hidden from the merged tree; it still must not hold focus.
        compose.onNodeWithTag("opener", useUnmergedTree = true).assertIsNotFocused()

        // The panel that finished its enter closes once, without a user dismissal.
        commit { first = false }
        startTransition()
        compose.onNodeWithTag("opener").assertIsFocused()
        compose.runOnIdle {
            assertTrue(host.entries.isEmpty())
            assertEquals(0, dismissals)
        }
    }

    @Test
    fun replacementDialogsReuseTheShellAndKeepOnlyTheCurrentRequestInteractive() {
        var current by mutableStateOf<String?>(null)
        val replacementKey = Any()
        show {
            current?.let { name ->
                androidx.compose.runtime.key(name) {
                    CompositionLocalProvider(LocalDialogOverlayKey provides replacementKey) {
                        ExampleDialog(name) { current = if (name == "Queued A") "Queued B" else null }
                    }
                }
            }
        }
        commit { current = "Queued A" }
        startTransition()
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong())
        val original = entry()
        val lateAction = compose.runOnIdle {
            host.guardAction(original) { current = null }
        }
        compose.onNodeWithText("Dismiss Queued A").performClick()
        compose.mainClock.advanceTimeByFrame()
        startTransition()
        compose.onNode(pane("Queued B")).assertIsFocused()
        compose.onNodeWithText("Private Queued A content").assertDoesNotExist()
        assertSame(original, entry())
        compose.runOnIdle {
            assertEquals(1f, original.motion.progress)
            lateAction()
            assertEquals("Queued B", current)
        }
    }

    @Test
    fun backDismissesOnceAndStaysInsideTheModalUntilItsExitEnds() {
        val back = object : NavigationEventInput() {
            fun complete() = dispatchOnBackCompleted()
        }
        show {
            val dispatcher = checkNotNull(LocalNavigationEventDispatcherOwner.current).navigationEventDispatcher
            DisposableEffect(dispatcher) {
                dispatcher.addInput(back)
                onDispose { dispatcher.removeInput(back) }
            }
        }
        openFirst()
        commit {
            back.complete()
            back.complete()
            assertEquals(1, dismissals)
        }
        startTransition()
        compose.mainClock.advanceTimeBy(48)
        compose.runOnIdle {
            back.complete()
            assertEquals(1, dismissals)
            assertTrue(host.hasOverlay)
        }
        compose.mainClock.advanceTimeBy(MotionTokens.ShortMs.toLong())
        compose.onNodeWithTag("opener").assertIsFocused()
    }

    @Test
    fun destroyingTheHostDiscardsAnExitAndItsPendingFocusPath() {
        show()
        openFirst()
        val former = entry()
        commit { first = false }
        startTransition()
        compose.mainClock.advanceTimeBy(48)
        commit { showHost = false }
        compose.runOnIdle {
            assertEquals(OverlayPhase.Removed, former.phase)
            assertTrue(host.entries.isEmpty())
            assertEquals(0, host.focusMemory.depth)
            assertTrue(!host.focusMemory.hasPendingReturn)
        }
    }

    @Test
    fun dialogWithoutAHostLogsOnceAndCreatesNoDialogWindow() {
        KmLogging.setLoggers(PlatformLogger(FixedLogLevel(true)))
        ShadowLog.clear()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CameraGpsTheme {
                ExampleDialog("Unhosted", {})
            }
        }
        startTransition()
        compose.onNode(pane("Unhosted")).assertDoesNotExist()
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.IsDialog)).assertCountEquals(0)
        assertEquals(listOf(MISSING_DIALOG_HOST), ShadowLog.getLogsForTag("CapsuleDialog").map { it.msg })
    }

    @Composable
    private fun ExampleDialog(name: String, onClose: () -> Unit) {
        CapsuleDialog(
            onDismissRequest = onClose,
            confirm = null,
            dismiss = DialogAction("Dismiss $name", onClose),
            title = name,
        ) {
            DisposableEffect(Unit) { onDispose { contentDisposals++ } }
            Text("Private $name content", style = AlphaType.Body)
        }
    }

    private fun show(extra: @Composable () -> Unit = {}) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val inputMode = LocalInputModeManager.current
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                CameraGpsTheme {
                    if (showHost) {
                        GlassBackground(Modifier.testTag("window")) {
                            host = LocalGlassOverlayHost.current!!
                            Box(Modifier.size(48.dp).focusable().testTag("opener"))
                            if (showOwner && first) ExampleDialog("First") {
                                dismissals++
                                first = false
                            }
                            if (second) ExampleDialog("Second") { second = false }
                            extra()
                        }
                    }
                }
            }
            DisposableEffect(inputMode) {
                inputMode.requestInputMode(InputMode.Keyboard)
                onDispose {}
            }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("opener").requestFocus().assertIsFocused()
    }

    private fun openFirst() {
        commit { first = true }
        startTransition()
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong())
        compose.onNode(pane("First")).assertIsFocused()
    }

    private fun pane(title: String) = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, title)
    private fun entry() = compose.runOnIdle { host.entries.single() }
    private fun pixel() = compose.onNodeWithTag("window").captureToImage().toPixelMap()[2, 2]

    private fun commit(change: () -> Unit) {
        compose.runOnIdle {
            change()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun startTransition() {
        compose.mainClock.advanceTimeByFrame() // Compose the host's changed entry.
        compose.mainClock.advanceTimeByFrame() // Establish animation play time at zero.
    }
}
