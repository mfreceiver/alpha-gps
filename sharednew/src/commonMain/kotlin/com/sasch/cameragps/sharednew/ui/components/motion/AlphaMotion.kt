package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens.Pace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Immutable
data class MotionPolicy(val reduced: Boolean, val visible: Boolean) {
    val animate: Boolean get() = visible && !reduced
}

val LocalMotionPolicy = compositionLocalOf { MotionPolicy(reduced = true, visible = false) }

private class ActivityClock(private val scope: CoroutineScope) {
    val phase = Animatable(0f)
    private var subscribers = 0
    private var job: Job? = null

    fun subscribe() {
        if (subscribers++ == 0) {
            job = scope.launch {
                phase.snapTo(0f)
                phase.animateTo(
                    targetValue = 1f,
                    animationSpec = infiniteRepeatable(tween(MotionTokens.ActivityCycleMs, easing = MotionTokens.Linear)),
                )
            }
        }
    }

    fun unsubscribe() {
        if (--subscribers == 0) {
            job?.cancel()
            job = null
        }
    }
}

private val LocalActivityClock = staticCompositionLocalOf<ActivityClock?> { null }

/** Uses the Compose effect context when present and the host's fallback scale otherwise. */
@Composable
fun ProvideAlphaMotion(
    visible: Boolean,
    platformScale: Float,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val scale = scope.coroutineContext[MotionDurationScale]?.scaleFactor ?: platformScale
    val policy = MotionPolicy(reduced = scale <= 0f, visible = visible)
    val activityClock = remember(policy.animate) { if (policy.animate) ActivityClock(scope) else null }
    CompositionLocalProvider(
        LocalMotionPolicy provides policy,
        LocalActivityClock provides activityClock,
        content = content,
    )
}

/** Shares one cycle in this motion scope while at least one visible indicator needs it. */
@Composable
internal fun rememberActivityPhase(visible: Boolean): State<Float>? {
    val clock = LocalActivityClock.current
    if (!visible || !LocalMotionPolicy.current.animate || clock == null) return null
    DisposableEffect(clock) {
        clock.subscribe()
        onDispose { clock.unsubscribe() }
    }
    return clock.phase.asState()
}

@Composable
internal fun ActivityIndicator(
    modifier: Modifier,
    active: Boolean,
    content: @Composable (Modifier, State<Float>?) -> Unit,
) {
    if (active && LocalMotionPolicy.current.animate) {
        var visible by remember { mutableStateOf(false) }
        val phase = rememberActivityPhase(visible)
        content(modifier.onVisibilityChanged(minFractionVisible = 0.01f) { visible = it }, phase)
    } else {
        content(modifier, null)
    }
}

/** Applies feedback to the drawn inner layer, inside the stable input and focus bounds. */
@Composable
fun Modifier.motionPress(pressed: Boolean, enabled: Boolean): Modifier {
    val scale = rememberPressScale(pressed, enabled)
    return graphicsLayer {
        val current = scale.value
        scaleX = current
        scaleY = current
    }
}

@Composable
internal fun Modifier.motionPress(interaction: InteractionSource, enabled: Boolean): Modifier {
    if (!enabled) return this
    val pressed by interaction.collectIsPressedAsState()
    return motionPress(pressed, enabled)
}

@Composable
internal fun rememberPressScale(
    pressed: Boolean,
    enabled: Boolean,
    pressedScale: Float = MotionTokens.PressedScale,
): State<Float> = rememberMotionFloat(
    target = if (pressed && enabled) pressedScale else 1f,
    pace = Pace.Short,
    label = "press",
    enabled = enabled,
)

@Composable
internal fun rememberMotionFloat(
    target: Float,
    pace: Pace,
    label: String,
    enabled: Boolean = true,
): State<Float> =
    if (enabled && LocalMotionPolicy.current.animate) {
        animateFloatAsState(target, MotionTokens.spec(pace), label = label)
    } else {
        rememberUpdatedState(target)
    }

private class ReplacementHistory(var key: Any?, var running: Animatable<Float, *>? = null)

/** Only the current content is drawn. A second change during the short animation lands immediately. */
@Composable
internal fun rememberReplacementProgress(contentKey: Any?, enabled: Boolean = true): State<Float>? {
    val animate = enabled && LocalMotionPolicy.current.animate
    val history = remember(LocalDensity.current, LocalLayoutDirection.current) { ReplacementHistory(contentKey) }
    val progress = remember(history, contentKey, animate) {
        val enter = animate && history.key != contentKey && history.running == null
        if (enter) Animatable(0f) else null
    }
    DisposableEffect(history, contentKey, progress) {
        history.key = contentKey
        history.running = progress
        onDispose { if (history.running === progress) history.running = null }
    }
    if (progress == null) return null
    LaunchedEffect(progress) {
        try {
            progress.animateTo(1f, MotionTokens.spec(Pace.Short))
        } finally {
            if (history.running === progress) history.running = null
        }
    }
    return progress.asState()
}

/** The current content keeps its natural measured height and full opacity. */
@Composable
internal fun Modifier.motionReplacement(contentKey: Any?): Modifier {
    val progress = rememberReplacementProgress(contentKey) ?: return this
    return graphicsLayer { translationY = (1f - progress.value) * MotionTokens.TextShift.toPx() }
}
