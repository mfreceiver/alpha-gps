package com.saschl.cameragps.service.coordinator

import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperation
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationStatus
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationToken
import com.sasch.cameragps.sharednew.bluetooth.transport.BlePeripheralTransport
import com.sasch.cameragps.sharednew.bluetooth.transport.BleTransportEvent
import com.saschl.cameragps.service.transport.GattConnectionRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants as Sony

/** Fakes the radio and ATT callbacks at the Android transport's real handle and token registry. */
internal class ReplayGattTransport(private val scope: CoroutineScope) : BlePeripheralTransport {
    class Handle(val address: String, val association: Int) {
        var opens = 0
        var closes = 0
        var pending: Reply? = null
        var lastReply: Reply? = null
    }

    class Reply(
        val answer: BleTransportEvent.AttResponse,
        val token: BleOperationToken,
    )

    private val registry = GattConnectionRegistry<Handle>()
    private val channel = Channel<BleTransportEvent>(Channel.UNLIMITED)
    override val events = channel.receiveAsFlow().filter { event ->
        if (event !is BleTransportEvent.Connected) return@filter true
        val current = registry.entry(event.identifier)?.handle === event.handle
        if (current) connectedEvents++
        current
    }
    val handles = mutableListOf<Handle>()
    val holdConfig = mutableSetOf<String>()
    val holdLocation = mutableSetOf<String>()
    val radioAbsent = mutableSetOf<String>()
    val overlappingOperations = mutableListOf<String>()
    val callbacksOnClosedHandles = mutableListOf<String>()
    var connectedEvents = 0
        private set
    var requiredTimeoutCloses = 0
        private set

    fun hasHandle(address: String) = registry.has(address)
    fun owner(address: String) = registry.entry(address)?.gatt?.association
    fun count() = registry.size
    fun isParked(address: String) = registry.entry(address)?.isActive == false
    fun linkEpoch(address: String) = registry.linkEpoch(address)

    fun open(address: String, association: Int) {
        val handle = Handle(address, association)
        check(registry.register(address, handle))
        handle.opens++
        handles += handle
        activate(address)
    }

    fun activate(address: String) {
        if (address in radioAbsent) return
        val gatt = registry.entry(address)?.gatt ?: return
        registry.activate(gatt, address) {
            emit(BleTransportEvent.Connected(address, it.handle))
        }
    }

    fun loseLink(address: String) {
        radioAbsent += address
        val handle = registry.entry(address)?.takeIf { it.isActive }?.gatt ?: return
        val retired = registry.disconnectLink(handle, address) {
            handle.pending = null
            emit(BleTransportEvent.Disconnected(address, statusCode = null))
        }
        retired?.let { if (it.replacementPending) replace(address, it) else close(it.gatt) }
    }

    fun disconnect(address: String): Boolean {
        val entry = registry.retire(address) ?: return false
        close(entry.gatt)
        emit(BleTransportEvent.Disconnected(address, statusCode = null, isManual = true))
        return true
    }

    fun retireConnecting(address: String): Boolean =
        registry.retireConnecting(address, isReady = { false }, close = ::close) {
            emit(BleTransportEvent.Disconnected(address, statusCode = null))
        }

    fun retireParked(address: String): Boolean =
        registry.retireParkedHandle(address, ::close) {
            emit(BleTransportEvent.Disconnected(address, statusCode = null))
        }

    override fun retireUnansweredOperation(identifier: String, token: BleOperationToken) {
        val entry = registry.retireOperation(identifier, token) {
            emit(BleTransportEvent.Disconnected(identifier, statusCode = null))
        } ?: return
        requiredTimeoutCloses++
        if (entry.replacementPending) replace(identifier, entry) else close(entry.gatt)
    }

    private fun replace(address: String, entry: GattConnectionRegistry.Entry<Handle>) {
        close(entry.gatt)
        val replacement = Handle(address, entry.gatt.association)
        if (registry.finishReplacement(address, entry, replacement)) {
            replacement.opens++
            handles += replacement
        } else close(replacement)
    }

