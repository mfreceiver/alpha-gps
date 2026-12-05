package com.saschl.cameragps.debug

import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants as Sony
import com.sasch.cameragps.sharednew.bluetooth.coordinator.LocationDataConfig
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperation
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationStatus
import com.sasch.cameragps.sharednew.bluetooth.transport.BleTransportEvent
import java.nio.ByteBuffer

/** Per-link ATT state. All calls are serialized with the link and camera settings. */
internal class VirtualCameraProtocol {
    private val subscriptions = mutableSetOf<String>()
    private val correction = mutableMapOf(
        Sony.AUTO_TIME_CORRECTION_UUID to 0.toByte(),
        Sony.AUTO_AREA_ADJUSTMENT_UUID to 0.toByte(),
    )
    private var unlocked = false
    private var wifiEnabled = false
    private var gpsReady = false
    private var remoteStatus = Sony.STATUS_READY

    data class Reply(
        val answer: BleTransportEvent.AttResponse,
        val notifications: List<BleTransportEvent.CharacteristicChanged> = emptyList(),
        val fix: VirtualFix? = null,
    )

    fun respondsTo(operation: BleOperation): Boolean = when (operation) {
        BleOperation.DiscoverServices -> true
        is BleOperation.Read -> operation.characteristicUuid.lowercase() in readable
        is BleOperation.Write -> operation.characteristicUuid.lowercase() in writable
        is BleOperation.Subscribe -> operation.characteristicUuid.lowercase() in notifiable
        is BleOperation.RequestMtu -> false
    }

    fun batteryChanged(camera: VirtualCamera) = notification(camera.mac, BATTERY_UUID, battery(camera))

    fun answer(camera: VirtualCamera, operation: BleOperation): Reply? {
        val mac = camera.mac
        return when (operation) {
            BleOperation.DiscoverServices -> Reply(BleTransportEvent.ServicesDiscovered(mac, true))
            is BleOperation.Read -> {
                val uuid = operation.characteristicUuid.lowercase()
                if (uuid == Sony.CHARACTERISTIC_READ_UUID && camera.failureMode == VirtualFailure.HandshakeTimeout) {
                    return null
                }
                Reply(BleTransportEvent.CharacteristicRead(mac, operation.characteristicUuid, read(camera, uuid), success))
            }
            is BleOperation.Write -> write(camera, operation)
            is BleOperation.Subscribe -> {
                val uuid = operation.characteristicUuid.lowercase()
                if (operation.enable) subscriptions.add(uuid) else subscriptions.remove(uuid)
                val current = when (uuid) {
                    Sony.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA -> Sony.LOCATION_TRANSFER_AVAILABLE
                    Sony.REMOTE_STATUS_UUID -> remoteStatus
                    Sony.CAMERA_STATUS_UUID -> wifiStatus(camera)
                    BATTERY_UUID -> battery(camera)
                    else -> null
                }
                Reply(
                    BleTransportEvent.SubscriptionChanged(mac, operation.characteristicUuid, operation.enable, success),
                    current?.let { notification(mac, uuid, it) }.orEmpty(),
                )
            }
            is BleOperation.RequestMtu -> error("MTU requests use the HCI event path")
        }
    }

    private fun read(camera: VirtualCamera, uuid: String): ByteArray = when (uuid) {
        Sony.CHARACTERISTIC_READ_UUID -> byteArrayOf(0, 0, 0, 0, 2)
        Sony.CAMERA_SUPPORT_UUID -> byteArrayOf(3, 0, 4, 1)
        Sony.CAMERA_STATUS_UUID -> wifiStatus(camera)
        Sony.REMOTE_STATUS_UUID -> remoteStatus
        BATTERY_UUID -> battery(camera)
        Sony.WIFI_SSID_UUID -> ByteArray(3) + "DIRECT-Virtual-${camera.id}".encodeToByteArray()
        Sony.WIFI_PASSWORD_UUID -> ByteArray(3) + "virtual-camera".encodeToByteArray()
        Sony.WIFI_BSSID_UUID -> camera.mac.encodeToByteArray()
        else -> byteArrayOf(correction.getValue(uuid))
    }

