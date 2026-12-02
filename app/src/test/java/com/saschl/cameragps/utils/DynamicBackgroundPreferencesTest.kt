package com.saschl.cameragps.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DynamicBackgroundPreferencesTest {
    @Test
    fun backgroundIsEnabledByDefaultAndBothToggleValuesRoundTrip() {
        val preferences = MemoryPreferences()
        assertTrue(PreferencesManager.isDynamicBackgroundEnabled(preferences))

        PreferencesManager.setDynamicBackgroundEnabled(preferences, false)
        assertEquals(false, preferences.all["dynamic_background_enabled"])
        assertFalse(PreferencesManager.isDynamicBackgroundEnabled(preferences))

        PreferencesManager.setDynamicBackgroundEnabled(preferences, true)
        assertEquals(true, preferences.all["dynamic_background_enabled"])
        assertTrue(PreferencesManager.isDynamicBackgroundEnabled(preferences))
    }

    @Test
    fun aValueStoredWithAnotherTypeReadsAsEnabled() {
        for (value in listOf<Any>("off", "", 0)) {
            assertEquals("stored $value", true, PreferencesManager.isDynamicBackgroundEnabled(MemoryPreferences("dynamic_background_enabled" to value)))
        }
    }
}
