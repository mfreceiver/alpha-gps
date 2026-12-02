package com.saschl.cameragps.service.coordinator

import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.database.devices.CameraDeviceDAO
import com.saschl.cameragps.ui.device.AssociatedPairingResult
import com.saschl.cameragps.ui.pairing.PairingBondState
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
) {
    private val intentLocks = mutableMapOf<String, Mutex>()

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
    ): DeviceConnectionRequest? {
        val normalized = address.uppercase()
        val associationId = snapshotAssociations()[normalized] ?: return null
        if (expectedAssociation != null && expectedAssociation != associationId) return null
        return DeviceConnectionRequest(normalized, associationId, source)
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
        start: (DeviceConnectionRequest) -> Boolean,
    ): Boolean {
        if (!current() || !isAllowedByAppSwitch(request) || !isAssociated(request)) return false
        // Let a user intent commit while the first read is in flight. Under the intent lock,
        // re-read before dispatch so a detached snapshot cannot authorize a platform effect.
        val initial = devices.findDevice(request.address)
        if (!request.permits(initial)) return false
        return intentLock(request).withLock {
            val row = devices.findDevice(request.address)
            currentCoroutineContext().ensureActive()
            if (!current() || !isAllowedByAppSwitch(request) || !isAssociated(request) ||
                row?.intentVersion != initial?.intentVersion || !request.permits(row)
            ) {
                Timber.d("Connection request %s from %s no longer eligible", request.id, request.source)
                return@withLock false
            }
            val failure = when (bondState(request.address)) {
                PairingBondState.Bonded -> null
                PairingBondState.BluetoothOff -> BleFailureReason.BluetoothOff
                PairingBondState.PermissionMissing -> BleFailureReason.PermissionMissing
                PairingBondState.Unbonded, PairingBondState.Bonding -> BleFailureReason.BondLost
                PairingBondState.Unavailable -> BleFailureReason.GattFailure
            }
            if (failure != null) {
                onFailure(failure)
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

    /** The caller supplies the observation and service delivery as a single main-thread effect. */
    suspend fun commitUserIntent(
        request: DeviceConnectionRequest,
        enabled: Boolean,
        onCommitted: (DeviceConnectionRequest) -> Unit = {},
    ): Boolean = intentLock(request).withLock {
        fun mayCommit() = if (enabled) canObserve(request) else isAssociated(request)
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
