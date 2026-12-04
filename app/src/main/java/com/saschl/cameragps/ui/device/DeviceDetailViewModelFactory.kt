package com.saschl.cameragps.ui.device

import android.companion.CompanionDeviceManager
import androidx.compose.runtime.Composable
import java.util.UUID
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sasch.cameragps.sharednew.bluetooth.location.PhoneLocationFix
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionOrchestrator
import com.sasch.cameragps.sharednew.bluetooth.status.CameraLiveStatus
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.database.devices.CameraDeviceDAO
import com.sasch.cameragps.sharednew.ui.device.DeviceDetailDataSource
import com.sasch.cameragps.sharednew.ui.device.DeviceDetailViewModel
import com.sasch.cameragps.sharednew.ui.device.DeviceLiveStatusSource
import com.sasch.cameragps.sharednew.ui.device.StoredDeviceName
import com.saschl.cameragps.AppServices
import com.saschl.cameragps.service.AssociatedDeviceCompat
import com.saschl.cameragps.service.getCompanionAssociations
import com.saschl.cameragps.service.coordinator.DeviceConnectionRequests
import com.saschl.cameragps.service.coordinator.DeviceConnectionSource
import com.saschl.cameragps.ui.pairing.PairingAssociation
import com.saschl.cameragps.ui.pairing.startDevicePresenceObservation
import com.saschl.cameragps.ui.pairing.stopDevicePresenceObservation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import timber.log.Timber

@Composable
internal fun rememberDeviceRecord(address: String): State<CameraDevice?> {
    val dao = AppServices.from(LocalContext.current).deviceDao
    val mac = address.uppercase()
    return key(dao, mac) {
        remember(dao, mac) {
            dao.observeAllDevices()
                .map { rows -> rows.firstOrNull { it.mac == mac } }
                .distinctUntilChanged()
        }.collectAsState(initial = null)
    }
}

/** The orchestrator's live-status hub as the device page sees it (read-only + signal lease). */
private class OrchestratorLiveStatusSource(private val orchestrator: CameraSessionOrchestrator) :
    DeviceLiveStatusSource {
    override fun observe(address: String): Flow<CameraLiveStatus?> = orchestrator.liveStatus.observe(address)
    override fun acquireSignalMonitoring(address: String): () -> Unit {
        val lease = orchestrator.acquireSignalMonitoring(address)
        return { lease.release() }
    }

    override fun observePhoneLocation(): Flow<PhoneLocationFix?> = orchestrator.liveStatus.phoneLocation
}

/**
 * The camera page's rows as Android stores them.
 *
 * The row a setting makes for a camera that had none is not enabled. Only a confirmed pairing
 * and the page's Connect button ([DeviceDetailViewModel.connect], through `setDeviceEnabled`)
 * enable a camera: a camera that was associated but never paired has no enabled record to
 * reconnect on its own, until the user says so.
 */
internal fun deviceDetailDataSource(
    dao: CameraDeviceDAO,
    requests: DeviceConnectionRequests,
): DeviceDetailDataSource {
    return object : DeviceDetailDataSource {
        override suspend fun ensureDeviceExists(deviceId: String, deviceName: String?) {
            // Companion/pairing flows own the row's settings, but a rename or a
            // switch needs a row to update: insert-if-absent never touches an
            // existing one, and the row it creates starts switched off.
            dao.insertDevice(
                CameraDevice(
                    mac = deviceId.uppercase(),
                    deviceEnabled = false,
                )
            )
        }

        override fun observeDeviceEnabled(deviceId: String): Flow<Boolean> =
            dao.observeAllDevices().map { rows ->
                rows.any { it.mac == deviceId && it.deviceEnabled }
            }.distinctUntilChanged()

        override suspend fun isDeviceEnabled(deviceId: String) = dao.isDeviceEnabled(deviceId)
        override suspend fun isAlwaysOnEnabled(deviceId: String) =
            dao.isDeviceAlwaysOnEnabled(deviceId)

        override suspend fun setDeviceEnabled(deviceId: String, enabled: Boolean) {
            val source = if (enabled) DeviceConnectionSource.Connect else DeviceConnectionSource.Disconnect
            requests.request(deviceId, source)?.let { requests.commitUserIntent(it, enabled) }
        }

        override suspend fun setAlwaysOnEnabled(deviceId: String, enabled: Boolean) {
            dao.setAlwaysOnEnabled(deviceId, enabled)
        }

        // The name and the flag that says a person chose it: a custom "N/A" stays the camera's
        // name, while a row made only for a setting still shows the association's name. The rows
        // are few and read whole, so the flag needs no query of its own (and no database change).
        override suspend fun getStoredDeviceName(deviceId: String) =
            dao.getAllCameraDevices()
                .firstOrNull { it.mac.equals(deviceId, ignoreCase = true) }
                ?.let { StoredDeviceName(it.deviceName, it.deviceNameIsCustom) }

        // Database only: the CompanionDeviceManager association keeps its own
        // name, which Android never shows to the user once a custom one exists.
        override suspend fun setDeviceName(deviceId: String, name: String) {
            dao.setDeviceName(deviceId, name, isCustom = true)
        }
    }
}

