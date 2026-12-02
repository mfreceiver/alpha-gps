package com.saschl.cameragps.ui.device

import android.content.Context
import android.content.Intent
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionAction
import com.sasch.cameragps.sharednew.ui.device.DeviceDetailServiceActions
import com.saschl.cameragps.service.LocationSenderService
import com.saschl.cameragps.service.coordinator.DeviceConnectionRequest
import com.saschl.cameragps.service.coordinator.DeviceConnectionRequests
import com.saschl.cameragps.service.coordinator.DeviceConnectionSource
import com.saschl.cameragps.service.serviceIntent
import timber.log.Timber

internal class AndroidDeviceDetailServiceActions(
    private val context: Context,
    private val requests: DeviceConnectionRequests,
    private val observePresence: (DeviceConnectionRequest, Boolean) -> Unit,
) : DeviceDetailServiceActions {

    override suspend fun requestConnection(
        deviceAddress: String,
        action: DeviceConnectionAction,
        associationId: Int?,
    ): Boolean {
        val source = when (action) {
            DeviceConnectionAction.Connect -> DeviceConnectionSource.Connect
            DeviceConnectionAction.Disconnect -> DeviceConnectionSource.Disconnect
            DeviceConnectionAction.Photo -> DeviceConnectionSource.Photo
        }
        val request = requests.request(deviceAddress, source, associationId) ?: return false
        if (action == DeviceConnectionAction.Photo) {
            return requests.submit(request, start = ::startAndObserve)
        }

        var delivered = false
        val enabled = action == DeviceConnectionAction.Connect
        val committed = requests.commitUserIntent(request, enabled) { committedRequest ->
            if (enabled) {
                delivered = startAndObserve(committedRequest)
            } else {
                setPresenceObservation(committedRequest, false)
                delivered = runCatching { context.startService(committedRequest.serviceIntent(context)) }
                    .onFailure { Timber.w(it, "Could not deliver disconnect for %s", deviceAddress) }
                    .isSuccess
            }
        }
        return committed && delivered
    }

    private fun startAndObserve(request: DeviceConnectionRequest): Boolean {
        if (requests.canObserve(request)) setPresenceObservation(request, true)
        return startForeground(request)
    }

    private fun setPresenceObservation(request: DeviceConnectionRequest, enabled: Boolean) {
        runCatching { observePresence(request, enabled) }
            .onFailure { Timber.w(it, "Presence observation change failed for %s", request.address) }
    }

    override fun startAlwaysOn(deviceAddress: String) {
        requests.request(deviceAddress, DeviceConnectionSource.KeepActive)?.let(::startForeground)
    }

    private fun startForeground(request: DeviceConnectionRequest): Boolean {
        if (!LocationSenderService.hasLocationPermission(context)) {
            Timber.w("Location permission missing, not starting service for %s", request.address)
            return false
        }
        return runCatching { context.startForegroundService(request.serviceIntent(context)) }
            .onFailure { Timber.w(it, "Could not start service for %s", request.address) }
            .isSuccess
    }

    override fun requestShutdown(deviceAddress: String) {
        val shutdownIntent = Intent(context, LocationSenderService::class.java).apply {
            action = SonyBluetoothConstants.ACTION_REQUEST_SHUTDOWN
            putExtra("address", deviceAddress.uppercase())
        }
        context.startService(shutdownIntent)
    }
}
