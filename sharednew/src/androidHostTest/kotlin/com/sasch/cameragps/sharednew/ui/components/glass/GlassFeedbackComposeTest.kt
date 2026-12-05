package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaColors
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlassFeedbackComposeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun warningCardActionUsesTonalByDefaultAndCanUsePrimary() {
        lateinit var colors: AlphaColors
        compose.setContent {
            CameraGpsTheme {
                colors = AlphaTheme.colors
                Column {
                    GlassWarningCard("First warning", null, actionLabel = "Tonal action", onAction = {})
                    GlassWarningCard(
                        "Second warning", null, actionLabel = "Primary action", onAction = {},
                        actionRole = CapsuleRole.Primary,
                    )
                }
            }
        }
        compose.waitForIdle()
        for ((label, color) in listOf("Tonal action" to colors.onAccentTonalFill, "Primary action" to colors.onAccentFill)) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(label, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals(label, color, layouts.single().layoutInput.style.color)
        }
    }

    @Test
    fun snackbarHonorsExtendedTimeoutAndRetiringActionLosesClick() {
        val state = GlassSnackbarHostState()
        val requests = mutableListOf<Pair<Long, Boolean>>()
        var clicks = 0
        val accessibility = object : AccessibilityManager {
            override fun calculateRecommendedTimeoutMillis(
                originalTimeoutMillis: Long,
                containsIcons: Boolean,
                containsText: Boolean,
                containsControls: Boolean,
            ): Long {
                assertTrue(containsText)
                requests += originalTimeoutMillis to containsControls
                return originalTimeoutMillis * 2
            }
        }
        state.show("First message", actionLabel = "Undo", onAction = { clicks++ })
        state.show("Next message", duration = GlassSnackbarDuration.Indefinite)
        compose.setContent {
            CameraGpsTheme {
                CompositionLocalProvider(LocalAccessibilityManager provides accessibility) {
                    GlassBackground { GlassSnackbarHost(state) }
                }
            }
        }
        val undo = compose.onNode(hasText("Undo") and hasClickAction())
        undo.assertExists()
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(6_000)
        compose.runOnIdle {
            assertEquals(listOf(5_000L to true), requests)
            assertEquals("First message", state.current?.message)
        }
        undo.assertExists()

        val stale = compose.runOnIdle { checkNotNull(state.current) }
        undo.performClick()
        compose.mainClock.advanceTimeBy(32)
        undo.assertDoesNotExist()
        compose.runOnIdle {
            state.performAction(stale)
            assertEquals(1, clicks)
            assertEquals("Next message", state.current?.message)
        }
        compose.mainClock.advanceTimeBy(20_000)
        compose.onNodeWithText("Next message").assertExists()
        compose.runOnIdle { assertEquals(listOf(5_000L to true), requests) }
    }

    @Test
    fun snackbarLiftsAboveTheBottomPadding() {
        val state = GlassSnackbarHostState()
        state.show("Gently animated", duration = GlassSnackbarDuration.Indefinite)
        compose.setContent {
            CameraGpsTheme {
                GlassBackground { GlassSnackbarHost(state, bottomPadding = 120.dp) }
            }
        }
        val density = compose.density
        val bottom = compose.onNodeWithText("Gently animated").fetchSemanticsNode().boundsInRoot.bottom
        val expected = with(density) { (640.dp - 120.dp - 16.dp).toPx() }
        // The message sits above the reserved band instead of hugging the navigation bar.
        assertTrue(bottom <= expected + 2f)
        assertTrue(bottom > with(density) { (640.dp - 160.dp).toPx() })
    }

    private fun animatedSnackbarHost(state: GlassSnackbarHostState, onHost: (GlassOverlayHost) -> Unit = {}) {
        compose.setContent {
            CameraGpsTheme {
                ProvideAlphaMotion(visible = true, platformScale = 1f) {
                    GlassBackground {
                        onHost(checkNotNull(LocalGlassOverlayHost.current))
                        GlassSnackbarHost(state)
                    }
                }
            }
        }
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(1_000) // the entrance is over before anything is measured
    }

    /**
     * One frame of the manual clock. The looper gets to deliver the state change first, otherwise
     * the recomposer does not learn of it until a later idle.
     */
    private fun stepFrame() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
    }

    /**
     * A page whose buttons start at the top edge read from [edgeTop], with the notice bar
     * anchored to them. Anything the bar covers counts its taps in [behindTap].
     */
    private fun anchoredContent(
        state: GlassSnackbarHostState,
        edgeTop: () -> Float,
        onHost: (GlassOverlayHost) -> Unit = {},
        behindTap: () -> Unit = {},
    ) {
        compose.setContent {
            CameraGpsTheme {
                ProvideAlphaMotion(visible = true, platformScale = 1f) {
                    GlassBackground {
                        onHost(checkNotNull(LocalGlassOverlayHost.current))
                        Box(Modifier.fillMaxSize().clickable(onClick = behindTap))
                        val edge = remember { WindowTopEdge() }
                        GlassSnackbarHost(state, above = edge, gap = 12.dp)
                        Box(
                            Modifier
                                .offset(y = with(LocalDensity.current) { edgeTop().toDp() })
                                .size(width = 320.dp, height = 8.dp)
                                .windowTopEdge(edge),
                        )
                    }
                }
            }
        }
    }

    private fun barBounds(): Rect = compose.onNodeWithTag("glass_snackbar").fetchSemanticsNode().boundsInRoot

    private fun px(value: Float): Float = with(compose.density) { value.dp.toPx() }

    @Test
    fun snackbarKeepsAGapAboveANamedEdge() {
        val state = GlassSnackbarHostState()
        state.show("Above the buttons")
        anchoredContent(state, edgeTop = { 400f })
        assertEquals(px(400f - 12f), barBounds().bottom, 1f)
    }

    @Test
    fun snackbarIsAnchoredOnItsFirstFrame() {
        val state = GlassSnackbarHostState()
        compose.mainClock.autoAdvance = false
        anchoredContent(state, edgeTop = { 400f })
        // The page is on screen with its edge placed; nothing is shown yet.
        repeat(2) { stepFrame() }
        compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(0)
        compose.runOnIdle { state.show("Above the buttons") }
        // The very first frame that draws the bar already has it where it will stay: it never
        // starts at the bottom edge of the screen and jumps up from there.
        var first: Rect? = null
        for (frame in 0 until 6) {
            stepFrame()
            val shown = compose.onAllNodesWithTag("glass_snackbar").fetchSemanticsNodes()
            if (shown.isNotEmpty()) {
                first = shown.single().boundsInRoot
                break
            }
        }
        val bounds = checkNotNull(first) { "the bar never appeared" }
        // The entrance slides the bar by a few dp, never from the bottom of the screen.
        assertTrue("first frame bottom ${bounds.bottom}", bounds.bottom <= px(388f) + 1f)
        assertTrue("first frame bottom ${bounds.bottom}", bounds.bottom >= px(388f) - px(12f))
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(px(388f), barBounds().bottom, 1f)
    }

    @Test
    fun snackbarFollowsItsEdgeAndNeverLeavesTheScreen() {
        val state = GlassSnackbarHostState()
        state.show("Above the buttons", duration = GlassSnackbarDuration.Indefinite)
        val edgeTop = mutableStateOf(400f)
        anchoredContent(state, edgeTop = { edgeTop.value })
        assertEquals(px(400f - 12f), barBounds().bottom, 1f)

        // The buttons scroll up towards the top of the window: the bar follows...
        compose.runOnIdle { edgeTop.value = 200f }
        assertEquals(px(200f - 12f), barBounds().bottom, 1f)
        // ...and then stops with room left for the bar and for the words it carries.
        compose.runOnIdle { edgeTop.value = 10f }
        val squeezed = barBounds()
        assertTrue("height ${squeezed.height}", squeezed.height >= px(52f))
        assertTrue("top ${squeezed.top}", squeezed.top >= px(16f))
    }

    @Test
    fun anExitingBarTakesNoTap() {
        var actions = 0
        val state = GlassSnackbarHostState()
        state.show(
            "Stays until dismissed",
            actionLabel = "Cancel",
            onAction = { actions++ },
            duration = GlassSnackbarDuration.Indefinite,
        )
        var host: GlassOverlayHost? = null
        var behindTaps = 0
        compose.mainClock.autoAdvance = false
        anchoredContent(state, edgeTop = { 400f }, onHost = { host = it }, behindTap = { behindTaps++ })
        compose.mainClock.advanceTimeBy(1_000) // the entrance is over
        val cancel = compose.onNodeWithText("Cancel")
        cancel.assertHasClickAction()
        val wasButton = cancel.fetchSemanticsNode().boundsInRoot.center
        // Control: the same touch on a part of the page the bar does not cover reaches the page.
        compose.onRoot().performTouchInput { click(Offset(40f, 100f)) }
        compose.runOnIdle { assertEquals("touch outside the bar", 1, behindTaps) }
        behindTaps = 0

        compose.runOnIdle { state.dismiss(checkNotNull(state.current)) }
        // Three frames in: the host has dropped the message, the layer has started the exit.
        repeat(3) { stepFrame() }
        compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(0)
        repeat(2) { stepFrame() }
        compose.runOnIdle {
            val entry = checkNotNull(host).entries.single()
            assertEquals(OverlayPhase.Exiting, entry.phase)
            assertTrue("exit progress ${entry.motion.progress}", entry.motion.progress > 0f)
            assertTrue("exit progress ${entry.motion.progress}", entry.motion.progress < 1f)
        }
        // The frame is still drawn, but it is no longer a control: nothing on it takes focus or
        // answers to a tap, and a touch where the button was goes through to what is behind.
        compose.onAllNodesWithText("Stays until dismissed").assertCountEquals(0)
        compose.onAllNodes(hasText("Cancel") and hasClickAction()).assertCountEquals(0)
        compose.runOnIdle {
            val clicks = compose.onAllNodes(hasClickAction(), useUnmergedTree = true).fetchSemanticsNodes()
            assertTrue(
                "clickable nodes while exiting: " + clicks.map { it.boundsInRoot.toString() + " " + it.config },
                clicks.size == 1,
            )
        }
        compose.onRoot().performTouchInput { click(wasButton) }
        compose.runOnIdle {
            assertEquals("the retired button fired", 0, actions)
            assertEquals("the tap went through the bar", 1, behindTaps)
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle { assertTrue(checkNotNull(host).entries.isEmpty()) }
    }


    @Test
    fun aReplacedMessageLeavesWithItsWords() {
        val state = GlassSnackbarHostState()
        state.show("First message")
        animatedSnackbarHost(state)
        compose.runOnIdle { state.replace("Second message") }
        // Three frames in: the host has the new message, the bar shows it, the change has begun.
        repeat(3) { stepFrame() }
        // Mid-change both messages are on screen: the old one fades out, it is not an empty frame.
        compose.onNodeWithText("First message").assertExists()
        compose.onNodeWithText("Second message").assertExists()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onAllNodesWithText("First message").assertCountEquals(0)
        compose.onNodeWithText("Second message").assertExists()
    }

    @Test
    fun aClosingBarLeavesWithItsWordsInsteadOfAnEmptyShell() {
        val state = GlassSnackbarHostState()
        state.show("Stays until dismissed", duration = GlassSnackbarDuration.Indefinite)
        var host: GlassOverlayHost? = null
        animatedSnackbarHost(state) { host = it }
        compose.runOnIdle { state.dismiss(checkNotNull(state.current)) }
        // Three frames in: the host has dropped the message, the layer has started the exit.
        repeat(3) { stepFrame() }
        // Leaving: nothing left to announce or to tap, while the message is still what is drawn.
        compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(0)
        repeat(2) { stepFrame() }
        compose.runOnIdle {
            val entry = checkNotNull(host).entries.single()
            assertEquals(OverlayPhase.Exiting, entry.phase)
            assertTrue(entry.exitWithContent)
            assertNotNull(entry.content)
            assertNotNull(entry.locals)
            assertTrue("exit progress ${entry.motion.progress}", entry.motion.progress > 0f)
            assertTrue("exit progress ${entry.motion.progress}", entry.motion.progress < 1f)
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle { assertTrue(checkNotNull(host).entries.isEmpty()) }
    }

    @Test
    fun aClosableBarStaysUntilItIsClosed() {
        val state = GlassSnackbarHostState()
        animatedSnackbarHost(state)
        compose.runOnIdle {
            state.replace("Still waiting for the camera", dismissLabel = "Close this message", duration = GlassSnackbarDuration.Indefinite)
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(60_000)
        compose.onNodeWithText("Still waiting for the camera").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close this message").assertIsDisplayed()

        compose.onNodeWithContentDescription("Close this message").performClick()
        compose.runOnIdle { assertNull(state.current) }
        // The bar leaves with its words (the frame clock is held, so the exit has not started).
        compose.mainClock.advanceTimeBy(1_000)
        compose.onAllNodesWithText("Still waiting for the camera").assertCountEquals(0)
        compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(0)
    }

    @Test
    fun destructiveActionsStackAndDisplayFullLabelsWithLargeText() {
        val cancel = "Keep the selected photos"
        val discard = "Discard the selected photos"
        var confirms = 0
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                CameraGpsTheme {
                    GlassBackground {
                        CapsuleDialog(
                            onDismissRequest = {},
                            title = "Leave the photo grid?",
                            message = "Your camera still has all of these photos.",
                            confirm = DialogAction(discard, { confirms++ }),
                            dismiss = DialogAction(cancel, {}),
                            destructive = true,
                        )
                    }
                }
            }
        }
        val cancelNode = compose.onNodeWithText(cancel)
        val discardNode = compose.onNodeWithText(discard)
        assertTrue(cancelNode.fetchSemanticsNode().boundsInRoot.bottom <= discardNode.fetchSemanticsNode().boundsInRoot.top)
        for (node in listOf(cancelNode, discardNode)) {
            val layouts = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertFalse(layouts.single().hasVisualOverflow)
        }
        discardNode.performClick()
        compose.runOnIdle { assertEquals(1, confirms) }
    }
}
