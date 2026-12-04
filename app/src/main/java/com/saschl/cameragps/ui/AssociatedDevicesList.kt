package com.saschl.cameragps.ui

import android.companion.CompanionDeviceManager
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sasch.cameragps.sharednew.bluetooth.BluetoothDeviceInfo
import com.sasch.cameragps.sharednew.ui.device.DeviceDialogRoute
import com.sasch.cameragps.sharednew.ui.device.DeviceDialogs
import com.sasch.cameragps.sharednew.ui.devicelist.DeviceListViewModel
import com.sasch.cameragps.sharednew.ui.devicelist.SharedDeviceList
import com.saschl.cameragps.AppServices
import com.saschl.cameragps.service.AssociatedDeviceCompat
import com.saschl.cameragps.ui.device.activity
import com.saschl.cameragps.ui.device.SCREENSHOT_MODE
import com.saschl.cameragps.ui.device.mockDeviceListItems
import com.saschl.cameragps.ui.device.rememberDeviceVisit
import com.saschl.cameragps.ui.device.rememberDeviceDetailViewModel
import com.saschl.cameragps.ui.device.rememberDeviceRecord
import com.saschl.cameragps.ui.pairing.PairingAssociation

internal data class DeviceTitleKey(val association: PairingAssociation)

internal class DeviceListTitleScenes(
    val keyOf: (AssociatedDeviceCompat) -> DeviceTitleKey,
    val capture: (AssociatedDeviceCompat, String) -> Unit,
)

internal val LocalDeviceListTitleScenes = compositionLocalOf<DeviceListTitleScenes?> { null }

/**
 * Android host for the shared device list: maps CDM associations to the shared
 * identity model and wires the callbacks back to CDM/service semantics. A row's ⓘ opens the same
 * camera-info dialog as the device page ([DeviceDialogs] on the camera's shared device view model),
 * so rename / keep active / connect·disconnect / remove work here too, connected or not.
 *
 * @param infoAddress the camera whose ⓘ dialog is open (survives rotation; null = closed). It is
 * kept by the host, which routes that dialog's Connect control; this list reports every change.
 * @param onConnectRequested takes the ⓘ dialog's Connect control over by address, the same way
 * the camera page's Connect is taken over; null keeps the direct manual connect.
 */
@Composable
fun AssociatedDevicesList(
    associatedDevices: List<AssociatedDeviceCompat>,
    deviceManager: CompanionDeviceManager,
    onConnect: (AssociatedDeviceCompat) -> Unit,
    onDisassociate: (AssociatedDeviceCompat) -> Unit,
    onOpenTroubleshooting: () -> Unit,
    infoAddress: String? = null,
    onInfoAddressChange: (String?) -> Unit = {},
    onConnectRequested: ((address: String) -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
) {
    val context = LocalContext.current
    val viewModel: DeviceListViewModel = viewModel {
        DeviceListViewModel(AndroidDeviceListDataSource(AppServices.from(context)))
    }
    val realItems by viewModel.items.collectAsState()
    // null until the list's first derived value exists; an empty map is a read that found no
    // camera. Only the first one holds a saved camera's status line back.
    val statusReady = SCREENSHOT_MODE || realItems != null
    val items = (if (SCREENSHOT_MODE) mockDeviceListItems else realItems).orEmpty()
    // The dialog belongs to the list: leaving the list (a camera page opened) closes it.
    val activity = context.activity()
    DisposableEffect(activity) {
        onDispose {
            if (activity?.isChangingConfigurations != true) onInfoAddressChange(null)
        }
    }

    // No empty card. With no camera saved, the pairing guide above the list is the whole message;
    // when the associations could not be read (a missing permission), the permission card is. A
    // list that was read before is still shown while that permission is missing.
    val scenes = LocalDeviceListTitleScenes.current
    if (associatedDevices.isNotEmpty()) {
        val devices = associatedDevices.map { compat ->
            BluetoothDeviceInfo(
                identifier = compat.address.uppercase(),
                // A name the user chose wins over the association name; CDM is left
                // alone, so its own record keeps whatever the pairing flow set.
                name = items[compat.address.uppercase()]?.customName ?: compat.name,
                // Drives the card's status line; mirrors the old "remote text only
                // while transmitting" gating
                isConnected = items[compat.address.uppercase()]?.isTransmissionActive == true,
                isSaved = true,
                isPaired = compat.isPaired,
            )
        }

        fun resolve(info: BluetoothDeviceInfo): AssociatedDeviceCompat? =
            associatedDevices.firstOrNull { it.address.uppercase() == info.identifier }

        SharedDeviceList(
            devices = devices,
            items = items,
            listState = listState,
            statusReady = statusReady,
            onConnect = { }, // tap-to-pair path: Android never lists unsaved devices
            onOpenInfo = { info -> onInfoAddressChange(resolve(info)?.address) },
            titleSceneKey = { info -> resolve(info)?.let { scenes?.keyOf?.invoke(it) } },
            onOpenDetails = { info ->
                resolve(info)?.let { camera ->
                    scenes?.capture?.invoke(camera, info.name)
                    onConnect(camera)
                }
            },
            onOpenTroubleshooting = onOpenTroubleshooting,
        )
    }

    // A removed (or otherwise vanished) camera closes its dialog with it.
    val infoDevice = infoAddress?.let { address -> associatedDevices.firstOrNull { it.address.equals(address, ignoreCase = true) } }
    if (infoDevice != null) {
        DeviceInfoDialogHost(
            device = infoDevice,
            deviceManager = deviceManager,
            onClosed = { onInfoAddressChange(null) },
            onDisassociate = onDisassociate,
            onConnectRequested = onConnectRequested,
        )
    } else if (infoAddress != null) {
        LaunchedEffect(infoAddress) { onInfoAddressChange(null) }
    }
}

@Composable
private fun DeviceInfoDialogHost(
    device: AssociatedDeviceCompat,
    deviceManager: CompanionDeviceManager,
    onClosed: () -> Unit,
    onDisassociate: (AssociatedDeviceCompat) -> Unit,
    /** Takes the dialog's Connect control over by address; null keeps the direct manual connect. */
    onConnectRequested: ((address: String) -> Unit)? = null,
) {
    val viewModel = rememberDeviceDetailViewModel(device, deviceManager)
    val endVisit = rememberDeviceVisit(device, viewModel)
    LaunchedEffect(viewModel, device.address) {
        viewModel.load(device.address, device.name)
        viewModel.refreshCameraSettings(device.address)
    }
    // Opening the host means "show the info dialog"; leaving every dialog closes the host.
    var route by rememberSaveable(device.address, device.id) { mutableStateOf(DeviceDialogRoute.Info) }
    val resolvedName = viewModel.uiState.collectAsState().value.deviceName.ifEmpty { device.name }
    val deviceRecord by rememberDeviceRecord(device.address)
    DeviceDialogs(
        route = route,
        onRoute = { next ->
            route = next
            if (next == DeviceDialogRoute.None) {
                endVisit()
                onClosed()
            }
        },
        viewModel = viewModel,
        deviceId = device.address,
        deviceName = resolvedName,
        bluetoothName = device.bluetoothName ?: device.name,
        deviceRecord = deviceRecord,
        onDelete = { onDisassociate(device) },
        // The dialog's Connect goes through the host's gate: a camera whose pairing was lost is
        // paired again before it is connected, as from the camera page.
        onConnectRequested = onConnectRequested?.let { request -> { request(device.address) } },
        connectionAssociationId = device.id,
    )
}
