package com.saschl.cameragps.service.coordinator

import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import timber.log.Timber

/** Service start ownership and per-device dispatch. All calls are confined to main. */
internal class ServiceConnectionRequests(
    private val requests: DeviceConnectionRequests,
    private val demand: ConnectionDemandGate,
    private val hasConnection: (String) -> Boolean,
    private val onExistingConnection: (String) -> Unit,
    private val connect: (String) -> BleFailureReason?,
    private val onFailure: (String, BleFailureReason) -> Unit,
    private val stop: (Int) -> Unit,
    private val watch: (String) -> ((DeviceConnectionOutcome) -> Unit) -> Job? = { { null } },
) {
    private val latestDeviceStart = mutableMapOf<String, Int>()
    private val latestDisconnect = mutableMapOf<String, Int>()
    private val latestDisappearance = mutableMapOf<String, Int>()
    private val latestBatchStart = mutableMapOf<String, Int>()
    private var latestStart = 0

    fun receivedStart(startId: Int) {
        latestStart = startId
    }

    fun receivedConnect(request: DeviceConnectionRequest?, startId: Int) {
        if (request != null && requests.isAssociated(request) && !requests.isAttemptSuppressed(request)) {
            latestDeviceStart[request.address] = startId
        }
    }

    fun receivedDisconnect(address: String, startId: Int) {
        latestDisconnect[address] = startId
        latestDeviceStart[address] = startId
    }

    fun receivedDisappearance(address: String, startId: Int) {
        latestDisappearance[address] = startId
    }

    fun isCurrentDisappearance(address: String, startId: Int): Boolean =
        latestDisappearance[address] == startId && (latestDeviceStart[address] ?: 0) <= startId

    fun receivedBatch(candidates: Map<String, DeviceConnectionRequest>, startId: Int) {
        candidates.values.forEach { request ->
            if (requests.isAssociated(request) && !requests.isAttemptSuppressed(request)) {
                latestBatchStart[request.address] = startId
            }
        }
    }

    fun isCurrentDisconnect(address: String, startId: Int): Boolean =
        latestDisconnect[address] == startId

    suspend fun connect(request: DeviceConnectionRequest?, startId: Int) {
        val accepted = request != null && attempt(request) {
            latestDeviceStart[request.address] == startId &&
                (request.source != DeviceConnectionSource.Presence ||
                    (latestDisappearance[request.address] ?: 0) <= startId)
        }
        if (!accepted) stopIfUnneeded(startId)
    }

    suspend fun reconnect(
        candidates: Map<String, DeviceConnectionRequest>,
        loadDevices: suspend () -> List<CameraDevice>,
        startId: Int,
    ) {
        var accepted = false
        try {
            for (device in bootReconnectTargets(loadDevices())) {
                val address = device.mac.uppercase()
                val request = candidates[address]?.copy(intentVersion = device.intentVersion) ?: continue
                if (attempt(request) {
                        latestBatchStart[address] == startId && (latestDeviceStart[address] ?: 0) <= startId
                    }
                ) accepted = true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            Timber.w(e, "Could not read cameras for boot reconnection")
        }
        if (!accepted) stopIfUnneeded(startId)
    }

    suspend fun stopIfUnneeded(startId: Int) {
        if (latestStart != startId) return
        demand.stopIfUnneeded(startId) {
            if (latestStart == it) stop(it)
        }
    }

    private suspend fun attempt(request: DeviceConnectionRequest, current: () -> Boolean): Boolean {
        var refusal: DeviceConnectionOutcome = DeviceConnectionOutcome.Cancelled
        var dispatched = false
        try {
            return requests.submit(request, current, onFailure = {
                refusal = DeviceConnectionOutcome.Failed(it)
                onFailure(request.address, it)
            }) { authorized ->
                val reuse = hasConnection(authorized.address)
                dispatched = true
                val failure = requests.serviceConnect(authorized, reuse, start = {
                    if (reuse) {
                        onExistingConnection(authorized.address)
                        null
                    } else {
                        openGatt(authorized)
                    }
                }, watch = watch)
                if (failure != null) onFailure(authorized.address, failure)
                failure == null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            Timber.w(e, "Could not dispatch connection request %s from %s", request.id, request.source)
            refusal = DeviceConnectionOutcome.Failed(BleFailureReason.GattFailure)
            return false
        } finally {
            if (!dispatched) requests.finishDelivery(request, refusal)
        }
    }
    private fun openGatt(request: DeviceConnectionRequest): BleFailureReason? = try {
        connect(request.address)
    } catch (e: CancellationException) {
        throw e
    } catch (e: RuntimeException) {
        Timber.w(e, "Could not open GATT for connection request %s", request.id)
        if (e is SecurityException) BleFailureReason.PermissionMissing else BleFailureReason.GattFailure
    }
}
