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
        val source = PlatformLocationSource(providers, { 45_000 }, { 1_000_000 }, FakeScheduler())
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
        val source = PlatformLocationSource(providers, { 45_000 }, { 1_000_000 }, FakeScheduler())
        providers.enabled += LocationManager.FUSED_PROVIDER
        providers.enabled += LocationManager.GPS_PROVIDER
        providers.unavailableRegistration += LocationManager.FUSED_PROVIDER
        assertTrue(source.start())
        // The unavailable provider's failed attempt must not count as a registration.
        assertEquals(listOf(LocationManager.GPS_PROVIDER), providers.registrations)
        source.stop()
        assertEquals(1, providers.removals)
    }

    @Test
    fun `disabled active provider switches to enabled alternative`() {
        val providers = FakeProviders()
        providers.enabled += LocationManager.GPS_PROVIDER
        providers.enabled += LocationManager.NETWORK_PROVIDER
        val source = PlatformLocationSource(providers, { 45_000 }, { 1_000_000 }, FakeScheduler())
        assertTrue(source.start())
        providers.enabled -= LocationManager.GPS_PROVIDER
        providers.invalidCallbacks.first().invoke()
        assertEquals(listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER), providers.registrations)
        assertEquals(1, providers.removals)
        source.stop()
    }

    @Test
    fun `unavailable providers retry with capped backoff then recover and stop cancels`() {
        val providers = FakeProviders()
        val scheduler = FakeScheduler()
        providers.enabled += LocationManager.GPS_PROVIDER
        val source = PlatformLocationSource(providers, { 45_000 }, { 1_000_000 }, scheduler)
        assertTrue(source.start())
        providers.enabled.clear()
        providers.invalidCallbacks[0]()
        assertEquals(listOf(5_000L), scheduler.delays)
        scheduler.runNext()
        scheduler.runNext()
        scheduler.runNext()
        scheduler.runNext()
        scheduler.runNext()
        assertEquals(listOf(5_000L, 10_000L, 20_000L, 40_000L, 60_000L, 60_000L), scheduler.delays)
        providers.enabled += LocationManager.NETWORK_PROVIDER
        scheduler.runNext()
        assertEquals(listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER), providers.registrations)
        providers.invalidCallbacks[1]()
        assertTrue(scheduler.pending)
        val lateRetry = scheduler.peek()
        source.stop()
        scheduler.runNext()
        lateRetry?.invoke()
        providers.invalidCallbacks[0]()
        assertEquals(2, providers.registrations.size)
        assertEquals(2, providers.removals)
    }

    @Test
    fun `old callbacks ignored and weak signal does not restart provider`() = runBlocking {
        val providers = FakeProviders()
        val scheduler = FakeScheduler()
        providers.enabled += LocationManager.GPS_PROVIDER
        providers.enabled += LocationManager.NETWORK_PROVIDER
        val source = PlatformLocationSource(providers, { 45_000 }, { 1_000_000 }, scheduler)
        assertTrue(source.start())
        val weak = GeoLocation(1.0, 2.0, 5000.0, 999_000, 44_000)
        providers.locationCallbacks[0](weak)
        assertEquals(weak, withTimeout(1_000) { source.locations.first() })
        assertEquals(1, providers.registrations.size)
        providers.enabled -= LocationManager.GPS_PROVIDER
        providers.invalidCallbacks[0]()
        providers.locationCallbacks[0](weak.copy(latitude = 3.0))
        providers.invalidCallbacks[0]()
        val current = weak.copy(latitude = 4.0)
        providers.locationCallbacks[1](current)
        assertEquals(current, withTimeout(1_000) { source.locations.first() })
        assertEquals(2, providers.registrations.size)
        source.stop()
    }

    @Test
    fun `permission loss during recovery stops retries`() {
        val providers = FakeProviders()
        val scheduler = FakeScheduler()
        providers.enabled += LocationManager.GPS_PROVIDER
        val source = PlatformLocationSource(providers, { 45_000 }, { 1_000_000 }, scheduler)
        assertTrue(source.start())
        providers.enabled.clear()
        providers.invalidCallbacks[0]()
        providers.enabled += LocationManager.GPS_PROVIDER
        providers.denyRegistration = true
        scheduler.runNext()
        assertFalse(scheduler.pending)
        assertEquals(1, providers.registrations.size)
        source.stop()
    }

    @Test
    fun `permission loss while reading seed unregisters and stops`() {
        val providers = FakeProviders()
        providers.enabled += LocationManager.GPS_PROVIDER
        providers.denyLastKnown = true
        val source = PlatformLocationSource(providers, { 45_000 }, { 1_000_000 }, FakeScheduler())
        assertFalse(source.start())
        assertEquals(1, providers.removals)
        providers.invalidCallbacks[0]()
        assertEquals(1, providers.registrations.size)
        source.stop()
    }

    private class FakeScheduler : LocationRetryScheduler {
        val delays = mutableListOf<Long>()
        private var task: (() -> Unit)? = null
        val pending get() = task != null
        override fun schedule(delayMillis: Long, task: () -> Unit): () -> Unit {
            delays += delayMillis
            this.task = task
            return { this.task = null }
        }
        fun peek() = task
        fun runNext() {
            val next = task
            task = null
            next?.invoke()
        }
    }

    private class FakeProviders : PlatformLocationProviders {
        val enabled = mutableSetOf<String>()
        val registrations = mutableListOf<String>()
        val fixes = mutableMapOf<String, GeoLocation>()
        var denyRegistration = false
        var denyLastKnown = false
        val unavailableRegistration = mutableSetOf<String>()
        var removals = 0
        val invalidCallbacks = mutableListOf<() -> Unit>()
        val locationCallbacks = mutableListOf<(GeoLocation) -> Unit>()

        override fun isEnabled(provider: String) = provider in enabled
        override fun lastKnown(provider: String): GeoLocation? {
            if (denyLastKnown) throw SecurityException("permission denied")
            return fixes[provider]
        }

        override fun register(provider: String, onLocation: (GeoLocation) -> Unit, onInvalid: () -> Unit): () -> Unit {
            if (denyRegistration) throw SecurityException("permission denied")
            if (provider in unavailableRegistration) throw IllegalArgumentException("provider unavailable")
            registrations += provider
            invalidCallbacks += onInvalid
            locationCallbacks += onLocation
            return { removals++ }
        }
    }
}
