package com.saschl.cameragps.ui.device

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteVisit
import com.sasch.cameragps.sharednew.remote.wifi.WifiSessionPurpose
import com.sasch.cameragps.sharednew.ui.remote.WifiRemoteControlScreen
import com.saschl.cameragps.AppServices
import com.saschl.cameragps.utils.PreferencesManager

private class RemoteControlVisitModel(identifier: String) : ViewModel() {
    val visit = WifiRemoteVisit(identifier, WifiSessionPurpose.RemoteControl)
}

/** R2 host: the shared remote-shooting page plus the platform's network permission and Wi-Fi settings hooks. */
@Composable
fun AndroidWifiRemoteControlScreen(
    identifier: String,
    onClose: () -> Unit,
    onFallbackToBle: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val controller = AppServices.from(context).wifiRemote
    val owner by controller.owner.collectAsState()
    KeepScreenOnWhileRemoteActive(owner.equals(identifier, ignoreCase = true))
    val model: RemoteControlVisitModel = viewModel(
        viewModelStoreOwner = rememberViewModelStoreOwner(),
        key = identifier.uppercase(),
    ) { RemoteControlVisitModel(identifier) }
    val openAppSettings = remember(context) {
        {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
            )
            Unit
        }
    }
    val messages = rememberWifiMessages(model.visit)
    val start = rememberWifiEntry(model.visit, controller, onAppSettings = openAppSettings, messages = messages)
    WifiRemoteControlScreen(
        identifier = identifier,
        controller = controller,
        visit = model.visit,
        hapticsEnabled = PreferencesManager.isHapticsEnabled(context),
        onConnect = start,
        onWifiSettings = {
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    context.startActivity(Intent(Settings.Panel.ACTION_WIFI))
                } catch (_: Exception) {
                    context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                }
            } else context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
        },
        onClose = onClose,
        onFallbackToBle = onFallbackToBle,
        onAppSettings = openAppSettings,
        onVpnSettings = rememberVpnSettingsAction(context, messages),
        messages = messages,
    )
}
