package com.sasch.cameragps.sharednew.ui.components.motion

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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens.Pace
import kotlin.math.roundToInt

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
