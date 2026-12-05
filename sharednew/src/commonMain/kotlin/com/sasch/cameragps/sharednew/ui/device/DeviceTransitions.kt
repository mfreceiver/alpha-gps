package com.sasch.cameragps.sharednew.ui.device

import com.sasch.cameragps.sharednew.ui.components.motion.FallbackMotion
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKey
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKind
import com.sasch.cameragps.sharednew.ui.components.motion.TransitionRecipe
import com.sasch.cameragps.sharednew.ui.components.motion.TransitionSpec

/** Null is the device list. A detail route is identified by its association. */
fun deviceTransition(
    from: SceneKey.DeviceTitle?,
    to: SceneKey.DeviceTitle?,
    reopening: SceneKey.DeviceTitle? = null,
): TransitionSpec = when {
    from == to || (to != null && to == reopening) -> TransitionSpec(TransitionRecipe.Instant)
    to != null -> TransitionSpec(
        TransitionRecipe.Flight(to, SceneKind.Title, returning = false, FallbackMotion.ShiftFromEnd),
    )
    else -> TransitionSpec(
        TransitionRecipe.Flight(checkNotNull(from), SceneKind.Title, returning = true, FallbackMotion.ShiftFromStart),
    )
}

/** A tile tap can capture before opening, except when interrupting its own return flight. */
fun deviceTitleOpenCapture(
    key: SceneKey.DeviceTitle,
    reopening: SceneKey.DeviceTitle?,
): TransitionSpec? = if (key == reopening) null else deviceTransition(null, key)

/** The list after its camera was removed: it arrives like a return that has no tile to fly back to. */
fun deviceRemovedTransition(from: SceneKey.DeviceTitle): TransitionSpec =
    TransitionSpec(TransitionRecipe.InPlace(FallbackMotion.ShiftFromStart))

fun toolTransition(key: SceneKey.ToolShell, returning: Boolean = false): TransitionSpec =
    TransitionSpec(TransitionRecipe.Flight(key, SceneKind.Shell, returning, FallbackMotion.ShiftFromBottom))
