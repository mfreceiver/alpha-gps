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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import cameragps.sharednew.generated.resources.wifi_entry_missing_camera
import cameragps.sharednew.generated.resources.wifi_remote_blocked_heading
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
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.ui.components.glass.glassContentSource
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleDialog
import com.sasch.cameragps.sharednew.ui.components.glass.DialogAction
import com.sasch.cameragps.sharednew.ui.components.motion.HostedPageEnter
import com.sasch.cameragps.sharednew.ui.components.motion.LocalSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.hostedContentReplacement
import com.sasch.cameragps.sharednew.ui.components.motion.rememberHostedPageSettled
import com.sasch.cameragps.sharednew.ui.device.LocalDeviceDetailTitleSceneKey
import com.sasch.cameragps.sharednew.ui.device.autoOpenDeviceAddress
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.saschl.cameragps.AppServices
import com.saschl.cameragps.service.AssociatedDeviceCompat
import com.saschl.cameragps.service.AssociatedDevicesRead
import com.saschl.cameragps.service.BluetoothStateBroadcastReceiver
import com.saschl.cameragps.service.LocationSenderService
import com.saschl.cameragps.service.coordinator.DeviceRemovalCoordinator
import com.saschl.cameragps.service.getAssociatedDevices
import com.saschl.cameragps.service.getCompanionAssociations
import com.saschl.cameragps.service.keepPrevious
import com.saschl.cameragps.ui.DeviceListTitleScenes
import com.saschl.cameragps.ui.DeviceTitleKey
import com.saschl.cameragps.ui.EnhancedLocationPermissionBox
import com.saschl.cameragps.ui.LocalDeviceListTitleScenes
import com.saschl.cameragps.ui.pairing.PendingPairingRequest
import com.saschl.cameragps.ui.pairing.PendingPairingRequestSaver
import com.saschl.cameragps.ui.pairing.PairingAssociation
import com.saschl.cameragps.ui.pairing.PairingManager
import com.saschl.cameragps.ui.pairing.PairingRequestSource
import com.saschl.cameragps.ui.pairing.readBondState
import com.saschl.cameragps.ui.pairing.startDevicePresenceObservation
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import timber.log.Timber

