package com.saschl.cameragps.ui.device

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.companion.CompanionDeviceManager
import android.companion.ObservingDevicePresenceRequest
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.device_pairing_unavailable
import cameragps.sharednew.generated.resources.dismiss_button
import cameragps.sharednew.generated.resources.guide_open_button
import cameragps.sharednew.generated.resources.m2_error_24px
import cameragps.sharednew.generated.resources.pairing_failed_device_message
import cameragps.sharednew.generated.resources.pairing_failed_hint_camera_pairing
import cameragps.sharednew.generated.resources.pairing_failed_hint_intro
import cameragps.sharednew.generated.resources.pairing_failed_hint_pairing_mode
import cameragps.sharednew.generated.resources.pairing_failed_hint_phone_pairing
import cameragps.sharednew.generated.resources.pairing_failed_title
import com.sasch.cameragps.sharednew.database.LogDatabase
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.database.getDatabaseBuilder
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleDialog
import com.sasch.cameragps.sharednew.ui.components.glass.DialogAction
import com.sasch.cameragps.sharednew.ui.device.autoOpenDeviceAddress
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.whatsnew.WhatsNewDialog
import com.sasch.cameragps.sharednew.whatsnew.WhatsNewState
import com.saschl.cameragps.AppServices
import com.saschl.cameragps.service.AssociatedDeviceCompat
import com.saschl.cameragps.service.BluetoothStateBroadcastReceiver
import com.saschl.cameragps.service.LocationSenderService
import com.saschl.cameragps.service.coordinator.DeviceRemovalCoordinator
import com.saschl.cameragps.service.getAssociatedDevices
import com.saschl.cameragps.ui.EnhancedLocationPermissionBox
import com.saschl.cameragps.ui.pairing.PendingPairingRequest
import com.saschl.cameragps.ui.pairing.PendingPairingRequestSaver
import com.saschl.cameragps.ui.pairing.PairingManager
import com.saschl.cameragps.ui.pairing.PairingRequestSource
import com.saschl.cameragps.ui.pairing.readBondState
import com.saschl.cameragps.ui.pairing.startDevicePresenceObservation
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import com.saschl.cameragps.utils.PreferencesManager
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import timber.log.Timber

