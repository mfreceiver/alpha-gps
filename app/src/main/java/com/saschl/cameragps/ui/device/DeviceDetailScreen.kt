package com.saschl.cameragps.ui.device

import android.Manifest
import android.companion.CompanionDeviceManager
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import androidx.annotation.RequiresPermission
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.arrow_back_24px
import cameragps.sharednew.generated.resources.back
import cameragps.sharednew.generated.resources.device_info_title
import cameragps.sharednew.generated.resources.info_24px
import com.sasch.cameragps.sharednew.bluetooth.coordinator.GpsRecoveryBaseline
import com.sasch.cameragps.sharednew.ui.components.glass.GlassIconButton
import com.sasch.cameragps.sharednew.ui.components.glass.GlassScrollingScaffold
import com.sasch.cameragps.sharednew.ui.components.glass.GlassTopBar
import com.sasch.cameragps.sharednew.ui.components.glass.isScrolledUnderTopBar
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassOverlayHost
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionStatus
import com.sasch.cameragps.sharednew.ui.device.DeviceDetailContent
import com.sasch.cameragps.sharednew.ui.device.DeviceDialogRoute
import com.sasch.cameragps.sharednew.ui.device.DeviceDialogs
import com.sasch.cameragps.sharednew.ui.device.deviceConnectionStatus
import com.sasch.cameragps.sharednew.ui.device.rememberDeviceDialogRoute
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import com.sasch.cameragps.sharednew.ui.remote.RemoteControlChooserScreen
import com.sasch.cameragps.sharednew.ui.remote.RemoteRoute
import com.sasch.cameragps.sharednew.ui.remote.remoteRouteOf
import com.saschl.cameragps.service.AssociatedDeviceCompat
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * Device page host (design v3): title = camera name, back and Ⓘ as icon buttons on a transparent
 * [GlassTopBar] over the app's [com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground]. Back only
 * leaves the page; Bluetooth stays as it is (a disconnect is an explicit, confirmed action).
 *
 * [onConnectRequested] takes the page's Connect control over, by address: the host then reads the
 * real bond first and pairs the camera before connecting it if the pairing was lost. Null keeps
 * the direct manual connect. It is the same for both Connect controls of the page, the status
 * card's and the Ⓘ dialog's.
 */
@Composable
@RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
fun DeviceDetailScreen(
    device: AssociatedDeviceCompat,
    deviceManager: CompanionDeviceManager,
    onDisassociate: (device: AssociatedDeviceCompat) -> Unit,
    associationId: Int,
    onClose: () -> Unit,
    photoTransferOpen: Boolean,
    photoEntryAttempted: MutableState<Boolean>,
    onPhotoTransferOpenChange: (Boolean) -> Unit,
    onOpenTroubleshooting: (GuideTopic?) -> Unit = {},
    onConnectRequested: ((address: String) -> Unit)? = null,
) {
    // R1/R2 remote shooting: in-page routes (the picker never connects by itself).
    var remoteRoute by rememberSaveable(device.address) { mutableStateOf(RemoteRoute.None.name) }
    var gpsRecoveryBaseline by remember(device.address) { mutableStateOf<GpsRecoveryBaseline?>(null) }
    val viewModel = rememberDeviceDetailViewModel(device, deviceManager)
    val resolvedName = viewModel.uiState.collectAsState().value.deviceName.ifEmpty { device.name }
    if (photoTransferOpen) {
        AndroidWifiRemoteScreen(device.address, photoEntryAttempted, onClose = { onPhotoTransferOpenChange(false) })
        return
    }
    when (remoteRouteOf(remoteRoute)) {
        RemoteRoute.None -> Unit
        RemoteRoute.Chooser -> {
            val session by remember(device.address, viewModel) {
                viewModel.observeSession(device.address)
            }.collectAsState(viewModel.sessions.value[device.address.uppercase()])
            RemoteControlChooserScreen(
                bluetoothReady = deviceConnectionStatus(session) == DeviceConnectionStatus.Connected,
                onBle = { remoteRoute = RemoteRoute.Ble.name },
                onWifi = { remoteRoute = RemoteRoute.Wifi.name },
                onBack = { remoteRoute = RemoteRoute.None.name },
            )
            return
        }
        RemoteRoute.Ble -> {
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
            return
        }
        RemoteRoute.Wifi -> {
            AndroidWifiRemoteControlScreen(
                identifier = device.address,
                onClose = { remoteRoute = RemoteRoute.None.name },
                onFallbackToBle = { remoteRoute = RemoteRoute.Ble.name },
            )
            return
        }
    }
    var dialogRoute by rememberDeviceDialogRoute(device.address)
    val overlayHost = LocalGlassOverlayHost.current

    val scroll = rememberScrollState()
    GlassScrollingScaffold(
        topBar = {
            GlassTopBar(
                title = resolvedName,
                scrolled = scroll.isScrolledUnderTopBar,
                navigationIcon = {
                    GlassIconButton(
                        icon = painterResource(Res.drawable.arrow_back_24px),
                        contentDescription = stringResource(Res.string.back),
                        onClick = onClose,
                    )
                },
                actions = {
                    // Rename, keep-active and remove live inside the Ⓘ dialog.
                    GlassIconButton(
                        icon = painterResource(Res.drawable.info_24px),
                        contentDescription = stringResource(Res.string.device_info_title),
                        onClick = { dialogRoute = DeviceDialogRoute.Info },
                    )
                },
            )
        },
    ) { innerPadding ->
        // An open in-tree dialog handles Back itself (closes the dialog, not the page).
        NavigationBackHandler(
            state = rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = overlayHost?.hasOverlay != true,
            onBackCompleted = onClose,
        )

        DeviceDetailContent(
            onWifiRemote = { onPhotoTransferOpenChange(true) },
            onRemoteControl = {
                timber.log.Timber.i("Wi-Fi entry purpose=RemoteControl routeOpen=true")
                remoteRoute = RemoteRoute.Wifi.name
            },
            gpsRecoveryBaseline = gpsRecoveryBaseline,
            onGpsRecoveryResolved = { gpsRecoveryBaseline = null },
            onOpenTroubleshooting = onOpenTroubleshooting,
            viewModel = viewModel,
            deviceId = device.address,
            deviceName = device.name,
            contentPadding = innerPadding,
            scrollState = scroll,
            onConnectRequested = onConnectRequested?.let { request -> { request(device.address) } },
        )
    }

    DeviceDialogs(
        route = dialogRoute,
        onRoute = { dialogRoute = it },
        viewModel = viewModel,
        deviceId = device.address,
        deviceName = resolvedName,
        // Still the caller's second confirmation path: the route's confirm step runs first.
        onDelete = { onDisassociate(device) },
        // The Ⓘ dialog's Connect goes through the page's gate too, like the status card's: a
        // camera whose pairing was lost is paired again before it is connected.
        onConnectRequested = onConnectRequested?.let { request -> { request(device.address) } },
    )
}
