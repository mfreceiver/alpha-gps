package com.saschl.cameragps.service.coordinator

import com.sasch.cameragps.sharednew.bluetooth.BleFailure
import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import com.sasch.cameragps.sharednew.bluetooth.session.OrchestratorEvent
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.database.devices.CameraDeviceDAO
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionAcceptance
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionOutcome
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionReceipt
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionRejection
import com.saschl.cameragps.ui.device.AssociatedPairingResult
import com.saschl.cameragps.ui.pairing.PairingBondState
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

internal enum class DeviceConnectionSource {
    Connect, Disconnect, Photo, Pairing, Presence, PresenceLost, Resume, Boot, KeepActive, Legacy,
}

/** A stamped absent row is distinct from a request that has not read Room yet. */
private const val NO_DEVICE_INTENT_VERSION = -1L

internal data class DeviceConnectionRequest(
    val address: String,
    val associationId: Int,
    val source: DeviceConnectionSource,
    val id: String = UUID.randomUUID().toString(),
    val intentVersion: Long? = null,
) {
    val pairingOwner: String get() = "$associationId/$id"
}

/** Main-confined, app-scoped decision point for connection requests and user intent commits. */
internal class DeviceConnectionRequests(
    private val devices: CameraDeviceDAO,
    private val associations: () -> Map<String, Int>,
    private val bondState: (String) -> PairingBondState,
    private val appEnabled: () -> Boolean,
    private val linkEpoch: (String) -> Long = { 0L },
    private val linkUp: (String) -> Boolean = { true },
) {
    private val intentLocks = mutableMapOf<String, Mutex>()
    private val deliveries = mutableMapOf<String, Attempt>()
    private val running = mutableMapOf<String, Attempt>()
    private val linkAssociations = mutableMapOf<String, Int>()

    private class Attempt(val owner: DeviceConnectionRequest, val deliveredLinkEpoch: Long? = null) {
        val outcome = CompletableDeferred<DeviceConnectionOutcome>()
        // A service start that was already queued may discover another start opened the link first.
        val joined = mutableListOf<Attempt>()
        var observer: Job? = null
    }

    /** Runs after authorizing a request against Room and the association, on the same dispatcher. */
    fun deliver(
        request: DeviceConnectionRequest,
        start: (DeviceConnectionRequest) -> BleFailureReason?,
    ): DeviceConnectionReceipt {
        if (request.source == DeviceConnectionSource.Disconnect) {
            retireAssociation(request.address, request.associationId)
        } else {
            joinConnection(request)?.let { return it }
        }
        val epoch = when (request.source) {
            DeviceConnectionSource.Connect, DeviceConnectionSource.Photo -> linkEpoch(request.address)
            else -> null
        }
        val attempt = Attempt(request, epoch)
        deliveries[request.id] = attempt
        val failure = try {
            start(request)
        } catch (e: RuntimeException) {
            finishDelivery(request, DeviceConnectionOutcome.Cancelled)
            throw e
        }
        if (failure != null) {
            finishDelivery(request, DeviceConnectionOutcome.Failed(failure))
            return DeviceConnectionReceipt.Rejected(request.id, DeviceConnectionRejection.Unavailable(failure))
        }
        return accepted(request, attempt, DeviceConnectionAcceptance.NewAttempt)
    }

    fun joinConnection(request: DeviceConnectionRequest): DeviceConnectionReceipt.Accepted? {
        val attempt = running[request.address]?.takeIf { it.owner.sameAssociation(request) }
            ?: deliveries.values.firstOrNull {
                it.owner.source != DeviceConnectionSource.Disconnect && it.owner.sameAssociation(request) &&
                    (request.intentVersion == null || request.intentVersion == it.owner.intentVersion)
            } ?: return null
        return accepted(request, attempt, DeviceConnectionAcceptance.JoinedAttempt)
    }

    fun readyConnection(request: DeviceConnectionRequest): DeviceConnectionReceipt? =
        if (linkAssociations[request.address] == request.associationId) {
            DeviceConnectionReceipt.Accepted(
                request.id, DeviceConnectionAcceptance.JoinedAttempt,
                CompletableDeferred(DeviceConnectionOutcome.Connected),
            )
        } else null

    private fun accepted(
        request: DeviceConnectionRequest,
        attempt: Attempt,
        acceptance: DeviceConnectionAcceptance,
    ) = DeviceConnectionReceipt.Accepted(request.id, acceptance, attempt.outcome)

    fun finishDelivery(request: DeviceConnectionRequest?, outcome: DeviceConnectionOutcome) {
        if (request == null) return
        val attempt = deliveries[request.id]?.takeIf { it.owner.sameAssociation(request) }
        if (attempt != null) {
            deliveries.remove(request.id)
            finish(attempt, outcome)
        } else {
            Timber.d("Ignoring a settled or untracked connection delivery")
        }
    }

    /** Wire the receipt to the actual service attempt once the command passes its startId guard. */
    fun serviceConnect(
        request: DeviceConnectionRequest,
        reuseHandle: Boolean,
        start: () -> BleFailureReason?,
        watch: (String) -> ((DeviceConnectionOutcome) -> Unit) -> Job?,
    ): BleFailureReason? {
        val delivery = deliveries.remove(request.id)
        val previous = running[request.address]
        val previousAssociation = linkAssociations[request.address]
        if (reuseHandle && previousAssociation != null && previousAssociation != request.associationId) {
            // The service may reuse a parked handle. Its terminal still belongs to the association
            // that opened it, so a replacement association cannot use it to enter Photos.
            previous?.let { finish(it, DeviceConnectionOutcome.Cancelled) }
            delivery?.let { finish(it, DeviceConnectionOutcome.Cancelled) }
            return start()
        }
        val attempt = if (previous != null && previous.owner.sameAssociation(request) && reuseHandle) {
            delivery?.let(previous.joined::add)
            previous
        } else {
            previous?.let { finish(it, DeviceConnectionOutcome.Cancelled) }
            (delivery ?: Attempt(request)).also { running[request.address] = it }
        }
        val observe = if (attempt.observer == null) watch(request.address) else null
        val observedEpoch = delivery?.deliveredLinkEpoch?.let {
            // A fresh handle starts its own wait, even if a prior link was lost while queued.
            if (reuseHandle) it else linkEpoch(request.address)
        }
        val failure = try {
            start()
        } catch (e: RuntimeException) {
            finish(attempt, when (e) {
                is CancellationException -> DeviceConnectionOutcome.Cancelled
                is SecurityException -> DeviceConnectionOutcome.Failed(BleFailureReason.PermissionMissing)
                else -> DeviceConnectionOutcome.Failed(BleFailureReason.GattFailure)
            })
            throw e
        }
        if (failure != null) {
            finish(attempt, DeviceConnectionOutcome.Failed(failure))
        } else {
            linkAssociations[request.address] = request.associationId
            if (delivery != null && !delivery.outcome.isCompleted && observedEpoch != null &&
                linkEpoch(request.address) != observedEpoch && !linkUp(request.address)
            ) {
                // The disconnect event may already be gone. A reused attempt keeps its own observer.
                if (attempt !== delivery) attempt.joined.remove(delivery)
                finish(delivery, DeviceConnectionOutcome.Failed(BleFailureReason.OutOfRange))
            }
            if (!attempt.outcome.isCompleted && observe != null) {
                attempt.observer = observe { finish(attempt, it) }
            }
        }
        return failure
    }

    /** A retired handle may already have reported its disconnect before this wait began. */
    fun linkRetired(address: String) {
        running[address.uppercase()]?.let { finish(it, DeviceConnectionOutcome.Cancelled) }
    }

    /** Removing an association, or committing Disconnect, retires only that owner's receipts. */
    fun retireAssociation(address: String, associationId: Int) {
        val id = address.uppercase()
        running[id]?.takeIf { it.owner.associationId == associationId }?.let {
            finish(it, DeviceConnectionOutcome.Cancelled)
        }
        deliveries.values.filter { it.owner.address == id && it.owner.associationId == associationId }
            .forEach { finishDelivery(it.owner, DeviceConnectionOutcome.Cancelled) }
    }

    private fun finish(attempt: Attempt, outcome: DeviceConnectionOutcome) {
        if (attempt.outcome.isCompleted) {
            Timber.d("Ignoring a duplicate connection terminal")
            return
        }
        val result = if (isAssociated(attempt.owner)) outcome else DeviceConnectionOutcome.Cancelled
        if (running[attempt.owner.address] === attempt) running.remove(attempt.owner.address)
        attempt.outcome.complete(result)
        attempt.joined.forEach { finish(it, result) }
        attempt.observer?.cancel()
    }

    private fun DeviceConnectionRequest.sameAssociation(other: DeviceConnectionRequest) =
        address == other.address && associationId == other.associationId

    fun snapshotAssociations(): Map<String, Int> = try {
        associations()
    } catch (e: RuntimeException) {
        Timber.w(e, "Could not read camera associations")
        emptyMap()
    }

    fun request(
        address: String,
        source: DeviceConnectionSource,
        expectedAssociation: Int? = null,
        requestId: String = UUID.randomUUID().toString(),
    ): DeviceConnectionRequest? {
        val normalized = address.uppercase()
        val associationId = snapshotAssociations()[normalized] ?: return null
        if (expectedAssociation != null && expectedAssociation != associationId) return null
        return DeviceConnectionRequest(normalized, associationId, source, id = requestId)
    }

    fun isAssociated(request: DeviceConnectionRequest): Boolean =
        snapshotAssociations()[request.address] == request.associationId

    fun canObserve(request: DeviceConnectionRequest): Boolean =
        isAssociated(request) && bondState(request.address) == PairingBondState.Bonded

    private fun isAllowedByAppSwitch(request: DeviceConnectionRequest): Boolean =
        request.source == DeviceConnectionSource.Connect || request.source == DeviceConnectionSource.Photo || appEnabled()

    suspend fun submit(
        request: DeviceConnectionRequest,
        current: () -> Boolean = { true },
        onFailure: (BleFailureReason) -> Unit = {},
        onRejected: (DeviceConnectionRejection) -> Unit = {},
        start: (DeviceConnectionRequest) -> Boolean,
    ): Boolean {
        if (!current() || !isAllowedByAppSwitch(request) || !isAssociated(request)) {
            onRejected(DeviceConnectionRejection.AssociationChanged)
            return false
        }
        // Let a user intent commit while the first read is in flight. Under the intent lock,
        // re-read before dispatch so a detached snapshot cannot authorize a platform effect.
        val initial = devices.findDevice(request.address)
        if (!request.permits(initial)) {
            onRejected(request.rejectionFor(initial))
            return false
        }
        return intentLock(request).withLock {
            val row = devices.findDevice(request.address)
            currentCoroutineContext().ensureActive()
            if (!current() || !isAllowedByAppSwitch(request) || !isAssociated(request) ||
                row?.intentVersion != initial?.intentVersion || !request.permits(row)
            ) {
                Timber.d("Connection request %s from %s no longer eligible", request.id, request.source)
                onRejected(if (current() && isAssociated(request)) request.rejectionFor(row)
                    else DeviceConnectionRejection.AssociationChanged)
                return@withLock false
            }
            val failure = bondFailure(request.address)
            if (failure != null) {
                onFailure(failure)
                onRejected(DeviceConnectionRejection.Unavailable(failure))
                return@withLock false
            }
            start(request.copy(intentVersion = row?.intentVersion ?: NO_DEVICE_INTENT_VERSION))
        }
    }

    suspend fun finishPairing(
        request: DeviceConnectionRequest,
        name: String,
        observe: () -> AssociatedPairingResult,
    ): AssociatedPairingResult {
        val existingResult = intentLock(request).withLock {
            val row = devices.findDevice(request.address)
            currentCoroutineContext().ensureActive()
            row?.let { observePairing(request, it, observe) }
        }
        if (existingResult != null) return existingResult
        if (!canObserve(request)) {
            return AssociatedPairingResult.AssociationChanged
        }
        val placeholder = CameraDevice(
            mac = request.address,
            deviceName = name,
            deviceEnabled = false,
            pairingIntentOwner = request.pairingOwner,
        )
        devices.insertDevice(placeholder)
        currentCoroutineContext().ensureActive()
        if (!canObserve(request)) {
            // Nothing was enabled for this placeholder; drop its owner so a later pairing with the
            // same camera is not treated as a handoff that was skipped.
            devices.clearDisabledPlaceholder(request.address, request.pairingOwner)
            return AssociatedPairingResult.AssociationChanged
        }

        val enabled = devices.enablePlaceholder(
            request.address, name, placeholder.intentVersion, request.pairingOwner,
        )
        if (enabled == 0) {
            val row = devices.findDevice(request.address)
            currentCoroutineContext().ensureActive()
            if (!canObserve(request)) return AssociatedPairingResult.AssociationChanged
            return if (request.permits(row)) {
                // A user Connect already took ownership and handles observation.
                AssociatedPairingResult.Observing
            } else {
                AssociatedPairingResult.Skipped
            }
        }
        val enabledVersion = placeholder.intentVersion + 1
        return intentLock(request).withLock {
            val row = devices.findDevice(request.address)
            currentCoroutineContext().ensureActive()
            if (!canObserve(request)) {
                devices.withdrawPlaceholder(request.address, enabledVersion, request.pairingOwner)
                return@withLock AssociatedPairingResult.AssociationChanged
            }
            if (row?.intentVersion != enabledVersion || row.pairingIntentOwner != request.pairingOwner) {
                return@withLock if (request.permits(row)) AssociatedPairingResult.Observing
                else AssociatedPairingResult.Skipped
            }
            if (appEnabled()) observe() else AssociatedPairingResult.AppDisabled
        }
    }

    private fun observePairing(
        request: DeviceConnectionRequest,
        row: CameraDevice,
        observe: () -> AssociatedPairingResult,
    ): AssociatedPairingResult = when {
        !canObserve(request) ->
            AssociatedPairingResult.AssociationChanged
        !request.permits(row) -> AssociatedPairingResult.Skipped
        !appEnabled() -> AssociatedPairingResult.AppDisabled
        else -> observe()
    }

    private fun bondFailure(address: String): BleFailureReason? = when (bondState(address)) {
        PairingBondState.Bonded -> null
        PairingBondState.BluetoothOff -> BleFailureReason.BluetoothOff
        PairingBondState.PermissionMissing -> BleFailureReason.PermissionMissing
        PairingBondState.Unbonded, PairingBondState.Bonding -> BleFailureReason.BondLost
        PairingBondState.Unavailable -> BleFailureReason.GattFailure
    }

    /** The caller supplies the observation and service delivery as a single main-thread effect. */
    suspend fun commitUserIntent(
        request: DeviceConnectionRequest,
        enabled: Boolean,
        onFailure: (BleFailureReason) -> Unit = {},
        onCommitted: (DeviceConnectionRequest) -> Unit = {},
    ): Boolean = intentLock(request).withLock {
        fun mayCommit(): Boolean {
            if (!isAssociated(request)) return false
            val failure = if (enabled) bondFailure(request.address) else null
            failure?.let(onFailure)
            return failure == null
        }
        if (!mayCommit()) return@withLock false
        devices.insertDevice(
            CameraDevice(
                mac = request.address,
                deviceEnabled = false,
                intentVersion = if (enabled) 0 else 1,
            ),
        )
        currentCoroutineContext().ensureActive()
        if (!mayCommit()) return@withLock false
        devices.setDeviceEnabled(request.address, enabled)
        val row = devices.findDevice(request.address) ?: return@withLock false
        currentCoroutineContext().ensureActive()
        if (!isAssociated(request) || row.deviceEnabled != enabled) return@withLock false
        onCommitted(request.copy(intentVersion = row.intentVersion))
        true
    }

    /** A manual disconnect can finish after Wi-Fi teardown only if it still owns the intent. */
    suspend fun disconnectIfCurrent(
        request: DeviceConnectionRequest,
        current: () -> Boolean,
        disconnect: () -> Boolean,
    ): Boolean = intentLock(request).withLock {
        val row = devices.findDevice(request.address)
        currentCoroutineContext().ensureActive()
        if (!current() || !isAssociated(request) || row?.deviceEnabled != false ||
            (request.intentVersion != null && request.intentVersion != row.intentVersion)
        ) return@withLock false
        disconnect()
    }

    /** Publishes completion only after the guarded close has returned. An absent handle is already closed. */
    suspend fun finishDisconnect(
        request: DeviceConnectionRequest,
        current: () -> Boolean,
        close: () -> Boolean,
    ): Boolean {
        var outcome: DeviceConnectionOutcome = DeviceConnectionOutcome.Cancelled
        try {
            return disconnectIfCurrent(request, current) {
                outcome = DeviceConnectionOutcome.Failed(BleFailureReason.GattFailure)
                close().also { outcome = DeviceConnectionOutcome.Disconnected }
            }
        } finally {
            finishDelivery(request, outcome)
        }
    }

    private fun DeviceConnectionRequest.rejectionFor(row: CameraDevice?): DeviceConnectionRejection =
        if (source == DeviceConnectionSource.Photo && row?.deviceEnabled != true) DeviceConnectionRejection.NeedsConnect
        else DeviceConnectionRejection.AssociationChanged

    private fun DeviceConnectionRequest.permits(row: CameraDevice?): Boolean {
        if (intentVersion != null && intentVersion != (row?.intentVersion ?: NO_DEVICE_INTENT_VERSION)) return false
        if (row == null) return source == DeviceConnectionSource.Presence || source == DeviceConnectionSource.Legacy
        if (!row.deviceEnabled) return false
        val owner = row.pairingIntentOwner ?: return true
        return owner.substringBefore('/').toIntOrNull() == associationId
    }

    private fun intentLock(request: DeviceConnectionRequest): Mutex =
        intentLocks.getOrPut(request.address) { Mutex() }
}