@SuppressLint("MissingPermission")
@Composable
fun CameraDeviceManager(
    whatsNew: WhatsNewState? = null,
    startupPromptActive: Boolean = false,
    onSettingsClick: () -> Unit = {},
    onTroubleshootingClick: (GuideTopic?) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val deviceManager = context.getSystemService<CompanionDeviceManager>()
    val devicesDao = LogDatabase.getRoomDatabase(
        getDatabaseBuilder(context)
    ).cameraDeviceDao()
    val adapter = context.getSystemService<BluetoothManager>()?.adapter
    val locationManager = context.getSystemService<LocationManager>()

    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateFlow.collectAsState()

    var associatedDevices by remember {
        mutableStateOf(
            when {
                SCREENSHOT_MODE -> mockDevices
                deviceManager != null && adapter != null -> deviceManager.getAssociatedDevices(adapter)
                else -> emptyList()
            }
        )
    }

    var selectedDeviceAddress by rememberSaveable {
        mutableStateOf<String?>(null)
    }

    // Set once the user backs out of the detail screen to the list, so the
    // single-camera shortcut below does not bounce them straight back in.
    var autoOpenDismissed by rememberSaveable { mutableStateOf(false) }

    // Pairing requests live here, above the list/detail switch: opening a camera's page (also the
    // automatic one for a single camera) or recreating the screen must not swallow a request that
    // is being waited for. What is saved is only the address, where it came from and its number;
    // a restored request re-reads the association and the bond, it never starts a second pairing.
    var pendingPairing by rememberSaveable(stateSaver = PendingPairingRequestSaver) {
        mutableStateOf<PendingPairingRequest?>(null)
    }
    var pairingAttempts by rememberSaveable { mutableIntStateOf(0) }
    // The camera the system picker just returned. It stands in for its request until the refreshed
    // association list has it by address; from then on the list's entry is used.
    var pickedCamera by remember { mutableStateOf<AssociatedDeviceCompat?>(null) }

    // With exactly one saved camera the list adds nothing: open its detail screen
    // directly (computed, not an effect, so the list never flashes first).
    val effectiveDeviceAddress = selectedDeviceAddress ?: if (SCREENSHOT_MODE) {
        null
    } else {
        autoOpenDeviceAddress(associatedDevices.map { it.address }, autoOpenDismissed)
    }

    val selectedDevice = associatedDevices.firstOrNull() { it.address == effectiveDeviceAddress }

    val pendingRequest = pendingPairing
    val pendingCamera = pendingRequest?.let { request ->
        associatedDevices.firstOrNull { it.address.equals(request.address, ignoreCase = true) }
            ?: pickedCamera?.takeIf { it.address.equals(request.address, ignoreCase = true) }
    }

    var isBluetoothEnabled by remember {
        mutableStateOf(adapter?.isEnabled == true)
    }

    var isLocationEnabled by remember {
        mutableStateOf(
            locationManager?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true ||
                    locationManager?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true
        )
    }

    val pairingFailedAddress by AppServices.from(context).pairingFailedDevice.collectAsState()
    // Suppresses re-showing the pairing-failure dialog for the same device: the failed
    // camera keeps auto-reconnecting and may exhaust its pairing retries repeatedly.
    // AppServices clears pairingFailedDevice on a successful handshake, which re-arms it.
    var dismissedPairingFailedAddress by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(pairingFailedAddress) {
        if (pairingFailedAddress == null) {
            dismissedPairingFailedAddress = null
        }
    }

    LaunchedEffect(associatedDevices) {
        if (SCREENSHOT_MODE) return@LaunchedEffect
        associatedDevices.forEach {
            devicesDao.insertDevice(
                CameraDevice(
                    deviceName = it.name,
                    mac = it.address.uppercase(),
                    alwaysOnEnabled = false,
                    deviceEnabled = true,
                )
            )
        }
    }

    DisposableEffect(context) {
        val bluetoothReceiver = BluetoothStateBroadcastReceiver { enabled ->
            isBluetoothEnabled = enabled
        }

        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        ContextCompat.registerReceiver(
            context.applicationContext,
            bluetoothReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        onDispose {
            context.applicationContext.unregisterReceiver(bluetoothReceiver)
        }
    }

    LaunchedEffect(lifecycleState) {
        if (SCREENSHOT_MODE || deviceManager == null || adapter == null) return@LaunchedEffect
        when (lifecycleState) {
            Lifecycle.State.RESUMED -> {
                associatedDevices = deviceManager.getAssociatedDevices(adapter)
                isBluetoothEnabled = adapter.isEnabled
                isLocationEnabled =
                    locationManager?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true ||
                            locationManager?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true
            }

            else -> { /* No action needed */
            }
        }
    }

    if (!SCREENSHOT_MODE && whatsNew?.pending == true && !startupPromptActive &&
        lifecycleState == Lifecycle.State.RESUMED && selectedDevice == null &&
        (pairingFailedAddress == null || pairingFailedAddress == dismissedPairingFailedAddress)
    ) {
        whatsNew.release?.let { WhatsNewDialog(it, onDismiss = whatsNew::dismiss) }
    }

    if (deviceManager == null || adapter == null) {
        Text(
            text = stringResource(Res.string.device_pairing_unavailable),
            style = AlphaType.Body,
            color = AlphaTheme.colors.textSecondary,
        )
    } else {
        val refreshAssociations: () -> Unit = {
            associatedDevices = deviceManager.getAssociatedDevices(adapter)
        }

        // A new association ends here: saving, enabling and observing the camera, or only refreshing
        // the list when the user left its pairing.
        val pairingHandoff = remember(deviceManager, adapter) {
            AssociatedPairingHandoff(
                devices = devicesDao,
                appEnabled = { PreferencesManager.isAppEnabled(context) },
                associationIdOf = { address ->
                    deviceManager.getAssociatedDevices(adapter)
                        .firstOrNull { it.address.equals(address, ignoreCase = true) }?.id
                },
                compareAssociationId = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
                startObservation = { address, associationId ->
                    startDevicePresenceObservation(deviceManager, address, associationId)
                },
                refreshAssociations = refreshAssociations,
            )
        }
        val pairingRequests = remember(deviceManager, adapter) {
            DevicePairingRequests(
                current = { pendingPairing },
                publish = { pendingPairing = it },
                nextAttempt = {
                    pairingAttempts += 1
                    pairingAttempts
                },
                newAssociation = pairingHandoff,
                refreshAssociations = refreshAssociations,
            )
        }

        // The shown camera page's Connect button: the only entry that may pair a saved camera again,
        // and the only one that may re-enable it.
        val connectGate = selectedDevice?.let { pageCamera ->
            val pageViewModel = rememberDeviceDetailViewModel(pageCamera, deviceManager)
            remember(pageCamera.address) {
                DeviceConnectGate(
                    address = pageCamera.address,
                    readBondState = { readBondState(context, pageCamera.address) },
                    connect = { pageViewModel.connect(pageCamera.address) },
                    requestPairing = {
                        pairingRequests.request(pageCamera.address, PairingRequestSource.DeviceConnect)
                    },
                )
            }
        }
        // The page is gone (Back, camera removed, another page shown): from now on a late bond of its
        // request reconnects nothing.
        DisposableEffect(connectGate) {
            onDispose { connectGate?.retire() }
        }

        // A request only outlives its owner while its camera is still there: the association must
        // still exist, and a Connect request also needs the camera page that asked for it.
        LaunchedEffect(pendingRequest, pendingCamera?.address, selectedDevice?.address) {
            val request = pendingRequest ?: return@LaunchedEffect
            if (pendingCamera == null) {
                pairingRequests.cameraGone(request)
            } else if (
                request.source == PairingRequestSource.DeviceConnect &&
                !selectedDevice.addressMatches(request.address)
            ) {
                pairingRequests.pageLeft(request.address)
            }
        }

        // Shared by the detail screen's Remove button and the list's swipe-to-delete
        val disassociateDevice: (AssociatedDeviceCompat) -> Unit = { device ->
            associatedDevices.find { ass -> ass.address == device.address }
                ?.let { foundDevice ->
                    Timber.i("Disassociating device: ${foundDevice.name} (${foundDevice.address})")
                    // A pairing waited for on this camera ends with the camera.
                    pairingRequests.cameraRemoved(foundDevice.address)
                    if (pickedCamera.addressMatches(foundDevice.address)) pickedCamera = null
                    scope.launch {

                        AppServices.from(context).wifiRemote.closeAndJoin(foundDevice.address)

                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                            deviceManager.stopObservingDevicePresence(
                                ObservingDevicePresenceRequest.Builder()
                                    .setAssociationId(foundDevice.id)
                                    .build()
                            )
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            @Suppress("DEPRECATION")
                            deviceManager.stopObservingDevicePresence(
                                foundDevice.address
                            )
                        }

                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            deviceManager.disassociate(foundDevice.id)
                        } else {
                            @Suppress("DEPRECATION")
                            deviceManager.disassociate(foundDevice.address)
                        }

                        // Delete must commit before the shutdown request: the service
                        // judges from the enabled-device count and must not see the
                        // removed device anymore (DeviceRemovalCoordinator serializes this).
                        DeviceRemovalCoordinator(devicesDao) { address ->
                            val serviceIntent = Intent(
                                context.applicationContext,
                                LocationSenderService::class.java
                            ).apply {
                                action =
                                    com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants.ACTION_REQUEST_SHUTDOWN
                            }
                            serviceIntent.putExtra("address", address)
                            context.startService(serviceIntent)
                        }.remove(CameraDevice(foundDevice.address.uppercase()))

                        associatedDevices =
                            deviceManager.getAssociatedDevices(adapter)
                    }
                    selectedDeviceAddress = null
                    // Removing one of several cameras must not auto-open the one left over.
                    autoOpenDismissed = true
                }
        }

        Box {
            if (selectedDevice == null) {
                EnhancedLocationPermissionBox {
                    DevicesScreen(
                        deviceManager = deviceManager,
                        isBluetoothEnabled = isBluetoothEnabled,
                        isLocationEnabled = isLocationEnabled,
                        associatedDevices = associatedDevices,
                        onPairingRequested = { camera ->
                            if (!SCREENSHOT_MODE) {
                                pickedCamera = camera
                                pairingRequests.request(camera.address, PairingRequestSource.NewAssociation)
                            }
                        },
                        onConnect = { device ->
                            if (!SCREENSHOT_MODE) {
                                selectedDeviceAddress = device.address
                            }
                        },
                        onDisassociate = disassociateDevice,
                        onSettingsClick = onSettingsClick,
                        onTroubleshootingClick = onTroubleshootingClick
                    )
                }
            } else {
                EnhancedLocationPermissionBox {
                deviceManager.getAssociatedDevices(adapter)
                    .find { it.address == selectedDevice?.address }?.id?.let {

                    DeviceDetailScreen(
                                device = selectedDevice!!,
                                deviceManager = deviceManager,
                                associationId = it,
                        onDisassociate = disassociateDevice,
                        onOpenTroubleshooting = onTroubleshootingClick,
                        onClose = {
                            selectedDeviceAddress = null
                            autoOpenDismissed = true
                            // Leaving the page ends a pairing its Connect button asked for.
                            pairingRequests.pageLeft(selectedDevice.address)
                        },
                        // The page's Connect button goes through its gate: a camera whose
                        // pairing was lost is paired again before it is connected.
                        onConnectRequested = connectGate?.let { gate ->
                            { address -> gate.connectRequested(address) }
                        },
                            )
                        }
                    }
            }
        }

        // The pairing dialog. It belongs to this screen, not to the list or the page behind it, so
        // neither the automatic step into a single camera's page nor a recreated screen swallows it.
        pendingRequest?.let { request ->
            pendingCamera?.let { camera ->
                PairingManager(
                    request = request,
                    deviceName = camera.name,
                    onBonded = {
                        pairingRequests.bonded(
                            request = request,
                            camera = AssociatedPairingTarget(camera.address, camera.name, camera.id),
                            // Only the camera page that asked reconnects, and only while it is still
                            // the page being shown.
                            reconnect = connectGate
                                ?.takeIf { it.owns(request.address) }
                                ?.let { gate -> { gate.pairingBonded() } },
                        )
                    },
                    onClosed = {
                        pairingRequests.closed(request)
                        if (pickedCamera.addressMatches(request.address)) pickedCamera = null
                    },
                    // A request blocked on Bluetooth being off reads again once it is back.
                    surroundingsChanged = isBluetoothEnabled,
                )
            }
        }

        pairingFailedAddress
            ?.takeIf { !SCREENSHOT_MODE && it != dismissedPairingFailedAddress }
            ?.let { failedAddress ->
                val failedDeviceName = associatedDevices
                    .find { it.address.equals(failedAddress, ignoreCase = true) }
                    ?.name
                    ?: failedAddress
                CapsuleDialog(
                    onDismissRequest = { dismissedPairingFailedAddress = failedAddress },
                    title = stringResource(Res.string.pairing_failed_title),
                    icon = painterResource(Res.drawable.m2_error_24px),
                    iconTint = AlphaTheme.colors.error,
                    confirm = DialogAction(
                        label = stringResource(Res.string.guide_open_button),
                        onClick = {
                            dismissedPairingFailedAddress = failedAddress
                            onTroubleshootingClick(null)
                        },
                    ),
                    dismiss = DialogAction(
                        label = stringResource(Res.string.dismiss_button),
                        onClick = { dismissedPairingFailedAddress = failedAddress },
                    ),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            stringResource(Res.string.pairing_failed_device_message, failedDeviceName),
                            stringResource(Res.string.pairing_failed_hint_intro),
                            stringResource(Res.string.pairing_failed_hint_pairing_mode),
                            stringResource(Res.string.pairing_failed_hint_camera_pairing),
                            stringResource(Res.string.pairing_failed_hint_phone_pairing),
                        ).forEach { line ->
                            Text(
                                text = line,
                                style = AlphaType.Body,
                                color = AlphaTheme.colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
    }
}

/** Whether [this] is the camera with [address]; false for no camera. */
private fun AssociatedDeviceCompat?.addressMatches(address: String): Boolean =
    this?.address?.equals(address, ignoreCase = true) == true
