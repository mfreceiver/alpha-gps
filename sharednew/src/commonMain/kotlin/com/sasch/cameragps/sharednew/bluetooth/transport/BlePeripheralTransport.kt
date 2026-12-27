package com.sasch.cameragps.sharednew.bluetooth.transport

import kotlinx.coroutines.flow.Flow

/**
 * Outcome of a single BLE I/O operation as reported by the platform stack.
 */
enum class BleOperationStatus {
    Success,
    Failure,

    /**
     * Authentication/encryption error (ATT error 5 or 15). On iOS this means the
     * device is not paired (or pairing was rejected); the orchestrator applies the
     * pairing retry policy. Effectively never fires on Android because devices are
     * bonded before connecting.
     */
    AuthError,
}

/**
 * Events emitted by a [BlePeripheralTransport].
 *
 * Identifiers are uppercase MAC addresses (Android) or peripheral UUID strings (iOS).
 * Platform callbacks may fire on any thread; events are delivered through a
 * Channel-backed flow and consumed by the single orchestrator collector.
 */
sealed interface BleTransportEvent {
    val identifier: String

    /** A peripheral connection was established (fresh connect or state restoration). */
    data class Connected(
        override val identifier: String,
        val handle: BleConnectionHandle? = null,
    ) : BleTransportEvent

    /**
     * A peripheral disconnected. [statusCode] is the platform status when available
     * (Android GATT status). When it is absent, [statusUnavailableReason] describes
     * how the event arose for logging (e.g. a local pause).
     */
    data class Disconnected(
        override val identifier: String,
        val statusCode: Int?,
        val isManual: Boolean = false,
        val statusUnavailableReason: String? = null,
    ) : BleTransportEvent

    /** A response to an initiated ATT operation. Transports deliver it in [OperationCompleted]. */
    sealed interface AttResponse : BleTransportEvent

    data class OperationCompleted(
        val answer: AttResponse,
        val token: BleOperationToken,
    ) : BleTransportEvent {
        override val identifier: String get() = answer.identifier
    }

    /** Service discovery finished. */
    data class ServicesDiscovered(
        override val identifier: String,
        val success: Boolean,
    ) : AttResponse

    data class MtuChanged(
        override val identifier: String,
        val mtu: Int,
        val status: BleOperationStatus,
    ) : BleTransportEvent

    /** A characteristic read completed (read response). */
    data class CharacteristicRead(
        override val identifier: String,
        val characteristicUuid: String,
        val value: ByteArray,
        val status: BleOperationStatus,
    ) : AttResponse

    /** A characteristic write completed. */
    data class CharacteristicWritten(
        override val identifier: String,
        val characteristicUuid: String,
        val status: BleOperationStatus,
    ) : AttResponse

    /** A notification subscription change completed (Android: CCCD descriptor write). */
    data class SubscriptionChanged(
        override val identifier: String,
        val characteristicUuid: String,
        val enabled: Boolean,
        val status: BleOperationStatus,
    ) : AttResponse

    /** Camera-initiated notification (e.g. remote status changes). */
    data class CharacteristicChanged(
        override val identifier: String,
        val characteristicUuid: String,
        val value: ByteArray,
    ) : BleTransportEvent

    /**
     * Result of a remote RSSI read ([BlePeripheralTransport.initiateReadRssi]). [rssi] is dBm and only
     * meaningful when [status] is [BleOperationStatus.Success]. This is an HCI-level read: it never
     * touches the ATT bearer and is not part of the [BleOperationQueue] lane.
     */
    data class RssiRead(
        override val identifier: String,
        val rssi: Int,
        val status: BleOperationStatus,
    ) : BleTransportEvent
}

/** Identity of a native GATT handle, independent of its address and autoConnect link state. */
class BleConnectionHandle

/**
 * Low-level, per-platform BLE contract. Implementations own the raw platform
 * objects (BluetoothGatt / CBPeripheral) and do nothing but initiate operations
 * and report their completion via [events].
 *
 * Operation sequencing and session state live above this interface. A transport
 * may retry a platform refusal during initiation of the same operation.
 * Exactly one operation per device is in flight at any time,
 * guaranteed by [com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationQueue].
 */
interface BlePeripheralTransport {

    /**
     * Channel-backed event stream. Single collector: the orchestrator.
     * Safe to feed from any thread.
     */
    val events: Flow<BleTransportEvent>

    /** Returns `true` if the device has an active connection. */
    fun isConnected(identifier: String): Boolean

    /** Returns `true` if a characteristic with [characteristicUuid] was discovered on the device. */
    fun hasCharacteristic(identifier: String, characteristicUuid: String): Boolean

    /** Whether the discovered characteristic advertises writes with a response. No BLE I/O. */
    fun supportsWriteWithResponse(identifier: String, characteristicUuid: String): Boolean

    /** Clear read/notification bookkeeping after success, timeout or cancellation. No BLE I/O. */
    fun finishRead(identifier: String, characteristicUuid: String) = Unit

    /** MTU to request before reading Wi-Fi credentials, or null if the cached MTU suffices or explicit requests are unsupported. */
    fun wifiMtuRequest(identifier: String): Int? = null

    fun initiateMtuRequest(identifier: String, mtu: Int): Boolean = false

    /** The MTU the link currently uses, if the platform exposes it. Read-only: asking never sends a request. */
    fun currentMtu(identifier: String): Int? = null

    /**
     * Asks the controller for the link's current RSSI; the answer arrives as
     * [BleTransportEvent.RssiRead]. Independent of the GATT operation lane, so it can never delay a
     * location write. Returns false when unsupported or the link is gone.
     */
    fun initiateReadRssi(identifier: String): Boolean = false

    /**
     * Start one queued ATT operation. Returning false means the stack did not accept it.
     * Check [canRetry] before reissuing a refused request after suspending. Once the stack
     * accepts the operation, echo [token] only with its [BleTransportEvent.AttResponse].
     * MTU requests use [initiateMtuRequest] because the platform can also negotiate MTU on its own.
     */
    suspend fun initiateOperation(
        identifier: String,
        operation: BleOperation,
        token: BleOperationToken,
        canRetry: () -> Boolean,
    ): Boolean

    /**
     * Retire the physical handle that started this unanswered operation before the queue advances.
     * Only the handle that owns [token] may be retired. Required handshake retirement leaves
     * cleanup to the orchestrator. An unanswered location write reports the terminated link;
     * the platform may replace its retired location handle while preserving connection demand.
     */
    fun retireUnansweredOperation(identifier: String, token: BleOperationToken)
}

/** A response still needs to match the operation kind and characteristic on its own handle. */
fun BleTransportEvent.AttResponse.answers(operation: BleOperation): Boolean = when (this) {
    is BleTransportEvent.ServicesDiscovered -> operation == BleOperation.DiscoverServices
    is BleTransportEvent.CharacteristicRead ->
        operation is BleOperation.Read && characteristicUuid.equals(operation.characteristicUuid, true)
    is BleTransportEvent.CharacteristicWritten ->
        operation is BleOperation.Write && characteristicUuid.equals(operation.characteristicUuid, true)
    is BleTransportEvent.SubscriptionChanged ->
        operation is BleOperation.Subscribe && characteristicUuid.equals(operation.characteristicUuid, true) &&
            enabled == operation.enable
}
