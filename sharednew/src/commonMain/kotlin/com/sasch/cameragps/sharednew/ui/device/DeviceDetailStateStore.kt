package com.sasch.cameragps.sharednew.ui.device

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

interface DeviceDetailDataSource {
    /**
     * Makes sure the camera has a row, so that a setting can be stored on it. It must never touch
     * an existing row, and a row it creates must not be enabled: only a confirmed pairing and the
     * camera page's Connect button enable a camera, so renaming a camera that was never paired
     * must not connect it.
     */
    suspend fun ensureDeviceExists(deviceId: String, deviceName: String? = null)
    fun observeDeviceEnabled(deviceId: String): Flow<Boolean> = emptyFlow()
    suspend fun isDeviceEnabled(deviceId: String): Boolean
    suspend fun isAlwaysOnEnabled(deviceId: String): Boolean
    suspend fun setDeviceEnabled(deviceId: String, enabled: Boolean)
    suspend fun setAlwaysOnEnabled(deviceId: String, enabled: Boolean)

    /**
     * The name stored for the camera and whether a person chose it; null when the camera has no
     * row. Only the flag tells the database's placeholder name ("N/A", written by a row made for a
     * setting) from a name the user gave the camera themselves.
     */
    suspend fun getStoredDeviceName(deviceId: String): StoredDeviceName?

    /** Persists a name a person chose, so it is never replaced by a hardware name. */
    suspend fun setDeviceName(deviceId: String, name: String)
}

/** A stored camera name: [name] and whether it is the user's own ([isCustom]). */
data class StoredDeviceName(val name: String, val isCustom: Boolean)

interface DeviceDetailServiceActions {
    /** Hosts with a coordinator return an in-process receipt. Null keeps the host's default actions. */
    suspend fun requestConnection(
        deviceAddress: String,
        action: DeviceConnectionAction,
        associationId: Int?,
        requestId: String,
    ): DeviceConnectionReceipt? = null

    /** Recheck the page's owner before exposing a terminal outcome or consuming photo readiness. */
    fun isConnectionOwnerCurrent(deviceAddress: String, associationId: Int?): Boolean = true

    fun startAlwaysOn(deviceAddress: String)
    fun requestShutdown(deviceAddress: String)

    /** Explicit user Connect: ask the platform to connect this camera now. */
    fun connect(deviceAddress: String) = Unit

    /** Explicit user Disconnect: really close this one camera's link (not a pause). */
    fun disconnect(deviceAddress: String) = Unit

    /** Start/stop the platform's "camera appeared" observation that auto-connects the camera. */
    fun setPresenceObservation(deviceAddress: String, enabled: Boolean) = Unit

    /** Register the non-persistent device-page stay that cancel and auto-connect suppression scope. */
    fun beginDeviceVisit(deviceAddress: String, associationId: Int?, visitId: String) = Unit

    /** End only this page stay; a late end of visit A must not clear a newer visit B. */
    fun endDeviceVisit(deviceAddress: String, visitId: String) = Unit

    /**
     * Abort this attempt only: no Disconnect, no enabled=false, no presence stop. Automatic
     * reconnects stay suppressed for the same visit. True when the visit was the current one.
     */
    suspend fun cancelAttempt(deviceAddress: String, associationId: Int?, visitId: String): Boolean = false

    /** A new page entry joins an in-flight attempt or asks the usual auto-connect path again. */
    fun resumeConnection(deviceAddress: String, associationId: Int?): Boolean = false
}

data class DeviceDetailToggleState(
    val buttonEnabled: Boolean = true,
    val deviceName: String = "",
    val isDeviceEnabled: Boolean = true,
    val isAlwaysOnEnabled: Boolean = false,
)

