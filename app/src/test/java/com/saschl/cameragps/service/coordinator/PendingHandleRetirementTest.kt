package com.saschl.cameragps.service.coordinator

import com.diamondedge.logging.FixedLogLevel
import com.diamondedge.logging.KmLogging
import com.diamondedge.logging.PlatformLogger
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.location.GeoLocation
import com.sasch.cameragps.sharednew.bluetooth.location.LocationSource
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionOrchestrator
import com.sasch.cameragps.sharednew.bluetooth.session.OrchestratorEvent
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperation
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationToken
import com.sasch.cameragps.sharednew.bluetooth.transport.BlePeripheralTransport
import com.sasch.cameragps.sharednew.bluetooth.transport.BleTransportEvent
import com.saschl.cameragps.service.transport.GattConnectionRegistry
import com.saschl.cameragps.service.transport.retireParkedConnection
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.database.devices.CameraDeviceDAO
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * Integration regression for the presence-sweep retirement of a GATT handle whose connect was
 * still pending — it never delivered any Disconnected, so retiring it must end the stuck
 * `Connecting` session above (via the synthetic Disconnected the transport emits), while the
 * other camera's handle and the service survive.
 *
 * Wires the real [GattConnectionRegistry], [ServicePresenceCoordinator] and
 * [CameraSessionOrchestrator]; only the Android Bluetooth layer is replaced by the fake
 * transport, whose `retireParkedHandle` delegates to [retireParkedConnection] — the production
 * function `AndroidBleTransport.retireParkedHandle` itself calls.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PendingHandleRetirementTest {

    @Before
    fun silenceOrchestratorLogs() {
        // The orchestrator logs transport events; without an installed backend the JVM test
        // would call android.util.Log, whose stub throws and kills the collector coroutine.
        KmLogging.setLoggers()
    }

    @After
    fun restoreLogging() {
        KmLogging.setLoggers(PlatformLogger(FixedLogLevel(true)))
    }

    @Test
    fun `sweep retires a never-connected pending handle, ends its Connecting session, keeps the other camera`() {
        val orchestratorThread = newSingleThreadContext("orchestrator")
        try {
            val fixture = Fixture(orchestratorThread)

            // Camera A: Connect requested, handle registered, but the stack has not delivered
            // any connection-state callback yet (link still pending, never disconnected).
            fixture.connectRequested(CAMERA)
            assertEquals(BleSessionPhase.Connecting, fixture.session(CAMERA).phase)
            val parkedHandle = fixture.gatts.getValue(CAMERA)

            // Camera B keeps the service alive with its own live link (connection demand).
            fixture.connectRequested(OTHER_CAMERA)
            fixture.linkEstablished(OTHER_CAMERA)

            // CDM disappearance of A triggers the presence sweep.
            runBlocking { fixture.presence.onDeviceDisappeared(CAMERA) }

            // A's handle is released and its session left Connecting for good (removable row).
            fixture.onOrchestratorThread {
                assertEquals(null, fixture.orchestrator.registry.get(CAMERA))
            }
            assertFalse(fixture.registry.has(CAMERA))
            // B is untouched and the service was never asked to stop.
            assertTrue(fixture.registry.has(OTHER_CAMERA))
            assertEquals(0, fixture.shutdowns)
            // The parked handle itself is released — exactly it, exactly once.
            assertEquals(listOf(parkedHandle), fixture.closedHandles)
            // The session ends through the production event: one disconnect, no status code
            // (the camera is gone, the stack reported nothing) and the reason spelled out.
            fixture.onOrchestratorThread {
                val disconnects = fixture.transportEvents.filterIsInstance<BleTransportEvent.Disconnected>()
                assertEquals(1, disconnects.size)
                val disconnect = disconnects.single()
                assertEquals(CAMERA, disconnect.identifier)
                assertEquals(null, disconnect.statusCode)
                assertFalse(disconnect.isManual)
                assertEquals("parked handle retired after camera disappeared", disconnect.statusUnavailableReason)
            }

            // A can connect again: fresh session, fresh handle.
            fixture.connectRequested(CAMERA)
            assertEquals(BleSessionPhase.Connecting, fixture.session(CAMERA).phase)
            assertTrue(fixture.registry.has(CAMERA))
            // The fresh handle was not touched by the retirement of the old one.
            assertEquals(listOf(parkedHandle), fixture.closedHandles)
        } finally {
            orchestratorThread.close()
        }
    }

    @Test
    fun `sweep retire of a parked handle that already reported its disconnect adds no synthetic event`() {
        val orchestratorThread = newSingleThreadContext("orchestrator")
        try {
            val fixture = Fixture(orchestratorThread)

            fixture.connectRequested(CAMERA)
            fixture.linkEstablished(CAMERA)
            val parkedHandle = fixture.gatts.getValue(CAMERA)
            // On the orchestrator thread: the collector launched in the Fixture's init is
            // subscribed before this real Disconnected is emitted, so the count below is exact.
            fixture.onOrchestratorThread { fixture.linkDropped(CAMERA) }
            fixture.onOrchestratorThread {
                // The real Disconnected already ended the session.
                assertEquals(null, fixture.orchestrator.registry.get(CAMERA))
            }

            runBlocking { fixture.presence.onDeviceDisappeared(CAMERA) }

            assertFalse(fixture.registry.has(CAMERA))
            // No synthetic second Disconnected: exactly one device-disconnect event total.
            fixture.onOrchestratorThread {
                assertEquals(listOf(CAMERA), fixture.deviceDisconnectedEvents)
            }
            // The handle is still released, once; and the session layer saw only the real
            // disconnect (status 8 from the stack), no synthetic one on top.
            assertEquals(listOf(parkedHandle), fixture.closedHandles)
            fixture.onOrchestratorThread {
                val disconnects = fixture.transportEvents.filterIsInstance<BleTransportEvent.Disconnected>()
                assertEquals(1, disconnects.size)
                assertEquals(CAMERA, disconnects.single().identifier)
                assertEquals(8, disconnects.single().statusCode)
                assertEquals(null, disconnects.single().statusUnavailableReason)
            }
            // Single absent camera with its handle retired: the sweep may stop the service.
            assertEquals(1, fixture.shutdowns)
        } finally {
            orchestratorThread.close()
        }
    }

    private class Fixture(thread: CoroutineContext) {
        val registry = GattConnectionRegistry<Any>()
        val gatts = mutableMapOf<String, Any>()
        /** Handles the production retirement closed, in order. */
        val closedHandles = mutableListOf<Any>()
        val channel = Channel<BleTransportEvent>(Channel.UNLIMITED)
        /** Transport events exactly as the session layer receives them. */
        val transportEvents = mutableListOf<BleTransportEvent>()
        var shutdowns = 0
        val deviceDisconnectedEvents = mutableListOf<String>()

        val transport = object : BlePeripheralTransport {
            override val events: Flow<BleTransportEvent> =
                channel.receiveAsFlow().onEach { transportEvents += it }
            override fun isConnected(identifier: String) = false
            override fun hasCharacteristic(identifier: String, characteristicUuid: String) = false
            override fun supportsWriteWithResponse(identifier: String, characteristicUuid: String) = false
            override fun retireUnansweredOperation(identifier: String, token: BleOperationToken) = Unit

            override suspend fun initiateOperation(
                identifier: String,
                operation: BleOperation,
                token: BleOperationToken,
                canRetry: () -> Boolean,
            ) = false
        }

        val scope = CoroutineScope(thread + SupervisorJob())

        val orchestrator =
            CameraSessionOrchestrator(transport, FakeSource(), FakeDao(), scope).also { it.start() }

        init {
            scope.launch {
                orchestrator.events.collect { event ->
                    if (event is OrchestratorEvent.DeviceDisconnected) {
                        deviceDisconnectedEvents += event.identifier
                    }
                }
            }
        }

        val presence = ServicePresenceCoordinator(
            hasConnectedDevices = { registry.size > 0 },
            hasAlwaysOnDevices = { false },
            isHandleParked = { address -> registry.entry(address.uppercase())?.isActive == false },
            isDeviceKeepActive = { false },
            retireParkedHandle = { address ->
                // The production wiring, unmodified: the retired handle is closed and a session
                // that never heard a disconnect is told the camera is gone.
                registry.retireParkedConnection(
                    address,
                    close = { closedHandles += it },
                    emit = { channel.trySend(it) },
                )
            },
            onShutdownRequested = { shutdowns++ },
        )

        /** Connect command: upper session enters Connecting, transport registers a pending handle. */
        fun connectRequested(id: String) {
            orchestrator.onConnectRequested(id)
            val gatt = Any()
            check(registry.register(id, gatt))
            gatts[id] = gatt
        }

        /** GATT Connected of a pending handle: the link is live (no further events emulated). */
        fun linkEstablished(id: String) {
            registry.update(gatts.getValue(id), id) { it.isActive = true }
        }

        /** GATT Disconnected: handle parks on autoConnect and reports its disconnect. */
        fun linkDropped(id: String) {
            registry.update(gatts.getValue(id), id) {
                it.isActive = false
                it.disconnectedReported = true
            }
            channel.trySend(BleTransportEvent.Disconnected(id, statusCode = 8))
        }

        fun session(id: String) = orchestrator.registry.get(id)!!

        /**
         * Runs [block] after every event queued so far was processed by the orchestrator. A failed
         * assertion inside [block] fails the test: `join()` would only cancel the coroutine and
         * hand the failure to the thread's uncaught-exception handler.
         */
        fun onOrchestratorThread(block: () -> Unit) = runBlocking {
            scope.async { block() }.await()
        }
    }

    private class FakeSource : LocationSource {
        override val locations = emptyFlow<GeoLocation>()
        var active = false
        override fun start(): Boolean {
            active = true; return true
        }

        override fun stop() {
            active = false
        }

        override fun hasPreciseAuthorization() = true
    }

    private class FakeDao : CameraDeviceDAO {
        override suspend fun getAllCameraDevices() = emptyList<CameraDevice>()
        override fun observeAllDevices() = flowOf(emptyList<CameraDevice>())
        override suspend fun insertDevice(device: CameraDevice) = Unit
        override suspend fun setDeviceName(deviceId: String, name: String, isCustom: Boolean) = Unit
        override suspend fun setDeviceInfo(mac: String, model: String?, firmware: String?, readAtMillis: Long) = 0
        override suspend fun getDeviceName(address: String): String? = null
        override suspend fun deleteDevice(device: CameraDevice) = Unit
        override suspend fun setDeviceEnabled(deviceId: String, enabled: Boolean) = Unit
        override suspend fun findDevice(address: String): CameraDevice? = null
        override suspend fun withdrawPlaceholder(deviceId: String, expectedVersion: Long, owner: String) = 0
        override suspend fun clearDisabledPlaceholder(deviceId: String, owner: String) = 0
        override suspend fun enablePlaceholder(deviceId: String, placeholderName: String, expectedVersion: Long, owner: String) = 0
        override suspend fun isDeviceAlwaysOnEnabled(address: String) = false
        override suspend fun setAlwaysOnEnabled(deviceId: String, enabled: Boolean) = Unit
        override suspend fun isDeviceEnabled(address: String) = true
        override suspend fun getAlwaysOnEnabledDeviceCount() = 0
        override suspend fun getKeepActiveDeviceCount() = 0
        override suspend fun getEnabledDeviceCount() = 0
        override suspend fun setRemoteControlEnabled(deviceId: String, enabled: Boolean) = 0
        override suspend fun isRemoteControlEnabled(address: String) = false
    }

    private companion object {
        const val CAMERA = "AA:BB:CC:DD:EE:01"
        const val OTHER_CAMERA = "AA:BB:CC:DD:EE:02"
    }
}
