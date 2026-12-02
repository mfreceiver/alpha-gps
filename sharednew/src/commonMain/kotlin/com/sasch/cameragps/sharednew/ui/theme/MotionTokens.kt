package com.sasch.cameragps.sharednew.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

/**
 * Shared timings and geometry for decorative motion at system scale 1×.
 * Permissions, measured progress, status colors, action availability, lifecycle changes,
 * live frames, sensitive content, layout breakpoints, active scrolling, and restored first
 * frames update immediately.
 */
object MotionTokens {
    /** Press, release, in-place replacement, and small exits. */
    const val ShortMs = 120

    /** Card, menu, and hint entrances, indicator movement, and large exits. */
    const val MediumMs = 200

    /** Forward navigation, photo expansion, and tall panel entrances. */
    const val LongMs = 280

    /** One cycle of an indeterminate indicator or decorative activity pulse. */
    const val ActivityCycleMs = 1200

    /** Scale of the drawn inner layer during a press. */
    const val PressedScale = 0.97f

    /** Peak scale of a decorative activity pulse. */
    const val ActivityPeakScale = 1.12f

    /** Alpha for muted, non-text images. */
    const val MutedImageAlpha = 0.8f

    /** Maximum baseline shift for in-place text replacement. */
    val TextShift = 4.dp

    /** Maximum shift for anchored menus, rows, and hints. */
    val AnchorShift = 8.dp

    /** Maximum shift for centered dialogs and target-only page entrances. */
    val PanelShift = 12.dp

    /** Nominal duration for a complete transition. */
    enum class Pace(val ms: Int) { Short(ShortMs), Medium(MediumMs), Long(LongMs) }

    /** Entrances, press and release, discrete movement, and settling after release. */
    val Regular = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

    /** Exits from the current position, with a shared progress for panel and scrim. */
    val Leaving = CubicBezierEasing(0.4f, 0f, 1f, 1f)

    /** Direct input, measured values, and repeating phase. */
    val Linear = LinearEasing

    /** Rounds the clamped remaining duration up to a millisecond. Compose applies system scale. */
    fun <T> spec(pace: Pace, easing: Easing = Regular, remaining: Float = 1f): TweenSpec<T> =
        tween(durationMillis = ceil(pace.ms * remaining.coerceIn(0f, 1f)).toInt(), easing = easing)
}
