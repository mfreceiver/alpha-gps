package com.saschl.cameragps.ui.nav

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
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
import androidx.compose.runtime.snapshots.Snapshot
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
import com.diamondedge.logging.logging
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassNavigationInProgress
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassNavigationTarget
import com.sasch.cameragps.sharednew.ui.components.glass.navigationInputGate
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.FallbackMotion
import com.sasch.cameragps.sharednew.ui.components.motion.LocalBackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.LocalMotionPolicy
import com.sasch.cameragps.sharednew.ui.components.motion.LocalSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKind
import com.sasch.cameragps.sharednew.ui.components.motion.SceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.TransitionRecipe
import com.sasch.cameragps.sharednew.ui.components.motion.TransitionSpec
import com.sasch.cameragps.sharednew.ui.components.motion.animateNavigationSlideCoverage
import com.sasch.cameragps.sharednew.ui.components.motion.clipNavigationUnderlay
import com.sasch.cameragps.sharednew.ui.components.motion.navigationSlide
import com.sasch.cameragps.sharednew.ui.components.motion.sceneFallbackMotion

private val sceneLog = logging("AlphaScene")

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
    edgeSpec: (from: T, to: T) -> TransitionSpec,
    content: @Composable (T) -> NavEntry<T>,
) {
    val stack = backStack.toList()
    val target by rememberUpdatedState(stack.last())
    val parentMoving = LocalGlassNavigationInProgress.current
    val animate = LocalMotionPolicy.current.animate && !parentMoving
    val motionEnabled by rememberUpdatedState(animate)
    val backdrop = LocalBackdropClock.current
    val phase = remember(backdrop) { NavigationBackdrop(backdrop) }

    val host = LocalSceneTransitionHost.current
    val history = remember { NavigationHistory(stack) }
    val (motion, generation, flight, recipe, reason) = remember(stack, animate) {
        val previous = history.stack
        if (previous == stack) {
            return@remember NavigationDecision(NavigationMotion.Instant, history.generation, history.flight)
        }
        val countChange = stack.size - previous.size
        val isPop = countChange < 0
        val commonSize = minOf(previous.size, stack.size)
        val singleStep = countChange == 1 || countChange == -1
        val replacesEntries = previous.take(commonSize) != stack.take(commonSize)
        val spec = if (singleStep) edgeSpec(previous.last(), stack.last()) else null
        val restricted = !animate || replacesEntries || spec?.recipe == TransitionRecipe.Instant
        val flight = spec?.flight?.takeIf { !restricted && it.returning == isPop }
        // Sample the handoff once per commit. Its expiry or completion must never start a slide.
        val (pending, active) = Snapshot.withoutReadObservation {
            host?.pending?.value to host?.active?.value
        }
        val matchingPending = flight != null && pending?.kind == flight.kind &&
            pending.key == flight.key && pending.returning == isPop
        val matchingActive = flight != null && active?.kind == flight.kind &&
            active.key == flight.key && active.returning == isPop
        val handoff = flight.takeIf { matchingPending || matchingActive }
        // A slide follows the stack, whatever direction the table named for the recipe.
        val motion = when {
            restricted || handoff != null -> NavigationMotion.Instant
            spec?.recipe is TransitionRecipe.InPlace -> NavigationMotion.Instant
            else -> navigationMotion(isPop, restricted = false, entryCountChange = countChange)
        }
        val recipe = spec?.recipe ?: when {
            replacesEntries -> TransitionRecipe.Instant
            isPop -> TransitionRecipe.PopSlide
            else -> TransitionRecipe.PushSlide
        }
        val reason = when {
            restricted -> "restricted"
            handoff != null -> "handoff"
            recipe is TransitionRecipe.InPlace -> "in-place"
            else -> null
        }
        NavigationDecision(
            motion,
            if (motion == NavigationMotion.Instant) history.generation + 1 else history.generation,
            handoff,
            recipe,
            reason,
        )
    }
    SideEffect {
        if (history.stack != stack) {
            sceneLog.i {
                val previous = history.stack
                val commonEntries = previous.zip(stack).takeWhile { (old, new) -> old == new }.size
                val steps = maxOf(previous.size, stack.size) - commonEntries
                val reasonField = reason?.let { " reason=$it" }.orEmpty()
                val stepsField = if (steps > 1) " steps=$steps" else ""
                "phase=navigate from=${previous.last()} to=${stack.last()} recipe=$recipe motion=$motion$reasonField$stepsField"
            }
        }
        if (history.stack != stack && host != null) {
            val pending = host.pending.value
            if (pending?.kind == SceneKind.Title &&
                (flight?.kind != pending.kind || flight.key != pending.key || flight.returning != pending.returning)
            ) {
                host.cancel(pending.key)
            }
            val active = host.active.value
            if (active?.kind == SceneKind.Title &&
                (flight?.kind != active.kind || flight.key != active.key || flight.returning != active.returning)
            ) {
                host.cancel(active.key)
            }
            // A fallback nobody claimed must not be replayed by the page this commit installs.
            host.fallback.value?.let { event ->
                if (flight == null || event.key != flight.key || event.returning != flight.returning) {
                    host.consumeFallback(event.generation)
                }
            }
        }
        history.stack = stack
        history.generation = generation
        history.flight = flight
    }

    val entryMotion by rememberUpdatedState(motion)
    val end = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    val entryEnd by rememberUpdatedState(end)

    // Keep saved entry state across a snap, which discards even an already interrupted transition.
    val decorator = rememberSaveableStateHolderNavEntryDecorator<T>()
    val entries = stack.map { destination ->
        key(destination) {
            val entry = content(destination)
            val latestEntry by rememberUpdatedState(entry)
            remember(entry.contentKey, entry.metadata, phase) {
                NavEntry<T>(navEntry = entry) {
                    NavigationEntry(
                        active = destination == target,
                        animate = motionEnabled,
                        phase = phase,
                        motion = entryMotion,
                        end = entryEnd,
                    ) {
                        latestEntry.Content()
                    }
                }
            }
        }
    }
    val decorated = rememberDecoratedNavEntries(entries, listOf(decorator))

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
            modifier = modifier.clipToBounds().sceneFallbackMotion(flight?.key, flight?.returning),
            sizeTransform = null,
            transitionSpec = {
                if (motion == NavigationMotion.Push) {
                    navigationSlide(end, returning = false)
                } else {
                    EnterTransition.None togetherWith ExitTransition.None
                }
            },
            popTransitionSpec = {
                if (motion == NavigationMotion.Pop) {
                    navigationSlide(end, returning = true)
                } else {
                    EnterTransition.None togetherWith ExitTransition.None
                }
            },
        )
    }
}

