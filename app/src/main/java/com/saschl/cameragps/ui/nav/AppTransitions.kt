package com.saschl.cameragps.ui.nav

import androidx.navigation3.runtime.NavKey
import com.saschl.cameragps.AppDestination
import com.sasch.cameragps.sharednew.ui.components.motion.FallbackMotion
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKey
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKind
import com.sasch.cameragps.sharednew.ui.components.motion.TransitionRecipe
import com.sasch.cameragps.sharednew.ui.components.motion.TransitionSpec
import com.saschl.cameragps.ui.HelpDestination
import com.saschl.cameragps.ui.settings.SettingsDestination

internal fun rootEdgeSpec(from: NavKey, to: NavKey): TransitionSpec = when {
    from == AppDestination.Welcome && to == AppDestination.Devices -> TransitionSpec(TransitionRecipe.Instant)
    (from as? AppDestination.Troubleshooting)?.topic != null ||
        (to as? AppDestination.Troubleshooting)?.topic != null -> TransitionSpec(TransitionRecipe.Instant)
    from == AppDestination.Help && to == AppDestination.Troubleshooting() ->
        titleFlight(SceneKey.HelpTroubleshooting, returning = false)
    from == AppDestination.Troubleshooting() && to == AppDestination.Help ->
        titleFlight(SceneKey.HelpTroubleshooting, returning = true)
    else -> slide(returning = rootDepth(from) > rootDepth(to))
}

private fun rootDepth(destination: NavKey): Int = when (destination) {
    AppDestination.Welcome, AppDestination.Devices -> 0
    AppDestination.Settings -> 1
    AppDestination.Help, AppDestination.Logs -> 2
    is AppDestination.Troubleshooting -> 3
    AppDestination.BackgroundConditions -> 4
    else -> 0
}

internal fun settingsEdgeSpec(from: NavKey, to: NavKey): TransitionSpec = when {
    from == SettingsDestination.Overview && to is SettingsDestination.Section ->
        titleFlight(SceneKey.SettingsSection(to.id), returning = false)
    from is SettingsDestination.Section && to == SettingsDestination.Overview ->
        titleFlight(SceneKey.SettingsSection(from.id), returning = true)
    else -> slide(returning = false)
}

internal fun helpEdgeSpec(from: NavKey, to: NavKey): TransitionSpec = when {
    from == HelpDestination.Faq && to == HelpDestination.About ->
        titleFlight(SceneKey.HelpAbout, returning = false)
    from == HelpDestination.About && to == HelpDestination.Faq ->
        titleFlight(SceneKey.HelpAbout, returning = true)
    from == HelpDestination.Faq && to == HelpDestination.Troubleshooting ->
        titleFlight(SceneKey.HelpTroubleshooting, returning = false)
    from == HelpDestination.Troubleshooting && to == HelpDestination.Faq ->
        titleFlight(SceneKey.HelpTroubleshooting, returning = true)
    else -> slide(returning = helpDepth(from) > helpDepth(to))
}

private fun helpDepth(destination: NavKey): Int = when (destination) {
    HelpDestination.Faq -> 0
    HelpDestination.About, HelpDestination.Troubleshooting -> 1
    HelpDestination.Licenses, HelpDestination.Privacy, HelpDestination.GplText -> 2
    is HelpDestination.LicenseText -> 3
    else -> 0
}

internal fun navigationFallback(returning: Boolean): FallbackMotion =
    if (returning) FallbackMotion.PopSlide else FallbackMotion.PushSlide

internal val TransitionSpec.flight: TransitionRecipe.Flight?
    get() = recipe as? TransitionRecipe.Flight

private fun titleFlight(key: SceneKey, returning: Boolean): TransitionSpec = TransitionSpec(
    TransitionRecipe.Flight(key, SceneKind.Title, returning, navigationFallback(returning)),
)

private fun slide(returning: Boolean): TransitionSpec =
    TransitionSpec(if (returning) TransitionRecipe.PopSlide else TransitionRecipe.PushSlide)
