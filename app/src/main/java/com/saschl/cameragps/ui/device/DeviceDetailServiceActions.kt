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
import timber.log.Timber

internal class AndroidDeviceDetailServiceActions(
    private val context: Context,
    private val requests: DeviceConnectionRequests,
    private val bluetoothReady: (String) -> Boolean,
    private val observePresence: (DeviceConnectionRequest, Boolean) -> Unit,
) : DeviceDetailServiceActions {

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
        return deliverToService { context.startService(request.serviceIntent(context)) }
    }

    private fun setPresenceObservation(request: DeviceConnectionRequest, enabled: Boolean) {
        runCatching { observePresence(request, enabled) }
            .onFailure { Timber.w(it, "Presence observation change failed for %s", request.address) }
    }

    override fun startAlwaysOn(deviceAddress: String) {
        requests.request(deviceAddress, DeviceConnectionSource.KeepActive)?.let(::startForeground)
    }

    private fun startForeground(request: DeviceConnectionRequest): BleFailureReason? {
        if (!LocationSenderService.hasLocationPermission(context)) {
            Timber.w("Location permission missing, not starting service for %s", request.address)
            return BleFailureReason.PermissionMissing
        }
        return deliverToService { context.startForegroundService(request.serviceIntent(context)) }
    }

    private fun deliverToService(start: () -> android.content.ComponentName?): BleFailureReason? = try {
        if (start() == null) BleFailureReason.GattFailure else null
    } catch (e: RuntimeException) {
        Timber.w(e, "Could not deliver a camera connection request")
        e.failureReason()
    }

    private fun RuntimeException.failureReason() =
        if (this is SecurityException) BleFailureReason.PermissionMissing else BleFailureReason.GattFailure

    override fun requestShutdown(deviceAddress: String) {
        val shutdownIntent = Intent(context, LocationSenderService::class.java).apply {
            action = SonyBluetoothConstants.ACTION_REQUEST_SHUTDOWN
            putExtra("address", deviceAddress.uppercase())
        }
        context.startService(shutdownIntent)
    }
}
