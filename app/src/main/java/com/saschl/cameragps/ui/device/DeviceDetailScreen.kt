package com.saschl.cameragps.ui.device

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.companion.CompanionDeviceManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.RequiresPermission
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import com.sasch.cameragps.sharednew.bluetooth.coordinator.GpsRecoveryBaseline
import com.sasch.cameragps.sharednew.ui.components.glass.GlassScrollingScaffold
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassOverlayHost
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassNavigationTarget
import com.sasch.cameragps.sharednew.ui.components.glass.isScrolledUnderTopBar
import com.sasch.cameragps.sharednew.ui.components.motion.HostedPageEnter
import com.sasch.cameragps.sharednew.ui.components.motion.LocalSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.rememberHostedPageSettled
import com.sasch.cameragps.sharednew.ui.device.DeviceBondSnapshot
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionStatus
import com.sasch.cameragps.sharednew.ui.device.DeviceDetailContent
import com.sasch.cameragps.sharednew.ui.device.DeviceDetailTopBar
import com.sasch.cameragps.sharednew.ui.device.ToolPurpose
import com.sasch.cameragps.sharednew.ui.device.DeviceDialogRoute
import com.sasch.cameragps.sharednew.ui.device.DeviceDialogs
import com.sasch.cameragps.sharednew.ui.device.deviceConnectionStatus
import com.sasch.cameragps.sharednew.ui.device.rememberDeviceDialogRoute
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import com.sasch.cameragps.sharednew.ui.remote.RemoteControlChooserScreen
import com.sasch.cameragps.sharednew.ui.remote.RemoteRoute
import com.sasch.cameragps.sharednew.ui.remote.ToolHandoffPage
import com.sasch.cameragps.sharednew.ui.remote.remoteRouteOf
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import com.saschl.cameragps.service.AssociatedDeviceCompat
import com.saschl.cameragps.ui.pairing.PairingBondState
import com.saschl.cameragps.ui.pairing.readBondState
import com.saschl.cameragps.utils.PreferencesManager

/**
 * Device page host: title = camera name, back and Ⓘ as icon buttons on a transparent
 * [DeviceDetailTopBar] over the app's [com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground]. Back only
 * leaves the page; Bluetooth stays as it is (a disconnect is an explicit, confirmed action).
 *
 * [onConnectRequested] takes the page's Connect control over, by address: the host then reads the
 * real bond first and pairs the camera before connecting it if the pairing was lost. Null keeps
 * the direct manual connect. The indicator strip and the Ⓘ dialog share this route.
 */
