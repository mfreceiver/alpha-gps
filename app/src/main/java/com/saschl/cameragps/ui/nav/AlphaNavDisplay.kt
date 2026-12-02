package com.saschl.cameragps.ui.nav

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.rememberNavigationEventState
import androidx.navigation3.scene.rememberSceneState
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventState
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassNavigationInProgress
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassNavigationTarget
import com.sasch.cameragps.sharednew.ui.components.glass.navigationInputGate
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.LocalBackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.LocalMotionPolicy
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens.Pace

internal enum class NavigationMotion { Push, Pop, Instant }

internal fun navigationMotion(isPop: Boolean, restricted: Boolean, entryCountChange: Int): NavigationMotion =
    when {
        restricted -> NavigationMotion.Instant
        isPop && entryCountChange < 0 -> NavigationMotion.Pop
        !isPop && entryCountChange > 0 -> NavigationMotion.Push
        else -> NavigationMotion.Instant
    }

@Composable
internal fun <T : NavKey> AlphaNavDisplay(
    backStack: List<T>,
    onBack: (Int) -> Unit,
    modifier: Modifier = Modifier,
    instantWhen: (from: T, to: T) -> Boolean = { _, _ -> false },
    content: @Composable (T) -> NavEntry<T>,
) {
    val stack = backStack.toList()
    val target by rememberUpdatedState(stack.last())
    val parentMoving = LocalGlassNavigationInProgress.current
    val animate = LocalMotionPolicy.current.animate && !parentMoving
    val motionEnabled by rememberUpdatedState(animate)
    val backdrop = LocalBackdropClock.current
    val phase = remember(backdrop) { NavigationBackdrop(backdrop) }

    val history = remember { NavigationHistory(stack) }
    val (motion, generation) = remember(stack, animate) {
        val previous = history.stack
        val countChange = stack.size - previous.size
        val commonSize = minOf(previous.size, stack.size)
        val replacesEntries = previous.take(commonSize) != stack.take(commonSize)
        val restricted = !animate || replacesEntries || instantWhen(previous.last(), stack.last())
        val motion = navigationMotion(countChange < 0, restricted, countChange)
        val snap = motion == NavigationMotion.Instant && previous != stack
        motion to if (snap) history.generation + 1 else history.generation
    }
    SideEffect {
        history.stack = stack
        history.generation = generation
    }

    // Keep saved entry state across a snap, which discards even an already interrupted transition.
    val decorator = rememberSaveableStateHolderNavEntryDecorator<T>()
    val entries = stack.map { destination ->
        key(destination) {
            val entry = content(destination)
            val latestEntry by rememberUpdatedState(entry)
            remember(entry.contentKey, entry.metadata, phase) {
                NavEntry<T>(navEntry = entry) {
                    NavigationEntry(active = destination == target, animate = motionEnabled, phase = phase) {
                        latestEntry.Content()
                    }
                }
            }
        }
    }
    val decorated = rememberDecoratedNavEntries(entries, listOf(decorator))
    val end = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1

    // Register the stack before its pages so page-local handlers keep priority.
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = stack.size > 1,
        onBackCompleted = { onBack(1) },
    )
    key(generation) {
        val scene = rememberSceneState(decorated, sceneStrategies = emptyList(), onBack = { onBack(1) })
        // This state is deliberately independent of the completion handler above.
        val idleEvents = rememberNavigationEventState(scene)
        NavDisplay(
            sceneState = scene,
            navigationEventState = idleEvents,
            modifier = modifier.clipToBounds(),
            sizeTransform = null,
            transitionSpec = {
                if (motion == NavigationMotion.Push) {
                    slideInHorizontally(MotionTokens.spec(Pace.Long)) { width -> end * width } togetherWith
                        // Visually None. Keep the stationary underlay until the moving page covers it.
                        ExitTransition.KeepUntilTransitionsFinished
                } else {
                    EnterTransition.None togetherWith ExitTransition.None
                }
            },
            popTransitionSpec = {
                if (motion == NavigationMotion.Pop) {
                    EnterTransition.None togetherWith slideOutHorizontally(
                        MotionTokens.spec(Pace.Medium, MotionTokens.Leaving),
                    ) { width -> end * width }
                } else {
                    EnterTransition.None togetherWith ExitTransition.None
                }
            },
        )
    }
}

@Composable
internal fun RootNavigationBackHandler(backStack: List<NavKey>, onBack: () -> Unit) {
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = backStack.size == 1,
        onBackCompleted = onBack,
    )
}

@Composable
private fun NavigationEntry(
    active: Boolean,
    animate: Boolean,
    phase: NavigationBackdrop,
    content: @Composable () -> Unit,
) {
    val transition = LocalNavAnimatedContentScope.current.transition
    val moving = animate && (!active || transition.currentState != transition.targetState || transition.isRunning)
    if (moving) {
        DisposableEffect(phase) {
            val lock = phase.acquire()
            onDispose { lock.close() }
        }
    }

    val isTarget = LocalGlassNavigationTarget.current && active
    val inProgress = LocalGlassNavigationInProgress.current || moving || phase.active
    val owner = rememberNavigationEventDispatcherOwner()
    SideEffect { owner.navigationEventDispatcher.isEnabled = isTarget }
    CompositionLocalProvider(
        LocalNavigationEventDispatcherOwner provides owner,
        LocalGlassNavigationTarget provides isTarget,
        LocalGlassNavigationInProgress provides inProgress,
    ) {
        // The page itself is gated, not only a GlassBackground it may or may not have.
        Box(Modifier.fillMaxSize().navigationInputGate(isTarget)) {
            if (active || animate) content()
        }
        // This guard is scoped to the retired entry. Shared dispatch skips the entire entry,
        // so an outgoing guard cannot outrank the target page or its modal overlays.
        NavigationBackHandler(
            state = rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = !isTarget,
            onBackCompleted = {},
        )
    }
}

private class NavigationHistory<T>(var stack: List<T>, var generation: Int = 0)

/** Multiple entries can share a transition, so the stack takes one phase lock for their lifetime. */
private class NavigationBackdrop(private val clock: BackdropClock?) {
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
