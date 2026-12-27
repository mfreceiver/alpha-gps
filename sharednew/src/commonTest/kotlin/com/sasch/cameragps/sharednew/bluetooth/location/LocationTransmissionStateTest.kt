package com.sasch.cameragps.sharednew.bluetooth.location

import com.diamondedge.logging.FixedLogLevel
import com.diamondedge.logging.KmLogging
import com.diamondedge.logging.PlatformLogger
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import com.sasch.cameragps.sharednew.bluetooth.status.CameraLiveStatusHub
import com.sasch.cameragps.sharednew.bluetooth.status.LocationDeliveryState
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants
import com.sasch.cameragps.sharednew.bluetooth.coordinator.BleGattPort
import com.sasch.cameragps.sharednew.bluetooth.transport.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Clock

@OptIn(ExperimentalCoroutinesApi::class)
class LocationTransmissionStateTest {
    @BeforeTest
    fun disablePlatformLogging() {
        KmLogging.setLoggers()
    }

    @AfterTest
    fun restorePlatformLogging() {
        KmLogging.setLoggers(PlatformLogger(FixedLogLevel(true)))
    }

    @Test
    fun requiresQueuedLocationAndClearsOnDisconnectOrAppDisable() = runTest {
        val f = Fixture(backgroundScope)
        f.source.elapsed = { testScheduler.currentTime }
        f.manager.onDeviceReady("A")
        runCurrent()
        assertTrue(f.manager.isActive.value)
        assertFalse(f.manager.isTransmitting.value)
        f.source.locations.emit(fix().copy(elapsedRealtimeMillis = testScheduler.currentTime))
        runCurrent()
        assertTrue(f.manager.isTransmitting.value)
        f.allowed = false
        f.manager.updateTracking()
        assertFalse(f.manager.isTransmitting.value)
        f.allowed = true
        f.manager.onDeviceReady("A")
        runCurrent()
        // A point stamped at the authorization boundary is still ineligible.
        f.source.locations.emit(fix().copy(elapsedRealtimeMillis = testScheduler.currentTime))
        runCurrent()
        assertFalse(f.manager.isTransmitting.value)
        advanceTimeBy(1)
        f.source.locations.emit(fix().copy(elapsedRealtimeMillis = testScheduler.currentTime))
        runCurrent()
        assertTrue(f.manager.isTransmitting.value)
        f.ready.clear()
        f.manager.updateTracking()
        assertFalse(f.manager.isTransmitting.value)
    }

    @Test
    fun rejectedWritesAndUnavailableLocationSourceDoNotReportTransmission() = runTest {
        val f = Fixture(backgroundScope)
        f.port.acceptWrites = false
        f.manager.onDeviceReady("A")
        runCurrent()
        f.source.locations.emit(fix())
        runCurrent()
        assertFalse(f.manager.isTransmitting.value)
        f.port.acceptWrites = true
        advanceTimeBy(SonyBluetoothConstants.LOCATION_UPDATE_INTERVAL_MS)
        runCurrent()
        assertTrue(f.manager.isTransmitting.value)
        f.manager.shutdown()
        assertFalse(f.manager.isTransmitting.value)
        f.source.canStart = false
        f.manager.onDeviceReady("A")
        runCurrent()
        assertFalse(f.manager.isActive.value)
        assertFalse(f.manager.isTransmitting.value)
    }

    @Test
    fun reportsOnlyAcceptedPacketsAsQueuedAndNeverTheirContent() = runTest {
        val f = Fixture(backgroundScope)
        f.manager.onDeviceReady("A")
        runCurrent()
        f.source.locations.emit(fix())
        runCurrent()
        assertEquals(listOf("A"), f.queued)
        f.port.acceptWrites = false
        advanceTimeBy(SonyBluetoothConstants.LOCATION_UPDATE_INTERVAL_MS)
        runCurrent()
        assertEquals(listOf("A"), f.queued)
        f.port.acceptWrites = true
        advanceTimeBy(SonyBluetoothConstants.LOCATION_UPDATE_INTERVAL_MS)
        runCurrent()
        assertEquals(listOf("A", "A"), f.queued)
    }

    @Test
    fun exposesTheLatestFixAccuracyWithoutChangingWhatIsSent() = runTest {
        val f = Fixture(backgroundScope)
        assertEquals(null, f.manager.latestFix.value)
        f.manager.onDeviceReady("A")
        runCurrent()
        val first = fix()
        f.source.locations.emit(first)
        runCurrent()
        assertEquals(PhoneLocationFix(5.0, first.timestampMillis), f.manager.latestFix.value)
        assertEquals(f.manager.latestFix.value, f.fixes.last())
        assertEquals(listOf("A"), f.queued)
        // Seen even while sending is not allowed (the gate decides sending, not what the phone sees).
        f.allowed = false
        val second = GeoLocation(52.52, 13.405, 42.0, first.timestampMillis + 1_000)
        f.source.locations.emit(second)
        runCurrent()
        assertEquals(PhoneLocationFix(42.0, second.timestampMillis), f.manager.latestFix.value)
        assertEquals(listOf("A"), f.queued)
        f.manager.shutdown()
        assertEquals(null, f.manager.latestFix.value)
        assertEquals(null, f.fixes.last())
    }

