package com.saschl.cameragps.debug

import com.diamondedge.logging.FixedLogLevel
import com.diamondedge.logging.KmLogging
import com.diamondedge.logging.PlatformLogger
import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.bluetooth.BleFailureStage
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.location.GeoLocation
import com.sasch.cameragps.sharednew.bluetooth.location.LocationSource
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionOrchestrator
import com.sasch.cameragps.sharednew.bluetooth.session.OrchestratorEvent
import com.sasch.cameragps.sharednew.bluetooth.status.TimeSyncOutcome
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperation
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationToken
import com.sasch.cameragps.sharednew.bluetooth.transport.BleTransportEvent
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.saschl.cameragps.service.transport.CameraBleTransport
import com.saschl.cameragps.service.transport.ConnectStartResult
import com.saschl.cameragps.ui.device.FakeCameraDeviceDao
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.time.Clock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VirtualCameraTest {
    @Before
    fun silencePlatformLogger() {
        KmLogging.setLoggers()
    }

    @After
    fun restorePlatformLogger() {
        KmLogging.setLoggers(PlatformLogger(FixedLogLevel(true)))
    }

    @Test
    fun connectsAndCompletesHandshakeThroughTheProductionOrchestrator() = runTest {
        val rig = Rig(this)
        rig.controller.connect(rig.mac)
        assertEquals(VirtualLink.Connecting, rig.state.link)
        assertEquals(BleSessionPhase.Connecting, rig.phase)

        advanceTimeBy(42)
        assertTrue(rig.transport.isConnected(rig.mac))
        assertFalse(rig.state.locationReady)
        advanceTimeBy(1_000)

        assertEquals(VirtualLink.Connected, rig.state.link)
        assertEquals(BleSessionPhase.Transmitting, rig.phase)
        assertTrue(rig.events.any { it is OrchestratorEvent.HandshakeCompleted })
        assertTrue(rig.controller.cameras.value.single().locationReady)
        assertEquals(TimeSyncOutcome.Applied, rig.orchestrator.liveStatus.statusOf(rig.mac)?.timeSync?.outcome)
    }

    @Test
    fun realLocationWritesCountPacketsAndExposeTheLatestFix() = runTest {
        val rig = Rig(this)
        rig.dao.insertDevice(CameraDevice(rig.mac, deviceEnabled = true))
        rig.controller.connect(rig.mac)
        advanceTimeBy(1_000)

        rig.location.send(25.033, -121.5654)
        advanceTimeBy(200)
        assertEquals(1L, rig.state.packets)
        assertEquals(VirtualFix(25.033, -121.5654), rig.state.lastFix)

        rig.location.send(-1.25, 15.125)
        advanceTimeBy(5_000)
        assertEquals(2L, rig.state.packets)
        assertEquals(VirtualFix(-1.25, 15.125), rig.state.lastFix)
    }

    @Test
    fun authenticationErrorExhaustsTheRealPairingRetries() = runTest {
        val rig = Rig(this)
        rig.controller.set(rig.mac, null, null, VirtualFailure.AuthenticationError)
        rig.controller.connect(rig.mac)
        advanceTimeBy(10_000)
        assertEquals(BleSessionPhase.Error, rig.phase)
        assertEquals(BleFailureReason.AuthenticationFailed, rig.state.failure?.reason)
        assertTrue(rig.events.any { it is OrchestratorEvent.PairingFailed })
        assertFalse(rig.state.locationReady)
    }

    @Test
    fun unansweredRequiredReadTimesOutAndRetiresItsHandle() = runTest {
        val rig = Rig(this)
        rig.controller.set(rig.mac, null, null, VirtualFailure.HandshakeTimeout)
        rig.controller.connect(rig.mac)
        advanceTimeBy(20_000)
        assertEquals(BleFailureReason.Timeout, rig.state.failure?.reason)
        assertEquals(BleFailureStage.Handshake, rig.state.failure?.stage)
        assertFalse(rig.state.locationReady)
        assertFalse(rig.transport.hasConnection(rig.mac))
    }

    @Test
    fun injectedLinkLossAndManualDisconnectUseDifferentSessionOutcomes() = runTest {
        val rig = Rig(this)
        rig.controller.set(rig.mac, null, null, VirtualFailure.LinkLoss)
        rig.controller.connect(rig.mac)
        advanceTimeBy(1_000)
        assertTrue(rig.state.locationReady)

        advanceTimeBy(2_100)
        assertEquals(VirtualLink.Parked, rig.state.link)
        assertEquals(8, rig.state.failure?.platformStatus)
        assertEquals(BleFailureReason.Timeout, rig.state.failure?.reason)
        assertFalse(rig.state.locationReady)

        assertTrue(rig.controller.disconnect(rig.mac))
        runCurrent()
        assertNull(rig.state.failure)
        assertEquals(VirtualLink.Disconnected, rig.state.link)
        assertFalse(rig.transport.hasConnection(rig.mac))
    }

    @Test
    fun delegatesOtherAddressesAndMergesTheirEvents() = runTest {
        val delegate = Delegate()
        val mac = "0a:00:00:00:00:01"
        val received = mutableListOf<BleTransportEvent>()
        val controller = VirtualCameraController(backgroundScope, MemoryStore())
        val transport = VirtualCameraTransport(delegate, controller)
        backgroundScope.launch { transport.events.collect(received::add) }
        runCurrent()

        assertEquals(ConnectStartResult.BluetoothOff, transport.connectWithResult(mac))
        assertEquals(listOf(mac), delegate.requested)
        assertTrue(transport.hasConnection(mac))
        val event = BleTransportEvent.Disconnected(mac, 8)
        delegate.events.emit(event)
        runCurrent()
        assertEquals(listOf(event), received)
        assertEquals(ConnectStartResult.BondLost, transport.connectWithResult("02:a1:fa:00:00:ff"))
        assertEquals(listOf(mac), delegate.requested)
    }

    @Test
    fun roundTripsSettingsAndNeverReusesAnAssociationIdentity() = runTest {
        val storage = MemoryStore()
        val original = VirtualCameraController(backgroundScope, storage)
        val first = original.add("Studio Camera")
        original.set(first.mac.lowercase(), 310, 65, VirtualFailure.HandshakeTimeout)
        original.set(first.mac, photos = PhotoLibrarySize.Large)
        val unchanged = original.add("Default Camera")
        val removed = original.add("Removed Camera")
        assertTrue(original.remove(removed.id))

        val restored = VirtualCameraController(backgroundScope, storage)
        val saved = restored.find(first.mac)!!
        assertEquals(first.id, saved.id)
        assertEquals(first.mac, saved.mac)
        assertEquals(first.name, saved.name)
        assertEquals(310, saved.latencyMs)
        assertEquals(65, saved.battery)
        assertEquals(VirtualFailure.HandshakeTimeout, saved.failureMode)
        assertEquals(PhotoLibrarySize.Large, saved.photos)
        assertEquals(PhotoLibrarySize.Off, restored.find(unchanged.mac)?.photos)
        assertEquals(14, GeneratedPhotoLibrary(saved).photos.groupBy { it.capturedAt.substringBefore('T') }.size)
        assertEquals(1_120, GeneratedPhotoLibrary(saved).photos.size)
        assertTrue(saved.bonded)
        assertEquals(VirtualLink.Disconnected, saved.link)
        assertTrue(restored.add("New Camera").id > removed.id)
    }

    private class Rig(test: TestScope) {
        private val scope = test.backgroundScope
        private val delegate = Delegate()
        val controller = VirtualCameraController(scope, MemoryStore())
        val mac = controller.add("Studio Camera").mac
        val state get() = controller.snapshot().single()
        val transport = VirtualCameraTransport(delegate, controller)
        val dao = FakeCameraDeviceDao()
        val location = TestLocation()
        val orchestrator = CameraSessionOrchestrator(
            transport, location, dao, scope, attemptNowMs = { test.currentTime },
        )
        val phase get() = orchestrator.registry.get(mac)?.phase
        val events = mutableListOf<OrchestratorEvent>()

        init {
            controller.bind(orchestrator)
            orchestrator.start()
            scope.launch { orchestrator.events.collect(events::add) }
            test.runCurrent()
        }
    }

    private class TestLocation : LocationSource {
        override val locations = MutableSharedFlow<GeoLocation>()
        override fun start() = true
        override fun stop() = Unit
        override fun hasPreciseAuthorization() = true

        suspend fun send(lat: Double, lon: Double) {
            locations.emit(GeoLocation(lat, lon, 5.0, Clock.System.now().toEpochMilliseconds()))
        }
    }

    private class MemoryStore : VirtualCameraController.Store {
        private var saved = emptyMap<String, String>()
        override fun load() = saved.toMap()
        override fun save(values: Map<String, String>) { saved = values.toMap() }
    }

    private class Delegate : CameraBleTransport {
        override val events = MutableSharedFlow<BleTransportEvent>()
        val requested = mutableListOf<String>()
        override fun connectWithResult(mac: String): ConnectStartResult {
            requested += mac
            return ConnectStartResult.BluetoothOff
        }
        override fun hasConnection(mac: String) = mac in requested
        override fun linkEpoch(mac: String) = 0L
        override fun disconnectAll() = Unit
        override fun disconnectDevice(mac: String) = false
        override fun pauseDevice(mac: String) = Unit
        override fun isHandleParked(mac: String) = false
        override fun retireParkedHandle(mac: String) = false
        override fun retireConnectingHandle(mac: String, isReady: (String) -> Boolean) = false
        override fun connectionCount() = requested.size
        override fun relaxConnection(mac: String) = Unit
        override fun isConnected(identifier: String) = false
        override fun hasCharacteristic(identifier: String, characteristicUuid: String) = false
        override fun supportsWriteWithResponse(identifier: String, characteristicUuid: String) = false
        override suspend fun initiateOperation(
            identifier: String,
            operation: BleOperation,
            token: BleOperationToken,
            canRetry: () -> Boolean,
        ) = false
        override fun retireUnansweredOperation(identifier: String, token: BleOperationToken) = Unit
    }
}