    private fun close(handle: Handle) {
        handle.closes++
        handle.pending = null
    }

    override fun isConnected(identifier: String) = registry.isActive(identifier)

    override fun hasCharacteristic(identifier: String, characteristicUuid: String) =
        isConnected(identifier) && characteristicUuid in handshakeCharacteristics

    override fun supportsWriteWithResponse(identifier: String, characteristicUuid: String) =
        hasCharacteristic(identifier, characteristicUuid)

    override suspend fun initiateOperation(
        identifier: String,
        operation: BleOperation,
        token: BleOperationToken,
        canRetry: () -> Boolean,
    ): Boolean = registry.startOperation(identifier, operation, token, awaitBusyRetry = { false }) { handle, _ ->
        if (handle.pending != null) {
            // Observe an attempted overlap independently of the registry's response slot.
            overlappingOperations += identifier
            GattConnectionRegistry.StartResult.Busy
        } else {
            val reply = Reply(response(identifier, operation), token)
            handle.pending = reply
            handle.lastReply = reply
            val held = (operation is BleOperation.Read && operation.characteristicUuid == Sony.CHARACTERISTIC_READ_UUID &&
                holdConfig.remove(identifier)) || (operation is BleOperation.Write &&
                operation.characteristicUuid == Sony.CHARACTERISTIC_UUID && holdLocation.remove(identifier))
            if (!held) scope.launch {
                delay(REPLY_DELAY_MS)
                if (handle.pending === reply) deliver(handle, reply)
            }
            GattConnectionRegistry.StartResult.Started
        }
    }

    fun answer(address: String) {
        val handle = registry.entry(address)?.gatt ?: return
        handle.pending?.let { deliver(handle, it) }
    }

    fun deliverLateReply(address: String) {
        val handle = handles.lastOrNull { it.address == address && it.closes > 0 && it.lastReply != null } ?: return
        val reply = checkNotNull(handle.lastReply)
        // Exercise both the native callback guard and a reply already queued above that guard.
        deliver(handle, reply)
        emit(BleTransportEvent.OperationCompleted(reply.answer, reply.token))
    }

    private fun deliver(handle: Handle, reply: Reply) {
        registry.update(handle, handle.address) { entry ->
            if (handle.closes > 0) callbacksOnClosedHandles += handle.address
            if (handle.pending !== reply) return@update
            handle.pending = null
            entry.operation?.complete(reply.answer)?.let(::emit)
        }
    }

    private fun emit(event: BleTransportEvent) {
        check(channel.trySend(event).isSuccess)
    }

    private fun response(address: String, operation: BleOperation): BleTransportEvent.AttResponse =
        when (operation) {
            BleOperation.DiscoverServices -> BleTransportEvent.ServicesDiscovered(address, true)
            is BleOperation.Read -> BleTransportEvent.CharacteristicRead(
                address, operation.characteristicUuid,
                if (operation.characteristicUuid == Sony.CAMERA_SUPPORT_UUID) byteArrayOf(3, 0, 4, 1)
                else byteArrayOf(0, 0, 0, 0, 2),
                BleOperationStatus.Success,
            )
            is BleOperation.Write -> BleTransportEvent.CharacteristicWritten(
                address, operation.characteristicUuid, BleOperationStatus.Success,
            )
            is BleOperation.Subscribe -> BleTransportEvent.SubscriptionChanged(
                address, operation.characteristicUuid, operation.enable, BleOperationStatus.Success,
            )
            is BleOperation.RequestMtu -> error("The replay radio does not request MTU")
        }

    private companion object {
        const val REPLY_DELAY_MS = 1L
        val handshakeCharacteristics = setOf(
            Sony.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA,
            Sony.CHARACTERISTIC_READ_UUID,
            Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND,
            Sony.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND,
            Sony.CAMERA_SUPPORT_UUID,
            Sony.INITIAL_SETTING_RESULT_UUID,
            Sony.TIME_SYNC_CHARACTERISTIC_UUID,
        )
    }
}
