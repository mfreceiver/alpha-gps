package com.saschl.cameragps.debug

import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperation
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationStatus
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationToken
import com.sasch.cameragps.sharednew.bluetooth.transport.BleTransportEvent
import com.saschl.cameragps.service.transport.CameraBleTransport
import com.saschl.cameragps.service.transport.ConnectStartResult
import com.saschl.cameragps.service.transport.GattConnectionRegistry
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

internal class VirtualCameraTransport(
    private val delegate: CameraBleTransport,
    private val controller: VirtualCameraController,
) : CameraBleTransport {
    private class Radio {
        var generation = 0
    }

    private val registry = GattConnectionRegistry<Radio>()
    private val channel = Channel<BleTransportEvent>(Channel.UNLIMITED)
    override val events = merge(delegate.events, channel.receiveAsFlow())

    init {
        controller.transport = this
    }

    private inline fun <T> route(mac: String, real: () -> T, virtual: (String) -> T): T =
        if (VirtualCameraController.reserves(mac)) {
            synchronized(controller.lock) { virtual(mac.uppercase()) }
        } else real()

    override fun connectWithResult(mac: String): ConnectStartResult =
        route(mac, { delegate.connectWithResult(mac) }) { id ->
            val camera = controller.find(id) ?: return@route ConnectStartResult.BondLost
            if (camera.link == VirtualLink.Connected || camera.link == VirtualLink.Connecting) {
                return@route ConnectStartResult.Started
            }
            val radio = Radio()
            registry.retire(id)
            registry.register(id, radio)
            link(id, VirtualLink.Connecting)
            later(camera.latencyMs) {
                registry.activate(radio, id) { entry ->
                    link(id, VirtualLink.Connected)
                    emit(BleTransportEvent.Connected(id, entry.handle))
                    emit(BleTransportEvent.ServicesDiscovered(id, true))
                    if (controller.find(id)?.failureMode == VirtualFailure.LinkLoss) scheduleDrop(id, radio)
                }
            }
            ConnectStartResult.Started
        }

    override fun hasConnection(mac: String) =
        route(mac, { delegate.hasConnection(mac) }, registry::has)

    override fun linkEpoch(mac: String) =
        route(mac, { delegate.linkEpoch(mac) }, registry::linkEpoch)

    override fun isConnected(identifier: String) =
        route(identifier, { delegate.isConnected(identifier) }, registry::isActive)

    override fun isHandleParked(mac: String) =
        route(mac, { delegate.isHandleParked(mac) }) { registry.entry(it)?.isActive == false }

    override fun connectionCount() = delegate.connectionCount() + registry.size

    override fun disconnectAll() {
        delegate.disconnectAll()
        synchronized(controller.lock) {
            registry.retireAll()
            controller.snapshot().forEach { link(it.mac, VirtualLink.Disconnected) }
        }
    }

    override fun disconnectDevice(mac: String): Boolean =
        route(mac, { delegate.disconnectDevice(mac) }) { id ->
            if (registry.retire(id) == null) return@route false
            link(id, VirtualLink.Disconnected)
            emit(BleTransportEvent.Disconnected(id, null, isManual = true))
            true
        }

    override fun pauseDevice(mac: String) = route(mac, { delegate.pauseDevice(mac) }) { id ->
        if (registry.pause(id)) {
            registry.entry(id)?.gatt?.generation++
            link(id, VirtualLink.Parked)
            emit(BleTransportEvent.Disconnected(id, null, isManual = true))
        }
    }

    override fun retireParkedHandle(mac: String): Boolean =
        route(mac, { delegate.retireParkedHandle(mac) }) { id ->
            registry.retireParkedHandle(id, { link(id, VirtualLink.Disconnected) }) {
                emit(BleTransportEvent.Disconnected(id, null))
            }
        }

    override fun retireConnectingHandle(mac: String, isReady: (String) -> Boolean): Boolean =
        route(mac, { delegate.retireConnectingHandle(mac, isReady) }) { id ->
            registry.retireConnecting(id, { isReady(id) }, { link(id, VirtualLink.Disconnected) }) {
                emit(BleTransportEvent.Disconnected(id, null))
            }
        }

    override fun relaxConnection(mac: String) = route(mac, { delegate.relaxConnection(mac) }) {}

    fun drop(mac: String): Boolean = synchronized(controller.lock) {
        val entry = registry.entry(mac)?.takeIf { it.isActive } ?: return false
        entry.gatt.generation++
        registry.disconnectLink(entry.gatt, mac) {
            link(mac, if (registry.has(mac)) VirtualLink.Parked else VirtualLink.Disconnected)
            emit(BleTransportEvent.Disconnected(mac, statusCode = 8))
        }
        true
    }

    private fun scheduleDrop(mac: String, radio: Radio) {
        later(3000) {
            if (registry.entry(mac)?.gatt === radio && controller.find(mac)?.failureMode == VirtualFailure.LinkLoss) {
                drop(mac)
            }
        }
    }

    fun settingsChanged(old: VirtualCamera, new: VirtualCamera) {
        val radio = registry.entry(new.mac)?.takeIf { it.isActive }?.gatt ?: return
        if (old.failureMode != new.failureMode && new.failureMode == VirtualFailure.LinkLoss) {
            scheduleDrop(new.mac, radio)
        }
    }

    override fun hasCharacteristic(identifier: String, characteristicUuid: String) =
        route(identifier, { delegate.hasCharacteristic(identifier, characteristicUuid) }) { false }

    override fun supportsWriteWithResponse(identifier: String, characteristicUuid: String) =
        route(identifier, { delegate.supportsWriteWithResponse(identifier, characteristicUuid) }) { false }

    override fun finishRead(identifier: String, characteristicUuid: String) =
        route(identifier, { delegate.finishRead(identifier, characteristicUuid) }) {}

    override fun wifiMtuRequest(identifier: String): Int? =
        route(identifier, { delegate.wifiMtuRequest(identifier) }) { null }

    override fun initiateMtuRequest(identifier: String, mtu: Int) =
        route(identifier, { delegate.initiateMtuRequest(identifier, mtu) }) { false }

    override fun currentMtu(identifier: String) =
        route(identifier, { delegate.currentMtu(identifier) }) { registry.entry(it)?.mtu }

    override fun initiateReadRssi(identifier: String) =
        route(identifier, { delegate.initiateReadRssi(identifier) }) { false }

    override suspend fun initiateOperation(
        identifier: String,
        operation: BleOperation,
        token: BleOperationToken,
        canRetry: () -> Boolean,
    ): Boolean {
        if (!VirtualCameraController.reserves(identifier)) {
            return delegate.initiateOperation(identifier, operation, token, canRetry)
        }
        return false
    }

    override fun retireUnansweredOperation(identifier: String, token: BleOperationToken) =
        route(identifier, { delegate.retireUnansweredOperation(identifier, token) }) { id ->
            if (registry.retireOperation(id, token) != null) link(id, VirtualLink.Disconnected)
        }

    private fun link(mac: String, state: VirtualLink) = controller.update(mac) { it.copy(link = state) }

    private fun later(latencyMs: Int, action: () -> Unit) {
        controller.scope.launch {
            // Always yield so the registry can mark the operation started before its callback.
            delay(latencyMs.coerceAtLeast(1).toLong())
            synchronized(controller.lock) { action() }
        }
    }

    private fun emit(event: BleTransportEvent) {
        check(channel.trySend(event).isSuccess)
    }
}
