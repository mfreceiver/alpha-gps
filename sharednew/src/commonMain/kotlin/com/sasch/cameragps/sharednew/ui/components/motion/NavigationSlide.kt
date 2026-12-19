package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventState
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassNavigationInProgress
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassNavigationTarget
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassOverlayHost
import com.sasch.cameragps.sharednew.ui.components.glass.navigationInputGate
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens.Pace
import kotlin.math.roundToInt

enum class NavigationSlideDirection { Push, Pop, Instant }

private fun <T> slideSpec(returning: Boolean) =
    if (returning) MotionTokens.spec<T>(Pace.Medium, MotionTokens.Leaving) else MotionTokens.spec<T>(Pace.Long)

/** Slides the upper page while the lower page stays in its full layout. */
fun AnimatedContentTransitionScope<*>.navigationSlide(end: Int, returning: Boolean): ContentTransform = if (returning) {
    EnterTransition.None togetherWith slideOutHorizontally(slideSpec(returning)) { end * it }
} else {
    slideInHorizontally(slideSpec(returning)) { end * it } togetherWith ExitTransition.KeepUntilTransitionsFinished
}

/** Tracks the visible fraction of the stationary page on its AnimatedContent transition. */
@Composable
fun Transition<EnterExitState>.animateNavigationSlideCoverage(returning: Boolean): State<Float> =
    animateFloat(transitionSpec = { slideSpec(returning) }, label = "navigation underlay") {
        if (it == EnterExitState.Visible) 1f else 0f
    }

/** Clips the stationary page so its visible edge follows the moving page on every frame. */
fun Modifier.clipNavigationUnderlay(coverage: State<Float>, end: Int): Modifier = drawWithContent {
    val visibleWidth = (size.width * coverage.value.coerceIn(0f, 1f)).roundToInt().toFloat()
    val left = if (end == 1) 0f else size.width - visibleWidth
    val right = if (end == 1) visibleWidth else size.width
    clipRect(left = left, right = right) { this@drawWithContent.drawContent() }
}

/** Multiple entries can share a transition, so the container takes one phase lock for their lifetime. */
class NavigationBackdrop(private val clock: BackdropClock?) {
    private var users by mutableIntStateOf(0)
    private var lock: AutoCloseable? = null
    val active: Boolean get() = users > 0

    fun acquire(): AutoCloseable {
        if (users++ == 0) lock = clock?.lockPhase()
        return AutoCloseable {
            if (--users == 0) {
                lock?.close()
                lock = null
            }
        }
    }
}

/**
 * Wraps one composed page entry inside a sliding container: locks the backdrop clock while moving,
 * clips the stationary underlay to the uncovered viewport, gates input/focus/a11y on the retired
 * entry, and prevents a back gesture from hitting the outgoing page twice.
 */
@Composable
fun NavigationSlideEntry(
    transition: Transition<EnterExitState>,
    active: Boolean,
    animate: Boolean,
    phase: NavigationBackdrop,
    direction: NavigationSlideDirection,
    end: Int,
    content: @Composable () -> Unit,
) {
    val moving = animate && (!active || transition.currentState != transition.targetState || transition.isRunning)
    if (moving) {
        DisposableEffect(phase) {
            val lock = phase.acquire()
            onDispose { lock.close() }
        }
    }

    val isTarget = LocalGlassNavigationTarget.current && active
    val inProgress = LocalGlassNavigationInProgress.current || moving || phase.active
    val overlayHost = LocalGlassOverlayHost.current
    val navToken = remember { Any() }
    DisposableEffect(overlayHost, navToken, inProgress) {
        overlayHost?.setNavigationTransitionActive(navToken, inProgress)
        onDispose { overlayHost?.setNavigationTransitionActive(navToken, false) }
    }
    val owner = rememberNavigationEventDispatcherOwner()
    SideEffect { owner.navigationEventDispatcher.isEnabled = isTarget }
    CompositionLocalProvider(
        LocalNavigationEventDispatcherOwner provides owner,
        LocalGlassNavigationTarget provides isTarget,
        LocalGlassNavigationInProgress provides inProgress,
    ) {
        val underlay = when (direction) {
            NavigationSlideDirection.Push -> !active
            NavigationSlideDirection.Pop -> active
            NavigationSlideDirection.Instant -> false
        }
        val clip = if (underlay) {
            val coverage = transition.animateNavigationSlideCoverage(returning = direction == NavigationSlideDirection.Pop)
            Modifier.clipNavigationUnderlay(coverage, end)
        } else {
            Modifier
        }
        Box(Modifier.fillMaxSize().navigationInputGate(isTarget).then(clip)) {
            if (active || animate) content()
        }
        NavigationBackHandler(
            state = rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = !isTarget,
            onBackCompleted = {},
        )
    }
}