@Composable
@RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
fun DeviceDetailScreen(
    device: AssociatedDeviceCompat,
    deviceManager: CompanionDeviceManager,
    onDisassociate: (device: AssociatedDeviceCompat) -> Unit,
    associationId: Int,
    isCurrentAssociation: () -> Boolean,
    onClose: () -> Unit,
    photoTransferOpen: Boolean,
    photoEntryAttempted: MutableState<Boolean>,
    onPhotoTransferOpenChange: (Boolean) -> Unit,
    onOpenTroubleshooting: (GuideTopic?) -> Unit = {},
    onConnectRequested: ((address: String) -> Unit)? = null,
    initialName: String? = null,
) {
    // R1/R2 remote shooting: in-page routes (the picker never connects by itself).
    var remoteRoute by rememberSaveable(device.address, device.id) { mutableStateOf(RemoteRoute.None.name) }
    var gpsRecoveryBaseline by remember(device.address, device.id) { mutableStateOf<GpsRecoveryBaseline?>(null) }
    val viewModel = rememberDeviceDetailViewModel(device, deviceManager)
    val endVisit = rememberDeviceVisit(device, viewModel)
    val context = LocalContext.current
    val activity = context.activity()
    val sceneHost = LocalSceneTransitionHost.current
    val cameraKey = "${device.address.uppercase()}/$associationId"
    val photoHandoffKey = "$cameraKey/tool/photo"
    val remoteHandoffKey = "$cameraKey/tool/remote"
    var snapToolEntry by remember(cameraKey) { mutableStateOf(false) }
    var snapDeviceReturn by remember(cameraKey) { mutableStateOf(false) }
    fun closeTool(key: String, close: () -> Unit) {
        snapDeviceReturn = sceneHost?.active?.value?.key == key ||
            sceneHost?.pending?.value?.let { it.key == key && !it.returning } == true
        close()
    }
    val closePage = {
        endVisit()
        viewModel.abandonPhotoTransfer()
        onClose()
    }
    // The list row already showed this name; until the record is read the page must not fall back
    // to the Bluetooth name and then fly the custom name in a frame later.
    val listedName = remember(device.address, device.id) { initialName ?: device.name }
    val resolvedName = viewModel.uiState.collectAsState().value.deviceName.ifEmpty { listedName }
    val settled = rememberHostedPageSettled()
    // Remote shooting needs the camera's Bluetooth link first: without it the Wi-Fi report would
    // be about the phone, not about why the camera cannot be reached.
    val session by remember(device.address, viewModel) { viewModel.observeSession(device.address) }
        .collectAsState(viewModel.sessions.value[device.address.uppercase()])
    val bluetoothReady = deviceConnectionStatus(session) == DeviceConnectionStatus.Connected
    val openRemoteEntry: () -> Unit = {
        snapToolEntry = sceneHost?.pending?.value?.key == remoteHandoffKey &&
            !context.hasAutomaticWifiEntryPermissions()
        if (snapToolEntry) sceneHost?.cancel()
        viewModel.abandonPhotoTransfer()
        timber.log.Timber.i("Wi-Fi entry purpose=RemoteControl routeOpen=true")
        remoteRoute = RemoteRoute.Wifi.name
    }
    // Keep the footer's viewport across a tool visit so a return can find the same visible button.
    val scroll = rememberScrollState()
    if (photoTransferOpen) {
        val enterTool = remember(cameraKey) { settled && !snapToolEntry }
        SideEffect { snapToolEntry = false }
        ToolHandoffPage(enterTool, openingKey = photoHandoffKey) {
            AndroidWifiRemoteScreen(device.address, photoEntryAttempted, onClose = {
                closeTool(photoHandoffKey) { onPhotoTransferOpenChange(false) }
            })
        }
        return
    }
    when (remoteRouteOf(remoteRoute)) {
        RemoteRoute.None -> Unit
        RemoteRoute.Chooser -> {
            HostedPageEnter(
                settled, Modifier.fillMaxSize(), shiftY = MotionTokens.PanelShift,
            ) {
                RemoteControlChooserScreen(
                    bluetoothReady = bluetoothReady,
                    onBle = { remoteRoute = RemoteRoute.Ble.name },
                    onWifi = { remoteRoute = RemoteRoute.Wifi.name },
                    onBack = { remoteRoute = RemoteRoute.None.name },
                )
            }
            return
        }
        RemoteRoute.Ble -> {
            HostedPageEnter(
                settled, Modifier.fillMaxSize(), shiftY = MotionTokens.PanelShift,
            ) {
                AndroidBleShutterScreen(
                    identifier = device.address,
                    deviceName = device.name,
                    isCustomName = resolvedName != device.name,
                    onClose = { remoteRoute = RemoteRoute.None.name },
                    onLeft = { gpsRecoveryBaseline = it },
                    onOpenGuide = { onOpenTroubleshooting(it) },
                    onSwitchToWifi = { remoteRoute = RemoteRoute.Wifi.name },
                    displayName = resolvedName,
                )
            }
            return
        }
        RemoteRoute.Wifi -> {
            val enterTool = remember(cameraKey) { settled && !snapToolEntry }
            SideEffect { snapToolEntry = false }
            ToolHandoffPage(enterTool, openingKey = remoteHandoffKey) {
                AndroidWifiRemoteControlScreen(
                    identifier = device.address,
                    onClose = { closeTool(remoteHandoffKey) { remoteRoute = RemoteRoute.None.name } },
                    onFallbackToBle = { remoteRoute = RemoteRoute.Ble.name },
                )
            }
            return
        }
    }
    val bond = rememberDeviceBondSnapshot(device.address, associationId, isCurrentAssociation)
    var dialogRoute by rememberDeviceDialogRoute(device.address to device.id)
    val overlayHost = LocalGlassOverlayHost.current
    val deviceRecord by rememberDeviceRecord(device.address)
    val bluetoothName = device.bluetoothName ?: device.name

    val enterDevice = remember(cameraKey) { settled && !snapDeviceReturn }
    SideEffect { snapDeviceReturn = false }
    ToolHandoffPage(enterDevice, returnKeys = setOf(photoHandoffKey, remoteHandoffKey)) {
        GlassScrollingScaffold(
            contentIsBackdropSource = false,
            topBar = {
                DeviceDetailTopBar(
                    title = resolvedName,
                    bluetoothName = bluetoothName,
                    model = deviceRecord?.model,
                    firmware = deviceRecord?.firmware,
                    scrolled = scroll.isScrolledUnderTopBar,
                    // The row itself is the record: until its model arrives the caption stays
                    // empty instead of flashing the Bluetooth name first.
                    identityLoaded = deviceRecord != null,
                    onBack = closePage,
                    onInfo = { dialogRoute = DeviceDialogRoute.Info },
                )
            },
        ) { innerPadding ->
            // An open in-tree dialog handles Back itself (closes the dialog, not the page).
            NavigationBackHandler(
                state = rememberNavigationEventState(NavigationEventInfo.None),
                isBackEnabled = overlayHost?.hasOverlay != true,
                onBackCompleted = closePage,
            )

            DeviceDetailContent(
                onWifiRemote = {
                    snapToolEntry = sceneHost?.pending?.value?.key == photoHandoffKey &&
                        (!context.hasAutomaticWifiEntryPermissions() ||
                            !PreferencesManager.isWifiRemoteNoticeAcknowledged(context))
                    if (snapToolEntry) sceneHost?.cancel()
                    onPhotoTransferOpenChange(true)
                },
                onRemoteControl = {
                    // Bluetooth first, exactly like photo transfer: no Wi-Fi report about the
                    // phone while the camera itself is not reachable over Bluetooth. The request
                    // rides the photo-entry state machine, so a failed, cancelled or abandoned
                    // attempt never opens the tool later.
                    val ready = deviceConnectionStatus(viewModel.sessions.value[device.address.uppercase()]) ==
                        DeviceConnectionStatus.Connected
                    if (!ready) {
                        if (sceneHost?.pending?.value?.key == remoteHandoffKey) sceneHost.cancel()
                        // The link may have dropped between the ready event and this tap: retire the
                        // entry it left behind, or it would stay on "opening" forever.
                        viewModel.abandonPhotoTransfer()
                        viewModel.requestPhotoTransfer(device.address, device.id, ToolPurpose.Remote)
                    } else {
                        openRemoteEntry()
                    }
                },
                gpsRecoveryBaseline = gpsRecoveryBaseline,
                onGpsRecoveryResolved = { gpsRecoveryBaseline = null },
                onOpenTroubleshooting = {
                    viewModel.abandonPhotoTransfer()
                    onOpenTroubleshooting(it)
                },
                viewModel = viewModel,
                deviceId = device.address,
                deviceName = device.name,
                contentPadding = innerPadding,
                scrollState = scroll,
                bond = bond,
                onConnectRequested = onConnectRequested?.let { request -> { request(device.address) } },
                connectionAssociationId = device.id,
                keepPhotoWaitOnDispose = { activity?.isChangingConfigurations == true },
                photoHandoffKey = photoHandoffKey,
                remoteHandoffKey = remoteHandoffKey,
                // Recovery for a link that fails on the phone's side: hand the user over to the
                // screen that fixes it. Only that screen is opened; the connection stays theirs.
                onOpenBluetoothSettings = {
                    context.openPhoneSettings(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                },
                onOpenAppSettings = {
                    context.openPhoneSettings(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null),
                        ),
                    )
                },
            )
        }
    }

    // Leaving the page for another root destination retires a waiting tool request at once: the
    // slide takes 280 ms and a link that comes up inside it must not open the tool behind us.
    val navigationTarget = LocalGlassNavigationTarget.current
    LaunchedEffect(navigationTarget) { if (!navigationTarget) viewModel.abandonPhotoTransfer() }

    DeviceDialogs(
        route = dialogRoute,
        onRoute = { dialogRoute = it },
        viewModel = viewModel,
        deviceId = device.address,
        deviceName = resolvedName,
        bluetoothName = bluetoothName,
        deviceRecord = deviceRecord,
        // Still the caller's second confirmation path: the route's confirm step runs first.
        onDelete = {
            viewModel.abandonPhotoTransfer()
            onDisassociate(device)
        },
        // The Ⓘ dialog's Connect goes through the page's gate too, like the indicator strip's: a
        // camera whose pairing was lost is paired again before it is connected.
        onConnectRequested = onConnectRequested?.let { request -> { request(device.address) } },
        connectionAssociationId = device.id,
    )
}