class DeviceDetailStateStore(
    private val dataSource: DeviceDetailDataSource,
) {
    private val _uiState = MutableStateFlow(DeviceDetailToggleState())
    val uiState: StateFlow<DeviceDetailToggleState> = _uiState.asStateFlow()

    /**
     * Loads the row and publishes its real flags: "disabled" is the user's manual disconnect and
     * must survive leaving and re-opening the screen. Opening the page creates nothing: a camera
     * without a row (associated, but its pairing was never completed) is read as not enabled and
     * keeps its platform name, and its Connect button stays available. The row is made by the
     * paths that enable the camera ([setDeviceEnabled] through the Connect button) or by a setting
     * the user changes on it ([setDeviceName], [setAlwaysOnEnabled]), never by this.
     * [reEnableDisabled] exists only for iOS, which has no connect button yet and so must not
     * leave a device disabled for good.
     *
     * @return true when a previously disabled device was re-enabled ([reEnableDisabled]).
     */
    suspend fun load(deviceId: String, deviceName: String? = null, reEnableDisabled: Boolean = false): Boolean {
        val normalized = deviceId.uppercase()
        var enabled = dataSource.isDeviceEnabled(normalized)
        var reEnabled = false
        if (!enabled && reEnableDisabled) {
            // The one way of re-enabling that has no Connect button behind it still makes the row.
            dataSource.ensureDeviceExists(normalized, deviceName)
            dataSource.setDeviceEnabled(normalized, true)
            enabled = true
            reEnabled = true
        }
        val alwaysOn = dataSource.isAlwaysOnEnabled(normalized)
        _uiState.update {
            it.copy(
                // A row made by a setting starts with the database's placeholder name; that is not
                // a name the user chose, so the association's name is shown instead. A name the
                // user chose is theirs even when it is "N/A".
                deviceName = storedName(dataSource.getStoredDeviceName(normalized)) ?: deviceName.orEmpty(),
                isAlwaysOnEnabled = alwaysOn,
                isDeviceEnabled = enabled,
            )
        }
        return reEnabled
    }

    /**
     * The camera's enabled flag: the page's Connect button sets it, a manual disconnect clears
     * it. The row is made if the camera had none, so the flag lands either way.
     */
    suspend fun setDeviceEnabled(deviceId: String, enabled: Boolean, deviceName: String? = null) {
        val normalized = deviceId.uppercase()
        dataSource.ensureDeviceExists(normalized, deviceName)
        dataSource.setDeviceEnabled(normalized, enabled)
        refreshDeviceEnabled(normalized)
    }

    suspend fun refreshDeviceEnabled(deviceId: String) {
        publishDeviceEnabled(dataSource.isDeviceEnabled(deviceId.uppercase()))
    }

    fun publishDeviceEnabled(enabled: Boolean) {
        _uiState.update { it.copy(isDeviceEnabled = enabled) }
    }

    /**
     * The stored flag, for an entry that must decide from it without changing it (the photo
     * transfer entry): a camera without a row reads as not enabled, exactly as the page does.
     */
    suspend fun isDeviceEnabled(deviceId: String): Boolean = dataSource.isDeviceEnabled(deviceId.uppercase())

    /** A setting only: the row it makes for a camera that had none is not enabled. */
    suspend fun setAlwaysOnEnabled(deviceId: String, enabled: Boolean, deviceName: String? = null) {
        val normalized = deviceId.uppercase()
        dataSource.ensureDeviceExists(normalized, deviceName)
        dataSource.setAlwaysOnEnabled(normalized, enabled)
        _uiState.update { it.copy(isAlwaysOnEnabled = enabled) }
    }

    /** A setting only: the row it makes for a camera that had none is not enabled. */
    suspend fun setDeviceName(deviceId: String, name: String) {
        val normalized = deviceId.uppercase()
        val trimmed = name.trim()
        // An empty rename is a no-op rather than a way to erase a camera's name.
        if (trimmed.isEmpty()) return
        dataSource.ensureDeviceExists(normalized, trimmed)
        dataSource.setDeviceName(normalized, trimmed)
        _uiState.update { it.copy(deviceName = trimmed) }
    }

    fun setButtonEnabled(enabled: Boolean) {
        _uiState.update { it.copy(buttonEnabled = enabled) }
    }

    private companion object {
        /** The name a row made only for its settings starts with (see CameraDevice). */
        const val PLACEHOLDER_DEVICE_NAME = "N/A"

        /**
         * The name the page shows for a stored row: its own name, except the database's placeholder
         * while nobody chose a name. A camera renamed to "N/A" keeps it.
         */
        fun storedName(stored: StoredDeviceName?): String? = stored?.name?.trim()?.takeIf { name ->
            name.isNotEmpty() && (stored.isCustom || name != PLACEHOLDER_DEVICE_NAME)
        }
    }
}
