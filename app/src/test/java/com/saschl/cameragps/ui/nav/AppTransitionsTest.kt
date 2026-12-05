package com.saschl.cameragps.ui.nav

import androidx.navigation3.runtime.NavKey
import com.saschl.cameragps.AppDestination
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKey
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKind
import com.sasch.cameragps.sharednew.ui.components.motion.TransitionRecipe
import com.sasch.cameragps.sharednew.ui.components.motion.TransitionSpec
import com.saschl.cameragps.ui.HelpDestination
import com.saschl.cameragps.ui.settings.SettingsDestination
import org.junit.Assert.assertEquals
import org.junit.Test

class AppTransitionsTest {
    @Test
    fun rootSlidesOnOrdinaryEdgesAndSnapsFromWelcome() {
        for ((source, destination) in listOf(
            AppDestination.Devices to AppDestination.Settings,
            AppDestination.Devices to AppDestination.Help,
            AppDestination.Settings to AppDestination.Help,
            AppDestination.Settings to AppDestination.Logs,
            AppDestination.Devices to AppDestination.Troubleshooting(),
            AppDestination.Troubleshooting() to AppDestination.BackgroundConditions,
        )) {
            assertEquals(TransitionRecipe.PushSlide, rootEdgeSpec(source, destination).recipe)
            assertEquals(TransitionRecipe.PopSlide, rootEdgeSpec(destination, source).recipe)
        }
        assertEquals(
            TransitionRecipe.Instant,
            rootEdgeSpec(AppDestination.Welcome, AppDestination.Devices).recipe,
        )
    }

    @Test
    fun allFlightEdgesDeclareTheirKeyKindDirectionAndNavigationFallback() {
        assertFlightPair(::rootEdgeSpec, AppDestination.Help, AppDestination.Troubleshooting(), SceneKey.HelpTroubleshooting)
        assertFlightPair(::helpEdgeSpec, HelpDestination.Faq, HelpDestination.Troubleshooting, SceneKey.HelpTroubleshooting)
        assertFlightPair(::helpEdgeSpec, HelpDestination.Faq, HelpDestination.About, SceneKey.HelpAbout)
        for ((destination, id) in listOf(
            SettingsDestination.EventSounds to "event_sounds",
            SettingsDestination.BatteryOptimization to "battery_optimization",
            SettingsDestination.BackgroundConditions to "background_conditions",
        )) {
            assertFlightPair(::settingsEdgeSpec, SettingsDestination.Overview, destination, SceneKey.SettingsSection(id))
        }
    }

    private fun assertFlightPair(
        edgeSpec: (NavKey, NavKey) -> TransitionSpec,
        source: NavKey,
        destination: NavKey,
        key: SceneKey,
    ) {
        assertEquals(
            TransitionRecipe.Flight(key, SceneKind.Title, false, navigationFallback(false)),
            edgeSpec(source, destination).recipe,
        )
        assertEquals(
            TransitionRecipe.Flight(key, SceneKind.Title, true, navigationFallback(true)),
            edgeSpec(destination, source).recipe,
        )
    }
}
