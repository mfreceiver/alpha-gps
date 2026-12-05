package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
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
import org.junit.Assert.assertSame
import com.sasch.cameragps.sharednew.ui.components.motion.LocalSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.SceneTransitionHost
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
        var moving by mutableStateOf(false)
        val sources = mutableSetOf<Float>()
        compose.setContent {
            CameraGpsTheme {
                CompositionLocalProvider(LocalGlassNavigationInProgress provides moving) {
                    GlassBackground(contentIsBackdropSource = false) {
                        val host = LocalGlassOverlayHost.current!!
                        val backdrop = LocalGlassBackdrop.current!!
                        GlassBackground(contentIsBackdropSource = includeContent) {
                            val nestedHost = LocalGlassOverlayHost.current
                            SideEffect { assertSame(host, nestedHost) }
                            GlassOverlay(host, modal = false) {
                                val input = remember(backdrop, moving, includeContent) {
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
            }
        }
        compose.runOnIdle {
            assertEquals(setOf(0f, 1f), sources)
            sources.clear()
            moving = true
        }
        compose.runOnIdle {
            assertEquals(setOf(0f), sources)
            sources.clear()
            moving = false
            includeContent = false
        }
        compose.runOnIdle { assertEquals(setOf(0f), sources) }
    }

    @Test
    fun scaffoldInheritsTheWindowHostsAndRetiresItsOverlayWhenNavigationLeaves() {
        var active by mutableStateOf(true)
        lateinit var rootBackdrop: GlassBackdrop
        lateinit var rootOverlay: GlassOverlayHost
        lateinit var rootScene: SceneTransitionHost
        val sources = mutableSetOf<Float>()
        compose.setContent {
            CameraGpsTheme {
                GlassBackground(contentIsBackdropSource = false) {
                    val backdrop = checkNotNull(LocalGlassBackdrop.current)
                    val host = checkNotNull(LocalGlassOverlayHost.current)
                    val scene = checkNotNull(LocalSceneTransitionHost.current)
                    SideEffect {
                        rootBackdrop = backdrop
                        rootOverlay = host
                        rootScene = scene
                    }
                    CompositionLocalProvider(
                        LocalGlassNavigationTarget provides active,
                        LocalGlassNavigationInProgress provides !active,
                    ) {
                        Box(Modifier.fillMaxSize().glassContentSource()) {
                            GlassPageScaffold("Scaffold", onBackClick = {}) {
                                val pageBackdrop = LocalGlassBackdrop.current
                                val pageOverlay = LocalGlassOverlayHost.current
                                val pageScene = LocalSceneTransitionHost.current
                                SideEffect {
                                    assertSame(rootBackdrop, pageBackdrop)
                                    assertSame(rootOverlay, pageOverlay)
                                    assertSame(rootScene, pageScene)
                                }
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
                }
            }
        }
        compose.runOnIdle {
            assertEquals(setOf(0f, 1f), sources)
            assertEquals(1, rootOverlay.entries.size)
            active = false
        }
        compose.runOnIdle { assertTrue(rootOverlay.entries.isEmpty()) }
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
