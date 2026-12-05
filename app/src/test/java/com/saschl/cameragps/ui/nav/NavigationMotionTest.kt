package com.saschl.cameragps.ui.nav

import com.saschl.cameragps.AppDestination
import com.sasch.cameragps.sharednew.ui.components.motion.TransitionRecipe
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import org.junit.Assert.assertEquals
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
    fun themedTroubleshootingSlidesFromEitherEntryPointInBothDirections() {
        for (topic in GuideTopic.entries) {
            val guide = AppDestination.Troubleshooting(topic)
            for (source in listOf(AppDestination.Devices, AppDestination.Help)) {
                assertEquals(TransitionRecipe.PushSlide, rootEdgeSpec(source, guide).recipe)
                assertEquals(TransitionRecipe.PopSlide, rootEdgeSpec(guide, source).recipe)
            }
        }
    }

    @Test
    fun replacingEntriesWithoutChangingCountSnaps() {
        assertEquals(NavigationMotion.Instant, navigationMotion(isPop = false, restricted = false, entryCountChange = 0))
    }
}
