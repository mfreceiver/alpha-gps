package com.saschl.cameragps.service.transport

import android.Manifest
import androidx.annotation.RequiresPermission
import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.bluetooth.transport.BlePeripheralTransport

/** BLE operations and connection handle lifecycle used by the app. */
interface CameraBleTransport : BlePeripheralTransport {
    fun connectWithResult(mac: String): ConnectStartResult

    /** A handle exists, including while connecting or parked. */
    fun hasConnection(mac: String): Boolean

    /** Identifies the current handle generation for this device. */
    fun linkEpoch(mac: String): Long

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun disconnectAll()

    /** Retire the device handle and report a manual disconnect. */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun disconnectDevice(mac: String): Boolean

    /** Report a manual disconnect while keeping the handle parked. */
    fun pauseDevice(mac: String)

    fun isHandleParked(mac: String): Boolean

    /** Retire an inactive handle, reporting a disconnect if one was never reported. */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun retireParkedHandle(mac: String): Boolean

    /** Retire the handle only if it still exists and [isReady] returns false. */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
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
