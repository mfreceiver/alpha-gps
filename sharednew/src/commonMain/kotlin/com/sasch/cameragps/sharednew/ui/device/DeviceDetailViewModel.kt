package com.sasch.cameragps.sharednew.ui.device

import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.diamondedge.logging.logging
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.bluetooth.location.PhoneLocationFix
import com.sasch.cameragps.sharednew.bluetooth.session.CameraAutoCorrectionControls
import com.sasch.cameragps.sharednew.bluetooth.session.CameraAutoCorrectionSetting
import com.sasch.cameragps.sharednew.bluetooth.status.CameraLiveStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

data class DeviceConnectionUiState(
    val pending: PendingConnection = PendingConnection.None,
    val failure: BleFailureReason? = null,
)

data class PhotoTransferReady(val requestId: String)

/** The tool a tool-entry connection is for. Remote shooting takes the same route as photo transfer. */
enum class ToolPurpose { Photo, Remote }

/**
 * A one-off message about a tool tap that had to connect Bluetooth first. Tool attempts do not
 * touch the page's connection state, so the result card keeps reading the real link instead of
 * flickering through a request that may fail a frame later.
 */
enum class ToolNoticeKind { Failed, NeedsConnect, Disconnecting }

/** A one-off notice; [id] lets a repeated tap re-raise the same words. */
data class ToolNotice(val kind: ToolNoticeKind, val id: Long)