/**
 * The presence observation of one camera page, resolved from the system each time it is started or
 * stopped. The page's ViewModel is per address and can outlive the association it was created for,
 * so a device object captured then must not be reused: a camera removed and associated again under
 * the same address would otherwise be observed (or stopped) under the old association's id.
 */
internal class PresenceObservationTarget(
    private val associationOf: (address: String) -> PairingAssociation?,
    private val start: (PairingAssociation) -> Unit,
    private val stop: (PairingAssociation) -> Unit,
) {
    /** [enabled] is the user's Connect/Disconnect intent for [address]. */
    fun set(address: String, enabled: Boolean, expectedAssociation: Int? = null) {
        val association = associationOf(address) ?: run {
            // Nothing to observe: the permission is gone or the camera is no longer associated.
            // Leaving it untouched is what a stale identity would have got wrong.
            Timber.w("No current association for the camera; presence observation left as it is")
            return
        }
        if (expectedAssociation != null && association.associationId != expectedAssociation) return
        if (enabled) start(association) else stop(association)
    }
}

/**
 * The one [DeviceDetailViewModel] of a camera, keyed by its association in the current
 * ViewModelStoreOwner: the device page and the device list's ⓘ dialog get the same instance (same
 * pending connect/disconnect state, same persisted intents), never a copy of the wiring.
 */
@Composable
internal fun rememberDeviceDetailViewModel(
    device: AssociatedDeviceCompat,
    deviceManager: CompanionDeviceManager,
): DeviceDetailViewModel {
    val context = LocalContext.current
    return viewModel(key = "${device.address.uppercase()}/${device.id}") {
        val services = AppServices.from(context)
        val orchestrator = services.orchestrator
        val presence = PresenceObservationTarget(
            associationOf = { address ->
                deviceManager.getCompanionAssociations()
                    .firstOrNull { it.address.equals(address, ignoreCase = true) }
                    ?.let { PairingAssociation(it.address, it.id) }
            },
            start = {
                startDevicePresenceObservation(deviceManager, it.address, it.associationId)
            },
            stop = {
                stopDevicePresenceObservation(deviceManager, it.address, it.associationId)
            },
        )
        DeviceDetailViewModel(
            dataSource = deviceDetailDataSource(services.deviceDao, services.connectionRequests),
            serviceActions = AndroidDeviceDetailServiceActions(
                context.applicationContext,
                requests = services.connectionRequests,
                bluetoothReady = {
                    services.transport.isConnected(it) && orchestrator.registry.get(it)?.isLocationReady == true
                },
                observePresence = { request, enabled ->
                    presence.set(request.address, enabled, request.associationId)
                },
                scope = services.scope,
            ),
            cameraSettings = orchestrator,
            liveStatusSource = OrchestratorLiveStatusSource(orchestrator),
        )
    }
}

/** Owns the pending connection visit for one detail route or standalone list dialog. */
@Composable
internal fun rememberDeviceVisit(device: AssociatedDeviceCompat, viewModel: DeviceDetailViewModel): () -> Unit {
    val activity = LocalContext.current.activity()
    val id = rememberSaveable(device.address, device.id) { UUID.randomUUID().toString() }
    val end = remember(viewModel, device.address, id) {
        { viewModel.endVisit(device.address, id) }
    }
    DisposableEffect(viewModel, device.address, device.id, id, activity) {
        viewModel.beginVisit(device.address, device.id, id)
        onDispose {
            if (activity?.isChangingConfigurations != true) end()
        }
    }
    return end
}
