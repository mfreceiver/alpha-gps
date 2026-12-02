package com.saschl.cameragps.service.coordinator

import android.annotation.SuppressLint
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.database.devices.CameraDeviceDAO
import com.saschl.cameragps.service.transport.AndroidBleTransport
import timber.log.Timber

class ServiceShutdownCoordinator(
    private val deviceDao: CameraDeviceDAO,
    private val transport: AndroidBleTransport,
    private val onShutdownRequested: (Int?) -> Unit,
) {
    @SuppressLint("MissingPermission")
    suspend fun handleShutdownRequest(address: String, startId: Int) {
        Timber.i("Shutdown requested for device $address")

        if (address == "all") {
            handleShutdownAllDevices(startId)
            return
        }

        // Explicit stop requests are user actions; saved devices are paused too.
        transport.pauseDevice(address)
        // connectionCount(): a still-pending or autoConnect-reconnecting GATT of another
        // camera must keep the service (and that handle) alive.
        if (transport.connectionCount() == 0 && deviceDao.getEnabledDeviceCount() == 0) {
            Timber.d("No connected or saved cameras remaining, shutting down service")
            onShutdownRequested(startId)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun handleShutdownAllDevices(startId: Int) {
        if (deviceDao.getEnabledDeviceCount() == 0) {
            Timber.i("No saved devices found, disconnecting all cameras and shutting down service")
            transport.disconnectAll()
            onShutdownRequested(startId)
        } else {
            Timber.i("At least one saved device found, not shutting down service")
        }
    }
}

/** Devices eligible for automatic reconnection after BOOT / package replacement. */
internal fun bootReconnectTargets(devices: List<CameraDevice>): List<CameraDevice> =
    devices.filter { it.deviceEnabled }
