package com.saschl.cameragps.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Only the FAQ ↔ About edge flies a title; every other help edge changes page without one. */
class HelpNavigationEdgeTest {

    @Test
    fun helpAboutEdgeIsBidirectionalAndOnlyMatchesFaq() {
        assertEquals(HelpDestination.About, helpAboutEdge(HelpDestination.Faq, HelpDestination.About))
        assertEquals(HelpDestination.About, helpAboutEdge(HelpDestination.About, HelpDestination.Faq))

        assertNull(helpAboutEdge(HelpDestination.Faq, HelpDestination.Privacy))
        assertNull(helpAboutEdge(HelpDestination.Faq, HelpDestination.Licenses))
        assertNull(helpAboutEdge(HelpDestination.About, HelpDestination.Licenses))
        assertNull(helpAboutEdge(HelpDestination.About, HelpDestination.LicenseText("haze")))
        assertNull(helpAboutEdge(HelpDestination.Licenses, HelpDestination.LicenseText("haze")))
        assertNull(helpAboutEdge(HelpDestination.Faq, HelpDestination.Faq))
        assertNull(helpAboutEdge(HelpDestination.About, HelpDestination.About))
    }
}