@SuppressLint("MissingPermission")
@Composable
fun CameraDeviceManager(
    photoTransferAddress: String? = null,
    onPhotoTransferRoute: (String?) -> Unit = {},
    onSettingsClick: () -> Unit = {},
    onTroubleshootingClick: (GuideTopic?) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val deviceManager = context.getSystemService<CompanionDeviceManager>()
    val services = AppServices.from(context)
    val adapter = context.getSystemService<BluetoothManager>()?.adapter
    val locationManager = context.getSystemService<LocationManager>()

    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateFlow.collectAsState()

    // Which cameras there are comes from the companion manager, and from Bluetooth how they are
    // called and whether they are paired. The read tells a missing Nearby devices permission apart
    // from an empty association list, so the screen keeps what it showed either way; the permission
    // itself is reported where the user can act on it, by a pairing request's own bond read.
    //
    // The list is built from the associations alone; a camera's record in the app is not made for
    // it here. An associated camera without a record shows as its association names it, not
    // connected, and opens a page that connects nothing by itself. The record is made by a
    // confirmed pairing (AssociatedPairingHandoff) or by the user's Connect on the camera page, so
    // a cancelled first pairing leaves no record behind: no camera reconnects on the app's next
    // start that the user never finished pairing.
    val initialAssociations = remember(deviceManager, adapter) {
        when {
            SCREENSHOT_MODE -> AssociatedDevicesRead.Loaded(mockDevices)
            deviceManager != null && adapter != null -> deviceManager.getAssociatedDevices(context, adapter)
            else -> AssociatedDevicesRead.Loaded(emptyList())
        }
    }
    var associatedDevices by remember {
        mutableStateOf(initialAssociations.keepPrevious(emptyList()))
    }
    // A read blocked by the missing permission keeps the previous list; the bookkeeping below must
    // not read "not in the list" as "camera removed" while that is the case.
    var associationsUnreadable by remember {
        mutableStateOf(initialAssociations is AssociatedDevicesRead.PermissionMissing)
    }
    // The gates are remembered per camera; this holder lets them read the current value without
    // being rebuilt whenever a read is blocked or works again.
    val associationsUnreadableState = rememberUpdatedState(associationsUnreadable)

    // How a camera is told apart from one that was removed and associated again under the same
    // address (by association id on API 33+, by the address alone before), and which association
    // the system has for it right now. Only the companion manager is asked, never Bluetooth.
    val associationIdentity = remember(deviceManager) {
        AssociationIdentity(
            idsIdentify = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
            associationOf = { address ->
                deviceManager?.getCompanionAssociations()
                    ?.firstOrNull { it.address.equals(address, ignoreCase = true) }
                    ?.let { PairingAssociation(address, it.id) }
            },
        )
    }

    val titleHost = LocalSceneTransitionHost.current
    val listState = rememberLazyListState()
    fun titleKey(camera: AssociatedDeviceCompat): DeviceTitleKey =
        DeviceTitleKey(associationIdentity.of(camera.address.uppercase(), camera.id))

    var openedTitle by remember { mutableStateOf<OpenedDeviceTitle?>(null) }
    var snapDeviceOpenFor by remember { mutableStateOf<DeviceTitleKey?>(null) }
    var snapListReturn by remember { mutableStateOf(false) }
    var selectedDeviceAddress by rememberSaveable {
        mutableStateOf<String?>(null)
    }

    // Set once the user backs out of the detail screen to the list, so the
    // single-camera shortcut below does not bounce them straight back in.
    var autoOpenDismissed by rememberSaveable { mutableStateOf(false) }

    // The camera whose ⓘ dialog is open in the device list (survives rotation; null = closed).
    // It lives here because the dialog's Connect control goes through the same gate as the camera
    // page's, and that gate is made here.
    var infoCameraAddress by rememberSaveable { mutableStateOf<String?>(null) }

    // Pairing requests live here, above the list/detail switch: opening a camera's page (also the
    // automatic one for a single camera) or recreating the screen must not swallow a request that
    // is being waited for. What is saved is only the address, where it came from and its number;
    // a restored request re-reads the association and the bond, it never starts a second pairing.
    var pendingPairing by rememberSaveable(stateSaver = PendingPairingRequestSaver) {
        mutableStateOf<PendingPairingRequest?>(null)
    }
    var pairingAttempts by rememberSaveable { mutableIntStateOf(0) }
    // The camera the system picker just returned. It stands in for its request only until the
    // refreshed association list first speaks about the address; once the list has the camera, or
    // has another association under the same address, it is dropped (see below), so a camera that
    // leaves the list later takes its request with it and a replacement is noticed at once.
    var pickedCamera by remember { mutableStateOf<AssociatedDeviceCompat?>(null) }
    // The name of the last camera the pending request was resolved to. A result that outlives its
    // camera (e.g. the association was replaced) still shows it instead of the raw address.
    var pendingCameraName by remember { mutableStateOf<String?>(null) }

    // With exactly one saved camera the list adds nothing: open its detail screen
    // directly (computed, not an effect, so the list never flashes first).
    // Keep auto-entry consumed even if a transient association read removes the detail
    // composable. The returned browser offers a retry instead of reopening a retired session.
    val photoEntryAttempted = rememberSaveable(photoTransferAddress) { mutableStateOf(false) }
    val effectiveDeviceAddress = photoTransferAddress ?: selectedDeviceAddress ?: if (SCREENSHOT_MODE) {
        null
    } else {
        autoOpenDeviceAddress(associatedDevices.map { it.address }, autoOpenDismissed)
    }

    val selectedDevice = associatedDevices.firstOrNull { it.address.equals(effectiveDeviceAddress, ignoreCase = true) }
    // The ⓘ dialog exists only while the list is shown.
    val infoCamera = if (selectedDevice == null) {
        infoCameraAddress?.let { address ->
            associatedDevices.firstOrNull { it.address.equals(address, ignoreCase = true) }
        }
    } else {
        null
    }

    val pendingRequest = pendingPairing
    // The camera a request is about is the association the request was made for, as the list has
    // it; under the same address the list may have another one meanwhile (API 33+).
    val pendingCamera = pendingRequest?.let { request ->
        pairingCameraOf(
            identity = associationIdentity,
            request = request,
            listed = associatedDevices,
            standIn = pickedCamera,
            associationOf = { camera -> associationIdentity.of(camera) },
        )
    }

    LaunchedEffect(pendingRequest?.owner, pendingCamera?.name) {
        when {
            pendingRequest == null -> pendingCameraName = null
            pendingCamera != null -> pendingCameraName = pendingCamera.name
        }
    }

    // Once the refreshed list has spoken about the address the picker returned, its stand-in is
    // dropped: either as the camera the request was made for, or as another association under the
    // same address, which the stand-in must not hide from the request (it then loses its camera).
    // A read the permission blocked says nothing: the list on screen is the previous one.
    LaunchedEffect(pendingRequest, associatedDevices, associationsUnreadable) {
        val request = pendingRequest ?: return@LaunchedEffect
        if (pickedCamera == null || associationsUnreadable) return@LaunchedEffect
        when (pickedCameraStateOf(associationIdentity, request, associatedDevices) { associationIdentity.of(it) }) {
            PickedCameraState.Listed, PickedCameraState.Replaced -> pickedCamera = null
            PickedCameraState.Unlisted -> Unit
        }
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

    val pairingFailedAddress by services.pairingFailedDevice.collectAsState()
    // Suppresses re-showing the pairing-failure dialog for the same device: the failed
    // camera keeps auto-reconnecting and may exhaust its pairing retries repeatedly.
    // AppServices clears pairingFailedDevice on a successful handshake, which re-arms it.
    var dismissedPairingFailedAddress by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(pairingFailedAddress) {
        if (pairingFailedAddress == null) {
            dismissedPairingFailedAddress = null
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
                val read = deviceManager.getAssociatedDevices(context, adapter)
                associationsUnreadable = read is AssociatedDevicesRead.PermissionMissing
                associatedDevices = read.keepPrevious(associatedDevices)
                isBluetoothEnabled = adapter.isEnabled
                isLocationEnabled =
                    locationManager?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true ||
                            locationManager?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true
            }

            else -> { /* No action needed */
            }
        }
    }

    if (deviceManager == null || adapter == null) {
        Text(
            text = stringResource(Res.string.device_pairing_unavailable),
            style = AlphaType.Body,
            color = AlphaTheme.colors.textSecondary,
        )
    } else {
        val refreshAssociations: () -> Unit = {
            val read = deviceManager.getAssociatedDevices(context, adapter)
            associationsUnreadable = read is AssociatedDevicesRead.PermissionMissing
            // A read the permission blocked is not an empty system: the list on screen stays.
            associatedDevices = read.keepPrevious(associatedDevices)
        }

        // A new association ends here: saving, enabling and observing the camera, or only refreshing
        // the list when the user left its pairing.
        val pairingHandoff = remember(deviceManager, adapter) {
            AssociatedPairingHandoff(
                requests = services.connectionRequests,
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
                identity = associationIdentity,
                newAssociation = pairingHandoff,
                refreshAssociations = refreshAssociations,
            )
        }

        // Two Connect buttons may pair a saved camera again, and they are the only entries that
        // may re-enable it: the shown camera page's, and the one in the list's ⓘ dialog. (The
        // photo transfer entry, automatic reconnects and service callbacks never come through
        // them.) Each gate belongs to its page or dialog and is retired with it.
        val pageConnectGate = selectedDevice?.let { pageCamera ->
            val pageViewModel = rememberDeviceDetailViewModel(pageCamera, deviceManager)
            // Keyed by the association, not only the address: a camera removed and associated
            // again under the same address is another one, with its own gate.
            remember(pageCamera.address, pageCamera.id) {
                val pageAssociation = associationIdentity.of(pageCamera)
                DeviceConnectGate(
                    address = pageCamera.address,
                    readBondState = { readBondState(context, pageCamera.address) },
                    connect = { pageViewModel.connect(pageCamera.address, pageAssociation.associationId) },
                    requestPairing = {
                        pairingRequests.request(
                            pageAssociation,
                            PairingRequestSource.DeviceConnect,
                        )
                    },
                    associationState = {
                        // A blocked list read leaves the association unknown, not changed: only the
                        // prompt path is open then, and it never connects (the bond may read as
                        // paired while nothing confirmed that it is still this camera).
                        when {
                            associationsUnreadableState.value -> AssociationState.Blocked
                            associationIdentity.isStill(pageAssociation) -> AssociationState.Current
                            else -> AssociationState.Changed
                        }
                    },
                )
            }
        }
        // The page is gone (Back, camera removed, another page shown): from now on a late bond of
        // its request reconnects nothing.
        DisposableEffect(pageConnectGate) {
            onDispose { pageConnectGate?.retire() }
        }
        val infoConnectGate = infoCamera?.let { dialogCamera ->
            val dialogViewModel = rememberDeviceDetailViewModel(dialogCamera, deviceManager)
            remember(dialogCamera.address, dialogCamera.id) {
                val dialogAssociation = associationIdentity.of(dialogCamera)
                DeviceConnectGate(
                    address = dialogCamera.address,
                    readBondState = { readBondState(context, dialogCamera.address) },
                    connect = { dialogViewModel.connect(dialogCamera.address, dialogAssociation.associationId) },
                    requestPairing = {
                        pairingRequests.request(
                            dialogAssociation,
                            PairingRequestSource.DeviceConnect,
                        )
                    },
                    associationState = {
                        when {
                            associationsUnreadableState.value -> AssociationState.Blocked
                            associationIdentity.isStill(dialogAssociation) -> AssociationState.Current
                            else -> AssociationState.Changed
                        }
                    },
                )
            }
        }
        // The dialog is closed (or its camera is gone): the same for its request.
        DisposableEffect(infoConnectGate) {
            onDispose { infoConnectGate?.retire() }
        }
        // Only one of the two exists at a time: the dialog lives in the list, the page replaces it.
        val connectGate = pageConnectGate ?: infoConnectGate

        // A request only outlives its owner while its camera is still there as the association it
        // was made for, and a Connect request only while the page or the ⓘ dialog that asked for
        // it is still shown.
        LaunchedEffect(
            pendingRequest,
            pendingCamera?.address,
            pendingCamera?.id,
            selectedDevice?.address,
            selectedDevice?.id,
            infoCamera?.address,
            infoCamera?.id,
            associationsUnreadable,
        ) {
            val request = pendingRequest ?: return@LaunchedEffect
            when (
                lostRequestOf(
                    request = request,
                    cameraThere = pendingCamera != null,
                    ownerShown = selectedDevice.addressMatches(request.address) ||
                        infoCamera.addressMatches(request.address),
                    // A list the permission blocked cannot tell a removed camera from a hidden one.
                    associationsReadable = !associationsUnreadable,
                )
            ) {
                LostRequest.Camera -> pairingRequests.cameraGone(request)
                LostRequest.Owner -> pairingRequests.pageLeft(request.address)
                null -> Unit
            }
        }

        // Shared by the detail screen's Remove button and the device page's own removal entry
        val disassociateDevice: (AssociatedDeviceCompat) -> Unit = { device ->
            associatedDevices.find { ass ->
                associationIdentity.matches(associationIdentity.of(device), associationIdentity.of(ass))
            }
                ?.let { foundDevice ->
                    Timber.i("Disassociating device: ${foundDevice.name} (${foundDevice.address})")
                    // A pairing waited for on this camera ends with the camera.
                    pairingRequests.cameraRemoved(foundDevice.address)
                    if (pickedCamera.addressMatches(foundDevice.address)) pickedCamera = null
                    scope.launch {

                        services.closeWifiIfStarted(foundDevice.address)
                        if (!associationIdentity.isStill(associationIdentity.of(foundDevice))) return@launch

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

                        // Explicit removal retires the association's waiters and GATT before
                        // this address can be used by a replacement association.
                        services.connectionRequests.retireAssociation(foundDevice.address, foundDevice.id)
                        services.transport.disconnectDevice(foundDevice.address)

                        // Delete must commit before the shutdown request: the service
                        // judges from the enabled-device count and must not see the
                        // removed device anymore (DeviceRemovalCoordinator serializes this).
                        DeviceRemovalCoordinator(services.deviceDao) { address ->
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

                        if (photoTransferAddress.equals(foundDevice.address, ignoreCase = true)) {
                            onPhotoTransferRoute(null)
                        }
                        refreshAssociations()
                    }
                    selectedDeviceAddress = null
                    // Removing one of several cameras must not auto-open the one left over.
                    autoOpenDismissed = true
                }
        }

        val settled = rememberHostedPageSettled()
        Box {
            if (selectedDevice == null) {
                val scenes = DeviceListTitleScenes(
                    keyOf = ::titleKey,
                    capture = { camera, name ->
                        if (!SCREENSHOT_MODE && selectedDeviceAddress == null && photoTransferAddress == null) {
                            val key = titleKey(camera)
                            snapListReturn = false
                            val reversing = titleHost?.active?.value?.key == key ||
                                titleHost?.pending?.value?.let { it.key == key && it.returning } == true
                            titleHost?.captureTitle(key)
                            val captured = titleHost?.pending?.value?.key == key
                            openedTitle = if (captured) OpenedDeviceTitle(key, name) else null
                            snapDeviceOpenFor = key.takeIf { captured || reversing }
                            Timber.i("Device title capture key=$key captured=$captured reversing=$reversing")
                        }
                    },
                )
                HostedPageEnter(settled && !snapListReturn, shiftFromEnd = true, shiftY = 0.dp) {
                    EnhancedLocationPermissionBox(
                        modifier = Modifier.glassContentSource(enabled = photoTransferAddress == null),
                    ) {
                        CompositionLocalProvider(LocalDeviceListTitleScenes provides scenes) {
                            DevicesScreen(
                                listState = listState,
                                deviceManager = deviceManager,
                                isBluetoothEnabled = isBluetoothEnabled,
                                isLocationEnabled = isLocationEnabled,
                                associatedDevices = associatedDevices,
                                onPairingRequested = { camera ->
                                    if (!SCREENSHOT_MODE) {
                                        pickedCamera = camera
                                        pairingRequests.request(
                                            associationIdentity.of(camera),
                                            PairingRequestSource.NewAssociation,
                                        )
                                    }
                                },
                                onConnect = { device ->
                                    if (!SCREENSHOT_MODE) {
                                        if (photoTransferAddress != null &&
                                            !photoTransferAddress.equals(device.address, ignoreCase = true)
                                        ) {
                                            Timber.i("Wi-Fi entry route closed: another camera selected")
                                            onPhotoTransferRoute(null)
                                        }
                                        selectedDeviceAddress = device.address
                                    }
                                },
                                onDisassociate = disassociateDevice,
                                onSettingsClick = onSettingsClick,
                                onTroubleshootingClick = onTroubleshootingClick,
                                // Not readable (permission missing): the list must not pass for empty.
                                associationsUnreadable = associationsUnreadable,
                                infoAddress = infoCameraAddress,
                                onInfoAddressChange = { infoCameraAddress = it },
                                // The ⓘ dialog's Connect goes through its own gate, like the page's.
                                onConnectRequested = infoConnectGate?.let { gate ->
                                    { address -> gate.connectRequested(address) }
                                },
                            )
                        }
                    }
                }
            } else {
                val page = selectedDevice
                val key = titleKey(page)
                val opened = openedTitle?.takeIf { it.key == key && photoTransferAddress == null }
                val snap = photoTransferAddress == null && snapDeviceOpenFor == key
                if (opened != null && titleHost != null) {
                    // Diagnosis for the "list → page with no flight" report. The page is
                    // committed instantly either way; this only records whether the captured
                    // handoff took off, and how long the destination's first layout took.
                    val pendingState = titleHost.pending
                    val activeState = titleHost.active
                    LaunchedEffect(opened.key, opened.name) {
                        val enteredAt = withFrameNanos { it }
                        val first = select {
                            async { snapshotFlow { activeState.value?.key }.first { it == opened.key } }
                                .onAwait { "flightStarted" }
                            async { snapshotFlow { pendingState.value?.key }.first { it != opened.key } }
                                .onAwait { "handoffLost" }
                        }
                        val atMs = withFrameNanos { (it - enteredAt) / 1_000_000 }
                        val flying = activeState.value?.key == opened.key
                        Timber.i(
                            "Device title handoff key=${opened.key} " +
                                if (flying) "flightStarted at ${atMs}ms" else "lost with no flight at ${atMs}ms",
                        )
                    }
                }
                HostedPageEnter(settled && !snap, shiftFromEnd = true, shiftY = 0.dp) {
                    EnhancedLocationPermissionBox {
                        CompositionLocalProvider(LocalDeviceDetailTitleSceneKey provides { title ->
                            opened?.key?.takeIf { title == opened.name }
                        }) {
                            // The association id is the one the list's entry was read with. The companion
                            // manager is not asked again for it on every recomposition: that read belongs
                            // to the refreshes of the list, and it is the list that says whether the camera
                            // is still associated at all.
                            DeviceDetailScreen(
                                device = page,
                                photoEntryAttempted = photoEntryAttempted,
                                photoTransferOpen = page.address.equals(photoTransferAddress, ignoreCase = true),
                                onPhotoTransferOpenChange = { open ->
                                    Timber.i("Wi-Fi entry purpose=Browse routeOpen=$open")
                                    onPhotoTransferRoute(page.address.takeIf { open })
                                },
                                deviceManager = deviceManager,
                                associationId = page.id,
                                isCurrentAssociation = { associationIdentity.isStill(associationIdentity.of(page)) },
                                onDisassociate = disassociateDevice,
                                onOpenTroubleshooting = onTroubleshootingClick,
                                onClose = close@{
                                    if (selectedDeviceAddress == null && autoOpenDismissed) return@close
                                    snapListReturn = opened?.key?.let { sceneKey ->
                                        val interrupted = titleHost?.active?.value?.key == sceneKey ||
                                            titleHost?.pending?.value?.key == sceneKey
                                        titleHost?.captureTitle(sceneKey, returning = true)
                                        interrupted || titleHost?.pending?.value?.key == sceneKey
                                    } == true
                                    openedTitle = null
                                    snapDeviceOpenFor = null
                                    selectedDeviceAddress = null
                                    autoOpenDismissed = true
                                    // Leaving the page ends a pairing its Connect button asked for.
                                    pairingRequests.pageLeft(page.address)
                                },
                                // The page's Connect button goes through its gate: a camera whose
                                // pairing was lost is paired again before it is connected.
                                onConnectRequested = connectGate?.let { gate ->
                                    { address -> gate.connectRequested(address) }
                                },
                                initialName = opened?.name,
                            )
                        }
                    }
                }
            }
        }

        // An empty association read can be transient. Keep the saved route until the camera
        // reappears or the user explicitly leaves it.
        if (photoTransferAddress != null && selectedDevice == null) {
            LaunchedEffect(photoTransferAddress, associationsUnreadable) {
                Timber.w("Wi-Fi entry purpose=Browse camera missing unreadable=$associationsUnreadable count=${associatedDevices.size}")
            }
            PhotoTransferMissingCameraNotice {
                Timber.i("Wi-Fi entry purpose=Browse missing camera dismissed")
                onPhotoTransferRoute(null)
            }
        }

        // The pairing dialog. It belongs to this screen, not to the list or the page behind it, so
        // neither the automatic step into a single camera's page nor a recreated screen swallows it.
        pendingRequest?.let { request ->
            val camera = pendingCamera
            // A terminal result is shown even when the association it was made for is gone, and a
            // request whose list the permission blocked is shown as well, so its dialog (with the
            // way to the permission) stays reachable until the system can be read again.
            if (camera != null || request.consumed || associationsUnreadable) {
                val cameraName = camera?.name ?: pendingCameraName ?: request.address
                PairingManager(
                    request = request,
                    deviceName = cameraName,
                    onBonded = {
                        pairingRequests.bonded(
                            request = request,
                            deviceName = cameraName,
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
                        pendingCameraName = null
                    },
                    // A request blocked on Bluetooth reads again once it is back; a wait whose list
                    // became unreadable (the permission went away) re-reads too, so it shows that
                    // reason instead of running into the deadline.
                    surroundingsChanged = listOf(isBluetoothEnabled, associationsUnreadable),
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
                    iconTint = AlphaTheme.colors.danger,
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
                        val reason = stringResource(Res.string.pairing_failed_device_message, failedDeviceName)
                        Text(
                            text = reason,
                            modifier = Modifier.hostedContentReplacement(reason),
                            style = AlphaType.Body,
                            color = AlphaTheme.colors.textSecondary,
                        )
                        listOf(
                            stringResource(Res.string.pairing_failed_hint_intro),
                            stringResource(Res.string.pairing_failed_hint_pairing_mode),
                            stringResource(Res.string.pairing_failed_hint_camera_pairing),
                            stringResource(Res.string.pairing_failed_hint_phone_pairing),
                        ).forEach { line ->
                            Text(
                                text = line,
                                style = AlphaType.Body,
                                color = AlphaTheme.colors.textSecondary,
                            )
                        }
                    }
                }
            }
    }
}

private data class OpenedDeviceTitle(val key: DeviceTitleKey, val name: String)

/** Whether [this] is the camera with [address]; false for no camera. */
private fun AssociatedDeviceCompat?.addressMatches(address: String): Boolean =
    this?.address?.equals(address, ignoreCase = true) == true


@Composable
internal fun PhotoTransferMissingCameraNotice(onLeave: () -> Unit) {
    CapsuleDialog(
        onDismissRequest = onLeave,
        title = stringResource(Res.string.wifi_remote_blocked_heading),
        message = stringResource(Res.string.wifi_entry_missing_camera),
        confirm = DialogAction(stringResource(Res.string.dismiss_button), onClick = onLeave),
        dismiss = null,
    )
}
