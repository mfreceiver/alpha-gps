package com.saschl.cameragps.ui.nav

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
    fun replacingEntriesWithoutChangingCountSnaps() {
        assertEquals(NavigationMotion.Instant, navigationMotion(isPop = false, restricted = false, entryCountChange = 0))
    }
}
