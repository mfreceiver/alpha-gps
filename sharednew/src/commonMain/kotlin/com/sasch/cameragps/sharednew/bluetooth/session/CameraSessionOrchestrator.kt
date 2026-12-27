package com.sasch.cameragps.sharednew.bluetooth.session

import com.diamondedge.logging.logging
import com.sasch.cameragps.sharednew.bluetooth.BleFailure
import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.bluetooth.BleFailureStage
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants
import com.sasch.cameragps.sharednew.bluetooth.coordinator.BleSessionCoordinator
import com.sasch.cameragps.sharednew.bluetooth.coordinator.BleShutterState
import com.sasch.cameragps.sharednew.bluetooth.coordinator.RemoteCommand
import com.sasch.cameragps.sharednew.bluetooth.coordinator.RemoteControlCoordinator
import com.sasch.cameragps.sharednew.bluetooth.location.LocationEvent
import com.sasch.cameragps.sharednew.bluetooth.location.LocationSource
import com.sasch.cameragps.sharednew.bluetooth.location.LocationTransmissionManager
import com.sasch.cameragps.sharednew.bluetooth.status.CameraLiveStatusHub
import com.sasch.cameragps.sharednew.bluetooth.status.CameraStatusPersistence
import com.sasch.cameragps.sharednew.bluetooth.status.RssiMonitor
import com.sasch.cameragps.sharednew.bluetooth.status.SignalMonitoringLease
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperation
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationQueue
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationResult
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationToken
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationStatus
import com.sasch.cameragps.sharednew.bluetooth.transport.BlePeripheralTransport
import com.sasch.cameragps.sharednew.bluetooth.transport.BleTransportEvent
import com.sasch.cameragps.sharednew.bluetooth.transport.BleTransportRouting
import com.sasch.cameragps.sharednew.bluetooth.transport.summaryLabel
import com.sasch.cameragps.sharednew.database.devices.CameraDeviceDAO
import com.sasch.cameragps.sharednew.database.logging.attemptClockMs
import com.sasch.cameragps.sharednew.remote.wifi.CameraWifiCredentials
import com.sasch.cameragps.sharednew.remote.wifi.SonyWifiBootstrap
import com.sasch.cameragps.sharednew.remote.wifi.WifiPrepareEnd
import com.sasch.cameragps.sharednew.remote.wifi.WifiPrepareStage
import com.sasch.cameragps.sharednew.remote.wifi.WifiPreparationSummary
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteConnectException
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

/**
 * The common session orchestrator. Owns the per-device session registry, the
 * sequential operation queue and the location transmission manager; routes
 * transport events into the existing shared [BleSessionCoordinator] and
 * [RemoteControlCoordinator].
 *
 * This unifies what `LocationSenderService` (+ its adapter coordinators) did
 * on Android and what the iOS controller's delegates/init-block did on iOS
 * (the iOS app has since been removed from this fork). Platform shells only
 * own sockets and lifecycle: they feed connects/disconnects in via the
 * transport and react to [events].
 *
 * Must be driven from a single-threaded [scope]
 * (`Dispatchers.Main.immediate` on both platforms).
 */
