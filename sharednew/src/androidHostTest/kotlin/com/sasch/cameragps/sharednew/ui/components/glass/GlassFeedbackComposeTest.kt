package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

    @Test
    fun snackbarKeepsAGapAboveANamedEdge() {
        val state = GlassSnackbarHostState()
        state.show("Above the buttons")
        compose.setContent {
            CameraGpsTheme {
                GlassBackground { GlassSnackbarHost(state, above = 400.dp, gap = 12.dp) }
            }
        }
        val bottom = compose.onNodeWithTag("glass_snackbar").fetchSemanticsNode().boundsInRoot.bottom
        assertEquals(with(compose.density) { (400.dp - 12.dp).toPx() }, bottom, 1f)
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