    @Test
    fun aThrowingFixObserverChangesNothingAboutGatingThrottlingOrSending() = runTest {
        suspend fun scenario(scope: CoroutineScope, throwing: Boolean): List<String> {
            val f = Fixture(scope, observer = if (throwing) { _ -> error("observer boom") } else null)
            val trace = mutableListOf<String>()
            fun snap(label: String) {
                trace += "$label queued=${f.queued} writes=${f.port.writes} " +
                    "tx=${f.manager.isTransmitting.value} active=${f.manager.isActive.value} " +
                    "latest=${f.manager.latestFix.value?.accuracyMeters}"
            }
            f.manager.onDeviceReady("A")
            runCurrent()
            val first = fix()
            f.source.locations.emit(first)
            runCurrent()
            snap("first")
            // Much worse accuracy and recent: gated out, nothing sent.
            f.source.locations.emit(GeoLocation(52.52, 13.405, 500.0, first.timestampMillis + 1_000))
            runCurrent()
            snap("gated")
            // Better fix: accepted, picked up by the periodic tick (throttle), not sent at once.
            f.source.locations.emit(GeoLocation(52.53, 13.406, 3.0, first.timestampMillis + 2_000))
            runCurrent()
            snap("throttled")
            advanceTimeBy(SonyBluetoothConstants.LOCATION_UPDATE_INTERVAL_MS)
            runCurrent()
            snap("tick")
            // Transmission not allowed: observed, but nothing sent.
            f.allowed = false
            f.source.locations.emit(GeoLocation(52.54, 13.407, 4.0, first.timestampMillis + 3_000))
            runCurrent()
            snap("blocked")
            f.allowed = true
            // The collector survived every observer failure: later fixes are still processed.
            f.source.locations.emit(GeoLocation(52.55, 13.408, 2.0, first.timestampMillis + 4_000))
            runCurrent()
            snap("after")
            f.manager.shutdown()
            snap("shutdown")
            assertEquals(if (throwing) 6 else 0, f.observerFailures)
            return trace
        }

        val withObserver = scenario(backgroundScope, throwing = true)
        val without = scenario(backgroundScope, throwing = false)
        assertEquals(without, withObserver)
        // Sanity: the scenario really sent packets (the comparison is not vacuous).
        assertTrue(without.any { it.startsWith("tick") && "queued=[A, A]" in it })
    }

    @Test
    fun aThrowingObserverDoesNotMakeShutdownThrow() = runTest {
        val f = Fixture(backgroundScope, observer = { error("observer boom") })
        f.manager.onDeviceReady("A")
        runCurrent()
        f.source.locations.emit(fix())
        runCurrent()
        f.manager.shutdown()
        assertEquals(null, f.manager.latestFix.value)
        assertFalse(f.manager.isActive.value)
        assertFalse(f.manager.isTransmitting.value)
    }

    @Test
    fun cancellationFromTheObserverIsNotSwallowed() = runTest {
        val f = Fixture(backgroundScope, observer = { throw CancellationException("cancelled") })
        assertFailsWith<CancellationException> { f.manager.shutdown() }
    }

    @Test
    fun expiresCachedFixForBothCamerasAndRejectsLateSamplesByMonotonicTime() = runTest {
        val f = Fixture(backgroundScope)
        f.source.elapsed = { testScheduler.currentTime }
        f.manager.onDeviceReady("A")
        runCurrent()
        val first = fix().copy(elapsedRealtimeMillis = 0)
        f.source.locations.emit(first)
        runCurrent()
        assertEquals(listOf("A"), f.queued)

        advanceTimeBy(35_001)
        runCurrent()
        assertFalse(f.manager.isTransmitting.value)
        val countAtExpiry = f.queued.size
        f.ready += "B"
        f.manager.onDeviceReady("B")
        // A wall-clock correction makes this stale Android fix look new in wall time.
        f.source.locations.emit(first.copy(timestampMillis = first.timestampMillis + 40_000))
        runCurrent()
        assertEquals(countAtExpiry, f.queued.size)

        val fresh = first.copy(latitude = 53.0, elapsedRealtimeMillis = 35_000)
        f.source.locations.emit(fresh)
        runCurrent()
        assertEquals(listOf("A", "B"), f.queued.drop(countAtExpiry))
        assertEquals(AT_53, f.port.packets.last().coordinates(), "the new fix is written with its own coordinates")

        f.source.locations.emit(fresh.copy(latitude = 54.0, elapsedRealtimeMillis = 34_000))
        advanceTimeBy(SonyBluetoothConstants.LOCATION_UPDATE_INTERVAL_MS)
        runCurrent()
        // Every tick rewrites that same fix: the same coordinates, whatever the wall clock did in between.
        assertEquals(listOf(AT_53, AT_53), f.port.packets.takeLast(2).map { it.coordinates() })
    }

