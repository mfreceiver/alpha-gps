package com.saschl.cameragps.ui.nav

import androidx.navigation3.runtime.NavKey
import com.saschl.cameragps.AppDestination
import com.sasch.cameragps.sharednew.ui.components.motion.FallbackMotion
import com.sasch.cameragps.sharednew.ui.components.motion.TransitionRecipe
import com.sasch.cameragps.sharednew.ui.components.motion.TransitionSpec
import com.saschl.cameragps.ui.HelpDestination
import com.saschl.cameragps.ui.settings.SettingsDestination

internal fun rootEdgeSpec(from: NavKey, to: NavKey): TransitionSpec = when {
    from == AppDestination.Welcome && to == AppDestination.Devices -> TransitionSpec(TransitionRecipe.Instant)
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

internal fun settingsEdgeSpec(from: NavKey, to: NavKey): TransitionSpec =
    slide(returning = from is SettingsDestination.Section && to == SettingsDestination.Overview)

internal fun helpEdgeSpec(from: NavKey, to: NavKey): TransitionSpec =
    slide(returning = helpDepth(from) > helpDepth(to))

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

private fun slide(returning: Boolean): TransitionSpec =
    TransitionSpec(if (returning) TransitionRecipe.PopSlide else TransitionRecipe.PushSlide)
