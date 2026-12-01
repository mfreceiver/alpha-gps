package com.saschl.cameragps.service.location

import android.location.LocationManager
import com.sasch.cameragps.sharednew.bluetooth.location.GeoLocation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformLocationSourceTest {
    @Test
    fun `registration recovers from disabled provider and permission loss with one fresh seed`() = runBlocking {
        val providers = FakeProviders()
        val source = PlatformLocationSource(providers, { 45_000 }, { 1_000_000 })
        assertFalse(source.start())
        assertTrue(providers.registrations.isEmpty())

        providers.enabled += LocationManager.GPS_PROVIDER
        providers.denyRegistration = true
        assertFalse(source.start())
        providers.denyRegistration = false
        val networkFix = GeoLocation(53.0, 13.0, 20.0, 995_000, elapsedRealtimeMillis = 40_000)
        providers.fixes[LocationManager.GPS_PROVIDER] =
            networkFix.copy(latitude = 10.0, elapsedRealtimeMillis = 10_000)
        providers.fixes[LocationManager.NETWORK_PROVIDER] = networkFix
        assertTrue(source.start())
        assertTrue(source.start())
        assertEquals(listOf(LocationManager.GPS_PROVIDER), providers.registrations)
        assertEquals(networkFix, withTimeout(1_000) { source.locations.first() })

        source.stop()
        source.stop()
        assertEquals(1, providers.removals)
    }

    @Test
    fun `registration falls through to the next provider when one is unavailable`() = runBlocking {
        val providers = FakeProviders()
        val source = PlatformLocationSource(providers, { 45_000 }, { 1_000_000 })
        providers.enabled += LocationManager.FUSED_PROVIDER
        providers.enabled += LocationManager.GPS_PROVIDER
        providers.unavailableRegistration += LocationManager.FUSED_PROVIDER
        assertTrue(source.start())
        // The unavailable provider's failed attempt must not count as a registration.
        assertEquals(listOf(LocationManager.GPS_PROVIDER), providers.registrations)
        source.stop()
        assertEquals(1, providers.removals)
    }

    private class FakeProviders : PlatformLocationProviders {
        val enabled = mutableSetOf<String>()
        val registrations = mutableListOf<String>()
        val fixes = mutableMapOf<String, GeoLocation>()
        var denyRegistration = false
        val unavailableRegistration = mutableSetOf<String>()
        var removals = 0

        override fun isEnabled(provider: String) = provider in enabled
        override fun lastKnown(provider: String) = fixes[provider]

        override fun register(provider: String, onLocation: (GeoLocation) -> Unit): () -> Unit {
            if (denyRegistration) throw SecurityException("permission denied")
            if (provider in unavailableRegistration) throw IllegalArgumentException("provider unavailable")
            registrations += provider
            return { removals++ }
        }
    }
}