/** Capture the preceding failure before dispatch so a synchronous discovery failure still belongs to this attempt. */
internal fun watchDeviceConnection(
    scope: CoroutineScope,
    registry: CameraSessionRegistry,
    events: Flow<OrchestratorEvent>,
    address: String,
): ((DeviceConnectionOutcome) -> Unit) -> Job {
    val previousFailure = registry.failures.value[address]
    return { complete ->
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var delivered = false
            try {
                // Readiness is observed as session state inside awaitConnectionSignal: the shared
                // event stream drops events while nobody collects, so success must never depend on
                // catching HandshakeCompleted.
                val outcome = awaitConnectionSignal(registry, events, address, previousFailure)
                delivered = true
                complete(outcome)
            } finally {
                if (!delivered) complete(DeviceConnectionOutcome.Cancelled)
            }
        }
    }
}

private suspend fun awaitConnectionSignal(
    registry: CameraSessionRegistry,
    events: Flow<OrchestratorEvent>,
    address: String,
    previousFailure: BleFailure?,
): DeviceConnectionOutcome = coroutineScope {
    val terminal = CompletableDeferred<DeviceConnectionOutcome>()
    val readyObserver = launch(start = CoroutineStart.UNDISPATCHED) {
        registry.sessions.first { it[address]?.isLocationReady == true }
        terminal.complete(DeviceConnectionOutcome.Connected)
    }
    val failureObserver = launch(start = CoroutineStart.UNDISPATCHED) {
        val failures = registry.failures.first { current ->
            current[address]?.let { it !== previousFailure } == true
        }
        terminal.complete(DeviceConnectionOutcome.Failed(failures.getValue(address).reason))
    }
    val linkObserver = launch(start = CoroutineStart.UNDISPATCHED) {
        val event = events.first {
            when (it) {
                is OrchestratorEvent.HandshakeCompleted -> it.identifier == address
                is OrchestratorEvent.DeviceDisconnected -> it.identifier == address
                else -> false
            }
        }
        val failure = registry.failures.value[address]
        val outcome = when {
            event is OrchestratorEvent.HandshakeCompleted -> DeviceConnectionOutcome.Connected
            failure != null && failure !== previousFailure -> DeviceConnectionOutcome.Failed(failure.reason)
            else -> DeviceConnectionOutcome.Cancelled
        }
        terminal.complete(outcome)
    }
    try {
        terminal.await()
    } finally {
        readyObserver.cancel()
        failureObserver.cancel()
        linkObserver.cancel()
    }
}
