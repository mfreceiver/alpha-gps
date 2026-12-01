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
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationStatus
import com.sasch.cameragps.sharednew.bluetooth.transport.BlePeripheralTransport
import com.sasch.cameragps.sharednew.bluetooth.transport.BleTransportEvent
import com.sasch.cameragps.sharednew.bluetooth.transport.BleTransportRouting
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
    /** Monotonic clock of the attempt summaries; tests substitute virtual time. */
    attemptNowMs: () -> Long = ::attemptClockMs,
    /** Receives the one-line attempt summaries; the default logs each at INFO. */
    attemptSink: ((String) -> Unit)? = null,
) : CameraAutoCorrectionControls {
    private val log = logging()

    /**
     * One local summary line per handshake attempt and per Wi-Fi preparation, on a monotonic
     * clock; see [HandshakeAttempts]. The default sink logs each line at INFO.
     */
    private val attemptNowMs: () -> Long = attemptNowMs
    private val emitAttempt: (String) -> Unit = attemptSink ?: { line -> log.i { line } }
    private val handshakes = HandshakeAttempts(attemptNowMs, emitAttempt)
    /**
     * Per upper-cased address, the in-flight auth-error retry of each handshake step, keyed by
     * step. Steps retry independently: a camera can auth-fail its config read (DD21) and, while
     * that retry is still waiting, auth-fail a subscription (DD01). Keying by device alone would
     * let the newer step cancel the older step's pending retry and, once the newer step then
     * succeeds, leave the handshake with no step left to advance it.
     */
    private val authRetryJobs = mutableMapOf<String, MutableMap<String, Job>>()

    /** Cancels only [identifier]'s pending retry of [step], leaving other steps untouched. */
    private fun cancelAuthRetry(identifier: String, step: String) {
        authRetryJobs[identifier]?.remove(step)?.cancel()
    }

    /** Cancels every pending auth retry of [identifier]: a new round or a finished one. */
    private fun cancelAllAuthRetries(identifier: String) {
        authRetryJobs.remove(identifier)?.values?.forEach { it.cancel() }
    }

    /** The camera Wi-Fi preparation in flight on a device, and whether the user asked to end it. */
    private class WifiPreparation(val summary: WifiPreparationSummary, var userCancelled: Boolean = false)

    /** Per upper-cased address, for the duration of [prepareCameraWifi] only. */
    private val wifiPreparations = mutableMapOf<String, WifiPreparation>()

    val registry = CameraSessionRegistry()

    /** Per-camera live status (time correction, GPS write counters, signal, MTU, battery); read-only for UI. */
    val liveStatus = CameraLiveStatusHub(registry, scope, persistence = statusPersistence)

    private val rssiMonitor = RssiMonitor(transport, registry, scope, report = { id, rssi -> liveStatus.onRssi(id, rssi) })

    private val queue: BleOperationQueue =
        BleOperationQueue(transport, scope, onOperationFinished = { id, operation, result, token ->
            // Only the GATT outcome counts as "written"; queueing is counted separately.
            handshakes.onOperationFinished(operation, result, token)
            if (operation is BleOperation.Write && result !is BleOperationResult.Cancelled &&
                operation.characteristicUuid.equals(SonyBluetoothConstants.CHARACTERISTIC_UUID, true)
            ) liveStatus.onGpsWriteResult(id, result is BleOperationResult.Success)
        }, onOperationStarted = { id, operation, token ->
            handshakes.onOperationStarted(id, operation, token)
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
    private val handshakePort = QueuedBleGattPort(queue, transport, registry, handshakes::currentRound)
    private val sessionCoordinator = BleSessionCoordinator(
        handshakePort,
        remoteControl,
        synchronizeTime = { id, complete ->
            val round = handshakes.currentRound(id)
            timeSync.synchronize(id) {
                if (round != null && isCurrentRound(id, round)) complete()
            }
        },
        onPhaseChanged = ::handleHandshakePhase,
        onHandshakeComplete = { id ->
            val round = handshakes.currentRound(id)
            if (round != null) scope.launch { handleHandshakeComplete(id, round) }
        },
    )

    val locationManager = LocationTransmissionManager(
        source = locationSource,
        readySessions = registry::readyIdentifiers,
        configFor = sessionCoordinator::getLocationDataConfig,
        port = port,
        scope = scope,
        isTransmissionAllowed = isTransmissionAllowed,
        onPacketQueued = { id -> liveStatus.onGpsQueued(id) },
        onFixObserved = { fix -> liveStatus.onPhoneLocationFix(fix) },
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
                // Completion matching must run before any other routing so the
                // queue can release its lane for the next operation.
                val routing = queue.onTransportEvent(event)
                // A repeat of an answer the queue already accepted tells nothing new. Routing it
                // again would advance the handshake twice: the unsequenced DD30 success would
                // unlock GPS a second time.
                if (routing is BleTransportRouting.Duplicate) return@collect
                handleTransportEvent(event, routing as? BleTransportRouting.Matched)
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
     * connection overlay's Cancel). It is still cancelled like any other attempt; only its
     * summary then ends as `userCancelled` instead of `cancelled`. A request that finds no
     * preparation in flight — the attempt is elsewhere, or already over — is dropped at once,
     * so it can never colour a later preparation.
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
        cancelAllAuthRetries(id)
        handshakes.retire(id)
        autoCorrection.clear(id)
        timeSync.clear(id)
        queue.cancelOperations(id, "session cleared")
        sessionCoordinator.clearSession(id)
        registry.markBleDisconnected(id)
        locationManager.updateTracking()
        liveStatus.onSessionEnded(id)
    }

    fun shutdownAll(preserveFailures: Boolean = false) {
        authRetryJobs.values.forEach { steps -> steps.values.forEach { it.cancel() } }
        authRetryJobs.clear()
        handshakes.clear()
        autoCorrection.clearAll()
        timeSync.clearAll()
        sessionCoordinator.clearAllSessions()
        queue.shutdown("shutdown")
        locationManager.shutdown()
        rssiMonitor.shutdown()
        if (preserveFailures) registry.clearSessions() else registry.clear()
    }

    // ---- Transport event routing ----

    private fun handleTransportEvent(event: BleTransportEvent, matched: BleTransportRouting.Matched?) {
        val completedOperation = matched?.operation
        val round = matched?.binding as? HandshakeRound
        if (round != null && !isCurrentRound(event.identifier, round)) return
        when (event) {
            is BleTransportEvent.Connected -> handleConnected(event.identifier)

            is BleTransportEvent.Disconnected -> {
                log.i { "Device ${event.identifier} disconnected (status=${event.statusCode}, manual=${event.isManual})" }
                val id = event.identifier.uppercase()
                val previousPhase = registry.get(id)?.phase
                if (event.isManual) {
                    registry.clearFailure(id)
                } else {
                    mapDisconnectFailure(event.statusCode, previousPhase)?.let {
                        registry.recordFailure(id, it)
                    }
                }
                clearDevice(event.identifier)
                _events.tryEmit(OrchestratorEvent.DeviceDisconnected(id))
            }

            is BleTransportEvent.CharacteristicWritten -> {
                // These operations consume their own queue result, including failures.
                if (CameraAutoCorrectionSetting.fromUuid(event.characteristicUuid) != null) return
                if (event.characteristicUuid.equals(
                        SonyBluetoothConstants.TIME_SYNC_CHARACTERISTIC_UUID,
                        true
                    )
                ) return
                handleWritten(event, completedOperation, round)
            }

            is BleTransportEvent.CharacteristicRead -> {
                if (round != null && completedOperation is BleOperation.Read &&
                    event.characteristicUuid.equals(SonyBluetoothConstants.CHARACTERISTIC_READ_UUID, true)
                ) handleRead(event, round)
            }

            is BleTransportEvent.SubscriptionChanged -> {
                if (round != null && completedOperation is BleOperation.Subscribe) {
                    handleSubscriptionChanged(event, round)
                }
            }

            is BleTransportEvent.CharacteristicChanged -> handleCharacteristicChanged(event)

            is BleTransportEvent.ServicesDiscovered -> Unit // consumed by the queue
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
        cancelAllAuthRetries(id)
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
                sessionCoordinator.beginHandshake(id)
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

    private fun handleWritten(
        event: BleTransportEvent.CharacteristicWritten,
        completedOperation: BleOperation?,
        round: HandshakeRound?,
    ) {
        val id = event.identifier.uppercase()
        if (gpsSetupPhaseOf(event.characteristicUuid) != null) {
            if (round == null || !isAnsweredGpsSetupWrite(id, event.characteristicUuid, completedOperation)) return
            when (event.status) {
                BleOperationStatus.AuthError -> retryAfterAuthError(id, round, "write:${event.characteristicUuid}") {
                    // A setup-write retry restarts the whole handshake: drop the other steps'
                    // pending retries so they cannot fire into the restarted sequence.
                    cancelAllAuthRetries(id)
                    sessionCoordinator.beginHandshake(id)
                }

                BleOperationStatus.Failure -> sessionCoordinator.onGpsSetupWriteFailed(id)

                BleOperationStatus.Success -> sessionCoordinator.onCharacteristicWrite(id, event.characteristicUuid, true)
            }
        } else {
            sessionCoordinator.onCharacteristicWrite(id, event.characteristicUuid, event.status == BleOperationStatus.Success)
        }
    }

    /**
     * The phase in which the handshake wrote its own GPS setup command to [characteristicUuid],
     * or null when that characteristic is not one of its two setup steps.
     */
    private fun gpsSetupPhaseOf(characteristicUuid: String): BleSessionPhase? = when {
        characteristicUuid.equals(SonyBluetoothConstants.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND, true) ->
            BleSessionPhase.EnablingGps

        characteristicUuid.equals(SonyBluetoothConstants.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND, true) ->
            BleSessionPhase.LockingGps

        else -> null
    }

    /**
     * Whether a DD30/DD31 callback answers the handshake's own GPS setup write, i.e. the step the
     * session is waiting for, so only that answer may advance or end the handshake:
     * - [completed] is the queued operation the callback matched. A late duplicate or a write
     *   issued outside the queue completes nothing: a success must not schedule the next step
     *   again, a failure must not end the handshake.
     * - It carries `GPS_ENABLE_COMMAND`: DD30 is shared with the location-lock release
     *   command, which is not part of the handshake.
     * - The session phase is the one that wrote it (EnablingGps for DD30, LockingGps for
     *   DD31), so a callback that arrives after the handshake moved on is ignored.
     */
    private fun isAnsweredGpsSetupWrite(id: String, characteristicUuid: String, completed: BleOperation?): Boolean {
        val write = completed as? BleOperation.Write ?: return false
        if (!write.value.contentEquals(SonyBluetoothConstants.GPS_ENABLE_COMMAND)) return false
        val expectedPhase = gpsSetupPhaseOf(characteristicUuid) ?: return false
        return registry.get(id)?.phase == expectedPhase
    }

    private fun handleRead(event: BleTransportEvent.CharacteristicRead, round: HandshakeRound) {
        val id = event.identifier.uppercase()
        val session = registry.get(id) ?: return
        if (session.phase != BleSessionPhase.ReadingConfig) return
        when (event.status) {
            BleOperationStatus.AuthError -> retryAfterAuthError(id, round, "read:${event.characteristicUuid}") {
                handshakePort.readCharacteristic(id, event.characteristicUuid)
            }

            BleOperationStatus.Failure -> {
                if (!session.hasRetriedConfigRead) {
                    log.w { "Config read failed for $id, retrying once" }
                    registry.updateIfPresent(id) { it.copy(hasRetriedConfigRead = true) }
                    handshakePort.readCharacteristic(id, event.characteristicUuid)
                } else {
                    sessionCoordinator.onCharacteristicRead(id, event.value, false)
                }
            }

            BleOperationStatus.Success -> sessionCoordinator.onCharacteristicRead(id, event.value, true)
        }
    }

    private fun handleSubscriptionChanged(event: BleTransportEvent.SubscriptionChanged, round: HandshakeRound) {
        val id = event.identifier.uppercase()
        when (event.status) {
            BleOperationStatus.AuthError -> retryAfterAuthError(id, round, "subscribe:${event.characteristicUuid}") {
                handshakePort.subscribeToNotifications(id, event.characteristicUuid)
            }

            BleOperationStatus.Failure ->
                log.w { "Subscription change failed for $id (${event.characteristicUuid})" }

            BleOperationStatus.Success -> Unit
        }
    }

    private fun isCurrentRound(identifier: String, round: HandshakeRound): Boolean =
        registry.currentGeneration(identifier) == round.generation && handshakes.isCurrent(identifier, round)

    private fun retryAfterAuthError(identifier: String, round: HandshakeRound, step: String, retry: () -> Unit) {
        if (!isCurrentRound(identifier, round)) return
        val session = registry.get(identifier) ?: return
        // This count belongs to the discovery round, including every handshake restart on it.
        val attempts = session.pairingRetryCount + 1
        // Only the same step replaces its own retry; another step's pending retry keeps running.
        cancelAuthRetry(identifier, step)
        if (attempts > pairingPolicy.maxRetries) {
            log.e { "Pairing retries exhausted for $identifier" }
            cancelAllAuthRetries(identifier)
            val failure = BleFailure(BleFailureReason.AuthenticationFailed, BleFailureStage.Handshake)
            registry.recordFailure(identifier, failure)
            registry.updateIfPresent(identifier) { it.copy(phase = BleSessionPhase.Error, failure = failure) }
            handshakes.finish(identifier, BleHandshakeEnd.error, failure)
            _events.tryEmit(OrchestratorEvent.PairingFailed(identifier))
            return
        }
        log.w { "Auth error for $identifier, retry $attempts/${pairingPolicy.maxRetries}" }
        registry.updateIfPresent(identifier) { it.copy(pairingRetryCount = attempts) }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val delayMs = if (attempts == 1) pairingPolicy.firstRetryDelayMs else pairingPolicy.retryDelayMs
            if (delayMs > 0) delay(delayMs.milliseconds)
            authRetryJobs[identifier]?.remove(step)
            if (isCurrentRound(identifier, round) && transport.isConnected(identifier)) retry()
        }
        authRetryJobs.getOrPut(identifier) { mutableMapOf() }[step] = job
        job.start()
    }

    private fun handleHandshakePhase(id: String, phase: BleSessionPhase) {
        if (phase == BleSessionPhase.Error) {
            cancelAllAuthRetries(id)
            val failure = BleFailure(BleFailureReason.GattFailure, BleFailureStage.Handshake)
            registry.recordFailure(id, failure)
            registry.updateIfPresent(id) { it.copy(phase = phase, failure = failure) }
            handshakes.finish(id, BleHandshakeEnd.error, failure)
        } else {
            // Publish the next phase before its operation can produce a callback.
            registry.updateIfPresent(id) { it.copy(phase = phase) }
        }
    }

    private suspend fun handleHandshakeComplete(id: String, round: HandshakeRound) {
        if (!isCurrentRound(id, round)) return
        val remainConnected = shouldRemainConnected(id)
        if (!isCurrentRound(id, round)) return
        cancelAllAuthRetries(id)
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
