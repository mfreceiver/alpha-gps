package com.saschl.cameragps.ui.device

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.net.toUri
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sasch.cameragps.sharednew.ui.remote.WifiRemoteScreen
import com.sasch.cameragps.sharednew.ui.remote.WifiRemoteViewModel
import com.saschl.cameragps.AppServices
import com.saschl.cameragps.utils.PreferencesManager

@Composable
fun AndroidWifiRemoteScreen(identifier: String, entryConnectAttempted: MutableState<Boolean>, onClose: () -> Unit) {
    val context = LocalContext.current
    val activity = remember(context) { context.activity() }
    val controller = AppServices.from(context).wifiRemote
    val owner by controller.owner.collectAsState()
    KeepScreenOnWhileRemoteActive(owner.equals(identifier, ignoreCase = true))
    val model: WifiRemoteViewModel = viewModel(viewModelStoreOwner = rememberViewModelStoreOwner(), key = identifier.uppercase()) {
        WifiRemoteViewModel(identifier.uppercase(), controller)
    }
    val openAppSettings = remember(context) {
        {
            context.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    "package:${context.packageName}".toUri()
                )
            )
            Unit
        }
    }
    val start = rememberWifiEntry(model.visit, controller, onAppSettings = openAppSettings)
    val connect: (String?) -> Unit = { host ->
        entryConnectAttempted.value = true
        start(host)
    }
    var gridOptions by remember { mutableStateOf(PreferencesManager.getWifiGridOptions(context)) }
    // Frame timing of the viewer's details drawer ("AlphaViewer" in the Run log), only while it opens.
    val onViewerDetailsVisibleChanged = rememberViewerFrameMetricsProbe(activity?.window)
    WifiRemoteScreen(model, onConnect = { connect(it) }, onConnectAutomatically = { connect(null) },
        autoConnectOnEntry = !entryConnectAttempted.value,
        onAutoEntryConsumed = { entryConnectAttempted.value = true },
        isExperimentalNoticeAcknowledged = {
            PreferencesManager.isWifiRemoteNoticeAcknowledged(
                context
            )
        },
        onAcknowledgeExperimentalNotice = { PreferencesManager.acknowledgeWifiRemoteNotice(context) },
        onAppSettings = openAppSettings,
        onVpnSettings = { context.openVpnSettings() },
        onDownloadPhotos = { downloads -> controller.downloadPhotos(identifier, downloads) },
        onWifiSettings = {
            // Android 10+: the inline Wi-Fi panel keeps the user in flow; older devices (or a
            // missing panel activity) fall back to the full Wi-Fi settings screen.
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    context.startActivity(Intent(Settings.Panel.ACTION_WIFI))
                } catch (_: Exception) {
                    context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                }
            } else context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
        },
        downloadFormat = PreferencesManager.wifiDownloadFormat(context),
        gridOptions = gridOptions,
        onGridOptionsChange = {
            gridOptions = it
            PreferencesManager.setWifiGridOptions(context, it)
        },
        onClose = onClose,
        onViewerDetailsVisibleChanged = onViewerDetailsVisibleChanged)
}

@Composable
internal fun KeepScreenOnWhileRemoteActive(active: Boolean) {
    val view = LocalView.current
    if (active) {
        DisposableEffect(view) {
            val previous = view.keepScreenOn
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = previous }
        }
    }
}

internal fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

internal fun Context.openVpnSettings() {
    try {
        startActivity(Intent(Settings.ACTION_VPN_SETTINGS))
    } catch (_: ActivityNotFoundException) {
        // Some Android builds do not offer a VPN settings activity.
    } catch (_: SecurityException) {
        // Some Android builds restrict access to the VPN settings activity.
    }
}
