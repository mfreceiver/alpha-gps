package com.saschl.cameragps.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreciseLocationPreferencesTest {
    @Test
    fun defaultIsOffAndSettingRoundTrips() {
        val prefs = MemoryPreferences()
        assertFalse(PreferencesManager.isPreciseLocationOnly(prefs))
        PreferencesManager.setPreciseLocationOnly(prefs, true)
        assertTrue(PreferencesManager.isPreciseLocationOnly(prefs))
        PreferencesManager.setPreciseLocationOnly(prefs, false)
        assertFalse(PreferencesManager.isPreciseLocationOnly(prefs))
        assertFalse(PreferencesManager.isPreciseLocationOnly(MemoryPreferences("precise_location_only" to "true")))
    }
}
