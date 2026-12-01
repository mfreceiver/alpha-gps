package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.page.GlassPageScaffold
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeSourceSelection
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlassBackdropComposeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun excludedPageIsNeverSelectedByAnOverlayBackdropEffect() {
        var includeContent by mutableStateOf(true)
        val sources = mutableSetOf<Float>()
        compose.setContent {
            CameraGpsTheme {
                GlassBackground(contentIsBackdropSource = includeContent) {
                    Box(Modifier.fillMaxSize())
                    val host = LocalGlassOverlayHost.current!!
                    val backdrop = LocalGlassBackdrop.current!!
                    GlassOverlay(host, modal = false) {
                        val input = remember(backdrop) {
                            HazeInput.Sources(backdrop.hazeState, HazeSourceSelection.Behind.where {
                                sources += it.zIndex
                                true
                            })
                        }
                        Box(Modifier.size(80.dp).hazeBlur(input, HazeBlurStyle { blurRadius(12.dp) }))
                    }
                }
            }
        }
        compose.runOnIdle {
            assertEquals(setOf(0f, 1f), sources.toSet())
            sources.clear()
            includeContent = false
        }
        compose.runOnIdle { assertEquals(setOf(0f), sources.toSet()) }
    }

    @Test
    fun firstItemStartsBelowTheTopBarAndCanScrollBehindIt() {
        compose.setContent {
            CameraGpsTheme {
                val scroll = rememberScrollState()
                GlassPageScaffold("Page heading", onBackClick = {}, scrolled = scroll.isScrolledUnderTopBar) { padding ->
                    Box(Modifier.fillMaxSize().testTag("scroll").verticalScroll(scroll).padding(padding)) {
                        Box(Modifier.size(200.dp, 900.dp).testTag("first"))
                    }
                }
            }
        }
        val title = compose.onNodeWithText("Page heading").fetchSemanticsNode().boundsInRoot
        val first = compose.onNodeWithTag("first")
        assertTrue(first.fetchSemanticsNode().boundsInRoot.top > title.bottom)

        compose.onNodeWithTag("scroll").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 200f) }
        compose.waitForIdle()
        assertTrue(first.fetchSemanticsNode().boundsInRoot.top < title.top)
    }
}
