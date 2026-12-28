package com.sasch.cameragps.sharednew.whatsnew

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WhatsNewStateTest {
    @Test
    fun dateTimeUpdateShowsOnceAfterUpgrade() {
        var stored = "1.0.2"
        fun launch() = WhatsNewState("v1.0.3", stored, false) { stored = it }

        val state = launch()
        assertTrue(state.pending)
        assertEquals("1.0.3", state.release?.version)
        assertEquals(1, state.release!!.highlights.size)
        state.dismiss()
        assertEquals("1.0.3", stored)
        assertFalse(launch().pending)
    }

    @Test
    fun dependencyUpdateShowsOnceAfterUpgrade() {
        var stored = "1.0.1"
        fun launch() = WhatsNewState("v1.0.2", stored, false) { stored = it }

        val state = launch()
        assertTrue(state.pending)
        assertEquals("1.0.2", state.release?.version)
        assertEquals(1, state.release!!.highlights.size)
        state.dismiss()
        assertEquals("1.0.2", stored)
        assertFalse(launch().pending)
    }

    @Test
    fun maintenanceReleaseShowsOnceAfterUpgrade() {
        var stored = "1.0.0"
        fun launch() = WhatsNewState("v1.0.1", stored, false) { stored = it }

        val state = launch()
        assertTrue(state.pending)
        assertEquals("1.0.1", state.release?.version)
        assertEquals(1, state.release!!.highlights.size)
        state.dismiss()
        assertEquals("1.0.1", stored)
        assertFalse(launch().pending)
    }

    @Test
    fun existingInstallWithoutTrackingSeesNotesUntilDismissed() {
        var stored: String? = null
        fun launch() =
            WhatsNewState("v1.6.2", stored, false) { stored = it }

        val state = launch()
        state.initialize()
        assertTrue(state.pending)
        assertNull(stored)
        assertTrue(launch().pending) // Interrupted before dismissal: retry next launch.
        state.dismiss()
        assertFalse(state.pending)
        assertEquals("1.6.2", stored)
        assertFalse(launch().pending)
    }

    @Test
    fun freshInstallEstablishesBaselineWithoutShowingNotes() {
        var stored: String? = null
        val state = WhatsNewState("1.6.2", stored, true) { stored = it }
        state.initialize()
        assertFalse(state.pending)
        assertEquals("1.6.2", stored)
        assertFalse(WhatsNewState("1.6.2", stored, false) {}.pending)
    }

    @Test
    fun skippedVersionsShowCurrentRelease() {
        val state = WhatsNewState("1.7.0", "1.4.0", false) {}
        assertTrue(state.pending)
        assertEquals("1.7.0", state.release?.version)
    }

    @Test
    fun theFirstCustomReleaseShowsItsNotes() {
        val state = WhatsNewState("v0.9.0", "0.8.3", false) {}
        assertTrue(state.pending)
        assertEquals("0.9.0", state.release?.version)
    }

    @Test
    fun aTwoDigitMinorVersionIsStillNewerThanThePreviousRelease() {
        val state = WhatsNewState("v0.10.0", "0.9.0", false) {}
        assertTrue(state.pending)
        assertEquals("0.10.0", state.release?.version)
        assertFalse(state.release?.highlights.isNullOrEmpty())
    }

    @Test
    fun downgradeDoesNotShowOrOverwriteNewerBaselineEvenFromSettings() {
        var stored = "1.7.0"
        val state = WhatsNewState("1.6.2", stored, false) { stored = it }
        state.initialize()
        state.dismiss()
        assertFalse(state.pending)
        assertEquals("1.7.0", stored)
    }

    @Test
    fun releaseWithoutNotesDoesNotReuseOldContent() {
        var stored = "1.6.2"
        val state = WhatsNewState("1.6.4", stored, false) { stored = it }
        state.initialize()
        assertNull(state.release)
        assertFalse(state.pending)
        assertEquals("1.6.4", stored)
    }

    @Test
    fun versionsCompareNumericallyAndIgnoreLeadingVAndTrailingZero() {
        assertTrue(WhatsNewPolicy.isNewer("1.10.0", "1.9.9"))
        assertFalse(WhatsNewPolicy.isNewer("1.9.9", "1.10.0"))
        assertFalse(WhatsNewPolicy.isNewer("v1.6.2", "1.6.2.0"))
        assertFalse(WhatsNewPolicy.isNewer("", "1.6.2"))
        assertFalse(WhatsNewPolicy.isNewer("1.6.2-beta", null))
    }

    @Test
    fun cameraFixReleaseShowsAfterUpgradeWithBothNotes() {
        val state = WhatsNewState("v1.7.1", "1.7.0", false) {}
        assertTrue(state.pending)
        assertEquals("1.7.1", state.release?.version)
        assertEquals(2, state.release!!.highlights.size)
    }
}
