package com.saschl.cameragps.service.location

import android.location.LocationManager
import com.sasch.cameragps.sharednew.bluetooth.location.GeoLocation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformLocationSourceTest {
    @org.junit.Before
    fun disableLogging() = com.diamondedge.logging.KmLogging.setLoggers()

    @org.junit.After
    fun restoreLogging() = com.diamondedge.logging.KmLogging.setLoggers(
        com.diamondedge.logging.PlatformLogger(com.diamondedge.logging.FixedLogLevel(true)),
    )

    @Test
    fun `registration retains its permission level until stopped`() {
        val providers = FakeProviders()
        providers.enabled += LocationManager.GPS_PROVIDER
        var permission = "fine"
        val source = PlatformLocationSource(providers, { 0 }, { 0 }, FakeScheduler(), { permission })
        assertTrue(source.start())
        permission = "coarse"
        assertEquals("fine", source.requiredPermission())
        source.stop()
        assertEquals("coarse", source.requiredPermission())
        assertTrue(source.start())
        assertEquals("coarse", source.requiredPermission())
        source.stop()
    }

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
    fun `repeated invalidation rotates retries through enabled providers`() {
        val providers = FakeProviders()
        val scheduler = FakeScheduler()
        providers.enabled += listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        val source = PlatformLocationSource(providers, { 45_000 }, { 1_000_000 }, scheduler)
        assertTrue(source.start())
        providers.invalidCallbacks[0]() // fused -> GPS immediately
        providers.invalidCallbacks[1]() // GPS -> delayed NETWORK
        assertEquals(listOf(5_000L), scheduler.delays)
        scheduler.runNext()
        assertEquals(listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER), providers.registrations)
        providers.invalidCallbacks[2]() // NETWORK -> delayed fused
        assertEquals(listOf(5_000L, 10_000L), scheduler.delays)
        scheduler.runNext()
        assertEquals(LocationManager.FUSED_PROVIDER, providers.registrations.last())
        source.stop()
    }

    @Test
    fun `stable recovery still rotates past the failed provider`() {
        val providers = FakeProviders()
        val scheduler = FakeScheduler()
        providers.enabled += listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        var now = 0L
        val source = PlatformLocationSource(providers, { now }, { 1_000_000 }, scheduler)
        assertTrue(source.start())
        providers.invalidCallbacks[0]()
        now = 60_000L
        providers.locationCallbacks[1](GeoLocation(1.0, 2.0, 5.0, 1_000_000, now))
        providers.invalidCallbacks[1]()
        assertEquals(listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER), providers.registrations)
        source.stop()
    }

    @Test
    fun `single invalid provider remains eligible for delayed retry`() {
        val providers = FakeProviders()
        val scheduler = FakeScheduler()
        providers.enabled += LocationManager.GPS_PROVIDER
        val source = PlatformLocationSource(providers, { 45_000 }, { 1_000_000 }, scheduler)
        assertTrue(source.start())
        providers.invalidCallbacks[0]()
        scheduler.runNext()
        assertEquals(listOf(LocationManager.GPS_PROVIDER, LocationManager.GPS_PROVIDER), providers.registrations)
        providers.invalidCallbacks[1]()
        assertEquals(listOf(5_000L, 10_000L), scheduler.delays)
        scheduler.runNext()
        assertEquals(3, providers.registrations.size)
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

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `manager stops sending cached fixes when recovery loses permission`() = kotlinx.coroutines.test.runTest {
        val providers = FakeProviders()
        val scheduler = FakeScheduler()
        providers.enabled += LocationManager.GPS_PROVIDER
        val source = PlatformLocationSource(providers, { testScheduler.currentTime }, { System.currentTimeMillis() }, scheduler)
        var writes = 0
        val port = java.lang.reflect.Proxy.newProxyInstance(
            com.sasch.cameragps.sharednew.bluetooth.coordinator.BleGattPort::class.java.classLoader,
            arrayOf(com.sasch.cameragps.sharednew.bluetooth.coordinator.BleGattPort::class.java),
        ) { _, method, _ ->
            if (method.name == "writeLatestLocation") writes++
            if (method.returnType == Boolean::class.javaPrimitiveType) true else null
        } as com.sasch.cameragps.sharednew.bluetooth.coordinator.BleGattPort
        val manager = com.sasch.cameragps.sharednew.bluetooth.location.LocationTransmissionManager(
            source, { setOf("A") }, { null }, port, backgroundScope,
        )
        manager.onDeviceReady("A")
        runCurrent()
        providers.locationCallbacks[0](GeoLocation(1.0, 2.0, 5.0, System.currentTimeMillis(), 0))
        runCurrent()
        assertEquals(1, writes)
        providers.enabled.clear()
        providers.invalidCallbacks[0]()
        providers.enabled += LocationManager.GPS_PROVIDER
        providers.denyRegistration = true
        scheduler.runNext()
        runCurrent()
        assertFalse(manager.isActive.value)
        advanceTimeBy(5_001)
        runCurrent()
        assertEquals(1, writes)
        providers.denyRegistration = false
        providers.fixes[LocationManager.GPS_PROVIDER] = GeoLocation(1.0, 2.0, 5.0, System.currentTimeMillis(), 0)
        manager.onAuthorizationChanged()
        runCurrent()
        assertTrue(manager.isActive.value)
        assertEquals(1, writes) // The pre-revocation fix must not be replayed.
        providers.locationCallbacks[0](GeoLocation(9.0, 2.0, 5.0, System.currentTimeMillis(), testScheduler.currentTime))
        runCurrent()
        assertEquals(1, writes) // Old registration is retired.
        providers.locationCallbacks.last()(GeoLocation(2.0, 2.0, 5.0, System.currentTimeMillis(), testScheduler.currentTime))
        runCurrent()
        assertEquals(2, writes)
        manager.shutdown()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `first registration denied does not retry until authorization is refreshed`() = kotlinx.coroutines.test.runTest {
        val providers = FakeProviders()
        val scheduler = FakeScheduler()
        providers.enabled += LocationManager.GPS_PROVIDER
        providers.denyRegistration = true
        val source = PlatformLocationSource(providers, { testScheduler.currentTime }, { System.currentTimeMillis() }, scheduler)
        val port = java.lang.reflect.Proxy.newProxyInstance(
            com.sasch.cameragps.sharednew.bluetooth.coordinator.BleGattPort::class.java.classLoader,
            arrayOf(com.sasch.cameragps.sharednew.bluetooth.coordinator.BleGattPort::class.java),
        ) { _, method, _ -> if (method.returnType == Boolean::class.javaPrimitiveType) true else null }
            as com.sasch.cameragps.sharednew.bluetooth.coordinator.BleGattPort
        var allowed = true
        val manager = com.sasch.cameragps.sharednew.bluetooth.location.LocationTransmissionManager(
            source, { setOf("A") }, { null }, port, backgroundScope, { allowed },
        )
        manager.onDeviceReady("A")
        runCurrent()
        assertEquals(1, providers.attempts)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(1, providers.attempts)
        allowed = false
        manager.onAuthorizationChanged()
        providers.denyRegistration = false
        allowed = true
        manager.onAuthorizationChanged()
        runCurrent()
        assertTrue(manager.isActive.value)
        assertEquals(2, providers.attempts)
        manager.shutdown()
        manager.onAuthorizationChanged()
        runCurrent()
        assertFalse(manager.isActive.value)
        assertEquals(2, providers.attempts)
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
        override fun hasPreciseAuthorization() = true
        val enabled = mutableSetOf<String>()
        val registrations = mutableListOf<String>()
        val fixes = mutableMapOf<String, GeoLocation>()
        var attempts = 0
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
            attempts++
            if (denyRegistration) throw SecurityException("permission denied")
            if (provider in unavailableRegistration) throw IllegalArgumentException("provider unavailable")
            registrations += provider
            invalidCallbacks += onInvalid
            locationCallbacks += onLocation
            return { removals++ }
        }
    }
}
