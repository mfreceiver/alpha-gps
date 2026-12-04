package com.saschl.cameragps.ui.device

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.mw_connect_grant
import cameragps.sharednew.generated.resources.remote_wifi_busy
import cameragps.sharednew.generated.resources.remote_wifi_download_busy
import cameragps.sharednew.generated.resources.review_entry_retry
import cameragps.sharednew.generated.resources.wifi_entry_setup_unavailable
import cameragps.sharednew.generated.resources.wifi_remote_other_camera
import cameragps.sharednew.generated.resources.wifi_remote_permission
import com.sasch.cameragps.sharednew.remote.wifi.WifiEntryResult
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteController
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteFailure
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteVisit
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHostState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import timber.log.Timber
import java.util.UUID

private val processIdentity = UUID.randomUUID().toString()

private fun networkPermissions(automatic: Boolean) = buildList {
    if (Build.VERSION.SDK_INT >= 37) add("android.permission.ACCESS_LOCAL_NETWORK")
    if (automatic) {
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
        else {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }
}

private data class WifiPermissionRequest(
    val id: String,
    val process: String,
    val host: String?,
    val attempt: Int,
    val launched: Boolean = false,
) {
    companion object {
        val Saver = listSaver<WifiPermissionRequest?, Any?>(
            save = { request ->
                if (request == null) emptyList()
                else listOf(request.id, request.process, request.host, request.attempt, request.launched)
            },
            restore = { WifiPermissionRequest(it[0] as String, it[1] as String, it[2] as String?, it[3] as Int, it[4] as Boolean) },
        )
    }
}

@Composable
internal fun rememberWifiPermissionEntry(
    entryAttempt: () -> Int,
    requiredPermissions: (String?) -> List<String>,
    permissionGranted: (String) -> Boolean,
    onFailure: (WifiRemoteFailure) -> Unit,
    onBusy: () -> Unit,
    onReady: suspend (host: String?, attempt: Int, isCurrent: () -> Boolean) -> Unit,
    process: String = processIdentity,
): (String?) -> Unit {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val failure by rememberUpdatedState(onFailure)
    val ready by rememberUpdatedState(onReady)
    var pending by rememberSaveable(stateSaver = WifiPermissionRequest.Saver) { mutableStateOf(null) }
    var starting by remember { mutableStateOf<Job?>(null) }
    val started = { lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }

    fun start(host: String?, attempt: Int) {
        starting = scope.launch { ready(host, attempt, started) }
    }

    val request = pending
    if (request != null && request.process != process) {
        LaunchedEffect(request.id) {
            pending = null
            failure(WifiRemoteFailure.EntryInterrupted)
        }
    } else if (request != null) {
        // A separate registry key for each launch prevents a retired result from being
        // delivered as the result of the next tap. Compose saves the key across rotation.
        key(request.id) {
            val permissions = requiredPermissions(request.host)
            val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
                scope.launch {
                    if (pending?.id != request.id) return@launch
                    lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.STARTED) }
                    if (pending?.id != request.id || pending?.launched != true) return@launch
                    pending = null
                    Timber.i("Wi-Fi entry permission result consumed grants=%d", grants.size)
                    if (permissions.all { grants[it] == true }) start(request.host, request.attempt)
                    else failure(WifiRemoteFailure.NetworkPermissionDenied)
                }
            }
            LaunchedEffect(request.id) {
                lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.STARTED) }
                if (pending?.id == request.id && pending?.launched == false) {
                    pending = request.copy(launched = true)
                    try {
                        launcher.launch(permissions.toTypedArray())
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // A ROM without a usable permission activity must fail visibly, not hang.
                        pending = null
                        failure(WifiRemoteFailure.EntryInterrupted)
                    }
                }
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (context.activity()?.isChangingConfigurations != true && (pending != null || starting?.isActive == true)) {
            pending = null
            starting?.cancel()
            failure(WifiRemoteFailure.EntryInterrupted)
        }
    }
    return { host ->
        when {
            !started() -> onFailure(WifiRemoteFailure.EntryInterrupted)
            pending != null || starting?.isActive == true -> onBusy()
            requiredPermissions(host).any { !permissionGranted(it) } -> {
                pending = WifiPermissionRequest(UUID.randomUUID().toString(), process, host, entryAttempt())
            }
            else -> start(host, entryAttempt())
        }
    }
}

/**
 * Both Wi-Fi pages use the same permission gate and entry-result messages. The messages go into
 * [messages], the page's own queue: the shared screen renders it, so an entry result and anything
 * the page reports (a copied credential, a settings screen that cannot open) never stack two bars.
 */
@Composable
internal fun rememberWifiEntry(
    visit: WifiRemoteVisit,
    controller: WifiRemoteController,
    onAppSettings: (() -> Unit)? = null,
    messages: GlassSnackbarHostState,
): (String?) -> Unit {
    val context = LocalContext.current
    val busy = stringResource(Res.string.remote_wifi_busy)
    val otherCamera = stringResource(Res.string.wifi_remote_other_camera)
    val downloading = stringResource(Res.string.remote_wifi_download_busy)
    val setupUnavailable = stringResource(Res.string.wifi_entry_setup_unavailable)
    // Said on the page while it stays open, so it asks for a new attempt. The failure card of an
    // attempt the page left behind keeps its own wording.
    val interrupted = stringResource(Res.string.review_entry_retry)
    val permission = stringResource(Res.string.wifi_remote_permission)
    val grant = stringResource(Res.string.mw_connect_grant)

    fun reportFailure(failure: WifiRemoteFailure) {
        controller.entryFailed(visit, failure)
        if (!visit.isRetired && controller.owner.value == visit.identifier) {
            if (failure == WifiRemoteFailure.NetworkPermissionDenied && onAppSettings != null) {
                messages.show(permission, actionLabel = grant, onAction = onAppSettings)
            } else {
                messages.show(if (failure == WifiRemoteFailure.NetworkPermissionDenied) permission else interrupted)
            }
        }
    }

    DisposableEffect(visit, controller) {
        onDispose {
            if (context.activity()?.isChangingConfigurations != true) controller.onRemoteScreenDisposed(visit)
        }
    }
    return key(visit.identifier, visit.purpose) {
        rememberWifiPermissionEntry(
            entryAttempt = { controller.entryAttempt },
            requiredPermissions = { host -> networkPermissions(automatic = host == null) },
            permissionGranted = { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED },
            onFailure = ::reportFailure,
            onBusy = { messages.show(busy) },
            onReady = { host, attempt, isCurrent ->
                when (controller.switchPurpose(visit, host, attempt, isCurrent)) {
                    WifiEntryResult.Started, WifiEntryResult.Reused -> Unit
                    WifiEntryResult.OtherCamera -> messages.show(otherCamera)
                    WifiEntryResult.DownloadBusy -> messages.show(downloading)
                    WifiEntryResult.Interrupted -> reportFailure(WifiRemoteFailure.EntryInterrupted)
                    WifiEntryResult.SetupUnavailable -> messages.show(setupUnavailable)
                    WifiEntryResult.SessionChanged -> messages.show(busy)
                }
            },
        )
    }
}
