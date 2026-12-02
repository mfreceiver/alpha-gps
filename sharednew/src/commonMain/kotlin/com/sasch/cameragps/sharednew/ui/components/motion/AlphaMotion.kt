package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.graphicsLayer
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens.Pace

@Immutable
data class MotionPolicy(val reduced: Boolean, val visible: Boolean) {
    val animate: Boolean get() = visible && !reduced
}

val LocalMotionPolicy = compositionLocalOf { MotionPolicy(reduced = true, visible = false) }

/** Uses the Compose effect context when present and the host's fallback scale otherwise. */
@Composable
fun ProvideAlphaMotion(
    visible: Boolean,
    platformScale: Float,
    content: @Composable () -> Unit,
) {
    val context = rememberCoroutineScope().coroutineContext
    val scale = context[MotionDurationScale]?.scaleFactor ?: platformScale
    val policy = MotionPolicy(reduced = scale <= 0f, visible = visible)
    CompositionLocalProvider(LocalMotionPolicy provides policy, content = content)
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
internal fun rememberPressScale(pressed: Boolean, enabled: Boolean): State<Float> {
    val target = if (pressed && enabled) MotionTokens.PressedScale else 1f
    return if (enabled && LocalMotionPolicy.current.animate) {
        animateFloatAsState(target, MotionTokens.spec(Pace.Short), label = "press")
    } else {
        rememberUpdatedState(target)
    }
}
