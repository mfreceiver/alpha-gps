package com.sasch.cameragps.sharednew.ui.device

import com.diamondedge.logging.logging
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.location.PhoneLocationFix
import com.sasch.cameragps.sharednew.bluetooth.session.CameraAutoCorrectionControls
import com.sasch.cameragps.sharednew.bluetooth.session.CameraAutoCorrectionSetting
import com.sasch.cameragps.sharednew.bluetooth.status.CameraLiveStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

class DeviceDetailViewModel(
    private val dataSource: DeviceDetailDataSource,
    private val serviceActions: DeviceDetailServiceActions,
    private val cameraSettings: CameraAutoCorrectionControls,
    private val liveStatusSource: DeviceLiveStatusSource = DeviceLiveStatusSource.None,
) : ViewModel() {

    private val log = logging()
    val sessions = cameraSettings.sessions

    fun observeSession(device: String) = device.uppercase().let { address ->
        sessions.map { it[address] }.distinctUntilChanged()
    }

    /** Live status (signal, GPS writes, time correction, cached battery); null until the camera was seen. */
    fun liveStatus(device: String): Flow<CameraLiveStatus?> = liveStatusSource.observe(device.uppercase())

    /** Signal polling while the page is visible; call the returned function when it is not. */
    fun acquireSignalMonitoring(device: String): () -> Unit =
        liveStatusSource.acquireSignalMonitoring(device.uppercase())

    /** Phone-level accuracy/time of the latest location fix (for the "location signal" cell). */
    val phoneLocation: Flow<PhoneLocationFix?> = liveStatusSource.observePhoneLocation()

    fun refreshCameraSettings(device: String) = cameraSettings.refreshAutoCorrectionSettings(device)

    fun setAutoCorrectionSetting(
        device: String,
        setting: CameraAutoCorrectionSetting,
        enabled: Boolean
    ) =
        cameraSettings.setAutoCorrectionSetting(device, setting, enabled)

    private val stateStore = DeviceDetailStateStore(dataSource)
    val uiState: StateFlow<DeviceDetailToggleState> = stateStore.uiState

    private var loadJob: Job? = null

    /**
     * [onReEnabled] (iOS only) fires when a disabled device was switched back on; Android reads the
     * flags as they are, so a manual disconnect survives re-opening the screen.
     */
    fun load(address: String, deviceName: String? = null, onReEnabled: (() -> Unit)? = null) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            if (stateStore.load(address, deviceName, reEnableDisabled = onReEnabled != null)) onReEnabled?.invoke()
            dataSource.observeDeviceEnabled(address.uppercase()).collect(stateStore::publishDeviceEnabled)
        }
    }

    private val _pending = MutableStateFlow(PendingConnection.None)

    /** The user's connect/disconnect request that the session has not confirmed yet. */
    val pending: StateFlow<PendingConnection> = _pending.asStateFlow()
    private var pendingJob: Job? = null

    /**
     * Manual disconnect: persist "disabled" first (so no automatic entry point reconnects), stop
     * the presence observation, then ask the service to really close this one link.
     */
    fun disconnect(device: String, associationId: Int? = null) {
        val id = device.uppercase()
        if (_pending.value != PendingConnection.None) return
        _pending.value = PendingConnection.Disconnecting
        pendingJob?.cancel()
        pendingJob = viewModelScope.launch {
            val accepted = serviceActions.requestConnection(id, DeviceConnectionAction.Disconnect, associationId)
            if (accepted == null) {
                stateStore.setDeviceEnabled(id, false)
                serviceActions.setPresenceObservation(id, false)
                serviceActions.disconnect(id)
            } else {
                stateStore.refreshDeviceEnabled(id)
                if (!accepted) {
                    _pending.value = PendingConnection.None
                    return@launch
                }
            }
            // Settled once the session is really gone; the timeout keeps a lost event from
            // freezing the button.
            withTimeoutOrNull(DISCONNECT_SETTLE) {
                sessions.first { map ->
                    map[id]?.let { deviceConnectionStatus(it) == DeviceConnectionStatus.Disconnected } ?: true
                }
            }
            _pending.value = PendingConnection.None
            if (_photoTransfer.value == PhotoTransferEntry.Disconnecting) _photoTransfer.value = PhotoTransferEntry.Idle
        }
    }

    /** Manual connect: re-enable, restore the presence observation, then connect explicitly. */
    fun connect(device: String, associationId: Int? = null) =
        requestConnect(device, enableDevice = true, associationId = associationId)

    /**
     * [enableDevice] is false for an entry that already checked (and must not change) the stored
     * flag, i.e. the photo transfer entry: it then only restores the presence observation and starts
     * the service, so it can never overrule a manual disconnect it raced with.
     */
    private fun requestConnect(device: String, enableDevice: Boolean, associationId: Int?) {
        val id = device.uppercase()
        if (_pending.value != PendingConnection.None) return
        _pending.value = PendingConnection.Connecting
        pendingJob?.cancel()
        pendingJob = viewModelScope.launch {
            // Makes the camera's row enabled if it had none: an explicit Connect, like a confirmed
            // pairing, is one of the two entrances that enable a camera.
            val action = if (enableDevice) DeviceConnectionAction.Connect else DeviceConnectionAction.Photo
            val accepted = serviceActions.requestConnection(id, action, associationId)
            if (accepted == null) {
                if (enableDevice) stateStore.setDeviceEnabled(id, true)
                serviceActions.setPresenceObservation(id, true)
                serviceActions.connect(id)
            } else {
                stateStore.refreshDeviceEnabled(id)
                if (!accepted) {
                    _pending.value = PendingConnection.None
                    return@launch
                }
            }
            // The session registry takes over as soon as the attempt starts (or fails).
            withTimeoutOrNull(CONNECT_SETTLE) {
                sessions.first { map ->
                    map[id]?.let { deviceConnectionStatus(it) != DeviceConnectionStatus.Disconnected } ?: false
                }
            }
            _pending.value = PendingConnection.None
        }
    }

    /**
     * "Cancel" while connecting: stop waiting and stop trying. It is the same persisted intent as a
     * manual disconnect (no automatic reconnect until the user taps Connect), so it reuses that
     * path, which also closes a GATT that is still waiting in autoConnect.
     */
    fun cancelConnecting(device: String, associationId: Int? = null) {
        abandonPhotoTransfer()
        if (_pending.value == PendingConnection.Disconnecting) return
        pendingJob?.cancel()
        _pending.value = PendingConnection.None
        disconnect(device, associationId)
    }

    private val _photoTransfer = MutableStateFlow(PhotoTransferEntry.Idle)

    /** Entry state of the photo-transfer button (see [requestPhotoTransfer]). */
    val photoTransfer: StateFlow<PhotoTransferEntry> = _photoTransfer.asStateFlow()
    private var photoTransferJob: Job? = null

    /**
     * Tap on "Photo transfer". Bluetooth ready → call [onOpen] at once. A link that is
     * already being set up is waited for. Otherwise the camera may be connected directly, but only
     * if the user already switched it on: a camera that was manually disconnected, or that was never
     * paired (no stored record), is not enabled from here; the entry stays in
     * [PhotoTransferEntry.NeedsConnect] and points at the page's Connect button. That is the same
     * rule as the Connect button, without its pairing dialog. Once a link is being set up, the
     * entry waits until it is ready for Wi-Fi ([BleSessionPhase.Transmitting]); a failed attempt or
     * the timeout ends in [PhotoTransferEntry.Failed]. The page then starts the Wi-Fi flow, which
     * owns everything after this point. A new tap after a failure is the retry.
     */
    fun requestPhotoTransfer(device: String, associationId: Int? = null, onOpen: () -> Unit) {
        val id = device.uppercase()
        val session = sessions.value[id]
        val status = deviceConnectionStatus(session)
        val action = photoTransferAction(status, _pending.value)
        val existing = _photoTransfer.value
        val inProgress = existing == PhotoTransferEntry.ConnectingBluetooth || existing == PhotoTransferEntry.Opening
        log.i {
            "Wi-Fi entry purpose=Browse ble=${session?.phase} pending=${_pending.value} " +
                "entry=$existing decision=${if (inProgress) "AlreadyRequested" else action.name}"
        }
        if (inProgress) return
        when (action) {
            PhotoTransferAction.Ignore -> {
                _photoTransfer.value = PhotoTransferEntry.Disconnecting
                return
            }
            PhotoTransferAction.Open -> {
                _photoTransfer.value = PhotoTransferEntry.Opening
                onOpen()
                return
            }
            PhotoTransferAction.ConnectFirst, PhotoTransferAction.Wait -> Unit
        }
        _photoTransfer.value = PhotoTransferEntry.ConnectingBluetooth
        photoTransferJob?.cancel()
        photoTransferJob = viewModelScope.launch {
            if (action == PhotoTransferAction.ConnectFirst) {
                // A manual disconnect and an unfinished pairing both leave the camera switched
                // off: the photo entry must not lift that intent by enabling it here.
                if (!stateStore.isDeviceEnabled(id)) {
                    log.i { "Wi-Fi entry purpose=Browse refused: camera disabled or unpaired" }
                    _photoTransfer.value = PhotoTransferEntry.NeedsConnect
                    return@launch
                }
                // Already on: connect without writing the flag again.
                requestConnect(id, enableDevice = false, associationId = associationId)
            }
            // An Error/Disconnected left over from an earlier attempt must not fail this one:
            // only count it after this attempt was seen running.
            var attemptSeen = status == DeviceConnectionStatus.Connecting
            val settled = withTimeoutOrNull(PHOTO_TRANSFER_CONNECT_TIMEOUT) {
                sessions.first { map ->
                    val phase = map[id]?.phase
                    if (phase != null && phase != BleSessionPhase.Disconnected && phase != BleSessionPhase.Error) {
                        attemptSeen = true
                    }
                    phase == BleSessionPhase.Transmitting || (attemptSeen &&
                        (phase == null || phase == BleSessionPhase.Disconnected || phase == BleSessionPhase.Error))
                }
            }
            val ready = settled?.get(id)?.phase == BleSessionPhase.Transmitting
            log.i { "Wi-Fi entry purpose=Browse waitReady=$ready ble=${sessions.value[id]?.phase}" }
            _photoTransfer.value = if (ready) PhotoTransferEntry.Opening else PhotoTransferEntry.Failed
            if (ready) onOpen()
        }
    }

    /**
     * Leaving the page (or cancelling) drops a pending entry so the Wi-Fi flow never opens later on
     * its own. The Bluetooth connection itself is left alone.
     */
    fun abandonPhotoTransfer() {
        if (_photoTransfer.value == PhotoTransferEntry.ConnectingBluetooth) {
            log.i { "Wi-Fi entry purpose=Browse cancelled while waiting for Bluetooth" }
        }
        photoTransferJob?.cancel()
        photoTransferJob = null
        _photoTransfer.value = PhotoTransferEntry.Idle
    }

    /** Auto time/area are fixed on: switch on whatever is supported but currently off. */
    fun enforceAutoCorrection(device: String) {
        val session = sessions.value[device.uppercase()]
        for (setting in autoCorrectionSettingsToEnable(session)) {
            cameraSettings.setAutoCorrectionSetting(device, setting, true)
        }
    }

    fun setDeviceEnabled(
        isEnabled: Boolean,
        device: String,
        onCompleted: ((Boolean) -> Unit)? = null,
    ) {
        viewModelScope.launch {
            stateStore.setDeviceEnabled(device, isEnabled)
            // Only notify once the write is committed: platform reactions
            // (reconnect, service shutdown) read the flag back from the database
            onCompleted?.invoke(isEnabled)
        }
    }

    /** In-app rename. iOS accessories rename through the system sheet instead. */
    fun renameDevice(device: String, name: String) {
        viewModelScope.launch {
            stateStore.setDeviceName(device, name)
        }
    }

    /**
     * "Keep active" only changes the running keep-alive policy (the service lingers for this camera
     * after it goes out of range); it never connects or disconnects anything, and leaving the app
     * still disconnects as before.
     */
    fun setAlwaysOnEnabled(enabled: Boolean, deviceAddress: String) {
        viewModelScope.launch {
            stateStore.setAlwaysOnEnabled(deviceAddress, enabled)
        }
    }

    private companion object {
        val DISCONNECT_SETTLE = 6.seconds
        val CONNECT_SETTLE = 8.seconds
        val PHOTO_TRANSFER_CONNECT_TIMEOUT = 30.seconds
    }
}
