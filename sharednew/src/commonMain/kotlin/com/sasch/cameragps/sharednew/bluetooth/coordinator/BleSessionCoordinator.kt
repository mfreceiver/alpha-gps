package com.sasch.cameragps.sharednew.bluetooth.coordinator

import com.diamondedge.logging.logging
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperation
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationResult

/** Sony GPS setup and camera notifications, with transport results supplied by the owning round. */
internal class BleSessionCoordinator(
    private val port: BleGattPort,
    private val remoteControlCoordinator: RemoteControlCoordinator,
) {
    private val log = logging("BleSessionCoordinator")

    private val locationConfigs = mutableMapOf<String, LocationDataConfig>()

    suspend fun configureGps(
        identifier: String,
        execute: suspend (BleSessionPhase, BleOperation) -> BleOperationResult,
    ): BleOperationResult {
        val readUuid = SonyBluetoothConstants.CHARACTERISTIC_READ_UUID
        val hasTimeZone = if (port.hasCharacteristic(identifier, readUuid)) {
            val result = execute(BleSessionPhase.ReadingConfig, BleOperation.Read(readUuid))
            if (result !is BleOperationResult.Success) return result
            RemoteControlCoordinator.hasTimeZoneDstFlag(result.value ?: byteArrayOf())
        } else false
        locationConfigs[identifier] = LocationDataConfig(shouldSendTimeZoneAndDst = hasTimeZone)

        val unlockUuid = SonyBluetoothConstants.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND
        if (!port.hasCharacteristic(identifier, unlockUuid)) return BleOperationResult.Success()
        val unlock = execute(
            BleSessionPhase.EnablingGps,
            BleOperation.Write(unlockUuid, SonyBluetoothConstants.GPS_ENABLE_COMMAND),
        )
        if (unlock !is BleOperationResult.Success) return unlock

        val lockUuid = SonyBluetoothConstants.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND
        if (!port.hasCharacteristic(identifier, lockUuid)) return BleOperationResult.Success()
        return execute(
            BleSessionPhase.LockingGps,
            BleOperation.Write(lockUuid, SonyBluetoothConstants.GPS_ENABLE_COMMAND),
        )
    }

    /**
     * Called when a characteristic value changes (notification from camera).
     * Returns `true` if the event was handled.
     */
    fun onCharacteristicChanged(
        identifier: String,
        characteristicUuid: String,
        value: ByteArray,
    ): Boolean {
        val id = identifier.uppercase()
        if (characteristicUuid.equals(
                SonyBluetoothConstants.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA,
                ignoreCase = true,
            ) && port.isConnected(id)
        ) {
            when {
                value.contentEquals(SonyBluetoothConstants.LOCATION_TRANSFER_DISABLED) -> {
                    log.d { "Camera $id reports location linking disabled (advisory)" }
                    port.setLocationDisabledByCamera(id, true)
                }

                value.contentEquals(SonyBluetoothConstants.LOCATION_TRANSFER_AVAILABLE) -> {
                    log.d { "Camera $id reports location transfer available" }
                    port.setLocationDisabledByCamera(id, false)
                }

                else -> return false
            }
            return true
        }
        if (characteristicUuid.equals(
                SonyBluetoothConstants.REMOTE_STATUS_UUID,
                ignoreCase = true
            )
        ) {
            val shouldSendShutterUp = remoteControlCoordinator.onRemoteStatusChanged(id, value)
            if (shouldSendShutterUp) {
                remoteControlCoordinator.sendShutterUp(id)
            }
            return true
        }
        return false
    }

    /**
     * Get the location data config for a device (populated during the handshake).
     */
    fun getLocationDataConfig(identifier: String): LocationDataConfig? {
        return locationConfigs[identifier.uppercase()]
    }

    /**
     * Clear session data for a single device (e.g. on disconnect).
     */
    fun clearSession(identifier: String) {
        val id = identifier.uppercase()
        locationConfigs.remove(id)
        remoteControlCoordinator.cancelProbe(id)
    }

    /**
     * Clear all session data (e.g. on service destroy / force shutdown).
     */
    fun clearAllSessions() {
        locationConfigs.clear()
        remoteControlCoordinator.cancelAllProbes()
    }
}
