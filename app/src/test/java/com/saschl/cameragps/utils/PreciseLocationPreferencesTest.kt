package com.saschl.cameragps.utils

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreciseLocationPreferencesTest {
    @Test
    fun readsOnlyBooleanAndFallsBackOnWrongStoredType() {
        val prefs = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getBoolean" -> throw ClassCastException("wrong type")
                else -> error("unexpected access: ${method.name}")
            }
        } as SharedPreferences
        assertFalse(PreferencesManager.isPreciseLocationOnly(prefs))
    }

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