/**
 * Opens one of the phone's settings screens. False when this phone has no such screen (or will
 * not show it), so the page reports that instead of pretending the settings opened.
 */
private fun Context.openPhoneSettings(intent: Intent): Boolean =
    try {
        startActivity(intent)
        true
    } catch (e: RuntimeException) {
        timber.log.Timber.w(e, "Could not open the phone settings")
        false
    }

/** Visual check only. WifiEntry owns requesting permissions and starting the visit. */
private fun Context.hasAutomaticWifiEntryPermissions(): Boolean {
    fun granted(permission: String) = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    if (Build.VERSION.SDK_INT >= 37 && !granted("android.permission.ACCESS_LOCAL_NETWORK")) return false
    return if (Build.VERSION.SDK_INT >= 33) granted(Manifest.permission.NEARBY_WIFI_DEVICES)
    else granted(Manifest.permission.ACCESS_FINE_LOCATION) && granted(Manifest.permission.ACCESS_COARSE_LOCATION)
}


/** Read on visible lifecycle events and Bluetooth broadcasts. Connect still rechecks the bond itself. */
@Composable
private fun rememberDeviceBondSnapshot(
    address: String,
    associationId: Int,
    isCurrentAssociation: () -> Boolean,
): DeviceBondSnapshot? {
    val context = LocalContext.current
    val currentAssociation by rememberUpdatedState(isCurrentAssociation)
    var state by remember(address, associationId) { mutableStateOf<DeviceBondSnapshot?>(null) }
    fun refresh() {
        state = when (readBondState(context, address)) {
            PairingBondState.PermissionMissing -> DeviceBondSnapshot.PermissionMissing
            PairingBondState.BluetoothOff -> DeviceBondSnapshot.BluetoothOff
            PairingBondState.Unavailable -> DeviceBondSnapshot.Unknown
            PairingBondState.Bonding -> if (currentAssociation()) DeviceBondSnapshot.Bonding else DeviceBondSnapshot.Unknown
            PairingBondState.Unbonded -> if (currentAssociation()) DeviceBondSnapshot.Unbonded else DeviceBondSnapshot.Unknown
            PairingBondState.Bonded -> if (currentAssociation()) DeviceBondSnapshot.Bonded else DeviceBondSnapshot.Unknown
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }
    LifecycleStartEffect(address, associationId) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) = refresh()
        }
        val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED).apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        // Broadcasts only trigger a fresh, permission-checked read of the selected camera.
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        refresh()
        onStopOrDispose { context.unregisterReceiver(receiver) }
    }
    return state
}
