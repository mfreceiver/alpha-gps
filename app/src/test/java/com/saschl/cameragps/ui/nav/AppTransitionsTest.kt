package com.saschl.cameragps.ui.nav

import androidx.navigation3.runtime.NavKey
import com.saschl.cameragps.AppDestination
import com.sasch.cameragps.sharednew.ui.components.motion.TransitionRecipe
import com.sasch.cameragps.sharednew.ui.components.motion.TransitionSpec
import com.saschl.cameragps.ui.HelpDestination
import com.saschl.cameragps.ui.settings.SettingsDestination
import org.junit.Assert.assertEquals
import org.junit.Test

class AppTransitionsTest {
    @Test
    fun rootSlidesOnAllPageEdgesAndSnapsFromWelcome() {
        for ((source, destination) in listOf(
            AppDestination.Devices to AppDestination.Settings,
            AppDestination.Devices to AppDestination.Help,
            AppDestination.Settings to AppDestination.Help,
            AppDestination.Settings to AppDestination.Logs,
            AppDestination.Devices to AppDestination.Troubleshooting(),
            AppDestination.Help to AppDestination.Troubleshooting(),
            AppDestination.Troubleshooting() to AppDestination.BackgroundConditions,
        )) {
            assertSlidePair(::rootEdgeSpec, source, destination)
        }
        assertEquals(
            TransitionRecipe.Instant,
            rootEdgeSpec(AppDestination.Welcome, AppDestination.Devices).recipe,
        )
    }

    @Test
    fun settingsAndHelpSectionsUseNavigationSlidesInBothDirections() {
        assertSlidePair(::helpEdgeSpec, HelpDestination.Faq, HelpDestination.Troubleshooting)
        assertSlidePair(::helpEdgeSpec, HelpDestination.Faq, HelpDestination.About)
        for (destination in listOf(
            SettingsDestination.EventSounds,
            SettingsDestination.BatteryOptimization,
            SettingsDestination.BackgroundConditions,
        )) {
            assertSlidePair(::settingsEdgeSpec, SettingsDestination.Overview, destination)
        }
    }

    private fun assertSlidePair(
        edgeSpec: (NavKey, NavKey) -> TransitionSpec,
        source: NavKey,
        destination: NavKey,
    ) {
        assertEquals(TransitionRecipe.PushSlide, edgeSpec(source, destination).recipe)
        assertEquals(TransitionRecipe.PopSlide, edgeSpec(destination, source).recipe)
    }
}
