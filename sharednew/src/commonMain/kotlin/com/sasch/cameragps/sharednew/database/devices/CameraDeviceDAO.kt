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

    @Query("SELECT * FROM camera_devices WHERE mac = UPPER(:address)")
    suspend fun findDevice(address: String): CameraDevice?

    /** Cache the last changed identification and the time it was read, if the camera is saved. */
    @Query(
        "UPDATE camera_devices SET model = :model, firmware = :firmware, " +
            "device_info_read_at_millis = :readAtMillis WHERE mac = UPPER(:mac) " +
            "AND (model IS NOT :model OR firmware IS NOT :firmware)"
    )
    suspend fun setDeviceInfo(mac: String, model: String?, firmware: String?, readAtMillis: Long): Int

    /**
     * Repeating an already committed user intent is idempotent. Explicitly taking ownership
     * from a pairing is a new intent even if its enabled bit already has the desired value.
     */
    @Query(
        "UPDATE camera_devices SET deviceEnabled = :enabled, intentVersion = intentVersion + 1, " +
            "pairingIntentOwner = NULL WHERE mac = UPPER(:deviceId) " +
            "AND (deviceEnabled != :enabled OR pairingIntentOwner IS NOT NULL)"
    )
    suspend fun setDeviceEnabled(deviceId: String, enabled: Boolean)

    @Query(
        "UPDATE camera_devices SET deviceEnabled = 1, intentVersion = intentVersion + 1 " +
            "WHERE mac = UPPER(:deviceId) AND deviceEnabled = 0 AND intentVersion = :expectedVersion " +
            "AND pairingIntentOwner = :owner AND deviceName = :placeholderName " +
            "AND alwaysOnEnabled = 0 AND deviceNameIsCustom = 0"
    )
    suspend fun enablePlaceholder(deviceId: String, placeholderName: String, expectedVersion: Long, owner: String): Int

    @Query(
        "UPDATE camera_devices SET deviceEnabled = 0, intentVersion = intentVersion + 1, " +
            "pairingIntentOwner = NULL WHERE mac = UPPER(:deviceId) AND deviceEnabled = 1 " +
            "AND intentVersion = :expectedVersion AND pairingIntentOwner = :owner"
    )
    suspend fun withdrawPlaceholder(deviceId: String, expectedVersion: Long, owner: String): Int

    /**
     * A placeholder that was written but never enabled, because its association changed before the
     * conditional enable. Only ever runs while the row is still switched off, so a user intent that
     * enabled it in the meantime is left alone.
     */
    @Query(
        "UPDATE camera_devices SET pairingIntentOwner = NULL WHERE mac = UPPER(:deviceId) " +
            "AND deviceEnabled = 0 AND pairingIntentOwner = :owner"
    )
    suspend fun clearDisabledPlaceholder(deviceId: String, owner: String): Int

    @Query("SELECT alwaysOnEnabled FROM camera_devices WHERE mac = UPPER(:address)")
    suspend fun isDeviceAlwaysOnEnabled(address: String): Boolean

    @Query("UPDATE camera_devices SET alwaysOnEnabled = :enabled WHERE mac = UPPER(:deviceId)")
    suspend fun setAlwaysOnEnabled(deviceId: String, enabled: Boolean)

    @Query("SELECT deviceEnabled FROM camera_devices WHERE mac = UPPER(:address)")
    suspend fun isDeviceEnabled(address: String): Boolean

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
