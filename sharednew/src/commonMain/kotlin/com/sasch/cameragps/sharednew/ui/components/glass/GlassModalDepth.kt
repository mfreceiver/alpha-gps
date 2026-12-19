package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.motion.LocalMotionPolicy
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.GlassTokens
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens.Pace
import kotlin.math.abs

/**
 * Declares whether an overlay requests subtle depth blur on the underlying page content.
 * Only [CapsuleDialog] and non-opaque [GlassBottomSheet] opt in to [Modal].
 */
enum class OverlayDepthRole { None, Modal }

/** Modal depth blur radius backed by [GlassTokens.modalDepth]. */
internal val DefaultModalDepthRadius: Dp
    get() = GlassTokens.modalDepth.radius

/** Hard ceiling for modal depth blur radius. */
internal val MaxModalDepthRadius: Dp = 8.dp

/**
 * Marks whether the current page opts in to modal depth blur behind G3 modal overlays.
 * Ordinary secondary pages ([com.sasch.cameragps.sharednew.ui.components.page.GlassPageScaffold])
 * provide `true`; photo browser, live view, viewer and special pages keep the default `false`.
 */
val LocalPageDepthEligible = compositionLocalOf { false }

/**
 * Conservative platform/layer budget signals for modal depth blur.
 * Wave 2 / Lane 1 & 3 can supply live low-RAM, power-save and layer-budget flags here.
 */
@Immutable
data class ModalDepthBudget(
    val lowRam: Boolean = false,
    val powerSave: Boolean = false,
    val layerBudgetAvailable: Boolean = false,
)

val LocalModalDepthBudget = compositionLocalOf { ModalDepthBudget() }

/** Clamps a requested depth blur radius to `[0.dp, MaxModalDepthRadius]`. */
internal fun resolveModalDepthRadiusDp(requested: Dp = DefaultModalDepthRadius): Dp =
    requested.coerceIn(0.dp, MaxModalDepthRadius)

/**
 * Conservative three-layer blur budget gate: modal depth only runs in [GlassRenderMode.Blur],
 * outside low-RAM, power-save and active navigation transitions, and when [budgetAvailable] is true.
 */
internal fun isModalDepthBudgetAvailable(
    renderMode: GlassRenderMode,
    lowRam: Boolean,
    powerSave: Boolean,
    budgetAvailable: Boolean,
    navigationInProgress: Boolean = false,
): Boolean =
    renderMode == GlassRenderMode.Blur &&
        !lowRam &&
        !powerSave &&
        budgetAvailable &&
        !navigationInProgress

/**
 * Pure policy derived directly from live [GlassOverlayEntry] records (no separate counter):
 * - Enters while at least one showing modal entry opts in with [OverlayDepthRole.Modal].
 * - Stays active if a lower eligible entry is still showing when an upper one begins closing.
 * - Weakens immediately when the last eligible entry enters [OverlayPhase.Exiting].
 * - Leaves zero residual once entries finish closing or their page retires.
 */
internal fun shouldShowModalDepth(
    entries: List<GlassOverlayEntry>,
    pageEligible: Boolean,
    layerBudgetAvailable: Boolean,
    isPageOwnerEligible: ((Any?) -> Boolean)? = null,
): Boolean {
    if (!layerBudgetAvailable) return false
    if (isPageOwnerEligible == null && !pageEligible) return false
    return entries.any { entry ->
        val ownerAllowed = if (isPageOwnerEligible == null) {
            true
        } else if (entry.pageOwner != null) {
            isPageOwnerEligible(entry.pageOwner)
        } else {
            pageEligible
        }
        ownerAllowed &&
            entry.phase == OverlayPhase.Showing &&
            entry.modal &&
            entry.depthRole == OverlayDepthRole.Modal
    }
}

/**
 * Animates modal depth progress between `0f` and `1f` at [Pace.Medium] using
 * [MotionTokens.Regular] on enter and [MotionTokens.Leaving] on exit.
 * Re-opening mid-close reverses continuously from the current value.
 * Drops straight to the target when motion is disabled or [allowAnimation] becomes false.
 */
@Composable
internal fun rememberModalDepthProgress(
    active: Boolean,
    allowAnimation: Boolean = true,
    snapToZero: Boolean = false,
): State<Float> {
    val animate = allowAnimation && LocalMotionPolicy.current.animate
    val progress = remember { Animatable(if (active && !animate && !snapToZero) 1f else 0f) }
    LaunchedEffect(active, animate, snapToZero) {
        val target = if (active && !snapToZero) 1f else 0f
        if (snapToZero || !animate) {
            progress.snapTo(target)
        } else if (progress.value != target) {
            val remaining = abs(target - progress.value)
            val easing = if (active) MotionTokens.Regular else MotionTokens.Leaving
            progress.animateTo(
                targetValue = target,
                animationSpec = MotionTokens.spec(Pace.Medium, easing, remaining),
            )
        }
    }
    return progress.asState()
}

/**
 * Applies a clamped depth blur to the lower page content layer when [radiusPx] returns `> 0f`.
 * Read inside the graphics layer so frame updates avoid recomposition.
 */
expect fun Modifier.glassPageDepth(radiusPx: () -> Float): Modifier