    @Test
    fun aSampleExactlyAtTheAccuracyThresholdIsWrittenLikeASlightlyBetterOne() = runTest {
        // The rule under test: a new fix replaces the cached one unless it is more than 200 m less accurate.
        val threshold = 200.0
        val interval = SonyBluetoothConstants.LOCATION_UPDATE_INTERVAL_MS
        // (sample, how much less accurate than the cached fix, packets written for it per tick)
        val samples = listOf(
            Triple("a sample exactly at the accuracy threshold", threshold, 1),
            Triple("a sample slightly beyond the accuracy threshold", threshold + 0.5, 0),
            Triple("a sample slightly within the accuracy threshold", threshold - 0.5, 1),
        )
        for ((label, difference, writesPerTick) in samples) {
            val f = Fixture(backgroundScope)
            f.source.elapsed = { testScheduler.currentTime }
            f.manager.onDeviceReady("A")
            runCurrent()
            f.source.locations.emit(sample(ageMillis = 0, accuracyMeters = 5.0))
            runCurrent()
            assertEquals(AT_START, f.port.packets.single().coordinates(), "$label: the first fix is written at once")
            // A packet counts as written for the new sample by its coordinates alone: every packet also
            // carries the wall-clock time, so two writes of one sample need not be byte-for-byte equal.
            fun newSampleWrites() = f.port.packets.count { it.coordinates() == ONE_STEP_NORTH }

            // One second later the phone delivers a fix that is `difference` less accurate than the cached one.
            advanceTimeBy(1_000)
            f.source.locations.emit(
                sample(ageMillis = 0, accuracyMeters = 5.0 + difference, latitude = 52.53),
            )
            runCurrent()
            // A sample that passes the gate waits for the periodic tick: nothing is written at once either way.
            assertEquals(1, f.port.writes, "$label: a fresh cached fix throttles the new sample")
            advanceTimeBy(interval - 1_000)
            runCurrent()
            assertEquals(2, f.port.writes, "$label: the tick writes one packet")
            assertEquals(writesPerTick, newSampleWrites(), "$label: written by the first tick after it arrived")

            // Three more ticks follow, all while the cached fix is well under 30 s old.
            advanceTimeBy(15_000)
            runCurrent()
            assertEquals(5, f.port.writes, "$label: one packet per tick")
            assertEquals(writesPerTick * 4, newSampleWrites(), "$label: written by all four ticks since it arrived")
            assertTrue(
                f.port.packets.all { it.coordinates() == AT_START || it.coordinates() == ONE_STEP_NORTH },
                "$label: only the cached fix or the new sample is ever written",
            )
        }
    }

    @Test
    fun anOlderSampleArrivingLateIsNeverWrittenInPlaceOfTheNewerOne() = runTest {
        val f = Fixture(backgroundScope)
        f.source.elapsed = { testScheduler.currentTime }
        f.manager.onDeviceReady("A")
        runCurrent()
        f.source.locations.emit(sample(ageMillis = 0, accuracyMeters = 5.0))
        runCurrent()
        assertEquals(AT_START, f.port.packets.single().coordinates(), "the first fix is written at once")
        advanceTimeBy(1_000)
        val newer = sample(ageMillis = 0, accuracyMeters = 5.0, latitude = 52.53)
        f.source.locations.emit(newer)
        runCurrent()
        advanceTimeBy(SonyBluetoothConstants.LOCATION_UPDATE_INTERVAL_MS - 1_000)
        runCurrent()
        assertEquals(2, f.port.writes)
        assertEquals(
            ONE_STEP_NORTH,
            f.port.packets.last().coordinates(),
            "the tick after the newer sample writes that sample",
        )

        // Right after that tick the phone delivers a fix that was taken half a second before the newer one.
        val older = sample(ageMillis = 4_500, accuracyMeters = 5.0, latitude = 52.54)
        f.source.locations.emit(older)
        runCurrent()
        // Rejected or merely throttled looks the same right now: wait for a whole tick before counting.
        advanceTimeBy(SonyBluetoothConstants.LOCATION_UPDATE_INTERVAL_MS)
        runCurrent()
        assertEquals(3, f.port.writes, "one packet per tick")
        assertEquals(
            0,
            f.port.packets.count { it.coordinates() == TWO_STEPS_NORTH },
            "the camera was written a fix that is older than the newest one",
        )
        assertEquals(
            ONE_STEP_NORTH,
            f.port.packets.last().coordinates(),
            "the tick rewrote the newest sample",
        )
    }

    @Test
    fun aFixUpToThirtySecondsOldIsWrittenAndAnOlderOneNeverIs() = runTest {
        val limit = 30_000L // A fix older than 30 s is never written to the camera.
        val interval = SonyBluetoothConstants.LOCATION_UPDATE_INTERVAL_MS
        val samples = listOf(
            Triple("a fix 29.999 s old", limit - 1, 1),
            Triple("a fix exactly 30 s old", limit, 1),
            Triple("a fix 30.001 s old", limit + 1, 0),
        )
        for ((label, age, expectedWrites) in samples) {
            val f = Fixture(backgroundScope)
            f.source.elapsed = { testScheduler.currentTime }
            f.manager.onDeviceReady("A")
            runCurrent()
            f.source.locations.emit(sample(ageMillis = 0, accuracyMeters = 5.0))
            runCurrent()
            // The cached fix is rewritten on every tick up to and including the one at 30 s after it was taken …
            advanceTimeBy(limit)
            runCurrent()
            val writesAtLimit = (1 + limit / interval).toInt()
            assertEquals(writesAtLimit, f.port.writes, "$label: the cached fix is rewritten up to the limit")
            // … and never on a later tick.
            advanceTimeBy(interval)
            runCurrent()
            assertEquals(writesAtLimit, f.port.writes, "$label: the cached fix is not rewritten once it is older than 30 s")
            assertFalse(f.manager.isTransmitting.value, "$label: nothing is being transmitted")

            // The phone delivers a fix that is `age` old while nothing fresher is cached.
            f.source.locations.emit(sample(ageMillis = age, accuracyMeters = 5.0, latitude = 52.53))
            runCurrent()
            assertEquals(
                writesAtLimit + expectedWrites,
                f.port.writes,
                "$label: written at once when it is within the limit",
            )
            // Two more ticks pass: an older fix is not picked up later either.
            advanceTimeBy(2 * interval)
            runCurrent()
            assertEquals(
                writesAtLimit + expectedWrites,
                f.port.writes,
                "$label: no further packet is written for it",
            )
        }
    }

