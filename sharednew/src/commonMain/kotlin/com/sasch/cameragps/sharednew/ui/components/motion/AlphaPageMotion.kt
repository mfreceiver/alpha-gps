package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens

/**
 * False only while the calling composition applies its very first frame.
 *
 * Read it once in the composable that owns a `when` / `if` switch and hand the value to [MotionEnter].
 * Content present from the first frame of a page (a page entering through navigation, a cold start)
 * then rests at once, while content that replaces other content later enters in place.
 */
@Composable
internal fun rememberCompositionSettled(): Boolean {
    val settled = remember { mutableStateOf(false) }
    SideEffect { settled.value = true }
    return settled.value
}

/**
 * 0 → 1 once over the medium pace when [settled]; rests at 1 for a new composition or reduced motion.
 *
 * Built on [rememberMotionFloat], so removing animations midway lands on the final state in the same frame.
 */
@Composable
internal fun rememberEnterProgress(settled: Boolean): State<Float> {
    val animate = settled && LocalMotionPolicy.current.animate
    val target = remember { mutableFloatStateOf(if (animate) 0f else 1f) }
    LaunchedEffect(Unit) { target.floatValue = 1f }
    return rememberMotionFloat(target.floatValue, MotionTokens.Pace.Medium, label = "enter")
}

/**
 * Draws [content] entering the place it already occupies: layout at once, then opacity 0 → 1 with a
 * slide of at most [shiftX] / [shiftY] when [settled]; the final state at once otherwise.
 *
 * Leaving is never animated here. The caller stops composing the content and the layout collapses
 * in the same frame; overlays own their own exit.
 */
@Composable
internal fun MotionEnter(
    settled: Boolean,
    modifier: Modifier = Modifier,
    shiftX: Dp = 0.dp,
    shiftY: Dp = MotionTokens.AnchorShift,
    content: @Composable () -> Unit,
) {
    val progress = rememberEnterProgress(settled)
    Box(
        modifier.graphicsLayer {
            val current = progress.value
            alpha = current
            translationX = (1f - current) * shiftX.toPx()
            translationY = (1f - current) * shiftY.toPx()
        },
    ) { content() }
}

/**
 * Text-only entrance beside [MotionEnter]: moves the text's pixels while links inside retain their
 * final hit coordinates.
 */
@Composable
internal fun Modifier.motionTextReveal(settled: Boolean): Modifier {
    val progress = rememberEnterProgress(settled)
    return drawWithContent {
        translate(top = (1f - progress.value) * MotionTokens.TextShift.toPx()) {
            this@drawWithContent.drawContent()
        }
    }.graphicsLayer { alpha = progress.value }
}

/**
 * Attach to the committed destination root. Holds it if mounted during a matching request
 * and plays a published fallback for [key]. [returning] limits both to one leg of the edge, so a
 * root left in place from the other leg never claims its event. Later captures leave the mounted
 * root in place.
 */
@Composable
fun Modifier.sceneFallbackMotion(key: Any?, returning: Boolean? = null): Modifier {
    val host = LocalSceneTransitionHost.current ?: return this
    if (key == null) return this
    val direction = LocalLayoutDirection.current
    val animate = LocalMotionPolicy.current.animate
    val heldGeneration = remember(host, key, returning) {
        Snapshot.withoutReadObservation {
            host.pending.value?.takeIf { it.isLegOf(key, returning) }?.generation
        }
    }
    val event = host.fallback.value?.takeIf { it.isLegOf(key, returning) }
    val progress = key(host, event?.generation) {
        if (event == null) null else {
            DisposableEffect(host, event.generation) {
                host.beginFallback(event.generation)
                onDispose { host.consumeFallback(event.generation) }
            }
            // A flight that already took off leaves this content on screen: only the shared
            // element needs a place to land, and it gets one in the same frame.
            if (!animate || event.afterTakeoff || event.motion == FallbackMotion.None) {
                SideEffect { host.consumeFallback(event.generation) }
                null
            } else {
                val target = remember { mutableFloatStateOf(0f) }
                LaunchedEffect(Unit) { target.floatValue = 1f }
                animateFloatAsState(
                    target.floatValue, MotionTokens.spec(MotionTokens.Pace.Medium),
                    label = "scene fallback", finishedListener = { host.consumeFallback(event.generation) },
                )
            }
        }
    }
    return graphicsLayer {
        // Layout can reject the target after this modifier composed. Start at zero on that draw,
        // unless the flight had already revealed this content.
        val current = host.fallback.value?.takeIf { it.isLegOf(key, returning) && animate }
        val fraction = when {
            current == null || current.afterTakeoff -> 1f
            current.generation == event?.generation -> progress?.value ?: 1f
            else -> 0f
        }
        applyDestinationMotion(current?.motion ?: FallbackMotion.None, direction, fraction)
        if (heldGeneration != null && host.pending.value?.generation == heldGeneration &&
            host.blockedReason() == null
        ) alpha = 0f
    }
}

