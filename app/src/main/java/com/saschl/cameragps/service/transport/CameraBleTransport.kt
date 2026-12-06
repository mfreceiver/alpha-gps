package com.saschl.cameragps.service.transport

import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.bluetooth.transport.BlePeripheralTransport

/**
 * BLE operations and connection handle lifecycle used by the app.
 *
 * Releasing a handle never requires a permission from the caller. [disconnectAll],
 * [disconnectDevice], [retireParkedHandle] and [retireConnectingHandle] run for a camera the user
 * is leaving, a camera that is gone or a service that is stopping, and the system can take the
 * connect permission back at any moment, before or during them. Each one takes the handle out of
 * the transport's registry before asking the stack to release it, so a refusal is logged and never
 * leaves the app counting a connection it no longer has.
 */
interface CameraBleTransport : BlePeripheralTransport {
    fun connectWithResult(mac: String): ConnectStartResult

    /** A handle exists, including while connecting or parked. */
    fun hasConnection(mac: String): Boolean

    /** Identifies the current handle generation for this device. */
    fun linkEpoch(mac: String): Long

    /** Forgets every handle and releases it; a refused release is logged, not kept. */
    fun disconnectAll()

    /** Retire the device handle and report a manual disconnect. */
    fun disconnectDevice(mac: String): Boolean

    /** Report a manual disconnect while keeping the handle parked. */
    fun pauseDevice(mac: String)

    fun isHandleParked(mac: String): Boolean

    /** Retire an inactive handle, reporting a disconnect if one was never reported. */
    fun retireParkedHandle(mac: String): Boolean

    /** Retire the handle only if it still exists and [isReady] returns false. */
    fun retireConnectingHandle(mac: String, isReady: (String) -> Boolean): Boolean

    /** Counts active, connecting and parked handles. */
    fun connectionCount(): Int

    fun relaxConnection(mac: String)
}

enum class ConnectStartResult {
    Started,
    BluetoothOff,
    PermissionMissing,
    BondLost,
    GattFailure;

    fun toFailureReason(): BleFailureReason = when (this) {
        Started -> BleFailureReason.Unknown
        BluetoothOff -> BleFailureReason.BluetoothOff
        PermissionMissing -> BleFailureReason.PermissionMissing
        BondLost -> BleFailureReason.BondLost
        GattFailure -> BleFailureReason.GattFailure
    }
}
