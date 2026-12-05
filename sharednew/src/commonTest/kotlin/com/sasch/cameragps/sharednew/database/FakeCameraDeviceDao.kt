package com.sasch.cameragps.sharednew.database

import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.database.devices.CameraDeviceDAO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * The camera table of a session test that has no camera saved: every write is accepted and
 * forgotten, reads answer "nothing stored", and every count is zero.
 *
 * Nothing here stands in for a condition of the real queries: the conditional writes always
 * answer 0. A test that needs a different answer keeps this by delegation and overrides that
 * member alone, so what it assumes stays visible in the test.
 */
internal class FakeCameraDeviceDao : CameraDeviceDAO {
    override suspend fun getAllCameraDevices() = emptyList<CameraDevice>()
    override fun observeAllDevices(): Flow<List<CameraDevice>> = flowOf(emptyList())
    override suspend fun insertDevice(device: CameraDevice) = Unit
    override suspend fun setDeviceName(deviceId: String, name: String, isCustom: Boolean) = Unit
    override suspend fun setDeviceInfo(mac: String, model: String?, firmware: String?, readAtMillis: Long) = 0
    override suspend fun getDeviceName(address: String): String? = null
    override suspend fun deleteDevice(device: CameraDevice) = Unit
    override suspend fun setDeviceEnabled(deviceId: String, enabled: Boolean) = Unit
    override suspend fun findDevice(address: String): CameraDevice? = null
    override suspend fun withdrawPlaceholder(deviceId: String, expectedVersion: Long, owner: String) = 0
    override suspend fun clearDisabledPlaceholder(deviceId: String, owner: String) = 0
    override suspend fun enablePlaceholder(deviceId: String, placeholderName: String, expectedVersion: Long, owner: String) = 0
    override suspend fun isDeviceAlwaysOnEnabled(address: String) = false
    override suspend fun setAlwaysOnEnabled(deviceId: String, enabled: Boolean) = Unit
    override suspend fun isDeviceEnabled(address: String) = true
    override suspend fun getAlwaysOnEnabledDeviceCount() = 0
    override suspend fun getKeepActiveDeviceCount() = 0
    override suspend fun getEnabledDeviceCount() = 0
    override suspend fun setRemoteControlEnabled(deviceId: String, enabled: Boolean) = 0
    override suspend fun isRemoteControlEnabled(address: String) = false
}
