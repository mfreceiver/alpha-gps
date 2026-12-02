package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.animation.core.animate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens.Pace
import kotlin.math.abs

/** One progress for a panel and its scrim, including direct drag and interrupted transitions. */
internal class OverlayMotion(animateOnOpen: Boolean) {
    var progress by mutableFloatStateOf(if (animateOnOpen) 0f else 1f)
        private set

    private enum class Target { Enter, Drag, Settle, Exit }

    private var target = Target.Enter
    private var revision by mutableIntStateOf(0)

    private var dragStart = 0f
    var dragDistance = 0f
        private set

    fun open() = moveTo(Target.Enter)
    fun close() = moveTo(Target.Exit)
    fun startDrag() {
        dragStart = progress
        dragDistance = 0f
        moveTo(Target.Drag)
    }

    fun settleDrag() {
        if (target == Target.Drag) moveTo(Target.Settle)
    }

    fun dragBy(delta: Float) {
        if (target != Target.Drag) return
        dragDistance += delta
        progress = (dragStart - dragDistance).coerceIn(0f, 1f)
    }

    private fun moveTo(next: Target) {
        target = next
        revision++
    }

    @Composable
    fun Run(animate: Boolean, tall: Boolean, onExitFinished: () -> Unit) {
        val generation = revision
        LaunchedEffect(generation, animate) {
            val motion = target
            if (motion == Target.Drag) return@LaunchedEffect
            val end = if (motion == Target.Exit) 0f else 1f
            val start = progress
            if (animate && start != end) {
                val pace = when (motion) {
                    Target.Exit -> if (tall) Pace.Medium else Pace.Short
                    Target.Enter -> if (tall) Pace.Long else Pace.Medium
                    else -> Pace.Medium
                }
                val easing = if (motion == Target.Exit) MotionTokens.Leaving else MotionTokens.Regular
                animate(start, end, animationSpec = MotionTokens.spec(pace, easing, abs(end - start))) { value, _ ->
                    if (generation == revision) progress = value
                }
            }
            if (generation == revision) {
                progress = end
                if (motion == Target.Exit) onExitFinished()
            }
        }
    }
}
