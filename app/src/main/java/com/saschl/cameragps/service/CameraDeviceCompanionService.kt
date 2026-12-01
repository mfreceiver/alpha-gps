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
import com.saschl.cameragps.service.coordinator.PresenceStartRequests
import com.saschl.cameragps.utils.PreferencesManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import timber.log.Timber


class CameraDeviceCompanionService : CompanionDeviceService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val presenceStarts = PresenceStartRequests(
        scope = scope,
        findEnabled = { address ->
            (application as CameraGpsApplication).preferencesLoaded.join()
            withContext(Dispatchers.IO) {
                AppServices.from(this@CameraDeviceCompanionService).deviceDao.findDeviceEnabled(address)
            }
        },
        onLookupFailure = { Timber.w(it, "Could not read the camera's presence setting") },
    )

    @SuppressLint("MissingPermission")
    private fun requestLocationSenderStart(address: String?, associationId: Int? = null) {
        // A presence event without a usable MAC cannot start a sender: the association id alone
        // is not an address, and a null extra would fall into the always-on reconnect path.
        val normalized = address?.uppercase() ?: return
        val key = associationId ?: normalized
        presenceStarts.appeared(key, normalized) {
            (application as CameraGpsApplication).preferencesLoaded.join()
            if (!PreferencesManager.isAppEnabled(this) || missingPermissions()) return@appeared
            if (!LocationSenderService.hasLocationPermission(this)) {
                Timber.w("Location permission missing, not starting LocationSenderService for $address")
                return@appeared
            }

            val manager = getSystemService<CompanionDeviceManager>() ?: return@appeared
            val intent = Intent(this, LocationSenderService::class.java).putExtra("address", normalized)
            try {
                // A removed or replaced association no longer owns this appearance.
                @Suppress("DEPRECATION")
                val stillAssociated = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    manager.myAssociations.any {
                        it.id == associationId && it.deviceMacAddress?.toString()?.uppercase() == normalized
                    }
                } else {
                    manager.associations.any { it.equals(normalized, ignoreCase = true) }
                }
                if (!stillAssociated) return@appeared
                Timber.i("Starting LocationSenderService for address: $address")
                startForegroundService(intent)
            } catch (e: IllegalStateException) {
                Timber.w(e, "Could not start LocationSenderService for $address after presence lookup")
            } catch (e: SecurityException) {
                Timber.w(e, "Permission changed while starting LocationSenderService for $address")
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
            Timber.i("Device appeared old API: ${associationInfo.id}")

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
            reportDeviceDisappeared(address)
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
            Timber.i("Device disappeared old API: ${associationInfo.id}")
            val address = associationInfo.deviceMacAddress?.toString() ?: return
            reportDeviceDisappeared(address)
        }
    }

    private fun reportDeviceDisappeared(address: String) {
        // startService from the background throws when the target service is not
        // already running — and if it is not running there is nothing to shut
        // down anyway. isRunning can flip between check and call, so keep both.
        if (!LocationSenderService.isRunning) {
            Timber.i("LocationSenderService not running, ignoring disappearance of $address")
            return
        }
        val presenceIntent = Intent(this, LocationSenderService::class.java).apply {
            action = ServiceCommandRouter.ACTION_DEVICE_DISAPPEARED
        }
        presenceIntent.putExtra("address", address.uppercase())
        try {
            startService(presenceIntent)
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
