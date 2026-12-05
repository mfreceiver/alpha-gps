package com.saschl.cameragps.ui.nav

import com.saschl.cameragps.AppDestination
import com.saschl.cameragps.appTitleSceneKey
import com.saschl.cameragps.isThemedTroubleshootingDestination
import com.saschl.cameragps.isThemedTroubleshootingEdge
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationMotionTest {
    @Test
    fun growingStackPushes() {
        assertEquals(NavigationMotion.Push, navigationMotion(isPop = false, restricted = false, entryCountChange = 1))
    }

    @Test
    fun shrinkingStackPops() {
        assertEquals(NavigationMotion.Pop, navigationMotion(isPop = true, restricted = false, entryCountChange = -1))
    }

    @Test
    fun restrictedRoutesSnapInBothDirections() {
        assertEquals(NavigationMotion.Instant, navigationMotion(isPop = false, restricted = true, entryCountChange = 1))
        assertEquals(NavigationMotion.Instant, navigationMotion(isPop = true, restricted = true, entryCountChange = -1))
    }

    @Test
    fun onlyThemedTroubleshootingDestinationsSnapAtTheRoot() {
        for (topic in GuideTopic.entries) {
            val guide = AppDestination.Troubleshooting(topic)
            assertTrue(isThemedTroubleshootingDestination(guide))
            assertNull(appTitleSceneKey(AppDestination.Help, guide))
            assertTrue(isThemedTroubleshootingEdge(AppDestination.Devices, guide))
            assertTrue(isThemedTroubleshootingEdge(guide, AppDestination.Devices))
        }
        val generalGuide = AppDestination.Troubleshooting()
        assertFalse(isThemedTroubleshootingEdge(AppDestination.Devices, generalGuide))
        assertFalse(isThemedTroubleshootingEdge(generalGuide, AppDestination.Devices))
        assertFalse(isThemedTroubleshootingEdge(AppDestination.Devices, AppDestination.Settings))
        assertFalse(isThemedTroubleshootingDestination(generalGuide))
        assertFalse(isThemedTroubleshootingDestination(AppDestination.Devices))
        assertFalse(isThemedTroubleshootingDestination(AppDestination.Settings))
        assertEquals(generalGuide, appTitleSceneKey(AppDestination.Help, generalGuide))
        assertEquals(generalGuide, appTitleSceneKey(generalGuide, AppDestination.Help))
    }

    @Test
    fun replacingEntriesWithoutChangingCountSnaps() {
        assertEquals(NavigationMotion.Instant, navigationMotion(isPop = false, restricted = false, entryCountChange = 0))
    }
}
