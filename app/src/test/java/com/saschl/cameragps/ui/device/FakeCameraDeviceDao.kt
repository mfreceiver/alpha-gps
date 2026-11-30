package com.saschl.cameragps.ui.device

import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.database.devices.CameraDeviceDAO
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Only what the pairing handoff and the camera page read and write. Every call is recorded in
 * order, so a test can tell that the observation came after the save and that it came once.
 */
internal class FakeCameraDeviceDao : CameraDeviceDAO {
    val table = mutableListOf<CameraDevice>()
    val events = mutableListOf<String>()

    /** Runs at the end of insertDevice(): what may change while a save is under way. */
    var afterInsert: () -> Unit = {}

    /** When set, a save waits here until the test lets it go. */
    var insertGate: CompletableDeferred<Unit>? = null

    /**
     * When set, the conditional enable has been written but waits here before it returns, as the
     * database does while the caller is still suspended.
     */
    var enableGate: CompletableDeferred<Unit>? = null

    /** When set, a save fails with it (e.g. the database is locked). */
    var insertFailure: RuntimeException? = null

    private fun row(address: String): CameraDevice? = table.firstOrNull { it.mac == address.uppercase() }

    /** What a setting changes lands in the row, as it would in the database. */
    private fun update(address: String, change: (CameraDevice) -> CameraDevice) {
        table.replaceAll { if (it.mac == address.uppercase()) change(it) else it }
    }

    override suspend fun getAllCameraDevices(): List<CameraDevice> = table.toList()

    override fun observeAllDevices(): Flow<List<CameraDevice>> = MutableStateFlow(table.toList())

    override suspend fun insertDevice(device: CameraDevice) {
        events += "insert:${device.mac}"
        insertFailure?.let { throw it }
        // OnConflictStrategy.IGNORE: a row that is there keeps everything the user set on it.
        if (row(device.mac) == null) table += device
        insertGate?.await()
        afterInsert()
    }

    override suspend fun setDeviceName(deviceId: String, name: String, isCustom: Boolean) {
        events += "name:$deviceId"
        update(deviceId) { it.copy(deviceName = name, deviceNameIsCustom = isCustom) }
    }

    override suspend fun getDeviceName(address: String): String? = row(address)?.deviceName

    override suspend fun deleteDevice(device: CameraDevice) {
        events += "delete:${device.mac}"
        table.removeAll { it.mac == device.mac }
    }

    override suspend fun setDeviceEnabled(deviceId: String, enabled: Boolean) {
        events += "enable:$deviceId=$enabled"
        update(deviceId) { it.copy(deviceEnabled = enabled) }
    }

    /** The conditional enable of the pairing handoff: only a row still in its placeholder state. */
    override suspend fun enablePlaceholder(deviceId: String, placeholderName: String): Int {
        events += "enablePlaceholder:$deviceId"
        val id = deviceId.uppercase()
        val isPlaceholder = table.any {
            it.mac == id &&
                !it.deviceEnabled &&
                it.deviceName == placeholderName &&
                !it.alwaysOnEnabled &&
                !it.deviceNameIsCustom
        }
        if (!isPlaceholder) return 0
        update(id) { it.copy(deviceEnabled = true) }
        // The write is committed, but the caller has not seen the result yet.
        enableGate?.await()
        return 1
    }

    override suspend fun isDeviceAlwaysOnEnabled(address: String) = row(address)?.alwaysOnEnabled ?: false

    override suspend fun setAlwaysOnEnabled(deviceId: String, enabled: Boolean) {
        events += "alwaysOn:$deviceId=$enabled"
        update(deviceId) { it.copy(alwaysOnEnabled = enabled) }
    }

    override suspend fun isDeviceEnabled(address: String) = row(address)?.deviceEnabled ?: false

    override suspend fun findDeviceEnabled(address: String): Boolean? {
        events += "findEnabled:$address"
        return row(address)?.deviceEnabled
    }

    override suspend fun getAlwaysOnEnabledDeviceCount(): Int = table.count { it.alwaysOnEnabled }

    override suspend fun getKeepActiveDeviceCount(): Int = table.count { it.alwaysOnEnabled && it.deviceEnabled }

    override suspend fun getEnabledDeviceCount(): Int = table.count { it.deviceEnabled }

    override suspend fun setRemoteControlEnabled(deviceId: String, enabled: Boolean): Int = 0

    override suspend fun isRemoteControlEnabled(address: String) = false
}
