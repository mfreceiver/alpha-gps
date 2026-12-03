package com.saschl.cameragps.ui.nav

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleDialog
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.LocalBackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.LocalSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.SceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.rememberSceneTitleEndpoint
import com.sasch.cameragps.sharednew.ui.components.motion.sceneTitleEndpoint
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsNavRow
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens.Pace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AlphaNavDisplayTest {
    private enum class Route : NavKey { Home, Parent, Child, Restricted }

    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>(effectContext = durationScale)

    private val routes = mutableStateListOf(Route.Home)
    private val mounted = mutableSetOf<Route>()
    private val left = mutableMapOf<Route, Float>()
    private val lockChanges = mutableListOf<Boolean>()
    private val backdrop = BackdropClock(onPlaybackChange = { lockChanges += it.locked })
    private var hostVisible by mutableStateOf(true)

    @Test
    fun pushAndPopSlideOnePageAndHoldTheBackdropUntilIdle() {
        showRoutes()
        val origin = compose.runOnIdle { left.getValue(Route.Home) }

        changeRoutes { add(Route.Parent) }
        advance(Pace.Long.ms / 2)
        compose.runOnIdle {
            assertEquals(setOf(Route.Home, Route.Parent), mounted)
            assertEquals(origin, left.getValue(Route.Home), 0f)
            assertTrue(left.getValue(Route.Parent) > origin)
            assertTrue(backdrop.playback.value.locked)
        }
        advance(Pace.Long.ms)
        compose.runOnIdle {
            assertEquals(setOf(Route.Parent), mounted)
            assertEquals(origin, left.getValue(Route.Parent), 0f)
            assertFalse(backdrop.playback.value.locked)
        }

        changeRoutes { removeAt(lastIndex) }
        advance(Pace.Medium.ms / 2)
        compose.runOnIdle {
            assertEquals(setOf(Route.Home, Route.Parent), mounted)
            assertEquals(origin, left.getValue(Route.Home), 0f)
            assertTrue(left.getValue(Route.Parent) > origin)
            assertTrue(backdrop.playback.value.locked)
        }
        advance(Pace.Medium.ms)
        compose.runOnIdle {
            assertEquals(setOf(Route.Home), mounted)
            assertEquals(listOf(true, false, true, false), lockChanges)
        }
    }

    @Test
    fun restrictedRouteDiscardsAnInterruptedTransitionInTheCommitFrame() {
        showRoutes()
        changeRoutes { add(Route.Parent) }
        advance(Pace.Long.ms / 2)
        compose.runOnIdle { assertTrue(backdrop.playback.value.locked) }

        changeRoutes { add(Route.Restricted) }
        compose.onNodeWithText(Route.Restricted.name).assertExists()
        compose.onNodeWithText(Route.Home.name).assertDoesNotExist()
        compose.onNodeWithText(Route.Parent.name).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(setOf(Route.Restricted), mounted)
            assertFalse(backdrop.playback.value.locked)
        }

        changeRoutes { removeAt(lastIndex) }
        compose.onNodeWithText(Route.Parent.name).assertExists()
        compose.runOnIdle { assertEquals(setOf(Route.Parent), mounted) }
    }

    @Test
    fun removingMotionWhileMovingReleasesTheBackdropAndSettlesThePage() {
        val pageState = mutableMapOf<Route, Any>()
        showRoutes { route -> pageState[route] = remember { Any() } }
        changeRoutes { add(Route.Parent) }
        advance(Pace.Long.ms / 2)
        val before = compose.runOnIdle {
            assertTrue(backdrop.playback.value.locked)
            pageState.getValue(Route.Parent).also { durationScale.scaleFactor = 0f }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertEquals(setOf(Route.Parent), mounted)
            assertFalse(backdrop.playback.value.locked)
            assertTrue(before === pageState.getValue(Route.Parent))
        }
    }

    @Test
    fun removingTheHostReleasesItsBackdropLock() {
        showRoutes()
        changeRoutes { add(Route.Parent) }
        advance(Pace.Long.ms / 2)
        compose.runOnIdle {
            assertTrue(backdrop.playback.value.locked)
            hostVisible = false
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertTrue(mounted.isEmpty())
            assertFalse(backdrop.playback.value.locked)
        }
    }

    @Test
    fun backDuringPopReachesTheTargetExactlyOnce() {
        routes.add(Route.Parent)
        val calls = mutableListOf<Route>()
        var targetCanGoBack by mutableStateOf(false)
        val input = DirectNavigationEventInput()
        showRoutes(input) { route ->
            TestBackHandler(enabled = route == Route.Parent || targetCanGoBack) { calls += route }
        }

        changeRoutes {
            targetCanGoBack = true
            removeAt(lastIndex)
        }
        advance(Pace.Medium.ms / 2)
        compose.runOnIdle {
            assertEquals(setOf(Route.Home, Route.Parent), mounted)
            input.backCompleted()
            assertEquals(listOf(Route.Home), calls)
        }
    }

    @Test
    fun backDuringPushReachesTheIncomingPageExactlyOnce() {
        val calls = mutableListOf<Route>()
        val input = DirectNavigationEventInput()
        showRoutes(input) { route -> TestBackHandler { calls += route } }

        changeRoutes { add(Route.Parent) }
        advance(Pace.Long.ms / 2)
        compose.runOnIdle {
            assertEquals(setOf(Route.Home, Route.Parent), mounted)
            input.backCompleted()
            assertEquals(listOf(Route.Parent), calls)
        }
    }

    @Test
    fun modalThenPageThenChildAndRootStackThenExplicitExitOwnBack() {
        routes.add(Route.Parent)
        val child = mutableStateListOf(Route.Parent, Route.Child)
        var modal by mutableStateOf(true)
        var pageCanGoBack by mutableStateOf(true)
        val calls = mutableListOf<String>()
        val input = DirectNavigationEventInput()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                CameraGpsTheme {
                    BindBackInput(input)
                    RootNavigationBackHandler(routes) { calls += "exit" }
                    AlphaNavDisplay(routes, onBack = {
                        calls += "root"
                        routes.removeAt(routes.lastIndex)
                    }) { route ->
                        NavEntry(route) {
                            when (route) {
                                Route.Parent -> AlphaNavDisplay(child, onBack = {
                                    calls += "child"
                                    child.removeAt(child.lastIndex)
                                }) { nested ->
                                    NavEntry(nested) {
                                        GlassBackground {
                                            BasicText(nested.name)
                                            TestBackHandler(nested == Route.Child && pageCanGoBack) {
                                                calls += "page"
                                                pageCanGoBack = false
                                            }
                                            if (modal) {
                                                CapsuleDialog(
                                                    onDismissRequest = {
                                                        calls += "modal"
                                                        modal = false
                                                    },
                                                    title = "Modal",
                                                    message = null,
                                                    confirm = null,
                                                    dismiss = null,
                                                )
                                            }
                                        }
                                    }
                                }
                                else -> GlassBackground { BasicText(route.name) }
                            }
                        }
                    }
                }
            }
        }
        advance(Pace.Medium.ms)
        compose.onNodeWithText("Modal").assertExists()
        compose.runOnIdle { input.backCompleted() }
        advance(Pace.Medium.ms)
        compose.runOnIdle { input.backCompleted() }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { input.backCompleted() }
        advance(Pace.Medium.ms / 2)
        compose.runOnIdle { input.backCompleted() }
        advance(Pace.Medium.ms / 2)
        compose.runOnIdle {
            input.backCompleted()
            assertEquals(listOf("modal", "page", "child", "root", "exit"), calls)
        }
    }

    @Test
    fun aLeavingPageIgnoresTouchFocusAndReadersWhileItMoves() {
        var clicks = 0
        var fieldFocused by mutableStateOf(false)
        val requester = FocusRequester()
        showRoutes { route ->
            if (route == Route.Home) {
                Box(Modifier.fillMaxSize()) {
                    Box(
                        Modifier
                            .align(Alignment.TopStart)
                            .size(96.dp)
                            .testTag("home-action")
                            .clickable { clicks++ },
                    )
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .size(48.dp)
                            .testTag("home-field")
                            .focusRequester(requester)
                            .onFocusChanged { fieldFocused = it.isFocused }
                            .focusable(),
                    )
                }
            }
        }
        val target = compose.onNodeWithTag("home-action").fetchSemanticsNode().boundsInRoot.center

        changeRoutes { add(Route.Parent) }
        advance(Pace.Long.ms / 2)
        compose.onNodeWithText(Route.Home.name).assertDoesNotExist()
        compose.onNodeWithTag("home-action").assertDoesNotExist()
        compose.onNodeWithTag("home-field").assertDoesNotExist()
        compose.onRoot().performTouchInput { click(target) }
        compose.runOnIdle {
            assertEquals(0, clicks)
            runCatching { requester.requestFocus() }
            assertFalse(fieldFocused)
        }

        changeRoutes { removeAt(lastIndex) }
        advance(Pace.Medium.ms)
        compose.onNodeWithTag("home-action").assertExists()
        compose.onRoot().performTouchInput { click(target) }
        compose.runOnIdle {
            assertEquals(1, clicks)
            requester.requestFocus()
            assertTrue(fieldFocused)
        }
    }

    @Test
    fun matchedTitleSnapsTheStackAndOwnsTheLockUntilItLands() {
        lateinit var host: SceneTransitionHost
        val input = DirectNavigationEventInput()
        var backCalls = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val window = LocalWindowInfo.current
            val focused = remember(window) {
                object : WindowInfo by window {
                    override val isWindowFocused: Boolean get() = true
                }
            }
            CompositionLocalProvider(LocalWindowInfo provides focused, LocalBackdropClock provides backdrop) {
                ProvideAlphaMotion(visible = true, platformScale = 1f) {
                    CameraGpsTheme {
                        BindBackInput(input)
                        GlassBackground {
                            val currentHost = checkNotNull(LocalSceneTransitionHost.current)
                            SideEffect { host = currentHost }

                            AlphaNavDisplay(
                                routes,
                                onBack = {
                                    backCalls++
                                    currentHost.captureNavigationTitleOnBack(Route.Parent)
                                    routes.removeAt(routes.lastIndex)
                                },
                                titleSceneKey = { from, to ->
                                    Route.Parent.takeIf {
                                        (from == Route.Home && to == Route.Parent) ||
                                            (from == Route.Parent && to == Route.Home)
                                    }
                                },
                            ) { route ->
                                NavEntry(route) {
                                    DisposableEffect(route) {
                                        mounted += route
                                        onDispose { mounted -= route }
                                    }
                                    if (route == Route.Home) {
                                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                            SharedSettingsNavRow(
                                                title = "Shared title",
                                                sceneKey = Route.Parent,
                                                onClick = {
                                                    routes.add(Route.Parent)
                                                    Snapshot.sendApplyNotifications()
                                                },
                                            )
                                        }
                                    } else {
                                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                                            val endpoint = rememberSceneTitleEndpoint(Route.Parent, "Shared title")
                                            BasicText(
                                                text = "Shared title",
                                                style = AlphaType.Title,
                                                modifier = Modifier.padding(top = 60.dp).sceneTitleEndpoint(endpoint),
                                                onTextLayout = endpoint?.onTextLayout,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        advance(0)

        compose.onNodeWithText("Shared title").performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertEquals(setOf(Route.Parent), mounted)
            assertEquals(Route.Parent, host.active.value?.key)
            assertTrue(backdrop.playback.value.locked)
        }
        advance(Pace.Long.ms)
        compose.runOnIdle {
            assertEquals(setOf(Route.Parent), mounted)
            assertFalse(backdrop.playback.value.locked)
        }

        compose.runOnIdle {
            input.backCompleted()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertEquals(setOf(Route.Home), mounted)
            assertEquals(1, backCalls)
            assertTrue(host.active.value?.returning == true)
            assertTrue(backdrop.playback.value.locked)
        }
        advance(Pace.Medium.ms)
        compose.runOnIdle { assertFalse(backdrop.playback.value.locked) }

        compose.onNodeWithText("Shared title").performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            input.backCompleted()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertEquals(setOf(Route.Home), mounted)
            assertEquals(2, backCalls)
            assertEquals(null, host.active.value)
            assertFalse(backdrop.playback.value.locked)
        }
    }

    private fun showRoutes(
        input: DirectNavigationEventInput? = null,
        content: @Composable (Route) -> Unit = {},
    ) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                if (hostVisible) CompositionLocalProvider(LocalBackdropClock provides backdrop) {
                    if (input != null) BindBackInput(input)
                    AlphaNavDisplay(
                        routes,
                        onBack = { routes.removeAt(routes.lastIndex) },
                        instantWhen = { from, to -> from == Route.Restricted || to == Route.Restricted },
                    ) { route ->
                        NavEntry(route) {
                            DisposableEffect(route) {
                                mounted += route
                                onDispose { mounted -= route }
                            }
                            Box(Modifier.fillMaxSize().onGloballyPositioned {
                                left[route] = it.localToRoot(Offset.Zero).x
                            }) {
                                BasicText(route.name)
                                content(route)
                            }
                        }
                    }
                }
            }
        }
        advance(0)
    }

    private fun changeRoutes(change: MutableList<Route>.() -> Unit) {
        compose.runOnIdle { routes.change() }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun advance(milliseconds: Int) {
        compose.mainClock.advanceTimeBy(milliseconds.toLong())
        compose.mainClock.advanceTimeByFrame()
    }
}

@Composable
private fun TestBackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = enabled,
        onBackCompleted = onBack,
    )
}

@Composable
private fun BindBackInput(input: DirectNavigationEventInput) {
    val dispatcher = checkNotNull(LocalNavigationEventDispatcherOwner.current).navigationEventDispatcher
    DisposableEffect(dispatcher, input) {
        dispatcher.addInput(input)
        onDispose { dispatcher.removeInput(input) }
    }
}