private fun ScenePending?.isLegOf(key: Any, returning: Boolean?): Boolean =
    this != null && this.key == key && (returning == null || this.returning == returning)

private fun SceneFallbackEvent?.isLegOf(key: Any, returning: Boolean?): Boolean =
    this != null && this.key == key && (returning == null || this.returning == returning)

private fun GraphicsLayerScope.applyDestinationMotion(
    motion: FallbackMotion,
    direction: LayoutDirection,
    progress: Float,
) {
    val end = if (direction == LayoutDirection.Rtl) -1 else 1
    val remaining = 1f - progress
    alpha = if (motion == FallbackMotion.None) 1f else progress
    translationX = when (motion) {
        FallbackMotion.ShiftFromEnd, FallbackMotion.PushSlide -> end * MotionTokens.AnchorShift.toPx() * remaining
        FallbackMotion.ShiftFromStart, FallbackMotion.PopSlide -> -end * MotionTokens.AnchorShift.toPx() * remaining
        else -> 0f
    }
    translationY = if (motion == FallbackMotion.ShiftFromBottom) MotionTokens.PanelShift.toPx() * remaining else 0f
}

private class CommittedState<S>(var value: S)

/**
 * Replaces the current branch in its final layout. Call [SceneTransitionHost.capture] with the same
 * edge spec before changing [state]. A flight without a matching capture uses its local entrance,
 * unless motion is off or an overlay blocks the scene, when it lands at once like any other cut.
 * Use [TransitionRecipe.InPlace] for direct entrances and [TransitionRecipe.Instant] for a cut.
 *
 * [state] is the coarse branch key of the page (which route is showing). Each change disposes and
 * recreates the branch, so keep scroll positions and other retained state outside this container.
 */
@Composable
fun <S> StateTransitionBox(
    state: S,
    specOf: (from: S, to: S) -> TransitionSpec,
    modifier: Modifier = Modifier,
    content: @Composable (S) -> Unit,
) {
    val host = LocalSceneTransitionHost.current
    val committed = remember { CommittedState(state) }
    val recipe = remember(state) {
        if (committed.value == state) TransitionRecipe.Instant else specOf(committed.value, state).recipe
    }
    val flight = recipe as? TransitionRecipe.Flight
    val captured = remember(state, host) {
        Snapshot.withoutReadObservation {
            host?.pending?.value?.let {
                flight != null && it.key == flight.key && it.kind == flight.kind &&
                    it.returning == flight.returning
            } == true
        }
    }
    // Sampled once per commit: a flight refused by the policy or by an overlay is a cut.
    val blocked = remember(state, host) {
        Snapshot.withoutReadObservation { host?.blockedReason() != null }
    }
    val fallback = when (recipe) {
        is TransitionRecipe.InPlace -> recipe.motion
        is TransitionRecipe.Flight -> if (blocked) FallbackMotion.None else recipe.fallback
        else -> FallbackMotion.None
    }
    val animate = LocalMotionPolicy.current.animate
    SideEffect {
        if (committed.value != state) {
            sceneLog.i {
                val motion = when {
                    captured -> flight
                    animate -> fallback
                    else -> FallbackMotion.None
                }
                "phase=replace from=${committed.value} to=$state recipe=$recipe captured=$captured motion=$motion"
            }
            committed.value = state
        }
    }

    key(state) {
        val root = if (flight != null && captured) {
            modifier.sceneFallbackMotion(flight.key, flight.returning)
        } else {
            if (fallback == FallbackMotion.None) modifier else {
                val progress = rememberEnterProgress(settled = true)
                val direction = LocalLayoutDirection.current
                modifier.graphicsLayer { applyDestinationMotion(fallback, direction, progress.value) }
            }
        }
        Box(root, propagateMinConstraints = true) { content(state) }
    }
}

/** Records the first composition of a page whose branches are owned by the platform host. */
@Composable
fun rememberHostedPageSettled(): Boolean = rememberCompositionSettled()

/** Runs the shared entrance on the committed branch of a platform-hosted page. */
@Composable
fun HostedPageEnter(
    settled: Boolean,
    modifier: Modifier = Modifier,
    shiftFromEnd: Boolean = false,
    shiftY: Dp = MotionTokens.AnchorShift,
    content: @Composable () -> Unit,
) {
    val endShift = when {
        !shiftFromEnd -> 0.dp
        LocalLayoutDirection.current == LayoutDirection.Rtl -> -MotionTokens.AnchorShift
        else -> MotionTokens.AnchorShift
    }
    MotionEnter(settled, modifier, shiftX = endShift, shiftY = shiftY, content = content)
}

/** Applies the shared in-place replacement to content supplied by a platform host. */
@Composable
fun Modifier.hostedContentReplacement(contentKey: Any?): Modifier = motionReplacement(contentKey)
