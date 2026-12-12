package com.saschl.cameragps.service

import android.Manifest
import android.companion.CompanionDeviceManager
import android.companion.ObservingDevicePresenceRequest
import android.os.Build
import androidx.annotation.RequiresPermission
import com.saschl.cameragps.debug.DebugHooks
import timber.log.Timber

/**
 * The companion manager's device presence observation, as the device pages and the service start
 * it and stop it. Nothing here is specific to pairing; it lives with the other companion manager
 * adapters so that no layer has to reach into the pairing UI for it.
 */
@RequiresPermission(allOf = [Manifest.permission.BLUETOOTH_CONNECT])
fun startDevicePresenceObservation(
    deviceManager: CompanionDeviceManager,
    device: AssociatedDeviceCompat
) {
    startDevicePresenceObservation(deviceManager, device.address, device.id)
}

/**
 * Same, for an association read from the system at the time of the call. [associationId] is the
 * companion association id where the platform has one (API 33+); before that only [address]
 * identifies the camera.
 */
internal fun startDevicePresenceObservation(
    deviceManager: CompanionDeviceManager,
    address: String,
    associationId: Int,
    sdkInt: Int = Build.VERSION.SDK_INT,
) {
    if (DebugHooks.overrides?.isVirtual(address) == true) return
    Timber.i("Starting device presence observation")
    if (sdkInt >= Build.VERSION_CODES.BAKLAVA && Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
        deviceManager.startObservingDevicePresence(
            ObservingDevicePresenceRequest.Builder().setAssociationId(associationId).build()
        )
    } else {
        @Suppress("DEPRECATION")
        deviceManager.startObservingDevicePresence(address)
    }
}

/**
 * Stops the presence observation of a camera the user manually disconnected, so the system no
 * longer starts the service when it appears. [startDevicePresenceObservation] restores it.
 */
fun stopDevicePresenceObservation(
    deviceManager: CompanionDeviceManager,
    device: AssociatedDeviceCompat
) {
    Timber.i("Stopping device presence observation for ${device.name}")
    stopDevicePresenceObservation(deviceManager, device.address, device.id)
}

/**
 * Same, for an association resolved at the time of the call. A page's ViewModel can outlive the
 * association it was created for, so its presence changes must not use an object captured earlier.
 *
 * Returns `true` when a real platform `stopObservingDevicePresence` call was made, `false` when
 * skipped (virtual camera or API < 33 where the API does not exist).
 */
internal fun stopDevicePresenceObservation(
    deviceManager: CompanionDeviceManager,
    address: String,
    associationId: Int,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Boolean {
    if (DebugHooks.overrides?.isVirtual(address) == true) return false
    return if (sdkInt >= Build.VERSION_CODES.BAKLAVA && Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
        deviceManager.stopObservingDevicePresence(
            ObservingDevicePresenceRequest.Builder().setAssociationId(associationId).build()
        )
        true
    } else if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
        @Suppress("DEPRECATION")
        deviceManager.stopObservingDevicePresence(address)
        true
    } else {
        false
    }
}
