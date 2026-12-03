package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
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