class CameraSessionOrchestrator(
    private val transport: BlePeripheralTransport,
    locationSource: LocationSource,
    private val deviceDao: CameraDeviceDAO,
    private val scope: CoroutineScope,
    private val pairingPolicy: PairingRetryPolicy = PairingRetryPolicy(),
    /**
     * Consulted when a handshake completes. Return `false` to abort the session
     * (iOS passes its device-enabled check here and disconnects inside the
     * lambda when disabled).
     */
    private val shouldRemainConnected: suspend (String) -> Boolean = { true },
    /** iOS: app-level transmission toggle for the location manager. */
    isTransmissionAllowed: () -> Boolean = { true },
    /** Optional storage of the last GPS write time (see [CameraLiveStatusHub]); in-memory when omitted. */
    statusPersistence: CameraStatusPersistence = CameraStatusPersistence.None,
    /** Monotonic clock for connection diagnostics; tests substitute virtual time. */
    attemptNowMs: () -> Long = ::attemptClockMs,
    /** Receives the one-line attempt summaries; the default logs each at INFO. */
    attemptSink: ((String) -> Unit)? = null,
    precisionRestrictionEnabled: () -> Boolean = { false },
) : CameraAutoCorrectionControls {
    private val log = logging("CameraSessionOrchestrator")

    /**
     * One local summary line per handshake attempt and per Wi-Fi preparation, on a monotonic
     * clock; see [HandshakeAttempts]. The default sink logs each line at INFO.
     */
    private val attemptNowMs: () -> Long = attemptNowMs
    private val emitAttempt: (String) -> Unit = attemptSink ?: { line -> log.i { line } }
    private val handshakes = HandshakeAttempts(attemptNowMs, emitAttempt)

    /** Log context for the current BLE session, including autoConnect links without a shell request. */
    private class LinkDiagnostics(val connectRequestedAtMs: Long?, var wasConnected: Boolean = false)

    private val linkDiagnostics = mutableMapOf<String, LinkDiagnostics>()

    /** The advisory DD01 subscription retries independently of the required GPS setup steps. */
    private val statusSubscriptionRetries = mutableMapOf<String, Job>()

    /** The camera Wi-Fi preparation in flight on a device, and whether the user asked to end it. */
    private class WifiPreparation(val summary: WifiPreparationSummary, var userCancelled: Boolean = false)

    /** Per upper-cased address, for the duration of [prepareCameraWifi] only. */
    private val wifiPreparations = mutableMapOf<String, WifiPreparation>()

    val registry = CameraSessionRegistry()

    private val _connectedDevices = MutableStateFlow<Set<String>>(emptySet())
    /** Transport-confirmed links, independent of handshake and location transmission. */
    val connectedDevices: StateFlow<Set<String>> = _connectedDevices.asStateFlow()

    private val _linkLosses = MutableSharedFlow<String>(extraBufferCapacity = 64)
    /** One event for each transport-confirmed link loss; never replays to a new subscriber. */
    val linkLosses: SharedFlow<String> = _linkLosses

    /** Per-camera live status (time correction, GPS write counters, signal, MTU); read-only for UI. */
    val liveStatus = CameraLiveStatusHub(registry, scope, persistence = statusPersistence)

    private val rssiMonitor = RssiMonitor(transport, registry, scope, report = { id, rssi -> liveStatus.onRssi(id, rssi) })

    private val locationWriteEpochs = mutableMapOf<String, Pair<BleOperationToken, Any>>()

    private val queue: BleOperationQueue =
        BleOperationQueue(transport, scope, onOperationFinished = { id, operation, result, token ->
            // Only the GATT outcome counts as "written"; queueing is counted separately.
            handshakes.onOperationFinished(operation, result, token)
            if (operation is BleOperation.Write && result !is BleOperationResult.Cancelled &&
                operation.characteristicUuid.equals(SonyBluetoothConstants.CHARACTERISTIC_UUID, true)
            ) {
                locationManager.publishAvailability()
                val started = locationWriteEpochs[id]?.takeIf { it.first == token }
                if (started != null) locationWriteEpochs.remove(id)
                // A missing start cannot establish that the result belongs to this fix period.
                val epoch = started?.second ?: Any()
                liveStatus.onGpsWriteResult(id, result is BleOperationResult.Success, epoch)
            }
        }, onOperationStarted = { id, operation, token ->
            handshakes.onOperationStarted(id, operation, token)
            if (operation is BleOperation.Write &&
                operation.characteristicUuid.equals(SonyBluetoothConstants.CHARACTERISTIC_UUID, true)
            ) {
                locationManager.publishAvailability()
                locationWriteEpochs[id] = token to liveStatus.gpsWriteEpoch(id)
            }
        },
            shouldExecute = { id, operation, binding ->
                if (binding is HandshakeRound && !isCurrentRound(id, binding)) {
                    false
                } else when {
                    // Parked location packets require a completed handshake. Camera-reported
                    // location status is advisory and does not gate transmission.
                    operation !is BleOperation.Write -> true
                    operation.characteristicUuid.equals(SonyBluetoothConstants.REMOTE_CHARACTERISTIC_UUID, true) &&
                        registry.get(id)?.wifiRemote?.phase?.let {
                            it != com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase.Idle &&
                                it != com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase.Failed
                        } == true -> listOf(SonyBluetoothConstants.FULL_SHUTTER_UP_COMMAND,
                        SonyBluetoothConstants.HALF_SHUTTER_UP_COMMAND, SonyBluetoothConstants.AF_ON_UP_COMMAND)
                        .any { it.contentEquals(operation.value) }
                    operation.characteristicUuid.equals(
                        SonyBluetoothConstants.CHARACTERISTIC_UUID,
                        true
                    ) ->
                        registry.get(id)?.isLocationReady == true

                    else -> true
                }
            })
    /** The queued GATT port; internal so tests can park a non-handshake write on the real lane. */
    internal val port = QueuedBleGattPort(queue, transport, registry)
    private val autoCorrection = CameraAutoCorrectionController(port, registry, scope)
    private val timeSync = CameraTimeSyncController(
        port, registry, scope,
        onStatus = { id, outcome, reason -> liveStatus.onTimeSync(id, outcome, reason) },
    )
    private val remoteControl: RemoteControlCoordinator = RemoteControlCoordinator(
        port = port,
        scope = scope,
        currentGeneration = registry::currentGeneration,
        onBleShutterStateChanged = registry::updateBleShutter,
    )
    private val sessionCoordinator = BleSessionCoordinator(port, remoteControl)

    val locationManager = LocationTransmissionManager(
        source = locationSource,
        readySessions = registry::readyIdentifiers,
        configFor = sessionCoordinator::getLocationDataConfig,
        port = port,
        scope = scope,
        isTransmissionAllowed = isTransmissionAllowed,
        onPacketQueued = { id -> liveStatus.onGpsQueued(id) },
        onFixObserved = { fix -> liveStatus.onPhoneLocationFix(fix) },
        onFixAvailabilityChanged = liveStatus::onFixAvailabilityChanged,
        precisionRestrictionEnabled = precisionRestrictionEnabled,
    )

    /**
     * SharedFlow, not a Channel: it supports several collectors (Android's app
     * graph and service both subscribe) and drops events while nobody collects
     * (a stopped Android service must not replay stale sounds on restart).
     * Subscribers must attach before the first connect — true for both shells,
     * which subscribe during construction on the main thread.
     */
    private val _events = MutableSharedFlow<OrchestratorEvent>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<OrchestratorEvent> = _events

    override val sessions: StateFlow<Map<String, CameraSession>> get() = registry.sessions

    override fun refreshAutoCorrectionSettings(identifier: String) =
        autoCorrection.refresh(identifier)

    override fun setAutoCorrectionSetting(
        identifier: String,
        setting: CameraAutoCorrectionSetting,
        enabled: Boolean
    ) =
        autoCorrection.set(identifier, setting, enabled)

    private var started = false

    fun start() {
        if (started) return
        started = true

        scope.launch {
            transport.events.collect { event ->
                // Retire the handshake before waking its cancelled operation on disconnect.
                val routing = if (event is BleTransportEvent.Disconnected) {
                    BleTransportRouting.None
                } else queue.onTransportEvent(event)
                if (routing !is BleTransportRouting.Duplicate) {
                    handleTransportEvent(event, routing as? BleTransportRouting.Matched)
                }
            }
        }
        scope.launch {
            locationManager.events.collect { event ->
                when (event) {
                    LocationEvent.FirstFixAcquired ->
                        _events.tryEmit(OrchestratorEvent.FirstLocationAcquired)

                    LocationEvent.NoLocationAvailable ->
                        _events.tryEmit(OrchestratorEvent.LocationUnavailable)
                }
            }
        }
    }

    // ---- Public API for platform shells ----

    /** A connection attempt was started by the shell. */
    fun onConnectRequested(identifier: String) {
        linkDiagnostics[identifier.uppercase()] = LinkDiagnostics(connectRequestedAtMs = attemptNowMs())
        registry.clearFailure(identifier)
        registry.upsert(identifier) { it.copy(phase = BleSessionPhase.Connecting, failure = null) }
    }

    /** A connection attempt failed before any transport event (e.g. Bluetooth off, bond lost, permission missing). */
    fun onConnectFailed(
        identifier: String,
        reason: BleFailureReason = BleFailureReason.Unknown,
    ) {
        val failure = BleFailure(reason, BleFailureStage.Connect)
        registry.recordFailure(identifier, failure)
        registry.updateIfPresent(identifier) { it.copy(phase = BleSessionPhase.Error, failure = failure) }
    }

    /**
     * Starts RSSI polling (every 10 s while the link is Transmitting) for [identifier] until the
     * returned lease is released. Reference counted: call from the device page when it becomes
     * visible, release when it goes away. The result lands in [liveStatus].
     */
    fun acquireSignalMonitoring(identifier: String): SignalMonitoringLease =
        rssiMonitor.acquire(identifier)

    fun triggerRemoteShutter(identifier: String): Boolean =
        sendRemoteCommand(identifier, RemoteCommand.ShutterFullPress)

    suspend fun claimWifiControls(identifier: String) = remoteControl.claimWifiControls(identifier)

    /**
     * Requests a larger MTU when the cached one is too small for the credentials, then reads
     * them. One summary line covers both steps: it starts here, before the MTU request, and the
     * bootstrap seals it with its own result. A cancellation ends the line as `cancelled`,
     * unless the user asked for it (see [noteWifiPreparationCancelledByUser]).
     */
    internal suspend fun prepareCameraWifi(identifier: String): CameraWifiCredentials? {
        val preparation = WifiPreparation(
            WifiPreparationSummary.begin(attemptNowMs, emitAttempt).apply {
                cachedMtu = { registry.get(identifier)?.mtu ?: transport.currentMtu(identifier) }
            },
        )
        val id = identifier.uppercase()
        wifiPreparations[id] = preparation
        val summary = preparation.summary
        try {
            if (registry.get(identifier)?.phase != BleSessionPhase.Transmitting) {
                summary.finish(WifiPrepareEnd.bluetoothRequired)
                throw WifiRemoteConnectException(WifiRemoteFailure.BluetoothRequired)
            }
            try {
                summary.stage(WifiPrepareStage.mtu)
                transport.wifiMtuRequest(identifier)?.let { mtu ->
                    summary.mtuRequested(mtu)
                    val result = queue.execute(identifier, BleOperation.RequestMtu(mtu))
                    log.i { "Wi-Fi BLE MTU request=$mtu result=$result" }
                    summary.mtuResult(result)
                }
                return SonyWifiBootstrap(
                    port, summary = summary, userCancelRequested = { preparation.userCancelled },
                ).prepare(identifier)
            } catch (cancelled: CancellationException) {
                // The caller's cancellation propagates untouched; it ends the attempt where it stands.
                summary.finish(
                    if (preparation.userCancelled) WifiPrepareEnd.userCancelled else WifiPrepareEnd.cancelled,
                )
                throw cancelled
            } catch (failed: Throwable) {
                summary.finish(WifiPrepareEnd.failed)
                throw failed
            }
        } finally {
            if (wifiPreparations[id] === preparation) wifiPreparations.remove(id)
        }
    }

    /**
     * The user asked to end the camera Wi-Fi preparation in flight on [identifier] (the
     * connection overlay's Cancel or system Back while the attempt is still in progress). It is
     * still cancelled like any other attempt; only its summary then ends as `userCancelled`
     * instead of `cancelled`. A request that finds no preparation in flight — the attempt is
     * elsewhere, already over, or no longer connecting — is dropped at once, so it can never
     * colour a later preparation.
     */
    internal fun noteWifiPreparationCancelledByUser(identifier: String) {
        wifiPreparations[identifier.uppercase()]?.userCancelled = true
    }

    fun releaseWifiControls(identifier: String) = remoteControl.releaseWifiControls(identifier)

    /**
     * Send a remote-control command. The coordinator gates on an active
     * connection and remote feature; the write is serialized via the queue.
     */
    fun sendRemoteCommand(identifier: String, command: RemoteCommand): Boolean =
        remoteControl.sendCommand(identifier, command)

    /**
     * Run one full shutter sequence (half press → focus delay → full press →
     * releases → wait for camera ready), as opposed to [triggerRemoteShutter]'s
     * single press with ack-driven release.
     */
    fun triggerShutterSequence(identifier: String): Boolean =
        remoteControl.startShutterSequence(identifier)

    /** R1 read-only single-shot BLE shutter state per device (retained across disconnect for Uncertain). */
    val bleShutterStates: StateFlow<Map<String, BleShutterState>> get() = remoteControl.bleShutterStates

    fun bleShutterState(identifier: String): BleShutterState =
        remoteControl.bleShutterState(identifier)

    fun acquireBleRemoteControl(identifier: String): Boolean =
        remoteControl.acquireBleRemoteControl(identifier)

    fun cancelActiveBleShutter(identifier: String) =
        remoteControl.cancelActiveBleShutter(identifier)

    fun triggerBleShutter(identifier: String): Boolean =
        remoteControl.triggerBleShutter(identifier)

    suspend fun releaseBleRemoteControl(identifier: String) =
        remoteControl.releaseBleRemoteControl(identifier)

    fun releaseBleRemoteControlAsync(identifier: String) {
        scope.launch { remoteControl.releaseBleRemoteControl(identifier) }
    }

    fun setRemoteMonitoring(identifier: String, enabled: Boolean) {
        val id = identifier.uppercase()
        if (enabled) {
            remoteControl.startRemoteStatusMonitoring(id)
        } else {
            remoteControl.cancelProbe(id)
            port.setRemoteFeatureActive(id, false)
        }
    }

    fun clearDevice(identifier: String) {
        val id = identifier.uppercase()
        if (!transport.isConnected(id)) _connectedDevices.value = _connectedDevices.value - id
        linkDiagnostics.remove(id)
        statusSubscriptionRetries.remove(id)?.cancel()
        handshakes.retire(id)
        autoCorrection.clear(id)
        timeSync.clear(id)
        queue.cancelOperations(id, "session cleared")
        sessionCoordinator.clearSession(id)
        registry.markBleDisconnected(id)
        locationManager.updateTracking()
        locationWriteEpochs.remove(id)
        liveStatus.onSessionEnded(id)
    }

    fun shutdownAll(preserveFailures: Boolean = false) {
        _connectedDevices.value = emptySet()
        linkDiagnostics.clear()
        statusSubscriptionRetries.values.forEach { it.cancel() }
        statusSubscriptionRetries.clear()
        handshakes.clear()
        autoCorrection.clearAll()
        timeSync.clearAll()
        sessionCoordinator.clearAllSessions()
        queue.shutdown("shutdown")
        locationWriteEpochs.clear()
        locationManager.shutdown()
        rssiMonitor.shutdown()
        if (preserveFailures) registry.clearSessions() else registry.clear()
    }

    // ---- Transport event routing ----

    private suspend fun handleTransportEvent(event: BleTransportEvent, matched: BleTransportRouting.Matched?) {
        when (event) {
            is BleTransportEvent.Connected -> handleConnected(event.identifier)

            is BleTransportEvent.Disconnected -> {
                val id = event.identifier.uppercase()
                val wasConnected = id in _connectedDevices.value
                _connectedDevices.value = _connectedDevices.value - id
                if (wasConnected) _linkLosses.emit(id)
                val previousPhase = registry.get(id)?.phase
                val failure = if (event.isManual) null else mapDisconnectFailure(event.statusCode, previousPhase)
                val link = linkDiagnostics[id]
                log.i {
                    val statusDetail = if (event.statusCode == null) {
                        ", no GATT status (${event.statusUnavailableReason ?: "none supplied by transport"})"
                    } else ""
                    val elapsed = link?.connectRequestedAtMs?.let {
                        ", sinceConnectRequestMs=${attemptNowMs() - it}"
                    }.orEmpty()
                    val failureDetail = failure?.let { "reason=${it.reason}, stage=${it.stage}" }
                        ?: "no failure mapped"
                    "Device ${event.identifier} disconnected (status=${event.statusCode}$statusDetail, manual=${event.isManual}, " +
                        "phase=${previousPhase ?: "no session"}, wasConnected=${link?.wasConnected == true}" +
                        "$elapsed, $failureDetail)"
                }
                if (event.isManual) {
                    registry.clearFailure(id)
                } else if (failure != null) {
                    registry.recordFailure(id, failure)
                }
                clearDevice(event.identifier)
                _events.tryEmit(OrchestratorEvent.DeviceDisconnected(id))
            }

            is BleTransportEvent.OperationCompleted -> {
                if (matched == null) return
                when (val answer = event.answer) {
                    is BleTransportEvent.CharacteristicWritten -> {
                        if (answer.characteristicUuid.equals(SonyBluetoothConstants.REMOTE_CHARACTERISTIC_UUID, true)) {
                            remoteControl.onRemoteControlWriteResponse(
                                answer.identifier.uppercase(), answer.status == BleOperationStatus.Success,
                            )
                        }
                    }
                    is BleTransportEvent.SubscriptionChanged -> {
                        val round = matched.binding as? HandshakeRound ?: return
                        if (isCurrentRound(answer.identifier, round)) handleStatusSubscription(answer, round)
                    }
                    else -> Unit // discovery and required setup consume their queue result
                }
            }

            is BleTransportEvent.AttResponse -> Unit // unowned answer already discarded by the queue
            is BleTransportEvent.CharacteristicChanged -> handleCharacteristicChanged(event)
            is BleTransportEvent.RssiRead -> rssiMonitor.onEvent(event)
            is BleTransportEvent.MtuChanged -> {
                // The queue consumes the event for its own request; the UI only reads the value.
                if (event.status == BleOperationStatus.Success) {
                    registry.updateIfPresent(event.identifier.uppercase()) { it.copy(mtu = event.mtu) }
                }
            }
        }
    }

    private fun handleCharacteristicChanged(event: BleTransportEvent.CharacteristicChanged) {
        if (event.characteristicUuid.equals(
                SonyBluetoothConstants.INITIAL_SETTING_RESULT_UUID,
                true
            )
        ) {
            timeSync.onResult(event.identifier, event.value)
            return
        }
        // The coordinator updates the camera-reported warning in the registry.
        // Neither status value releases the GPS lock or restarts the handshake.
        sessionCoordinator.onCharacteristicChanged(
            event.identifier, event.characteristicUuid, event.value,
        )
    }

    private fun handleConnected(identifier: String) {
        val id = identifier.uppercase()
        _connectedDevices.value = _connectedDevices.value + id
        linkDiagnostics.getOrPut(id) { LinkDiagnostics(connectRequestedAtMs = null) }.wasConnected = true
        registry.clearFailure(id)
        autoCorrection.clear(id)
        timeSync.clear(id)
        log.i { "Device $id connected" }
        val generation = registry.nextGeneration(id)
        liveStatus.onSessionStarted(id)
        registry.upsert(id) {
            it.copy(
                phase = BleSessionPhase.Connected,
                pairingRetryCount = 0,
                hasRetriedConfigRead = false,
                locationDisabledByCamera = false,
                autoTimeCorrection = CameraSettingState(),
                autoAreaAdjustment = CameraSettingState(),
                mtu = transport.currentMtu(id),
                failure = null,
                connectionGeneration = generation,
                bleShutter = BleShutterState(connectionGeneration = generation),
            )
        }
        _events.tryEmit(OrchestratorEvent.DeviceConnected(id))

        startDiscoveryAndHandshake(id, generation)
    }

    /** Clears failure state on explicit user disconnect, even when no GATT handle was active. */
    fun onManualDisconnect(identifier: String) {
        val id = identifier.uppercase()
        registry.clearFailure(id)
        registry.updateIfPresent(id) { it.copy(failure = null) }
    }

    /** Retries service discovery and handshake on an already-connected handle that ended in [BleSessionPhase.Error]. */
    fun retryDiscoveryAndHandshake(identifier: String) {
        val id = identifier.uppercase()
        if (registry.get(id)?.phase != BleSessionPhase.Error || !transport.isConnected(id)) return
        registry.clearFailure(id)
        registry.updateIfPresent(id) {
            it.copy(
                phase = BleSessionPhase.Connected,
                pairingRetryCount = 0,
                hasRetriedConfigRead = false,
                failure = null,
            )
        }
        startDiscoveryAndHandshake(id, registry.currentGeneration(id))
    }

    private fun startDiscoveryAndHandshake(id: String, generation: Long) {
        statusSubscriptionRetries.remove(id)?.cancel()
        val round = handshakes.begin(id, generation)
        registry.updateIfPresent(id) { it.copy(phase = BleSessionPhase.DiscoveringServices) }
        scope.launch { runDiscoveryAndHandshake(id, round) }
    }

    /**
     * One discovery round and, when it succeeds, the handshake that follows it.
     *
     * The round is kept as an identity. A later connection event on the same handle starts a
     * newer round while this one may still wait for its discovery; the old round's line is
     * sealed as cancelled the moment the newer round begins. When the answer, the failure or
     * the timeout of the old discovery arrives, nothing is written on its behalf — neither the
     * session's phase or failure, nor a handshake start — because all of it would land on the
     * round that replaced it. Every outcome below therefore goes to the device's current round
     * alone; a disconnect or a shutdown retires the round the same way.
     */
    private suspend fun runDiscoveryAndHandshake(id: String, round: HandshakeRound) {
        if (!isCurrentRound(id, round)) return
        // The operation carries its round from the moment it is queued: if a newer round begins
        // while it waits, the queue drops it before the transport sees it, so it can neither be
        // reported as the new round's discovery nor count as its retry.
        when (val discovery = queue.execute(id, BleOperation.DiscoverServices, round)) {
            is BleOperationResult.Success -> {
                if (!isCurrentRound(id, round)) return
                handshakes.onServicesDiscovered(id) { uuid -> transport.hasCharacteristic(id, uuid) }
                runHandshake(id, round)
            }
            is BleOperationResult.Cancelled -> Unit // the lane was torn down meanwhile
            else -> {
                if (!isCurrentRound(id, round)) return
                val timedOut = discovery is BleOperationResult.Timeout
                if (timedOut) log.e { "Service discovery timed out for $id" } else log.e { "Service discovery failed for $id" }
                val failure = BleFailure(
                    if (timedOut) BleFailureReason.Timeout else BleFailureReason.GattFailure,
                    BleFailureStage.DiscoverServices,
                )
                registry.recordFailure(id, failure)
                registry.updateIfPresent(id) { it.copy(phase = BleSessionPhase.Error, failure = failure) }
                handshakes.finish(id, BleHandshakeEnd.error, failure)
            }
        }
    }

    private suspend fun runHandshake(id: String, round: HandshakeRound) {
        while (isCurrentRound(id, round)) {
            port.setRemoteFeatureActive(id, false)
            subscribeToCameraStatus(id, round)
            if (!isCurrentRound(id, round)) return
            val result = sessionCoordinator.configureGps(id) { phase, operation ->
                if (!isCurrentRound(id, round)) return@configureGps BleOperationResult.Cancelled
                registry.updateIfPresent(id) { it.copy(phase = phase) }
                if (operation is BleOperation.Read) {
                    readGpsConfig(id, round, operation)
                } else {
                    queue.executeRequired(id, operation, round)
                }
            }
            if (!isCurrentRound(id, round)) return

            when (result) {
                is BleOperationResult.Success -> {
                    if (port.hasCharacteristic(id, SonyBluetoothConstants.TIME_SYNC_CHARACTERISTIC_UUID)) {
                        registry.updateIfPresent(id) { it.copy(phase = BleSessionPhase.SyncingTime) }
                        timeSync.synchronize(id) { scope.launch { handleHandshakeComplete(id, round) } }
                    } else {
                        handleHandshakeComplete(id, round)
                    }
                    return
                }
                BleOperationResult.Failure(BleOperationStatus.AuthError) -> {
                    // DD30/DD31 auth failures retry setup (including DD21) on the answered handle.
                    val retryDelay = nextAuthRetryDelay(id, round) ?: return
                    delay(retryDelay.milliseconds)
                    if (!isCurrentRound(id, round)) return
                    statusSubscriptionRetries.remove(id)?.cancel()
                }
                else -> {
                    failRequiredSetup(id, round, result)
                    return
                }
            }
        }
    }

    private suspend fun readGpsConfig(id: String, round: HandshakeRound, operation: BleOperation.Read): BleOperationResult {
        while (isCurrentRound(id, round)) {
            val result = queue.executeRequired(id, operation, round)
            if (!isCurrentRound(id, round)) return BleOperationResult.Cancelled
            when (result) {
                BleOperationResult.Failure(BleOperationStatus.AuthError) -> {
                    val retryDelay = nextAuthRetryDelay(id, round) ?: return BleOperationResult.Cancelled
                    delay(retryDelay.milliseconds)
                }
                BleOperationResult.Failure(BleOperationStatus.Failure) -> {
                    if (registry.get(id)?.hasRetriedConfigRead != false) return result
                    log.w { "Config read failed for $id, retrying once" }
                    registry.updateIfPresent(id) { it.copy(hasRetriedConfigRead = true) }
                }
                else -> return result
            }
        }
        return BleOperationResult.Cancelled
    }

    private suspend fun subscribeToCameraStatus(id: String, round: HandshakeRound) {
        val uuid = SonyBluetoothConstants.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA
        if (port.hasCharacteristic(id, uuid)) {
            // Let the advisory operation drain before starting a required step's deadline.
            queue.execute(id, BleOperation.Subscribe(uuid, enable = true), round)
        }
    }

    private fun handleStatusSubscription(event: BleTransportEvent.SubscriptionChanged, round: HandshakeRound) {
        val id = event.identifier.uppercase()
        when (event.status) {
            BleOperationStatus.AuthError -> {
                statusSubscriptionRetries.remove(id)?.cancel()
                val retryDelay = nextAuthRetryDelay(id, round) ?: return
                val job = scope.launch(start = CoroutineStart.LAZY) {
                    delay(retryDelay.milliseconds)
                    statusSubscriptionRetries.remove(id)
                    if (isCurrentRound(id, round) && transport.isConnected(id)) {
                        queue.enqueue(id, BleOperation.Subscribe(event.characteristicUuid, enable = true), round)
                    }
                }
                statusSubscriptionRetries[id] = job
                job.start()
            }
            BleOperationStatus.Failure -> log.w { "Camera location status subscription failed for $id" }
            BleOperationStatus.Success -> Unit
        }
    }

    private fun isCurrentRound(identifier: String, round: HandshakeRound): Boolean =
        registry.currentGeneration(identifier) == round.generation && handshakes.isCurrent(identifier, round)

    /** Counts auth retries across DD01 and the required steps, with the existing per-round limit. */
    private fun nextAuthRetryDelay(id: String, round: HandshakeRound): Long? {
        val attempts = (registry.get(id)?.pairingRetryCount ?: return null) + 1
        if (attempts > pairingPolicy.maxRetries) {
            log.e { "Pairing retries exhausted for $id" }
            failHandshake(id, round, BleFailureReason.AuthenticationFailed)
            _events.tryEmit(OrchestratorEvent.PairingFailed(id))
            return null
        }
        log.w { "Auth error for $id, retry $attempts/${pairingPolicy.maxRetries}" }
        registry.updateIfPresent(id) { it.copy(pairingRetryCount = attempts) }
        return if (attempts == 1) pairingPolicy.firstRetryDelayMs else pairingPolicy.retryDelayMs
    }

    private fun failRequiredSetup(id: String, round: HandshakeRound, result: BleOperationResult) {
        val timeout = result == BleOperationResult.Timeout
        val handleRetired = timeout && !transport.isConnected(id)
        log.w { "Required GPS setup failed in ${registry.get(id)?.phase}: ${result.summaryLabel()}" }
        failHandshake(id, round, if (timeout) BleFailureReason.Timeout else BleFailureReason.GattFailure)
        if (handleRetired) {
            val wasConnected = id in _connectedDevices.value
            _connectedDevices.value = _connectedDevices.value - id
            if (wasConnected) scope.launch(start = CoroutineStart.UNDISPATCHED) { _linkLosses.emit(id) }
            sessionCoordinator.clearSession(id)
            locationManager.updateTracking()
            locationWriteEpochs.remove(id)
            liveStatus.onSessionEnded(id)
            _events.tryEmit(OrchestratorEvent.DeviceDisconnected(id))
        }
    }

    private fun failHandshake(id: String, round: HandshakeRound, reason: BleFailureReason) {
        if (!isCurrentRound(id, round)) return
        statusSubscriptionRetries.remove(id)?.cancel()
        val failure = BleFailure(reason, BleFailureStage.Handshake)
        handshakes.finish(id, BleHandshakeEnd.error, failure)
        registry.recordFailure(id, failure)
        registry.updateIfPresent(id) { it.copy(phase = BleSessionPhase.Error, failure = failure) }
    }

    private suspend fun handleHandshakeComplete(id: String, round: HandshakeRound) {
        if (!isCurrentRound(id, round)) return
        val remainConnected = shouldRemainConnected(id)
        if (!isCurrentRound(id, round)) return
        statusSubscriptionRetries.remove(id)?.cancel()
        if (!remainConnected) {
            log.i { "Device $id should not remain connected, skipping session start" }
            handshakes.finish(id, BleHandshakeEnd.cancelled)
            return
        }
        log.i { "Handshake complete for $id" }
        registry.updateIfPresent(id) { it.copy(phase = BleSessionPhase.Transmitting, pairingRetryCount = 0) }
        handshakes.finish(id, BleHandshakeEnd.ready)
        locationManager.onDeviceReady(id)
        timeSync.onDeviceReady(id)
        autoCorrection.refresh(id)

        _events.tryEmit(OrchestratorEvent.HandshakeCompleted(id))
    }

    /** Maps a non-manual GATT disconnect status code + prior phase into a [BleFailure], if any. */
    internal fun mapDisconnectFailure(statusCode: Int?, previousPhase: BleSessionPhase?): BleFailure? {
        if (statusCode == null || statusCode == 0) return null
        val stage = when (previousPhase) {
            null, BleSessionPhase.Disconnected, BleSessionPhase.Connecting, BleSessionPhase.Error -> BleFailureStage.Connect
            BleSessionPhase.Connected, BleSessionPhase.DiscoveringServices -> BleFailureStage.DiscoverServices
            else -> BleFailureStage.Handshake
        }
        val reason = when (statusCode) {
            SonyBluetoothConstants.ATT_ERROR_INSUFFICIENT_AUTHENTICATION,
            SonyBluetoothConstants.ATT_ERROR_INSUFFICIENT_ENCRYPTION -> BleFailureReason.AuthenticationFailed
            8 -> if (stage == BleFailureStage.Connect || stage == BleFailureStage.Handshake) BleFailureReason.Timeout else BleFailureReason.OutOfRange
            19 -> BleFailureReason.Unknown
            else -> BleFailureReason.GattFailure
        }
        return BleFailure(reason = reason, stage = stage, platformStatus = statusCode)
    }
}