private class SlideStateHistory<S>(var state: S) {
    var generation = 0
    var layer = 0f
}

private data class SlideDecision(
    val direction: NavigationSlideDirection,
    val generation: Int,
    val layer: Float,
)

/**
 * Full-page state switch using the same Push / Pop side slide and underlay clipping as
 * [com.saschl.cameragps.ui.nav.AlphaNavDisplay], for routes hosted outside a Navigation 3 stack.
 */
@Composable
fun <S> NavigationSlideBox(
    state: S,
    directionOf: (from: S, to: S) -> NavigationSlideDirection,
    modifier: Modifier = Modifier,
    content: @Composable (S) -> Unit,
) {
    val target by rememberUpdatedState(state)
    val parentMoving = LocalGlassNavigationInProgress.current
    val animate = LocalMotionPolicy.current.animate && !parentMoving
    val motionEnabled by rememberUpdatedState(animate)
    val backdrop = LocalBackdropClock.current
    val phase = remember(backdrop) { NavigationBackdrop(backdrop) }
    val history = remember { SlideStateHistory(state) }

    val (direction, generation, layer) = remember(state, animate) {
        val previous = history.state
        if (previous == state) {
            return@remember SlideDecision(NavigationSlideDirection.Instant, history.generation, history.layer)
        }
        val raw = if (!animate) NavigationSlideDirection.Instant else directionOf(previous, state)
        val nextGeneration = if (raw == NavigationSlideDirection.Instant) history.generation + 1 else history.generation
        val nextLayer = when (raw) {
            NavigationSlideDirection.Push -> history.layer + 1f
            NavigationSlideDirection.Pop -> history.layer - 1f
            NavigationSlideDirection.Instant -> 0f
        }
        SlideDecision(raw, nextGeneration, nextLayer)
    }
    SideEffect {
        if (history.state != state) {
            sceneLog.i { "phase=replace from=${history.state} to=$state motion=$direction" }
            history.state = state
            history.generation = generation
            history.layer = layer
        }
    }

    val entryDirection by rememberUpdatedState(direction)
    val end = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    val entryEnd by rememberUpdatedState(end)

    key(generation) {
        AnimatedContent(
            targetState = state,
            modifier = modifier.clipToBounds(),
            transitionSpec = {
                when (direction) {
                    NavigationSlideDirection.Push -> navigationSlide(end, returning = false).apply {
                        targetContentZIndex = layer
                    }.using(null)
                    NavigationSlideDirection.Pop -> navigationSlide(end, returning = true).apply {
                        targetContentZIndex = layer
                    }.using(null)
                    NavigationSlideDirection.Instant ->
                        (EnterTransition.None togetherWith ExitTransition.None).using(null)
                }
            },
            label = "navigation slide box",
        ) { branch ->
            NavigationSlideEntry(
                transition = transition,
                active = branch == target,
                animate = motionEnabled,
                phase = phase,
                direction = entryDirection,
                end = entryEnd,
            ) {
                content(branch)
            }
        }
    }
}
