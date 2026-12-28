package com.saschl.cameragps.ui.nav

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.test.ComposeUiTestConfig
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
import com.sasch.cameragps.sharednew.ui.components.motion.CaptureFailure
import com.sasch.cameragps.sharednew.ui.components.motion.CaptureResult
import com.sasch.cameragps.sharednew.ui.components.motion.DefaultPendingWindowMs
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKey
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKind
import com.sasch.cameragps.sharednew.ui.components.motion.TransitionRecipe
import com.sasch.cameragps.sharednew.ui.components.motion.TransitionSpec
import com.sasch.cameragps.sharednew.ui.components.motion.capture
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

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>(ComposeUiTestConfig(effectContext = durationScale))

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
                    AlphaNavDisplay(routes, edgeSpec = ::routeEdge, onBack = {
                        calls += "root"
                        routes.removeAt(routes.lastIndex)
                    }) { route ->
                        NavEntry(route) {
                            when (route) {
                                Route.Parent -> AlphaNavDisplay(child, edgeSpec = ::routeEdge, onBack = {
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
                                    currentHost.captureNavigationTitleOnBack(titleKey)
                                    routes.removeAt(routes.lastIndex)
                                },
                                edgeSpec = ::flightEdge,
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
                                                sceneKey = titleKey,
                                                onClick = {
                                                    routes.add(Route.Parent)
                                                    Snapshot.sendApplyNotifications()
                                                },
                                            )
                                        }
                                    } else {
                                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                                            val endpoint = rememberSceneTitleEndpoint(titleKey, "Shared title")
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
            assertEquals(titleKey, host.active.value?.key)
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
        // The forward flight is still in the air, so the return is a slide rather than a handoff.
        // First frame after the commit: the return was dispatched exactly once more, and the
        // scene still in flight is retired (measured on the device).
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertEquals(2, backCalls)
            assertEquals(null, host.active.value)
        }
        // The page it returns to is mounted by the slide, one frame later than an instant swap
        // (measured on the device: the second frame). Two frames are the whole tolerance; the
        // 200 ms of the slide is no mounting budget.
        val frame = 16
        val frames = 1 + advanceFramesUntil { Route.Home in mounted }
        assertTrue("the base page mounts within two frames of the return, took $frames", frames <= 2)
        compose.runOnIdle {
            assertEquals(setOf(Route.Home, Route.Parent), mounted)
            assertEquals(2, backCalls)
            assertEquals(null, host.active.value)
        }
        // Time is counted from the return commit: half-way through the slide the page that is
        // leaving is still on screen and the backdrop is still held; once the slide's duration
        // has passed the stack is Home alone and the backdrop is released.
        advance(Pace.Medium.ms / 2 - frame * frames)
        compose.runOnIdle {
            assertEquals(setOf(Route.Home, Route.Parent), mounted)
            assertTrue(backdrop.playback.value.locked)
        }
        advance(Pace.Medium.ms / 2)
        compose.runOnIdle {
            assertEquals(setOf(Route.Home), mounted)
            assertEquals(null, host.active.value)
            assertFalse(backdrop.playback.value.locked)
        }
    }

    @Test
    fun flightWithoutSourceCaptureSlides() {
        val host = showFlightRoutes(sourceTitle = false)
        changeRoutes {
            val result = host.capture(flightEdge(Route.Home, Route.Parent))
            assertEquals(CaptureFailure.NoSource, (result as CaptureResult.NotCaptured).failure)
            add(Route.Parent)
        }

        advance(Pace.Long.ms / 2)
        compose.runOnIdle {
            assertEquals(setOf(Route.Home, Route.Parent), mounted)
            assertTrue(left.getValue(Route.Parent) > 0f)
        }
        advance(Pace.Long.ms)
        compose.runOnIdle { assertEquals(setOf(Route.Parent), mounted) }
    }

    @Test
    fun pendingFlightSnapsAndHoldsTheCommittedDestinationUntilFallback() {
        val host = showFlightRoutes(sourceTitle = true)
        changeRoutes {
            assertTrue(host.capture(flightEdge(Route.Home, Route.Parent)) is CaptureResult.Captured)
            add(Route.Parent)
        }
        compose.runOnIdle {
            assertEquals(setOf(Route.Parent), mounted)
            assertEquals(titleKey, host.pending.value?.key)
        }
        assertEquals(Color.White, centerPixel())

        advance(DefaultPendingWindowMs.toInt())
        compose.runOnIdle {
            assertEquals(navigationFallback(returning = false), host.fallback.value?.motion)
        }
        advance(Pace.Medium.ms)
        assertEquals(Color.Red, centerPixel())
    }

    private fun showFlightRoutes(sourceTitle: Boolean): SceneTransitionHost {
        lateinit var host: SceneTransitionHost
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val window = LocalWindowInfo.current
            val focused = remember(window) {
                object : WindowInfo by window {
                    override val isWindowFocused: Boolean get() = true
                }
            }
            CompositionLocalProvider(LocalWindowInfo provides focused) {
                ProvideAlphaMotion(visible = true, platformScale = 1f) {
                    CameraGpsTheme {
                        GlassBackground {
                            val currentHost = checkNotNull(LocalSceneTransitionHost.current)
                            SideEffect { host = currentHost }
                            Box(Modifier.fillMaxSize().background(Color.White)) {
                                AlphaNavDisplay(routes, onBack = {}, edgeSpec = ::flightEdge) { route ->
                                    NavEntry(route) {
                                        DisposableEffect(route) {
                                            mounted += route
                                            onDispose { mounted -= route }
                                        }
                                        if (route == Route.Home && sourceTitle) {
                                            val endpoint = rememberSceneTitleEndpoint(titleKey, "Source")
                                            // A title endpoint measures itself from a text size in sp,
                                            // like every page title in the app; unstyled text has none.
                                            BasicText(
                                                "Source",
                                                modifier = Modifier.padding(60.dp).sceneTitleEndpoint(endpoint),
                                                style = AlphaType.Label,
                                                onTextLayout = endpoint?.onTextLayout,
                                            )
                                        } else if (route == Route.Parent) {
                                            Box(Modifier.fillMaxSize().background(Color.Red).onGloballyPositioned {
                                                left[route] = it.localToRoot(Offset.Zero).x
                                            })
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

        return host
    }

    private fun centerPixel(): Color {
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        return pixels[pixels.width / 2, pixels.height / 2]
    }

    private val titleKey = SceneKey.HelpAbout

    private fun routeEdge(from: Route, to: Route): TransitionSpec = TransitionSpec(
        when {
            from == Route.Restricted || to == Route.Restricted -> TransitionRecipe.Instant
            from.ordinal > to.ordinal -> TransitionRecipe.PopSlide
            else -> TransitionRecipe.PushSlide
        },
    )

    private fun flightEdge(from: Route, to: Route): TransitionSpec {
        if (setOf(from, to) != setOf(Route.Home, Route.Parent)) return routeEdge(from, to)
        val returning = from == Route.Parent
        return TransitionSpec(TransitionRecipe.Flight(titleKey, SceneKind.Title, returning, navigationFallback(returning)))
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
                        edgeSpec = ::routeEdge,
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

    /**
     * Advances test frames until [condition] holds on the main thread and returns how many frames
     * it took. The clock does not move on its own here, so a page that mounts a frame or two
     * after its commit is waited for explicitly instead of being assumed mounted. The wait is
     * bounded; how many frames are accepted is the caller's statement, not this helper's.
     */
    private fun advanceFramesUntil(condition: () -> Boolean): Int {
        fun met() = compose.runOnIdle { condition() }
        var frames = 0
        repeat(Pace.Medium.ms / 16) {
            if (met()) return frames
            compose.mainClock.advanceTimeByFrame()
            frames++
        }
        assertTrue("not met within $frames frames", met())
        return frames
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
