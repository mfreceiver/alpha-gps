package com.saschl.cameragps.service.coordinator

import com.sasch.cameragps.sharednew.bluetooth.BleFailure
import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import com.sasch.cameragps.sharednew.bluetooth.session.OrchestratorEvent
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionAcceptance
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionOutcome
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionReceipt
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionRejection
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionTerminal
import com.saschl.cameragps.ui.device.FakeCameraDeviceDao
import com.saschl.cameragps.ui.pairing.PairingBondState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceConnectionRequestsTest {
    private companion object {
        const val CAMERA = "AA:BB"
        const val OTHER = "CC:DD"
    }

    private class Rig {
        val dao = FakeCameraDeviceDao()
        val associations = mutableMapOf(CAMERA to 7, OTHER to 8)
        var bond = PairingBondState.Bonded
        val linkEpochs = mutableMapOf<String, Long>()
        val liveLinks = mutableSetOf<String>()
        val requests = DeviceConnectionRequests(
            dao, { associations.toMap() }, { bond }, { true },
            linkEpoch = { linkEpochs[it] ?: 0L },
            linkUp = liveLinks::contains,
        )
        val handles = mutableSetOf<String>()
        val opened = mutableListOf<String>()
        val rejoined = mutableListOf<String>()
        val failures = mutableListOf<String>()
        val stops = mutableListOf<Int>()
        var failStart: Set<String> = emptySet()
        val terminalCallbacks = mutableListOf<(DeviceConnectionOutcome) -> Unit>()
        val service = ServiceConnectionRequests(
            requests,
            ConnectionDemandGate({ handles.isNotEmpty() }, { dao.getKeepActiveDeviceCount() > 0 }),
            hasConnection = handles::contains,
            onExistingConnection = { rejoined.add(it) },
            connect = {
                opened += it
                if (it in failStart) BleFailureReason.GattFailure
                else {
                    check(handles.add(it))
                    null
                }
            },
            onFailure = { address, _ -> failures += address },
            stop = { stops += it },
            watch = {
                { complete ->
                    terminalCallbacks += complete
                    Job()
                }
            },
        )

        fun announceConnect(id: Int) {
            service.receivedStart(id)
            service.receivedConnect(CAMERA, id)
        }

        suspend fun connect(id: Int, source: DeviceConnectionSource) {
            service.connect(requests.request(CAMERA, source), id)
        }

        suspend fun boot(id: Int) {
            service.receivedStart(id)
            service.receivedBatch(id)
            service.reconnect(requests.snapshotAssociations(), dao::getAllCameraDevices, id)
        }
    }

    @Test
    fun `link loss during service read settles the photo receipt and leaves its parked handle`() = runBlocking {
        val rig = Rig()
        rig.dao.insertDevice(CameraDevice(CAMERA))
        rig.handles += CAMERA
        rig.liveLinks += CAMERA
        val request = checkNotNull(rig.requests.request(CAMERA, DeviceConnectionSource.Photo))
        val receipt = rig.requests.deliver(request) { null }
        val result = async(start = CoroutineStart.UNDISPATCHED) { receipt.awaitTerminal() }
        val readStarted = CompletableDeferred<Unit>()
        val resumeRead = CompletableDeferred<Unit>()
        rig.dao.afterRead = { if (readStarted.complete(Unit)) resumeRead.await() }

        rig.announceConnect(1)
        val serviceStart = async { rig.service.connect(request, 1) }
        readStarted.await()
        rig.linkEpochs[CAMERA] = 1L
        rig.liveLinks -= CAMERA
        resumeRead.complete(Unit)
        serviceStart.await()

        assertTrue(result.isCompleted)
        val terminal = DeviceConnectionTerminal(request.id, DeviceConnectionOutcome.Failed(BleFailureReason.OutOfRange))
        assertEquals(terminal, result.await())
        rig.requests.retireAssociation(CAMERA, request.associationId)
        assertEquals(terminal, receipt.awaitTerminal())
        assertTrue(rig.terminalCallbacks.isEmpty())
        assertEquals(setOf(CAMERA), rig.handles)
        assertEquals(listOf(CAMERA), rig.rejoined)
        assertTrue(rig.opened.isEmpty())
        assertTrue(rig.failures.isEmpty())
        assertTrue(rig.stops.isEmpty())
    }

    @Test
    fun `a link that reconnected before observation can still settle as connected`() = runBlocking {
        val rig = Rig()
        rig.dao.insertDevice(CameraDevice(CAMERA))
        rig.handles += CAMERA
        rig.liveLinks += CAMERA
        val request = checkNotNull(rig.requests.request(CAMERA, DeviceConnectionSource.Connect))
        val receipt = rig.requests.deliver(request) { null }
        val result = async(start = CoroutineStart.UNDISPATCHED) { receipt.awaitTerminal() }

        rig.liveLinks -= CAMERA
        rig.linkEpochs[CAMERA] = 1L
        rig.liveLinks += CAMERA
        rig.announceConnect(1)
        rig.service.connect(request, 1)

        assertFalse(result.isCompleted)
        rig.terminalCallbacks.single()(DeviceConnectionOutcome.Connected)
        assertEquals(DeviceConnectionTerminal(request.id, DeviceConnectionOutcome.Connected), result.await())
    }

    @Test
    fun `a link lost before delivery stays eligible for autoConnect`() = runBlocking {
        val rig = Rig()
        rig.dao.insertDevice(CameraDevice(CAMERA))
        rig.handles += CAMERA
        rig.linkEpochs[CAMERA] = 1L
        val request = checkNotNull(rig.requests.request(CAMERA, DeviceConnectionSource.Connect))
        val receipt = rig.requests.deliver(request) { null }
        val result = async(start = CoroutineStart.UNDISPATCHED) { receipt.awaitTerminal() }

        rig.announceConnect(1)
        rig.service.connect(request, 1)

        assertFalse(result.isCompleted)
        rig.terminalCallbacks.single()(DeviceConnectionOutcome.Cancelled)
        assertEquals(DeviceConnectionTerminal(request.id, DeviceConnectionOutcome.Cancelled), result.await())
    }

    @Test
    fun `background starts without a delivery still observe the pending connection`() = runBlocking {
        val rig = Rig()
        rig.dao.insertDevice(CameraDevice(CAMERA))
        rig.handles += CAMERA
        rig.linkEpochs[CAMERA] = 1L
        rig.announceConnect(1)
        rig.connect(1, DeviceConnectionSource.Presence)

        val page = checkNotNull(rig.requests.request(CAMERA, DeviceConnectionSource.Connect))
        val receipt = checkNotNull(rig.requests.joinConnection(page))
        val result = async(start = CoroutineStart.UNDISPATCHED) { receipt.awaitTerminal() }
        assertFalse(result.isCompleted)
        rig.terminalCallbacks.single()(DeviceConnectionOutcome.Connected)
        assertEquals(DeviceConnectionTerminal(page.id, DeviceConnectionOutcome.Connected), result.await())
    }

    @Test
    fun `an older page delivery fails independently of an observed background attempt`() = runBlocking {
        val rig = Rig()
        rig.dao.insertDevice(CameraDevice(CAMERA))
        val page = checkNotNull(rig.requests.request(CAMERA, DeviceConnectionSource.Connect))
        val receipt = rig.requests.deliver(page) { null }
        rig.linkEpochs[CAMERA] = 1L
        rig.handles += CAMERA
        rig.announceConnect(1)
        rig.connect(1, DeviceConnectionSource.Presence)

        rig.announceConnect(2)
        rig.service.connect(page, 2)

        val result = async(start = CoroutineStart.UNDISPATCHED) { receipt.awaitTerminal() }
        assertTrue(result.isCompleted)
        assertEquals(DeviceConnectionOutcome.Failed(BleFailureReason.OutOfRange), result.await().outcome)
        val nextPage = checkNotNull(rig.requests.request(CAMERA, DeviceConnectionSource.Photo))
        val joined = checkNotNull(rig.requests.joinConnection(nextPage))
        rig.terminalCallbacks.single()(DeviceConnectionOutcome.Connected)
        assertEquals(DeviceConnectionTerminal(nextPage.id, DeviceConnectionOutcome.Connected), joined.awaitTerminal())
    }

    @Test
    fun `superseded startId cancels the queued receipt without affecting the newer start`() = runBlocking {
        val rig = Rig()
        rig.dao.insertDevice(CameraDevice(CAMERA))
        val old = requireNotNull(rig.requests.request(CAMERA, DeviceConnectionSource.Connect))
        val receipt = rig.requests.deliver(old) { null } as DeviceConnectionReceipt.Accepted
        val readStarted = CompletableDeferred<Unit>()
        val resumeRead = CompletableDeferred<Unit>()
        rig.dao.afterRead = { address ->
            if (address == CAMERA && readStarted.complete(Unit)) resumeRead.await()
        }
        rig.announceConnect(1)
        val firstStart = async { rig.service.connect(old, 1) }
        readStarted.await()
        rig.announceConnect(2)
        resumeRead.complete(Unit)
        firstStart.await()

        assertEquals(DeviceConnectionTerminal(old.id, DeviceConnectionOutcome.Cancelled), receipt.awaitTerminal())
        assertEquals(emptyList<String>(), rig.opened)
        rig.connect(2, DeviceConnectionSource.Presence)
        assertEquals(listOf(CAMERA), rig.opened)
        assertEquals(emptyList<Int>(), rig.stops)
    }

    @Test
    fun `new and joined page receipts share the outcome with separate request ids`() = runBlocking {
        val rig = Rig()
        rig.dao.insertDevice(CameraDevice(CAMERA))
        val manual = requireNotNull(rig.requests.request(CAMERA, DeviceConnectionSource.Connect))
        val photo = requireNotNull(rig.requests.request(CAMERA, DeviceConnectionSource.Photo))
        val first = rig.requests.deliver(manual) { null } as DeviceConnectionReceipt.Accepted
        val second = rig.requests.deliver(photo) { error("Joined request dispatched again") }
            as DeviceConnectionReceipt.Accepted
        assertEquals(DeviceConnectionAcceptance.NewAttempt, first.acceptance)
        assertEquals(DeviceConnectionAcceptance.JoinedAttempt, second.acceptance)

        rig.announceConnect(1)
        rig.service.connect(manual, 1)
        val finish = rig.terminalCallbacks.single()
        finish(DeviceConnectionOutcome.Connected)
        finish(DeviceConnectionOutcome.Failed(BleFailureReason.Timeout))
        assertEquals(DeviceConnectionTerminal(manual.id, DeviceConnectionOutcome.Connected), first.awaitTerminal())
        assertEquals(DeviceConnectionTerminal(photo.id, DeviceConnectionOutcome.Connected), second.awaitTerminal())
        assertEquals(listOf(CAMERA), rig.opened)
    }

    @Test
    fun `abandoning a joined receipt cancels only its own wait`() = runBlocking {
        val rig = Rig()
        rig.dao.insertDevice(CameraDevice(CAMERA))
        val manual = requireNotNull(rig.requests.request(CAMERA, DeviceConnectionSource.Connect))
        val photo = requireNotNull(rig.requests.request(CAMERA, DeviceConnectionSource.Photo))
        val first = rig.requests.deliver(manual) { null }
        val joined = requireNotNull(rig.requests.joinConnection(photo))
        joined.abandon()
        assertEquals(DeviceConnectionTerminal(photo.id, DeviceConnectionOutcome.Cancelled), joined.awaitTerminal())

        rig.announceConnect(1)
        rig.service.connect(manual, 1)
        rig.terminalCallbacks.single()(DeviceConnectionOutcome.Connected)
        assertEquals(DeviceConnectionTerminal(manual.id, DeviceConnectionOutcome.Connected), first.awaitTerminal())
        assertEquals(DeviceConnectionTerminal(photo.id, DeviceConnectionOutcome.Cancelled), joined.awaitTerminal())
        assertEquals(setOf(CAMERA), rig.handles)
    }

    @Test
    fun `launch rejection and immediate transport failure retain their specific reason`() = runBlocking {
        val rig = Rig()
        rig.dao.insertDevice(CameraDevice(CAMERA))
        val rejected = requireNotNull(rig.requests.request(CAMERA, DeviceConnectionSource.Connect))
        val rejectedReceipt = rig.requests.deliver(rejected) { BleFailureReason.PermissionMissing }
        assertEquals(
            DeviceConnectionReceipt.Rejected(rejected.id, DeviceConnectionRejection.Unavailable(BleFailureReason.PermissionMissing)),
            rejectedReceipt,
        )
        assertEquals(
            DeviceConnectionTerminal(rejected.id, DeviceConnectionOutcome.Failed(BleFailureReason.PermissionMissing)),
            rejectedReceipt.awaitTerminal(),
        )

        val dispatched = requireNotNull(rig.requests.request(CAMERA, DeviceConnectionSource.Photo))
        val receipt = rig.requests.deliver(dispatched) { null }
        rig.failStart = setOf(CAMERA)
        rig.announceConnect(1)
        rig.service.connect(dispatched, 1)
        assertEquals(
            DeviceConnectionTerminal(dispatched.id, DeviceConnectionOutcome.Failed(BleFailureReason.GattFailure)),
            receipt.awaitTerminal(),
        )
        assertTrue(rig.terminalCallbacks.isEmpty())
    }

    @Test
    fun `late completion for replaced association cannot settle the new one at the same address`() = runBlocking {
        val rig = Rig()
        rig.dao.insertDevice(CameraDevice(CAMERA))
        val old = requireNotNull(rig.requests.request(CAMERA, DeviceConnectionSource.Connect))
        val oldReceipt = rig.requests.deliver(old) { null }
        rig.announceConnect(1)
        rig.service.connect(old, 1)
        val late = rig.terminalCallbacks.single()

        rig.associations[CAMERA] = 9
        rig.requests.retireAssociation(CAMERA, 7)
        rig.handles.remove(CAMERA)
        val replacement = requireNotNull(rig.requests.request(CAMERA, DeviceConnectionSource.Photo))
        val newReceipt = rig.requests.deliver(replacement) { null }
        rig.announceConnect(2)
        rig.service.connect(replacement, 2)
        val wait = async { newReceipt.awaitTerminal() }
        late(DeviceConnectionOutcome.Connected)
        assertEquals(DeviceConnectionOutcome.Cancelled, oldReceipt.awaitTerminal().outcome)
        assertFalse(wait.isCompleted)
        rig.terminalCallbacks.last()(DeviceConnectionOutcome.Connected)
        assertEquals(DeviceConnectionTerminal(replacement.id, DeviceConnectionOutcome.Connected), wait.await())
    }

    @Test
    fun `old link cannot provide readiness for a new association while Android reuses its handle`() = runBlocking {
        val rig = Rig()
        rig.dao.insertDevice(CameraDevice(CAMERA))
        val old = requireNotNull(rig.requests.request(CAMERA, DeviceConnectionSource.Connect))
        rig.announceConnect(1)
        rig.service.connect(old, 1)
        rig.associations[CAMERA] = 9
        val replacement = requireNotNull(rig.requests.request(CAMERA, DeviceConnectionSource.Photo))
        assertEquals(null, rig.requests.readyConnection(replacement))
        val receipt = rig.requests.deliver(replacement) { null }

        rig.announceConnect(2)
        rig.service.connect(replacement, 2)
        rig.terminalCallbacks.single()(DeviceConnectionOutcome.Connected)
        assertEquals(DeviceConnectionTerminal(replacement.id, DeviceConnectionOutcome.Cancelled), receipt.awaitTerminal())
        assertEquals(null, rig.requests.readyConnection(replacement))
        assertEquals(listOf(CAMERA), rig.opened)
        assertEquals(listOf(CAMERA), rig.rejoined)
    }

    @Test
    fun `disconnect receipt waits for the guarded close and an absent GATT also completes`() = runBlocking {
        val rig = Rig()
        rig.dao.insertDevice(CameraDevice(CAMERA))
        val request = requireNotNull(rig.requests.request(CAMERA, DeviceConnectionSource.Disconnect))
        var committed = request
        lateinit var receipt: DeviceConnectionReceipt
        rig.requests.commitUserIntent(request, enabled = false) {
            committed = it
            receipt = rig.requests.deliver(it) { null }
        }
        val wait = async(start = CoroutineStart.UNDISPATCHED) { receipt.awaitTerminal() }
        assertTrue(rig.requests.disconnectIfCurrent(committed, { true }) { true })
        assertFalse(wait.isCompleted)
        assertFalse(rig.requests.finishDisconnect(committed, { true }) { false })
        assertEquals(DeviceConnectionTerminal(request.id, DeviceConnectionOutcome.Disconnected), wait.await())
    }

    @Test
    fun `terminal watcher sees failure between dispatch and installing its collectors`() = runBlocking {
        val registry = CameraSessionRegistry()
        val events = MutableSharedFlow<OrchestratorEvent>()
        registry.recordFailure(CAMERA, BleFailure(BleFailureReason.AuthenticationFailed))
        val install = watchDeviceConnection(this, registry, events, CAMERA)
        registry.clearFailure(CAMERA)
        registry.upsert(CAMERA)
        registry.recordFailure(CAMERA, BleFailure(BleFailureReason.Timeout))
        registry.updateIfPresent(CAMERA) { it.copy(phase = BleSessionPhase.Error) }

        val outcomes = mutableListOf<DeviceConnectionOutcome>()
        install { outcomes += it }.join()
        assertEquals(listOf(DeviceConnectionOutcome.Failed(BleFailureReason.Timeout)), outcomes)
    }

    @Test
    fun `a ready session settles the watcher even when no completion event arrives`() = runBlocking {
        val registry = CameraSessionRegistry()
        val events = MutableSharedFlow<OrchestratorEvent>()
        val install = watchDeviceConnection(this, registry, events, CAMERA)
        val outcomes = mutableListOf<DeviceConnectionOutcome>()
        val job = install { outcomes += it }
        // The shared event stream drops events while nobody collects: only the session state proves
        // that this attempt became ready.
        registry.upsert(CAMERA)
        registry.updateIfPresent(CAMERA) { it.copy(phase = BleSessionPhase.Transmitting) }
        job.join()

        assertEquals(listOf(DeviceConnectionOutcome.Connected), outcomes)
    }

    @Test
    fun `a disconnect seen by an installed watcher still cancels`() = runBlocking {
        val events = MutableSharedFlow<OrchestratorEvent>()
        val install = watchDeviceConnection(this, CameraSessionRegistry(), events, CAMERA)
        val outcomes = mutableListOf<DeviceConnectionOutcome>()
        val job = install { outcomes += it }

        events.emit(OrchestratorEvent.DeviceDisconnected(CAMERA))
        job.join()

        assertEquals(listOf(DeviceConnectionOutcome.Cancelled), outcomes)
    }

    @Test
    fun `boot read superseded for one camera joins newer launch without a second handle`() = runBlocking {
        val rig = Rig()
        rig.dao.insertDevice(CameraDevice(CAMERA))
        rig.dao.insertDevice(CameraDevice(OTHER, alwaysOnEnabled = true))
        rig.handles += OTHER // parked connection from an earlier start
        val readStarted = CompletableDeferred<Unit>()
        val resumeRead = CompletableDeferred<Unit>()
        rig.dao.afterRead = { address ->
            if (address == CAMERA && readStarted.complete(Unit)) resumeRead.await()
        }

        val boot = async { rig.boot(1) }
        readStarted.await()
        rig.announceConnect(2)
        resumeRead.complete(Unit)
        boot.await()
        rig.connect(2, DeviceConnectionSource.Connect)
        rig.announceConnect(3)
        rig.connect(3, DeviceConnectionSource.Presence)

        assertEquals(listOf(CAMERA), rig.opened)
        assertEquals(listOf(OTHER, CAMERA), rig.rejoined)
        assertEquals(setOf(CAMERA, OTHER), rig.handles)
        assertEquals(emptyList<Int>(), rig.stops)
    }

    @Test
    fun `old association and old start have no platform effects after paused read`() = runBlocking {
        val rig = Rig()
        rig.dao.insertDevice(CameraDevice(CAMERA))
        val readStarted = CompletableDeferred<Unit>()
        val resumeRead = CompletableDeferred<Unit>()
        rig.dao.afterRead = {
            if (readStarted.complete(Unit)) resumeRead.await()
        }

        rig.announceConnect(1)
        val outdated = async { rig.connect(1, DeviceConnectionSource.Presence) }
        readStarted.await()
        rig.associations[CAMERA] = 9
        rig.announceConnect(2)
        resumeRead.complete(Unit)
        outdated.await()
        assertEquals(emptyList<String>(), rig.opened)
        assertEquals(emptyList<String>(), rig.failures)
        assertEquals(emptyList<Int>(), rig.stops)

        rig.connect(2, DeviceConnectionSource.Resume)
        assertEquals(listOf(CAMERA), rig.opened)
    }

    @Test
    fun `presence requires a system bond and respects the explicit off intent`() = runBlocking {
        val rig = Rig()
        rig.bond = PairingBondState.Unbonded
        rig.announceConnect(1)
        rig.connect(1, DeviceConnectionSource.Presence)
        assertEquals(emptyList<String>(), rig.opened)
        assertEquals(listOf(CAMERA), rig.failures)

        // A missing row does not block a bonded camera's presence event.
        rig.bond = PairingBondState.Bonded
        rig.announceConnect(2)
        rig.connect(2, DeviceConnectionSource.Presence)
        assertEquals(listOf(CAMERA), rig.opened)

        rig.handles.clear()
        rig.opened.clear()
        rig.dao.insertDevice(CameraDevice(CAMERA, deviceEnabled = false))
        rig.announceConnect(3)
        rig.connect(3, DeviceConnectionSource.Presence)
        assertEquals(emptyList<String>(), rig.opened)
        assertEquals(listOf(1, 3), rig.stops)
    }

    @Test
    fun `association replacement during the final Room read blocks a still current start`() = runBlocking {
        val rig = Rig()
        rig.dao.insertDevice(CameraDevice(CAMERA))
        val readStarted = CompletableDeferred<Unit>()
        val resumeRead = CompletableDeferred<Unit>()
        var reads = 0
        rig.dao.afterRead = {
            if (++reads == 2) {
                readStarted.complete(Unit)
                resumeRead.await()
            }
        }

        rig.announceConnect(1)
        val pending = async { rig.connect(1, DeviceConnectionSource.Presence) }
        readStarted.await()
        rig.associations[CAMERA] = 9
        resumeRead.complete(Unit)
        pending.await()

        assertEquals(emptyList<String>(), rig.opened)
        assertEquals(emptyList<String>(), rig.failures)
        assertEquals(listOf(1), rig.stops)
    }

    @Test
    fun `a newer enable protects the camera while disconnect is closing Wi-Fi`() = runBlocking {
        val rig = Rig()
        rig.dao.insertDevice(CameraDevice(CAMERA))
        val disable = checkNotNull(rig.requests.request(CAMERA, DeviceConnectionSource.Disconnect))
        var committed: DeviceConnectionRequest? = null
        rig.requests.commitUserIntent(disable, enabled = false) { committed = it }
        val disconnect = checkNotNull(committed)

        val wifiClosing = CompletableDeferred<Unit>()
        val wifiClosed = CompletableDeferred<Unit>()
        val closer = DeviceDisconnectCoordinator(
            closeWifi = {
                wifiClosing.complete(Unit)
                wifiClosed.await()
            },
            closeLink = { error("Expected the guarded close") },
        )
        var closed = false
        val pending = async {
            closer.disconnect(CAMERA) {
                rig.requests.disconnectIfCurrent(disconnect, current = { true }) {
                    closed = true
                    true
                }
            }
        }

        wifiClosing.await()
        val enable = checkNotNull(rig.requests.request(CAMERA, DeviceConnectionSource.Connect))
        rig.requests.commitUserIntent(enable, enabled = true)
        wifiClosed.complete(Unit)

        assertEquals(false, pending.await())
        assertEquals(false, closed)
        assertEquals(true, rig.dao.findDevice(CAMERA)?.deviceEnabled)
    }

    @Test
    fun `failed batch waits for every candidate and only stops with no other demand`() = runBlocking {
        val rig = Rig()
        rig.dao.insertDevice(CameraDevice(CAMERA))
        rig.dao.insertDevice(CameraDevice(OTHER))
        rig.failStart = setOf(CAMERA)
        rig.boot(1)
        assertEquals(listOf(CAMERA, OTHER), rig.opened)
        assertEquals(listOf(CAMERA), rig.failures)
        assertEquals(emptyList<Int>(), rig.stops)

        // Failure for CAMERA never retires the parked handle of OTHER.
        rig.announceConnect(2)
        rig.connect(2, DeviceConnectionSource.Presence)
        assertEquals(setOf(OTHER), rig.handles)
        assertEquals(emptyList<Int>(), rig.stops)

        rig.handles.clear()
        rig.dao.setAlwaysOnEnabled(OTHER, true)
        rig.failStart = setOf(CAMERA, OTHER)
        rig.boot(3)
        assertEquals(emptyList<Int>(), rig.stops)

        rig.dao.setAlwaysOnEnabled(OTHER, false)
        rig.opened.clear()
        rig.failures.clear()
        rig.boot(4)
        assertEquals(listOf(CAMERA, OTHER), rig.opened)
        assertEquals(listOf(CAMERA, OTHER), rig.failures)
        assertEquals(listOf(4), rig.stops)
    }
}
