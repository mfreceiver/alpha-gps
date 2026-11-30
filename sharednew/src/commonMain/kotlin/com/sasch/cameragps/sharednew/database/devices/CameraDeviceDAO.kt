package com.sasch.cameragps.sharednew.database.devices

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy.Companion.IGNORE
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface CameraDeviceDAO {

    @Query("SELECT * FROM camera_devices")
    suspend fun getAllCameraDevices(): List<CameraDevice>

    /** Reactive variant for UI state (re-emits on every table change). */
    @Query("SELECT * FROM camera_devices")
    fun observeAllDevices(): Flow<List<CameraDevice>>

    @Insert(onConflict = IGNORE)
    suspend fun insertDevice(device: CameraDevice)

    /**
     * Update identity text without replacing per-camera settings. [isCustom]
     * records whether a person chose the name, so a later hardware name can
     * upgrade a derived one without overwriting a deliberate rename.
     */
    @Query(
        "UPDATE camera_devices SET deviceName = :name, deviceNameIsCustom = :isCustom " +
            "WHERE mac = UPPER(:deviceId)"
    )
    suspend fun setDeviceName(deviceId: String, name: String, isCustom: Boolean)

    @Query("SELECT deviceName FROM camera_devices WHERE mac = UPPER(:address)")
    suspend fun getDeviceName(address: String): String?

    @Delete
    suspend fun deleteDevice(device: CameraDevice)

    @Query("UPDATE camera_devices SET deviceEnabled = :enabled WHERE mac = UPPER(:deviceId)")
    suspend fun setDeviceEnabled(deviceId: String, enabled: Boolean)

    /**
     * Enables the camera only while its row is still the switched-off placeholder a pairing
     * handoff inserted: still disabled, still the name it was given, no "keep active" and no custom
     * name. A row the user enabled already is left alone; one they renamed, turned keep-active on,
     * disconnected or removed stays as it is.
     *
     * @return 1 when this call enabled the placeholder, 0 otherwise.
     */
    @Query(
        "UPDATE camera_devices SET deviceEnabled = 1 WHERE mac = UPPER(:deviceId) " +
            "AND deviceEnabled = 0 AND deviceName = :placeholderName " +
            "AND alwaysOnEnabled = 0 AND deviceNameIsCustom = 0"
    )
    suspend fun enablePlaceholder(deviceId: String, placeholderName: String): Int

    @Query("SELECT alwaysOnEnabled FROM camera_devices WHERE mac = UPPER(:address)")
    suspend fun isDeviceAlwaysOnEnabled(address: String): Boolean

    @Query("UPDATE camera_devices SET alwaysOnEnabled = :enabled WHERE mac = UPPER(:deviceId)")
    suspend fun setAlwaysOnEnabled(deviceId: String, enabled: Boolean)

    @Query("SELECT deviceEnabled FROM camera_devices WHERE mac = UPPER(:address)")
    suspend fun isDeviceEnabled(address: String): Boolean

    @Query("SELECT deviceEnabled FROM camera_devices WHERE mac = UPPER(:address)")
    suspend fun findDeviceEnabled(address: String): Boolean?

    @Query("SELECT count(1) FROM camera_devices WHERE alwaysOnEnabled = 1")
    suspend fun getAlwaysOnEnabledDeviceCount(): Int

    /** Enabled devices whose "keep active" switch asks the service to linger while they are away. */
    @Query("SELECT count(1) FROM camera_devices WHERE deviceEnabled = 1 AND alwaysOnEnabled = 1")
    suspend fun getKeepActiveDeviceCount(): Int

    /** Saved devices eligible for automatic reconnection (BOOT / package replacement). */
    @Query("SELECT count(1) FROM camera_devices WHERE deviceEnabled = 1")
    suspend fun getEnabledDeviceCount(): Int

    @Query("UPDATE camera_devices SET remoteControlEnabled = :enabled WHERE mac = UPPER(:deviceId)")
    suspend fun setRemoteControlEnabled(deviceId: String, enabled: Boolean): Int

    @Query("SELECT remoteControlEnabled FROM camera_devices WHERE mac = UPPER(:address)")
    suspend fun isRemoteControlEnabled(address: String): Boolean
}
