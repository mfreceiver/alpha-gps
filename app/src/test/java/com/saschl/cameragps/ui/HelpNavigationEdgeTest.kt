package com.saschl.cameragps.ui

import com.sasch.cameragps.sharednew.ui.components.motion.TransitionRecipe
import com.saschl.cameragps.ui.nav.helpEdgeSpec
import org.junit.Assert.assertEquals
import org.junit.Test

class HelpNavigationEdgeTest {
    @Test
    fun privacyAndLicenseEdgesUseNavigationSlidesInBothDirections() {
        for ((source, destination) in listOf(
            HelpDestination.Faq to HelpDestination.Privacy,
            HelpDestination.About to HelpDestination.Privacy,
            HelpDestination.About to HelpDestination.Licenses,
            HelpDestination.About to HelpDestination.GplText,
            HelpDestination.Licenses to HelpDestination.LicenseText("haze"),
        )) {
            assertEquals(TransitionRecipe.PushSlide, helpEdgeSpec(source, destination).recipe)
            assertEquals(TransitionRecipe.PopSlide, helpEdgeSpec(destination, source).recipe)
        }
    }
}
