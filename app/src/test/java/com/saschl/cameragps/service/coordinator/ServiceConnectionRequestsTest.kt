package com.saschl.cameragps.service.coordinator

import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.saschl.cameragps.ui.device.FakeCameraDeviceDao
import com.saschl.cameragps.ui.pairing.PairingBondState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
        val requests = DeviceConnectionRequests(dao, { associations.toMap() }, { bond }, { true })
        val handles = mutableSetOf<String>()
        val opened = mutableListOf<String>()
        val rejoined = mutableListOf<String>()
        val failures = mutableListOf<String>()
        val stops = mutableListOf<Int>()
        var failStart: Set<String> = emptySet()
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
