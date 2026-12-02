package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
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
