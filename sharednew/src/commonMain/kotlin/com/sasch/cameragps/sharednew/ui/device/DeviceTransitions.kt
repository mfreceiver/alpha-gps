package com.sasch.cameragps.sharednew.ui.device

import com.sasch.cameragps.sharednew.ui.components.motion.FallbackMotion
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKey
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKind
import com.sasch.cameragps.sharednew.ui.components.motion.TransitionRecipe
import com.sasch.cameragps.sharednew.ui.components.motion.TransitionSpec

// A future forward title flight can replace this recipe while retaining ShiftFromEnd as its fallback.
private val OpenDevice = TransitionSpec(TransitionRecipe.InPlace(FallbackMotion.ShiftFromEnd))

/** Null is the device list. A detail route is identified by its association. */
fun deviceTransition(
    from: SceneKey.DeviceTitle?,
    to: SceneKey.DeviceTitle?,
    reopening: SceneKey.DeviceTitle? = null,
): TransitionSpec = when {
    from == to || (to != null && to == reopening) -> TransitionSpec(TransitionRecipe.Instant)
    to != null -> OpenDevice
    else -> TransitionSpec(
        TransitionRecipe.Flight(checkNotNull(from), SceneKind.Title, returning = true, FallbackMotion.ShiftFromStart),
    )
}

/** The list after its camera was removed: it arrives like a return that has no tile to fly back to. */
fun deviceRemovedTransition(from: SceneKey.DeviceTitle): TransitionSpec =
    TransitionSpec(TransitionRecipe.InPlace(FallbackMotion.ShiftFromStart))

fun toolTransition(key: SceneKey.ToolShell, returning: Boolean = false): TransitionSpec =
    TransitionSpec(TransitionRecipe.Flight(key, SceneKind.Shell, returning, FallbackMotion.ShiftFromBottom))