/** Let the commit retire an interrupted forward handoff before measuring the return page. */
internal fun SceneTransitionHost.captureNavigationTitleOnBack(
    key: Any,
    fallback: FallbackMotion = FallbackMotion.PopSlide,
) {
    val flight = active.value
    val request = pending.value
    if (flight?.kind == SceneKind.Title && flight.key == key) return
    if (request?.kind == SceneKind.Title && request.key == key && !request.returning) return
    captureTitle(key, returning = true, fallback = fallback)
}

@Composable
internal fun RootNavigationBackHandler(backStack: List<NavKey>, onBack: () -> Unit) {
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = backStack.size == 1,
        onBackCompleted = onBack,
    )
}

/**
 * One composed stack entry, as [AlphaNavDisplay] installs it.
 *
 * An outgoing entry stays in composition until its transition has finished or snapped
 * (`active || animate` below). Disposal therefore reports "no longer part of a transition", not
 * that a navigation was committed: the commit is the back-stack change itself, and it can be
 * followed, interrupted or reversed while the old page is still composed. Pages must not use
 * `onDispose` (or `DisposableEffect` cleanup) as the signal to persist or to finalise a choice.
 */
@Composable
private fun NavigationEntry(
    active: Boolean,
    animate: Boolean,
    phase: NavigationBackdrop,
    motion: NavigationMotion,
    end: Int,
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
        val underlay = when (motion) {
            NavigationMotion.Push -> !active
            NavigationMotion.Pop -> active
            NavigationMotion.Instant -> false
        }
        val clip = if (underlay) {
            val coverage = transition.animateNavigationSlideCoverage(returning = motion == NavigationMotion.Pop)
            Modifier.clipNavigationUnderlay(coverage, end)
        } else {
            Modifier
        }
        Box(Modifier.fillMaxSize().navigationInputGate(isTarget).then(clip)) {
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

private data class NavigationDecision(
    val motion: NavigationMotion,
    val generation: Int,
    val flight: TransitionRecipe.Flight?,
    val recipe: TransitionRecipe = TransitionRecipe.Instant,
    val reason: String? = null,
)

private class NavigationHistory<T>(var stack: List<T>) {
    var generation = 0
    var flight: TransitionRecipe.Flight? = null
}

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
