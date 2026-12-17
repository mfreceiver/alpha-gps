package com.saschl.cameragps.service

import android.Manifest
import android.annotation.SuppressLint
import android.companion.AssociationInfo
import android.companion.CompanionDeviceManager
import android.companion.CompanionDeviceService
import android.companion.DevicePresenceEvent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.app.ActivityCompat
import androidx.core.content.getSystemService
import com.saschl.cameragps.AppServices
import com.saschl.cameragps.CameraGpsApplication
import com.saschl.cameragps.service.coordinator.DeviceConnectionSource
import com.saschl.cameragps.service.coordinator.PresenceStartRequests
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import timber.log.Timber


class CameraDeviceCompanionService : CompanionDeviceService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val presenceStarts = PresenceStartRequests(scope)

    /**
     * What a presence request waits for before it may start the sender: the app's preferences,
     * loaded once per process. Tests replace it to see the request arrive at the wait.
     */
    internal var awaitPreferencesLoaded: suspend () -> Unit = {
        (application as CameraGpsApplication).preferencesLoaded.join()
    }

    /** The presence request in flight for the association, or `null` when there is none. Observation only. */
    internal fun presenceRequest(associationId: Int): Job? = presenceStarts.pending(associationId)

    /** The scope the service's presence callbacks and requests run in. Observation only. */
    internal fun serviceScope(): CoroutineScope = scope

    @SuppressLint("MissingPermission")
    private fun requestLocationSenderStart(address: String?, associationId: Int? = null) {
        address ?: return
        val requests = AppServices.from(this).connectionRequests
        val request = requests.request(address, DeviceConnectionSource.Presence, associationId) ?: return
        val key = associationId ?: request.address
        presenceStarts.appeared(key) {
            awaitPreferencesLoaded()
            if (missingPermissions() || !LocationSenderService.hasLocationPermission(this)) return@appeared
            try {
                requests.submit(request) { approved ->
                    Timber.i("Starting LocationSenderService for presence of %s", approved.address)
                    startForegroundService(approved.serviceIntent(this))
                    true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                Timber.w(e, "Could not dispatch presence request for %s", request.address)
            }
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onDeviceAppeared(address: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU || missingPermissions()) {
            return
        }
        if (
            ActivityCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            Timber.w("Cannot post notifications, App may not work as expected")
        }
        Timber.i("Device appeared oldest API: $address")

        requestLocationSenderStart(address)
    }

    @Deprecated("Deprecated in Java")
    @SuppressLint("MissingPermission")
    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        super.onDeviceAppeared(associationInfo)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) {
            Timber.i("Device appeared old API (id=${associationInfo.id})")

            val address = associationInfo.deviceMacAddress?.toString() ?: return

            requestLocationSenderStart(address, associationInfo.id)
        }
    }

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    @SuppressLint("MissingPermission")
    override fun onDevicePresenceEvent(event: DevicePresenceEvent) {
        super.onDevicePresenceEvent(event)

        Timber.i(
            "CDM presence event: ${presenceEventName(event.event)} (${event.event}), association=${event.associationId}"
        )

        if (event.event == DevicePresenceEvent.EVENT_BLE_DISAPPEARED) {
            presenceStarts.disappeared(event.associationId)
        }

        // when bluetooth is not permitted, we're done
        if (missingPermissions()) {
            Timber.e("Missing bluetooth permissions in  ${CameraDeviceCompanionService::class.java}")
            return
        }

        if (
            ActivityCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            Timber.w("Cannot post notifications, App may not work as expected")
        }

        val associationId = event.associationId
        val deviceManager = getSystemService<CompanionDeviceManager>()
        val associatedDevices = deviceManager?.getMyAssociations()
        val associationInfo = associatedDevices?.find { it.id == associationId }
        val address = associationInfo?.deviceMacAddress?.toString()

        if (event.event == DevicePresenceEvent.EVENT_BLE_APPEARED) {
            requestLocationSenderStart(address, associationId)
        }

        if (event.event == DevicePresenceEvent.EVENT_BLE_DISAPPEARED) {
            if (address == null) {
                Timber.e("Could not get address for disappeared device with association id: $associationId")
                return
            }
            reportDeviceDisappeared(address, associationId)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onDeviceDisappeared(address: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            presenceStarts.disappeared(address.uppercase())
            Timber.i("Device disappeared oldest API: $address")
            reportDeviceDisappeared(address)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) {
            presenceStarts.disappeared(associationInfo.id)
            super.onDeviceDisappeared(associationInfo)
            Timber.i("Device disappeared old API (id=${associationInfo.id})")
            val address = associationInfo.deviceMacAddress?.toString() ?: return
            reportDeviceDisappeared(address, associationInfo.id)
        }
    }

    private fun reportDeviceDisappeared(address: String, associationId: Int? = null) {
        // startService from the background throws when the target service is not
        // already running — and if it is not running there is nothing to shut
        // down anyway. isRunning can flip between check and call, so keep both.
        if (!LocationSenderService.isRunning) {
            Timber.i("LocationSenderService not running, ignoring disappearance of $address")
            return
        }
        val request = AppServices.from(this).connectionRequests
            .request(address, DeviceConnectionSource.PresenceLost, associationId) ?: return
        try {
            startService(request.serviceIntent(this))
        } catch (e: IllegalStateException) {
            Timber.w(e, "Could not deliver disappearance intent for $address")
        }
    }

    override fun onCreate() {
        super.onCreate()
        Timber.i("CDM started")
    }


    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        Timber.i("CompanionDeviceService unbound; foreground service follows GATT connection state")
        return super.onUnbind(intent)
    }

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun presenceEventName(event: Int): String = when (event) {
        DevicePresenceEvent.EVENT_BLE_APPEARED -> "BLE_APPEARED"
        DevicePresenceEvent.EVENT_BLE_DISAPPEARED -> "BLE_DISAPPEARED"
        DevicePresenceEvent.EVENT_BT_CONNECTED -> "BT_CONNECTED"
        DevicePresenceEvent.EVENT_BT_DISCONNECTED -> "BT_DISCONNECTED"
        DevicePresenceEvent.EVENT_SELF_MANAGED_APPEARED -> "SELF_MANAGED_APPEARED"
        DevicePresenceEvent.EVENT_SELF_MANAGED_DISAPPEARED -> "SELF_MANAGED_DISAPPEARED"
        else -> "UNKNOWN"
    }


    /**
     * Check BLUETOOTH_CONNECT is granted and POST_NOTIFICATIONS is granted for devices running
     * Android 13 and above.
     */
    private fun missingPermissions(): Boolean = ActivityCompat.checkSelfPermission(
        this,
        Manifest.permission.BLUETOOTH_CONNECT,
    ) != PackageManager.PERMISSION_GRANTED

}
