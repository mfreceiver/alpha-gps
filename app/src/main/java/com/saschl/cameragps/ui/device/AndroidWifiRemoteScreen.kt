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
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.review_vpn_unavailable
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteVisit
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHostState
import com.sasch.cameragps.sharednew.ui.remote.WifiRemoteScreen
import com.sasch.cameragps.sharednew.ui.remote.WifiRemoteViewModel
import com.saschl.cameragps.AppServices
import com.saschl.cameragps.utils.PreferencesManager
import org.jetbrains.compose.resources.stringResource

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
    val messages = rememberWifiMessages(model.visit)
    val start = rememberWifiEntry(model.visit, controller, onAppSettings = openAppSettings, messages = messages)
    val openVpnSettings = rememberVpnSettingsAction(context, messages)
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
        hapticsEnabled = PreferencesManager.isHapticsEnabled(context),
        onAppSettings = openAppSettings,
        onVpnSettings = openVpnSettings,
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
        onViewerDetailsVisibleChanged = onViewerDetailsVisibleChanged,
        messages = messages)
}

/**
 * The one message queue of a Wi-Fi page. It belongs to the visit, so the platform entry and the
 * shared page report into the same queue, and nothing said about an earlier camera survives here.
 */
@Composable
internal fun rememberWifiMessages(visit: WifiRemoteVisit): GlassSnackbarHostState =
    remember(visit.identifier, visit.purpose) { GlassSnackbarHostState() }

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

/** Opens the system VPN settings; false when this build offers no such screen or refuses the call. */
internal fun Context.openVpnSettings(start: (Intent) -> Unit = { startActivity(it) }): Boolean = try {
    start(Intent(Settings.ACTION_VPN_SETTINGS))
    true
} catch (_: ActivityNotFoundException) {
    // Some Android builds do not offer a VPN settings activity.
    false
} catch (_: SecurityException) {
    // Some Android builds restrict access to the VPN settings activity.
    false
}

/**
 * The VPN settings action of both Wi-Fi pages. A settings screen that cannot open says so once in
 * the page's message queue instead of failing silently; the camera state is left as it is.
 */
@Composable
internal fun rememberVpnSettingsAction(context: Context, messages: GlassSnackbarHostState): () -> Unit {
    val unavailable = stringResource(Res.string.review_vpn_unavailable)
    return remember(context, messages, unavailable) {
        { if (!context.openVpnSettings()) messages.show(unavailable) }
    }
}
