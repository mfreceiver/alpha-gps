package com.saschl.cameragps.ui.device

import android.content.Context
import android.content.Intent
import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionReceipt
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionRejection
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionAction
import com.sasch.cameragps.sharednew.ui.device.DeviceDetailServiceActions
import com.saschl.cameragps.service.LocationSenderService
import com.saschl.cameragps.service.coordinator.DeviceConnectionRequest
import com.saschl.cameragps.service.coordinator.DeviceConnectionRequests
import com.saschl.cameragps.service.coordinator.DeviceConnectionSource
import com.saschl.cameragps.service.serviceIntent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import timber.log.Timber

internal class AndroidDeviceDetailServiceActions(
    private val requests: DeviceConnectionRequests,
    private val bluetoothReady: (String) -> Boolean,
    private val observePresence: (DeviceConnectionRequest, Boolean) -> Unit,
    private val scope: CoroutineScope,
    private val hasLocationPermission: () -> Boolean,
    private val startForegroundService: (DeviceConnectionRequest) -> Boolean,
    private val startDisconnectService: (DeviceConnectionRequest) -> Boolean,
    private val shutdownService: (String) -> Unit,
) : DeviceDetailServiceActions {

    constructor(
        context: Context,
        requests: DeviceConnectionRequests,
        bluetoothReady: (String) -> Boolean,
        observePresence: (DeviceConnectionRequest, Boolean) -> Unit,
        scope: CoroutineScope,
    ) : this(
        requests, bluetoothReady, observePresence, scope,
        hasLocationPermission = { LocationSenderService.hasLocationPermission(context) },
        startForegroundService = { context.startForegroundService(it.serviceIntent(context)) != null },
        startDisconnectService = { context.startService(it.serviceIntent(context)) != null },
        shutdownService = { address ->
            context.startService(Intent(context, LocationSenderService::class.java).apply {
                action = SonyBluetoothConstants.ACTION_REQUEST_SHUTDOWN
                putExtra("address", address)
            })
        },
    )

    override fun beginDeviceVisit(deviceAddress: String, associationId: Int?, visitId: String) {
        requests.beginDeviceVisit(deviceAddress, associationId, visitId)
    }

    override fun endDeviceVisit(deviceAddress: String, visitId: String) {
        requests.endDeviceVisit(deviceAddress, visitId)
    }

    override suspend fun cancelAttempt(
        deviceAddress: String,
        associationId: Int?,
        visitId: String,
    ): Boolean = requests.cancelAttempt(deviceAddress, associationId, visitId)

    /**
     * Next page entry: join whatever is already running for this camera, otherwise use the same
     * auto-connect delivery as the app-start resume. Never touches the enabled switch.
     */
    override fun resumeConnection(deviceAddress: String, associationId: Int?): Boolean {
        if (!hasLocationPermission()) return false
        val request = requests.request(deviceAddress, DeviceConnectionSource.Resume, associationId)
            ?: return false
        requests.joinConnection(request)?.let { return true }
        if (bluetoothReady(request.address)) requests.readyConnection(request)?.let { return true }
        scope.launch {
            try {
                requests.submit(request) { approved ->
                    requests.deliver(approved, ::startForeground) is DeviceConnectionReceipt.Accepted
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                Timber.w(e, "Could not submit resume request for %s", request.address)
            }
        }
        return true
    }

    override fun isConnectionOwnerCurrent(deviceAddress: String, associationId: Int?): Boolean =
        requests.request(deviceAddress, DeviceConnectionSource.Connect, associationId) != null

    override suspend fun requestConnection(
        deviceAddress: String,
        action: DeviceConnectionAction,
        associationId: Int?,
        requestId: String,
    ): DeviceConnectionReceipt {
        val changed = DeviceConnectionRejection.AssociationChanged
        val source = when (action) {
            DeviceConnectionAction.Connect -> DeviceConnectionSource.Connect
            DeviceConnectionAction.Disconnect -> DeviceConnectionSource.Disconnect
            DeviceConnectionAction.Photo -> DeviceConnectionSource.Photo
        }
        val request = requests.request(deviceAddress, source, associationId, requestId)
            ?: return DeviceConnectionReceipt.Rejected(requestId, changed)
        var receipt: DeviceConnectionReceipt = DeviceConnectionReceipt.Rejected(requestId, changed)
        return try {
            if (action == DeviceConnectionAction.Photo) {
                requests.joinConnection(request)?.let { return it }
                if (bluetoothReady(request.address)) requests.readyConnection(request)?.let { return it }
                requests.submit(request, onRejected = { receipt = DeviceConnectionReceipt.Rejected(requestId, it) }) {
                    receipt = requests.deliver(it, ::startAndObserve)
                    true
                }
            } else {
                val enabled = action == DeviceConnectionAction.Connect
                requests.commitUserIntent(
                    request, enabled,
                    onFailure = {
                        receipt = DeviceConnectionReceipt.Rejected(requestId, DeviceConnectionRejection.Unavailable(it))
                    },
                ) { committed ->
                    if (enabled && requests.canObserve(committed)) setPresenceObservation(committed, true)
                    receipt = requests.deliver(committed, if (enabled) ::startForeground else ::deliverDisconnect)
                }
            }
            receipt
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            Timber.w(e, "Could not authorize connection request")
            DeviceConnectionReceipt.Rejected(requestId, DeviceConnectionRejection.Unavailable(e.failureReason()))
        }
    }

    private fun startAndObserve(request: DeviceConnectionRequest): BleFailureReason? {
        if (requests.canObserve(request)) setPresenceObservation(request, true)
        return startForeground(request)
    }

    private fun deliverDisconnect(request: DeviceConnectionRequest): BleFailureReason? {
        setPresenceObservation(request, false)
        return deliverToService { startDisconnectService(request) }
    }

    private fun setPresenceObservation(request: DeviceConnectionRequest, enabled: Boolean) {
        runCatching { observePresence(request, enabled) }
            .onFailure { Timber.w(it, "Presence observation change failed for %s", request.address) }
    }

    override fun startAlwaysOn(deviceAddress: String) {
        requests.request(deviceAddress, DeviceConnectionSource.KeepActive)?.let(::startForeground)
    }

    private fun startForeground(request: DeviceConnectionRequest) =
        startLocationForeground(request, hasLocationPermission, startForegroundService)

    private fun deliverToService(start: () -> Boolean): BleFailureReason? = try {
        if (start()) null else BleFailureReason.GattFailure
    } catch (e: RuntimeException) {
        Timber.w(e, "Could not deliver a camera connection request")
        e.failureReason()
    }

    private fun RuntimeException.failureReason() =
        if (this is SecurityException) BleFailureReason.PermissionMissing else BleFailureReason.GattFailure

    override fun requestShutdown(deviceAddress: String) {
        shutdownService(deviceAddress.uppercase())
    }
}

/** Shared permission gate for Activity resume, page entry and explicit connection starts. */
internal fun Context.startLocationForeground(request: DeviceConnectionRequest): BleFailureReason? =
    startLocationForeground(request, { LocationSenderService.hasLocationPermission(this) }) {
        startForegroundService(it.serviceIntent(this)) != null
    }

private fun startLocationForeground(
    request: DeviceConnectionRequest,
    hasLocationPermission: () -> Boolean,
    startForegroundService: (DeviceConnectionRequest) -> Boolean,
): BleFailureReason? {
    if (!hasLocationPermission()) {
        Timber.w("Location permission missing, not starting service for %s", request.address)
        return BleFailureReason.PermissionMissing
    }
    return try {
        if (startForegroundService(request)) null else BleFailureReason.GattFailure
    } catch (e: RuntimeException) {
        Timber.w(e, "Could not start the location service for %s", request.address)
        if (e is SecurityException) BleFailureReason.PermissionMissing else BleFailureReason.GattFailure
    }
}