    /** The latitude and longitude fields of a written packet (bytes 11–18), without the wall-clock time it carries. */
    private fun List<Byte>.coordinates() = (11..18).joinToString(" ") { hex(this[it]) }

    private fun hex(byte: Byte) = byte.toInt().and(0xFF).toString(16).uppercase().padStart(2, '0')

    /** A fix taken [ageMillis] before the virtual "now"; freshness is judged on the virtual monotonic clock. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.sample(ageMillis: Long, accuracyMeters: Double, latitude: Double = 52.52) =
        GeoLocation(latitude, 13.405, accuracyMeters, 0L, elapsedRealtimeMillis = testScheduler.currentTime - ageMillis)

    @Test
    fun retriesFailedRegistrationOnlyWhileAReadyCameraNeedsTracking() = runTest {
        val f = Fixture(backgroundScope)
        f.source.elapsed = { testScheduler.currentTime }
        f.source.canStart = false
        f.manager.onDeviceReady("A")
        runCurrent()
        assertFalse(f.manager.isActive.value)
        assertEquals(1, f.source.startCalls)

        f.source.canStart = true
        advanceTimeBy(SonyBluetoothConstants.LOCATION_UPDATE_INTERVAL_MS)
        runCurrent()
        assertTrue(f.manager.isActive.value)
        assertEquals(2, f.source.startCalls)
        f.source.locations.emit(fix().copy(elapsedRealtimeMillis = testScheduler.currentTime))
        runCurrent()
        assertEquals(listOf("A"), f.queued)

        f.ready.clear()
        f.manager.updateTracking()
        assertFalse(f.manager.isActive.value)
        f.source.canStart = false
        f.ready += "A"
        f.manager.onDeviceReady("A")
        assertEquals(3, f.source.startCalls)
        assertEquals(LocationFixAvailability.WaitingForFix, f.availability.last())
        assertEquals(listOf("A"), f.queued, "failed registration must not send the cached fix")

        f.source.canStart = true
        advanceTimeBy(SonyBluetoothConstants.LOCATION_UPDATE_INTERVAL_MS)
        runCurrent()
        assertTrue(f.manager.isActive.value)
        advanceTimeBy(SonyBluetoothConstants.LOCATION_UPDATE_INTERVAL_MS)
        runCurrent()
        assertEquals(LocationFixAvailability.Fresh, f.availability.last())
        assertEquals(listOf("A", "A"), f.queued, "the periodic tick sends the cached fix after recovery")

        f.ready.clear()
        f.manager.updateTracking()
        f.source.canStart = false
        f.ready += "A"
        f.manager.onDeviceReady("A")
        assertEquals(5, f.source.startCalls)
        f.ready.clear()
        f.manager.updateTracking()
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(5, f.source.startCalls)
    }

    @Test
    fun deliveryTracksUsableFixAndIndependentCameraResultsAcrossExpiry() = runTest {
        val registry = CameraSessionRegistry()
        val hub = CameraLiveStatusHub(registry, backgroundScope)
        val source = FakeSource().apply { elapsed = { testScheduler.currentTime } }
        val port = FakePort()
        val ready = mutableSetOf("A", "B")
        for (id in ready) {
            hub.onSessionStarted(id)
            registry.upsert(id) { it.copy(phase = BleSessionPhase.Transmitting) }
        }
        val manager = LocationTransmissionManager(
            source, { ready }, { null }, port, backgroundScope,
            onPacketQueued = hub::onGpsQueued,
            onFixAvailabilityChanged = hub::onFixAvailabilityChanged,
        )
        fun delivery(id: String) = hub.statusOf(id)!!.delivery
        manager.onDeviceReady("A")
        runCurrent()
        assertEquals(LocationDeliveryState.WaitingForFix, delivery("A"))
        source.locations.emit(sample(ageMillis = 30_001, accuracyMeters = 5.0))
        runCurrent()
        assertEquals(LocationDeliveryState.WaitingForFix, delivery("A"), "observed stale fix is not usable")
        source.locations.emit(sample(ageMillis = 0, accuracyMeters = 5.0))
        runCurrent()
        assertEquals(LocationDeliveryState.WaitingForWrite, delivery("A"))
        assertEquals(LocationDeliveryState.WaitingForWrite, delivery("B"))
        hub.onGpsWriteResult("A", true)
        hub.onGpsWriteResult("B", false)
        runCurrent()
        assertEquals(LocationDeliveryState.Written, delivery("A"))
        assertEquals(LocationDeliveryState.WriteFailed, delivery("B"))
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(LocationDeliveryState.Written, delivery("A"), "periodic enqueue retains acknowledgement")
        val oldWrite = hub.gpsWriteEpoch("A")
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(LocationDeliveryState.Expired, delivery("A"))
        assertEquals(LocationDeliveryState.Expired, delivery("B"))
        source.locations.emit(sample(ageMillis = 0, accuracyMeters = 5.0))
        runCurrent()
        assertEquals(LocationDeliveryState.WaitingForWrite, delivery("A"))
        assertEquals(LocationDeliveryState.WaitingForWrite, delivery("B"))
        assertEquals(1, hub.statusOf("A")!!.gps.writtenCount)
        hub.onGpsWriteResult("A", true, oldWrite)
        runCurrent()
        assertEquals(LocationDeliveryState.WaitingForWrite, delivery("A"), "late acknowledgement belongs to expired fix")
        hub.onGpsWriteResult("B", true)
        runCurrent()
        assertEquals(LocationDeliveryState.WaitingForWrite, delivery("A"))
        assertEquals(LocationDeliveryState.Written, delivery("B"))
        registry.upsert("B") { it.copy(locationDisabledByCamera = true) }
        runCurrent()
        assertEquals(LocationDeliveryState.DisabledByCamera, delivery("B"))
        val before = port.writes
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(before + 2, port.writes, "camera advisory must not stop writes")
        registry.upsert("B") { it.copy(phase = BleSessionPhase.Disconnected) }
        hub.onSessionEnded("B")
        runCurrent()
        assertEquals(null, delivery("B"))
        hub.onSessionStarted("B")
        registry.upsert("B") { it.copy(phase = BleSessionPhase.Transmitting, locationDisabledByCamera = false) }
        runCurrent()
        assertEquals(LocationDeliveryState.WaitingForWrite, delivery("B"))
    }

    @Test
    fun queuedFixIsRetiredAcrossAuthorizationLossAndRecovery() = runTest {
        val transport = object : TestBleTransport() {
            override val events = emptyFlow<BleTransportEvent>()
            override fun supportsWriteWithResponse(identifier: String, characteristicUuid: String) = true
            val writes = mutableListOf<ByteArray>()
            override fun isConnected(identifier: String) = true
            override fun hasCharacteristic(identifier: String, characteristicUuid: String) = true
            override fun initiateRead(identifier: String, characteristicUuid: String) = true
            override fun initiateWrite(identifier: String, characteristicUuid: String, value: ByteArray): Boolean {
                writes += value
                return true
            }
        }
        val queue = BleOperationQueue(transport, backgroundScope)
        val port = object : FakePort() {
            override fun writeLatestLocation(identifier: String, value: ByteArray, canSend: () -> Boolean) =
                queue.enqueueLatestLocation(identifier, BleOperation.Write(SonyBluetoothConstants.CHARACTERISTIC_UUID, value), canSend)
        }
        val source = FakeSource()
        var allowed = true
        val manager = LocationTransmissionManager(source, { setOf("A") }, { null }, port, backgroundScope, { allowed })
        val blocking = async { queue.execute("A", BleOperation.Read("busy")) }
        runCurrent()
        manager.onDeviceReady("A")
        runCurrent()
        source.locations.emit(fix())
        runCurrent()
        allowed = false
        manager.onAuthorizationChanged()
        allowed = true
        manager.onAuthorizationChanged()
        runCurrent()
        queue.onTransportEvent(transport.correlate(BleTransportEvent.CharacteristicRead("A", "busy", byteArrayOf(), BleOperationStatus.Success)))
        blocking.await()
        runCurrent()
        assertTrue(transport.writes.isEmpty(), "retired authorization must invalidate the parked location")
        source.locations.emit(fix().copy(latitude = 53.0))
        runCurrent()
        assertEquals(1, transport.writes.size)
    }

    @Test
    fun disabledPrecisionPolicyNeverChecksPreciseAuthorizationOnHotPaths() = runTest {
        val f = Fixture(backgroundScope)
        f.source.precise = false
        f.manager.onDeviceReady("A")
        runCurrent()
        f.source.locations.emit(fix())
        runCurrent()
        f.ready += "B"
        f.manager.onDeviceReady("B")
        f.manager.publishAvailability()
        f.manager.onPrecisionPolicyChanged()
        advanceTimeBy(SonyBluetoothConstants.LOCATION_UPDATE_INTERVAL_MS)
        runCurrent()
        assertTrue(f.port.predicates.last()())
        assertTrue(f.port.writes >= 2)
        assertEquals(0, f.source.preciseChecks)
    }

    @Test
    fun oneAvailabilityDecisionReadsAuthorizationAtMostOnceAndQueueRechecksIndependently() = runTest {
        val f = Fixture(backgroundScope)
        f.restricted = true
        f.manager.onDeviceReady("A")
        runCurrent()
        f.source.locations.emit(fix())
        runCurrent()
        for (precise in listOf(true, false, true)) {
            f.source.precise = precise
            f.source.preciseChecks = 0
            f.manager.publishAvailability()
            assertEquals(1, f.source.preciseChecks)
        }
        f.manager.onDeviceReady("A")
        val queued = f.port.predicates.last()
        f.source.preciseChecks = 0
        assertTrue(queued())
        assertEquals(1, f.source.preciseChecks)
        f.source.precise = false
        f.source.preciseChecks = 0
        assertFalse(queued())
        assertEquals(1, f.source.preciseChecks)
        f.source.precise = true
        for ((accuracy, expected) in listOf(
            0.0 to LocationFixAvailability.UnknownAccuracy,
            50.0 to LocationFixAvailability.ExcessiveAccuracyRadius,
        )) {
            f.source.locations.emit(fix().copy(horizontalAccuracyMeters = accuracy, timestampMillis = fix().timestampMillis + 1))
            runCurrent()
            f.source.preciseChecks = 0
            f.manager.publishAvailability()
            assertEquals(1, f.source.preciseChecks)
            assertEquals(expected, f.availabilities.last())
        }
    }

    @Test
    fun precisionRestrictionRechecksCachedAndPeriodicFixesAndRecovers() = runTest {
        val source = FakeSource().apply { elapsed = { testScheduler.currentTime } }
        val port = FakePort()
        val ready = mutableSetOf("A")
        var restricted = false
        val states = mutableListOf<LocationFixAvailability>()
        val manager = LocationTransmissionManager(
            source, { ready }, { null }, port, backgroundScope,
            precisionRestrictionEnabled = { restricted },
            onFixAvailabilityChanged = { states += it },
        )
        manager.onDeviceReady("A")
        runCurrent()
        source.locations.emit(sample(0, 50.0))
        runCurrent()
        assertEquals(1, port.writes)
        restricted = true
        manager.onPrecisionPolicyChanged()
        assertEquals(LocationFixAvailability.ExcessiveAccuracyRadius, states.last())
        ready += "B"
        manager.onDeviceReady("B")
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(1, port.writes)
        source.locations.emit(sample(0, 30.0))
        runCurrent()
        assertEquals(LocationFixAvailability.Fresh, states.last())
        assertEquals(3, port.writes)
        source.precise = false
        manager.onPrecisionPolicyChanged()
        assertEquals(LocationFixAvailability.ApproximateAuthorization, states.last())
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(3, port.writes)
    }

    @Test
    fun queuedFixIsRecheckedAfterPolicyAuthorizationAndNewFixChange() = runTest {
        val f = Fixture(backgroundScope)
        f.manager.onDeviceReady("A")
        runCurrent()
        f.source.locations.emit(fix())
        runCurrent()
        val first = f.port.predicates.last()
        assertTrue(first())
        f.source.precise = false
        f.restricted = true
        assertFalse(first())
        f.source.precise = true
        assertFalse(first(), "an authorization restriction permanently retires the packet")
        f.source.locations.emit(fix().copy(horizontalAccuracyMeters = 50.0, timestampMillis = fix().timestampMillis + 1))
        runCurrent()
        assertFalse(first())
        f.restricted = false
        assertFalse(first(), "disabling the restriction cannot revive a retired packet")
    }

    @Test
    fun restrictionInvalidatesBothCamerasAndOldAcknowledgements() = runTest {
        val registry = CameraSessionRegistry()
        val hub = CameraLiveStatusHub(registry, backgroundScope)
        val source = FakeSource().apply { elapsed = { testScheduler.currentTime } }
        val ready = setOf("A", "B")
        val port = FakePort()
        var restricted = false
        for (id in ready) {
            hub.onSessionStarted(id)
            registry.upsert(id) { it.copy(phase = BleSessionPhase.Transmitting) }
        }
        val manager = LocationTransmissionManager(source, { ready }, { null }, port, backgroundScope,
            onFixAvailabilityChanged = hub::onFixAvailabilityChanged,
            precisionRestrictionEnabled = { restricted })
        manager.onDeviceReady("A")
        runCurrent()
        source.locations.emit(sample(0, 45.0))
        runCurrent()
        hub.onGpsWriteResult("A", true)
        hub.onGpsWriteResult("B", true)
        val oldEpoch = hub.gpsWriteEpoch("A")
        runCurrent()
        assertEquals(LocationDeliveryState.Written, hub.statusOf("A")!!.delivery)
        restricted = true
        manager.onPrecisionPolicyChanged()
        runCurrent()
        for (id in ready) assertEquals(LocationDeliveryState.ExcessiveAccuracyRadius, hub.statusOf(id)!!.delivery)
        source.locations.emit(sample(0, 0.0))
        runCurrent()
        assertEquals(LocationDeliveryState.UnknownAccuracy, hub.statusOf("B")!!.delivery)
        source.precise = false
        manager.onPrecisionPolicyChanged()
        runCurrent()
        assertEquals(LocationDeliveryState.ApproximateAuthorization, hub.statusOf("A")!!.delivery)
        source.precise = true
        source.locations.emit(sample(0, 20.0))
        runCurrent()
        hub.onGpsWriteResult("A", true, oldEpoch)
        runCurrent()
        for (id in ready) assertEquals(LocationDeliveryState.WaitingForWrite, hub.statusOf(id)!!.delivery)
    }

    @Test
    fun restrictedFixPermanentlyRetiresEarlierQueuedPacket() = runTest {
        val f = Fixture(backgroundScope)
        f.restricted = true
        f.manager.onDeviceReady("A")
        runCurrent()
        f.source.locations.emit(fix().copy(horizontalAccuracyMeters = 10.0))
        runCurrent()
        val old = f.port.predicates.last()
        f.source.locations.emit(fix().copy(horizontalAccuracyMeters = 50.0, timestampMillis = fix().timestampMillis + 1))
        runCurrent()
        f.source.locations.emit(fix().copy(horizontalAccuracyMeters = 20.0, timestampMillis = fix().timestampMillis + 2))
        runCurrent()
        assertFalse(old(), "a restricted fix must retire the earlier packet even after recovery")
    }

    @Test
    fun busyRetryDoesNotSendOldPacketAfterRestrictedFixAndRecovery() = runTest {
        val attempts = mutableListOf<List<Byte>>()
        val base = object : TestBleTransport() {
            override val events = emptyFlow<BleTransportEvent>()
            override fun isConnected(identifier: String) = true
            override fun hasCharacteristic(identifier: String, characteristicUuid: String) = true
            override fun supportsWriteWithResponse(identifier: String, characteristicUuid: String) = true
        }
        val transport = object : BlePeripheralTransport by base {
            override suspend fun initiateOperation(identifier: String, operation: BleOperation, token: BleOperationToken, canRetry: () -> Boolean): Boolean {
                val packet = (operation as BleOperation.Write).value.toList()
                attempts += packet
                delay(100)
                if (canRetry()) attempts += packet
                return false
            }
        }
        val queue = BleOperationQueue(transport, backgroundScope)
        val port = object : FakePort() {
            override fun writeLatestLocation(identifier: String, value: ByteArray, canSend: () -> Boolean) =
                queue.enqueueLatestLocation(identifier, BleOperation.Write(SonyBluetoothConstants.CHARACTERISTIC_UUID, value), canSend)
        }
        val source = FakeSource()
        val manager = LocationTransmissionManager(source, { setOf("A") }, { null }, port, backgroundScope,
            precisionRestrictionEnabled = { true })
        manager.onDeviceReady("A")
        runCurrent()
        val first = fix()
        source.locations.emit(first.copy(horizontalAccuracyMeters = 10.0))
        runCurrent()
        assertEquals(1, attempts.size)
        val old = attempts.single()
        source.locations.emit(first.copy(horizontalAccuracyMeters = 50.0, timestampMillis = first.timestampMillis + 1))
        runCurrent()
        source.locations.emit(first.copy(latitude = 53.0, horizontalAccuracyMeters = 20.0, timestampMillis = first.timestampMillis + 2))
        runCurrent()
        advanceTimeBy(100)
        runCurrent()
        assertEquals(1, attempts.count { it == old })
        assertEquals(2, attempts.size, "the recovered location should enter the lane")
    }

    @Test
    fun approximateAuthorizationWinsWhenRegistrationFails() = runTest {
        val f = Fixture(backgroundScope)
        f.restricted = true
        f.source.precise = false
        f.source.canStart = false
        f.manager.onDeviceReady("A")
        runCurrent()
        assertEquals(LocationFixAvailability.ApproximateAuthorization, f.availability.last())
    }

    @Test
    fun appOpNotificationImmediatelyRetiresPacketBeforeAuthorizationRecheck() = runTest {
        val f = Fixture(backgroundScope)
        f.manager.onDeviceReady("A")
        runCurrent()
        f.source.locations.emit(fix())
        runCurrent()
        val old = f.port.predicates.last()
        f.manager.onAppOpNotification()
        f.manager.onAppOpNotification()
        assertFalse(old(), "old BUSY retry must be retired before the main-thread recheck")
    }

    @Test
    fun appOpChangesDuringPreciseAuthorizationQueryRetireCurrentPredicate() = runTest {
        val f = Fixture(backgroundScope)
        f.restricted = true
        f.manager.onDeviceReady("A")
        runCurrent()
        f.source.locations.emit(fix())
        runCurrent()
        val old = f.port.predicates.last()
        f.source.onPreciseCheck = {
            f.manager.onAppOpNotification()
            f.manager.onAppOpNotification()
        }
        assertFalse(old(), "authorization changes during the query must retire this invocation")
    }

    @Test
    fun rapidAppOpChangesRetireBusyRetryAndAcceptOnlyLaterFixes() = runTest {
        val attempts = mutableListOf<List<Byte>>()
        val base = object : TestBleTransport() {
            override val events = emptyFlow<BleTransportEvent>()
            override fun isConnected(identifier: String) = true
            override fun hasCharacteristic(identifier: String, characteristicUuid: String) = true
            override fun supportsWriteWithResponse(identifier: String, characteristicUuid: String) = true
        }
        val transport = object : BlePeripheralTransport by base {
            override suspend fun initiateOperation(identifier: String, operation: BleOperation, token: BleOperationToken, canRetry: () -> Boolean): Boolean {
                val packet = (operation as BleOperation.Write).value.toList()
                attempts += packet
                delay(100)
                if (canRetry()) attempts += packet
                return false
            }
        }
        val queue = BleOperationQueue(transport, backgroundScope)
        val port = object : FakePort() {
            override fun writeLatestLocation(identifier: String, value: ByteArray, canSend: () -> Boolean) =
                queue.enqueueLatestLocation(identifier, BleOperation.Write(SonyBluetoothConstants.CHARACTERISTIC_UUID, value), canSend)
        }
        var elapsed = 1_000L
        val source = FakeSource().apply { this.elapsed = { elapsed } }
        val manager = LocationTransmissionManager(source, { setOf("A") }, { null }, port, backgroundScope)
        manager.onDeviceReady("A")
        runCurrent()
        val old = fix().copy(elapsedRealtimeMillis = 999)
        source.locations.emit(old)
        runCurrent()
        assertEquals(1, attempts.size)
        source.precise = false
        manager.onAppOpNotification()
        source.precise = true
        manager.onAppOpNotification()
        manager.onAppOpAuthorizationChanged()
        manager.onAppOpAuthorizationChanged()
        runCurrent()
        assertEquals(2, source.startCalls, "coalesced rechecks must not register again")
        source.locations.emit(old.copy(elapsedRealtimeMillis = 1_000))
        runCurrent()
        elapsed = 1_001
        source.locations.emit(old.copy(latitude = 53.0, elapsedRealtimeMillis = 1_001))
        runCurrent()
        advanceTimeBy(100)
        runCurrent()
        assertEquals(2, attempts.size)
        assertNotEquals(attempts[0], attempts[1])
    }

    @Test
    fun defaultPolicyKeepsGenuineCoarseAuthorizationWorkingAfterAppOpChange() = runTest {
        val f = Fixture(backgroundScope)
        var elapsed = 1_000L
        f.source.elapsed = { elapsed }
        f.source.precise = false
        f.manager.onDeviceReady("A")
        runCurrent()
        f.source.locations.emit(fix().copy(elapsedRealtimeMillis = 999))
        runCurrent()
        assertEquals(1, f.port.writes)
        f.manager.onAppOpNotification()
        f.manager.onAppOpAuthorizationChanged()
        runCurrent()
        elapsed++
        f.source.locations.emit(fix().copy(elapsedRealtimeMillis = elapsed))
        runCurrent()
        assertEquals(2, f.port.writes)
    }

    @Test
    fun authorizationChangeImmediatelyUpdatesPrecisionAndRetiresQueuedPacket() = runTest {
        val f = Fixture(backgroundScope)
        f.restricted = true
        f.manager.onDeviceReady("A")
        runCurrent()
        f.source.locations.emit(fix())
        runCurrent()
        val old = f.port.predicates.last()
        f.source.precise = false
        f.manager.onAuthorizationChanged()
        assertEquals(LocationFixAvailability.ApproximateAuthorization, f.availability.last())
        f.source.precise = true
        f.manager.onAuthorizationChanged()
        assertFalse(old())
        assertEquals(LocationFixAvailability.Fresh, f.availability.last())
    }

    @Test
    fun acceptingPreviouslyRestrictedFixEmitsFirstFixOnlyOnce() = runTest {
        val f = Fixture(backgroundScope)
        f.restricted = true
        f.manager.onDeviceReady("A")
        runCurrent()
        f.source.locations.emit(fix().copy(horizontalAccuracyMeters = 50.0))
        runCurrent()
        f.restricted = false
        f.manager.onPrecisionPolicyChanged()
        val first = async { f.manager.events.first() }
        runCurrent()
        assertTrue(first.isCompleted)
        assertEquals(LocationEvent.FirstFixAcquired, first.await())
        f.manager.onPrecisionPolicyChanged()
        val second = async { f.manager.events.first() }
        runCurrent()
        assertFalse(second.isCompleted)
        second.cancel()
    }

    private class Fixture(scope: CoroutineScope, observer: ((PhoneLocationFix?) -> Unit)? = null) {
        var observerFailures = 0
        val source = FakeSource()
        val port = FakePort()
        val ready = mutableSetOf("A")
        var allowed = true
        var restricted = false
        val queued = mutableListOf<String>()
        val fixes = mutableListOf<PhoneLocationFix?>()
        val availability = mutableListOf<LocationFixAvailability>()
        val availabilities = mutableListOf<LocationFixAvailability>()
        val manager = LocationTransmissionManager(
            source, { ready }, { null }, port, scope, { allowed },
            precisionRestrictionEnabled = { restricted },
            onFixAvailabilityChanged = { availabilities += it; availability += it },
            onPacketQueued = { queued += it },
            onFixObserved = {
                fixes += it
                if (observer != null) {
                    try {
                        observer(it)
                    } catch (e: Exception) {
                        observerFailures++
                        throw e
                    }
                }
            },
        )
    }

    private class FakeSource : LocationSource {
        override val locations = MutableSharedFlow<GeoLocation>()
        var canStart = true
        var precise = true
        var preciseChecks = 0
        var onPreciseCheck: () -> Unit = {}
        var elapsed: () -> Long? = { null }
        var startCalls = 0
        override fun elapsedRealtimeMillis() = elapsed()
        override fun start(): Boolean {
            startCalls++
            return canStart
        }
        override fun stop() = Unit
        override fun hasPreciseAuthorization(): Boolean {
            preciseChecks++
            onPreciseCheck()
            return precise
        }
    }

    private open class FakePort : BleGattPort {
        override fun setAutoCorrectionState(
            identifier: String,
            setting: com.sasch.cameragps.sharednew.bluetooth.session.CameraAutoCorrectionSetting,
            state: com.sasch.cameragps.sharednew.bluetooth.session.CameraSettingState,
        ) = Unit
        var acceptWrites = true
        var writes = 0
        val packets = mutableListOf<List<Byte>>()
        val predicates = mutableListOf<() -> Boolean>()
        override fun writeLatestLocation(identifier: String, value: ByteArray, canSend: () -> Boolean): Boolean {
            predicates += canSend
            return canSend() && writeCharacteristic(identifier, SonyBluetoothConstants.CHARACTERISTIC_UUID, value)
        }
        override fun writeCharacteristic(
            identifier: String,
            characteristicUuid: String,
            value: ByteArray
        ): Boolean {
            writes++
            packets += value.toList()
            return acceptWrites
        }

        override fun subscribeToNotifications(identifier: String, characteristicUuid: String) =
            false

        override fun isConnected(identifier: String) = true
        override fun hasRemoteControlCharacteristic(identifier: String) = false
        override fun isRemoteFeatureActive(identifier: String) = false
        override fun setRemoteFeatureActive(identifier: String, active: Boolean) = Unit
        override fun setShutterSequenceActive(identifier: String, active: Boolean) = Unit
        override fun setLocationDisabledByCamera(identifier: String, disabled: Boolean) = Unit
        override fun isLocationDisabledByCamera(identifier: String) = false
        override fun readCharacteristic(identifier: String, characteristicUuid: String) = false
        override fun hasCharacteristic(identifier: String, characteristicUuid: String) = true
    }

    private companion object {
        /** Bytes 11–18 of a packet, for the latitudes used below; the longitude is always 13.405 (07 FD 70 D0). */
        const val AT_START = "1F 4D EA 80 07 FD 70 D0"
        const val ONE_STEP_NORTH = "1F 4F 71 20 07 FD 70 D0"
        const val TWO_STEPS_NORTH = "1F 50 F7 C0 07 FD 70 D0"
        const val AT_53 = "1F 97 28 80 07 FD 70 D0"

        fun fix() = GeoLocation(52.52, 13.405, 5.0, Clock.System.now().toEpochMilliseconds())
    }
}