class DeviceDetailViewModel(
    private val dataSource: DeviceDetailDataSource,
    private val serviceActions: DeviceDetailServiceActions,
    private val cameraSettings: CameraAutoCorrectionControls,
    private val liveStatusSource: DeviceLiveStatusSource = DeviceLiveStatusSource.None,
    private val clock: TimeSource = TimeSource.Monotonic,
) : ViewModel() {

    private val log = logging("DeviceDetailViewModel")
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

    private var visitId: String? = null
    private var visitAddress: String? = null

    /** Android route owners keep the same token across config changes. */
    fun beginVisit(address: String, associationId: Int, id: String) {
        val normalized = address.uppercase()
        if (visitId == id && visitAddress == normalized) return
        visitAddress?.let { previous -> visitId?.let { endVisit(previous, it) } }
        visitId = id
        visitAddress = normalized
        serviceActions.beginDeviceVisit(normalized, associationId, id)
        serviceActions.resumeConnection(normalized, associationId)
    }

    fun endVisit(address: String, id: String) {
        val normalized = address.uppercase()
        if (visitId == id && visitAddress == normalized) {
            visitId = null
            visitAddress = null
        }
        serviceActions.endDeviceVisit(normalized, id)
    }

    /**
     * [onReEnabled] (iOS only) fires when a disabled device was switched back on; Android reads the
     * flags as they are, so a manual disconnect survives re-opening the screen.
     */
    fun load(address: String, deviceName: String? = null, onReEnabled: (() -> Unit)? = null) {
        val normalized = address.uppercase()
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            if (stateStore.load(address, deviceName, reEnableDisabled = onReEnabled != null)) onReEnabled?.invoke()
            dataSource.observeDeviceEnabled(normalized).collect(stateStore::publishDeviceEnabled)
        }
    }

    override fun onCleared() {
        super.onCleared()
        visitAddress?.let { address -> visitId?.let { endVisit(address, it) } }
    }

    @OptIn(ExperimentalUuidApi::class)
    private class Request(
        val address: String,
        val associationId: Int?,
        val id: String = Uuid.random().toString(),
        val purpose: ToolPurpose = ToolPurpose.Photo,
    ) {
        var receipt: DeviceConnectionReceipt? = null
    }

    private class ManualAction(val action: DeviceConnectionAction) {
        val submitted = CompletableDeferred<DeviceConnectionReceipt?>()
        var job: Job? = null
    }

    private val _connection = MutableStateFlow(DeviceConnectionUiState())
    val connection: StateFlow<DeviceConnectionUiState> = _connection.asStateFlow()
    private var manual: ManualAction? = null

    /** Manual disconnect persists disabled before the service closes this camera's link. */
    fun disconnect(device: String, associationId: Int? = null) =
        requestManualAction(device, associationId, DeviceConnectionAction.Disconnect)

    /** Manual connect re-enables the camera and restores presence observation. */
    fun connect(device: String, associationId: Int? = null) =
        requestManualAction(device, associationId, DeviceConnectionAction.Connect)

    private fun requestManualAction(device: String, associationId: Int?, action: DeviceConnectionAction) {
        if (manual != null) return
        if (action == DeviceConnectionAction.Connect && photoRequest != null) return
        if (action == DeviceConnectionAction.Disconnect) abandonPhotoTransfer()
        val request = Request(device.uppercase(), associationId)
        val operation = ManualAction(action)
        manual = operation
        val enable = action == DeviceConnectionAction.Connect
        _connection.value = DeviceConnectionUiState(
            if (enable) PendingConnection.Connecting else PendingConnection.Disconnecting,
        )
        operation.job = viewModelScope.launch {
            var failure: BleFailureReason? = null
            try {
                val receipt = serviceActions.requestConnection(request.address, action, associationId, request.id)
                request.receipt = receipt
                operation.submitted.complete(receipt)
                if (receipt == null) {
                    // The default host keeps its original direct actions and owns its live status.
                    stateStore.setDeviceEnabled(request.address, enable)
                    serviceActions.setPresenceObservation(request.address, enable)
                    if (enable) serviceActions.connect(request.address) else serviceActions.disconnect(request.address)
                } else {
                    val terminal = receipt.awaitTerminal()
                    if (isCurrent(request, terminal.requestId)) {
                        failure = (terminal.outcome as? DeviceConnectionOutcome.Failed)?.reason
                    }
                }
            } finally {
                request.receipt?.abandon()
                operation.submitted.cancel()
                if (manual === operation) {
                    manual = null
                    _connection.value = DeviceConnectionUiState(failure = failure)
                    if (_photoTransfer.value == PhotoTransferEntry.Disconnecting) {
                        _photoTransfer.value = PhotoTransferEntry.Idle
                    }
                }
            }
        }
    }

    /**
     * Aborts only the current attempt. It never persists a disconnect: the device stays enabled,
     * presence observation stays as it is, and the next page visit may auto-connect again. A commit
     * that already reached Room keeps its enabled switch (Cancel never rolls it back); a delivery
     * that only reaches the service later dies in the generation check.
     */
    fun cancelConnecting(device: String, associationId: Int? = null) {
        if (manual?.action == DeviceConnectionAction.Disconnect) return
        abandonPhotoTransfer()
        val previous = manual
        manual = null
        _connection.value = DeviceConnectionUiState()
        // Cancel only the page's pending hand-off; the service-side attempt is aborted by the
        // visit-scoped cancelAttempt below.
        previous?.job?.cancel()
        val id = visitId?.takeIf { visitAddress == device.uppercase() } ?: return
        viewModelScope.launch {
            serviceActions.cancelAttempt(device.uppercase(), associationId, id)
        }
    }

    private val _photoTransfer = MutableStateFlow(PhotoTransferEntry.Idle)
    val photoTransfer: StateFlow<PhotoTransferEntry> = _photoTransfer.asStateFlow()

    private val _toolNotice = MutableStateFlow<ToolNotice?>(null)
    val toolNotice: StateFlow<ToolNotice?> = _toolNotice.asStateFlow()
    private var toolNoticeSequence = 0L

    private fun announceToolNotice(kind: ToolNoticeKind) {
        toolNoticeSequence += 1
        _toolNotice.value = ToolNotice(kind, toolNoticeSequence)
    }

    /** The page finished showing the notice [id]; a newer one is left alone. */
    fun dismissToolNotice(id: Long) {
        if (_toolNotice.value?.id == id) _toolNotice.value = null
    }
    private val _photoReady = MutableStateFlow<PhotoTransferReady?>(null)
    val photoReady: StateFlow<PhotoTransferReady?> = _photoReady.asStateFlow()
    private val _toolPurpose = MutableStateFlow(ToolPurpose.Photo)
    /** The purpose of the entry on show; back to [ToolPurpose.Photo] once the entry is retired. */
    val toolPurpose: StateFlow<ToolPurpose> = _toolPurpose.asStateFlow()
    private val _toolWaiting = MutableStateFlow<ToolPurpose?>(null)
    /**
     * The tool whose tap is waiting on Bluetooth, for as long as that takes: the page keeps its
     * bar up meanwhile. Set only once the request is really waiting — a request refused on the
     * spot (a camera that was switched off) never raises the bar, so its words do not flash and
     * turn into the refusal a moment later.
     */
    val toolWaiting: StateFlow<ToolPurpose?> = _toolWaiting.asStateFlow()
    private var photoRequest: Request? = null
    private var photoJob: Job? = null

    /**
     * The receipt's terminal outcome, within the 30-second gate, owns the tool's readiness: one
     * ready event on success, a failed entry otherwise. Remote shooting [purpose] rides the same
     * route, so a failed or abandoned attempt can never open the tool later.
     */
    fun requestPhotoTransfer(
        device: String,
        associationId: Int? = null,
        purpose: ToolPurpose = ToolPurpose.Photo,
    ) {
        val pending = photoRequest
        if (pending != null) {
            // Tapping the other tool takes the waiting entry over; tapping the same one again is a
            // repeat press and must not start a second request.
            if (pending.purpose == purpose) return
            abandonPhotoTransfer()
        }
        val inFlight = manual
        if (inFlight?.action == DeviceConnectionAction.Disconnect) {
            _photoTransfer.value = PhotoTransferEntry.Disconnecting
            announceToolNotice(ToolNoticeKind.Disconnecting)
            return
        }
        val request = Request(device.uppercase(), associationId, purpose = purpose)
        val tappedAt = clock.markNow()
        photoRequest = request
        _toolPurpose.value = purpose
        _photoTransfer.value = PhotoTransferEntry.ConnectingBluetooth
        // A tool tap explains itself only while the link is still down; an established link
        // finishes its handshake silently and the button just spins.
        val phase = sessions.value[request.address]?.phase
        val linkDown = phase == null || phase == BleSessionPhase.Disconnected || phase == BleSessionPhase.Error
        photoJob = viewModelScope.launch {
            val result = try {
                withTimeoutOrNull(PHOTO_TRANSFER_CONNECT_TIMEOUT - tappedAt.elapsedNow()) {
                    val manualReceipt = inFlight?.submitted?.await()
                    val receipt = if (manualReceipt is DeviceConnectionReceipt.Rejected) {
                        DeviceConnectionReceipt.Rejected(request.id, manualReceipt.reason)
                    } else {
                        serviceActions.requestConnection(request.address, DeviceConnectionAction.Photo, associationId, request.id)
                            ?: legacyPhotoReceipt(request)
                    }
                    request.receipt = receipt
                    if (photoRequest === request && linkDown && receipt !is DeviceConnectionReceipt.Rejected) {
                        _toolWaiting.value = purpose
                    }
                    receipt to receipt.awaitTerminal()
                }
            } finally {
                request.receipt?.abandon()
            }
            val receipt = result?.first
            val terminal = result?.second
            if (photoRequest !== request) return@launch
            if (!isCurrent(request, terminal?.requestId ?: request.id)) {
                abandonPhotoTransfer()
                return@launch
            }
            val outcome = terminal?.outcome?.takeIf { tappedAt.elapsedNow() < PHOTO_TRANSFER_CONNECT_TIMEOUT }
            val entry = when {
                outcome == DeviceConnectionOutcome.Connected -> PhotoTransferEntry.Opening
                outcome != null && receipt is DeviceConnectionReceipt.Rejected &&
                    receipt.reason == DeviceConnectionRejection.NeedsConnect -> PhotoTransferEntry.NeedsConnect
                else -> PhotoTransferEntry.Failed
            }
            // The wait is over: the bar leaves before the result's words take its place.
            _toolWaiting.value = null
            when (entry) {
                PhotoTransferEntry.Failed -> announceToolNotice(ToolNoticeKind.Failed)
                PhotoTransferEntry.NeedsConnect -> announceToolNotice(ToolNoticeKind.NeedsConnect)
                else -> Unit
            }
            _photoTransfer.value = entry
            if (entry == PhotoTransferEntry.Opening) {
                _photoReady.value = PhotoTransferReady(request.id)
            } else {
                photoRequest = null
            }
            val entryName = if (purpose == ToolPurpose.Remote) "RemoteControl" else "Browse"
            log.i { "Wi-Fi entry purpose=$entryName Bluetooth result=$entry" }
        }
    }

    private suspend fun legacyPhotoReceipt(request: Request): DeviceConnectionReceipt =
        if (sessions.value[request.address]?.isLocationReady == true) {
            DeviceConnectionReceipt.Accepted(
                request.id, DeviceConnectionAcceptance.JoinedAttempt,
                CompletableDeferred(DeviceConnectionOutcome.Connected),
            )
        } else {
            DeviceConnectionReceipt.Rejected(
                request.id,
                if (stateStore.isDeviceEnabled(request.address)) DeviceConnectionRejection.Unavailable(BleFailureReason.Unknown)
                else DeviceConnectionRejection.NeedsConnect,
            )
        }

    private fun isCurrent(request: Request, id: String): Boolean =
        request.id == id && serviceActions.isConnectionOwnerCurrent(request.address, request.associationId)

    /** The current page consumes this event once, immediately before navigating. */
    fun consumePhotoTransferReady(event: PhotoTransferReady): Boolean {
        val request = photoRequest ?: return false
        if (_photoReady.value != event) return false
        _photoReady.value = null
        if (isCurrent(request, event.requestId)) return true
        abandonPhotoTransfer()
        return false
    }

    /** Retire the photo entry and its navigation event, leaving Bluetooth alone. */
    fun abandonPhotoTransfer() {
        val request = photoRequest
        photoRequest = null
        _photoReady.value = null
        request?.receipt?.abandon()
        photoJob?.cancel()
        photoJob = null
        _photoTransfer.value = PhotoTransferEntry.Idle
        _toolPurpose.value = ToolPurpose.Photo
        _toolWaiting.value = null
        if (request != null && manual == null && _connection.value.pending == PendingConnection.Connecting) {
            _connection.value = DeviceConnectionUiState()
        }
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
        val PHOTO_TRANSFER_CONNECT_TIMEOUT = 30.seconds
    }
}