    private fun write(camera: VirtualCamera, operation: BleOperation.Write): Reply {
        val uuid = operation.characteristicUuid.lowercase()
        val value = operation.value
        var status = success
        var notifications = emptyList<BleTransportEvent.CharacteristicChanged>()
        var fix: VirtualFix? = null
        when (uuid) {
            Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND -> when {
                value.contentEquals(Sony.LOCATION_LOCK_RELEASE_COMMAND) -> {
                    unlocked = false
                    gpsReady = false
                }
                !value.contentEquals(Sony.GPS_ENABLE_COMMAND) -> status = failure
                camera.failureMode == VirtualFailure.AuthenticationError -> status = BleOperationStatus.AuthError
                else -> unlocked = true
            }
            Sony.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND -> {
                if (unlocked && value.contentEquals(Sony.GPS_ENABLE_COMMAND)) gpsReady = true
                else status = failure
            }
            Sony.CHARACTERISTIC_UUID -> {
                fix = if (gpsReady) locationFix(value) else null
                if (fix == null) status = failure
            }
            Sony.TIME_SYNC_CHARACTERISTIC_UUID -> {
                if (value.size == 13) {
                    notifications = notification(camera.mac, Sony.INITIAL_SETTING_RESULT_UUID, timeApplied)
                } else status = failure
            }
            Sony.REMOTE_CHARACTERISTIC_UUID -> {
                remoteStatus = when {
                    value.contentEquals(Sony.FULL_SHUTTER_DOWN_COMMAND) -> Sony.STATUS_SHUTTER_ACTIVE
                    value.contentEquals(Sony.HALF_SHUTTER_DOWN_COMMAND) -> Sony.STATUS_FOCUS_ACQUIRED
                    else -> Sony.STATUS_READY
                }
                notifications = notification(camera.mac, Sony.REMOTE_STATUS_UUID, remoteStatus)
            }
            Sony.WIFI_ON_UUID -> {
                if (camera.photos != PhotoLibrarySize.Off && value.contentEquals(Sony.WIFI_ON_COMMAND)) {
                    wifiEnabled = true
                    notifications = notification(camera.mac, Sony.CAMERA_STATUS_UUID, wifiStatus(camera))
                } else status = failure
            }
            else -> {
                val setting = value.singleOrNull()
                if (setting == 0.toByte() || setting == 1.toByte()) correction[uuid] = setting
                else status = failure
            }
        }
        return Reply(
            BleTransportEvent.CharacteristicWritten(camera.mac, operation.characteristicUuid, status),
            notifications,
            fix,
        )
    }

    private fun locationFix(value: ByteArray): VirtualFix? {
        val config = LocationDataConfig(shouldSendTimeZoneAndDst = true)
        if (value.size != config.dataSize || !value.copyOf(config.fixedBytes.size).contentEquals(config.fixedBytes)) {
            return null
        }
        val buffer = ByteBuffer.wrap(value, config.fixedBytes.size, Int.SIZE_BYTES * 2)
        return VirtualFix(buffer.int / 1e7, buffer.int / 1e7)
    }

    private fun notification(mac: String, uuid: String, value: ByteArray) =
        if (uuid in subscriptions) listOf(BleTransportEvent.CharacteristicChanged(mac, uuid, value.copyOf()))
        else emptyList()

    private fun wifiStatus(camera: VirtualCamera) =
        if (wifiEnabled && camera.photos != PhotoLibrarySize.Off) wifiOn else wifiOff

    private fun battery(camera: VirtualCamera) = byteArrayOf(camera.battery.toByte())

    companion object {
        private const val BATTERY_UUID = "00002a19-0000-1000-8000-00805f9b34fb"
        private val success = BleOperationStatus.Success
        private val failure = BleOperationStatus.Failure
        private val wifiOn = byteArrayOf(4, 0, 1, 2, 0)
        private val wifiOff = byteArrayOf(4, 0, 1, 0, 0)
        private val timeApplied = byteArrayOf(7, 0, 4, 1, 0, 0, 0, 0)
        private val readable = setOf(
            Sony.CHARACTERISTIC_READ_UUID, Sony.CAMERA_SUPPORT_UUID, Sony.AUTO_TIME_CORRECTION_UUID,
            Sony.AUTO_AREA_ADJUSTMENT_UUID, Sony.CAMERA_STATUS_UUID, Sony.REMOTE_STATUS_UUID, BATTERY_UUID,
            Sony.WIFI_SSID_UUID, Sony.WIFI_PASSWORD_UUID, Sony.WIFI_BSSID_UUID,
        )
        private val notifiable = setOf(
            Sony.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA, Sony.INITIAL_SETTING_RESULT_UUID,
            Sony.CAMERA_STATUS_UUID, Sony.REMOTE_STATUS_UUID, BATTERY_UUID,
            Sony.WIFI_SSID_UUID, Sony.WIFI_PASSWORD_UUID, Sony.WIFI_BSSID_UUID,
        )
        val writable = setOf(
            Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND, Sony.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND,
            Sony.CHARACTERISTIC_UUID, Sony.TIME_SYNC_CHARACTERISTIC_UUID, Sony.AUTO_TIME_CORRECTION_UUID,
            Sony.AUTO_AREA_ADJUSTMENT_UUID, Sony.REMOTE_CHARACTERISTIC_UUID, Sony.WIFI_ON_UUID,
        )
        val characteristics = readable + notifiable + writable
    }
}
