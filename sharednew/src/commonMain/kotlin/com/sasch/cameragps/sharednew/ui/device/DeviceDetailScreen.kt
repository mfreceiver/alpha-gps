package com.sasch.cameragps.sharednew.ui.device

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.camera_24px
import cameragps.sharednew.generated.resources.cancel
import cameragps.sharednew.generated.resources.m2_age_days
import cameragps.sharednew.generated.resources.m2_age_hours
import cameragps.sharednew.generated.resources.m2_age_just_now
import cameragps.sharednew.generated.resources.m2_age_minutes
import cameragps.sharednew.generated.resources.m2_bt_disconnecting
import cameragps.sharednew.generated.resources.m2_tool_hint_bt_first
import cameragps.sharednew.generated.resources.m2_error_24px
import cameragps.sharednew.generated.resources.m2_photo_library_24px
import cameragps.sharednew.generated.resources.m2_photo_transfer
import cameragps.sharednew.generated.resources.m2_photo_transfer_bt_failed
import cameragps.sharednew.generated.resources.m2_photo_transfer_connect_first
import cameragps.sharednew.generated.resources.m2_photo_transfer_hint_bt_first
import cameragps.sharednew.generated.resources.remote_entry
import cameragps.sharednew.generated.resources.remote_gps_restored
import cameragps.sharednew.generated.resources.review_phone_settings_failed
import cameragps.sharednew.generated.resources.snackbar_dismiss
import com.sasch.cameragps.sharednew.bluetooth.coordinator.GpsRecoveryBaseline
import com.sasch.cameragps.sharednew.bluetooth.coordinator.GpsRecoveryStatus
import com.sasch.cameragps.sharednew.bluetooth.coordinator.evaluateGpsRecoveryStatus
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleButton
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleSize
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarData
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarDuration
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHost
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHostState
import com.sasch.cameragps.sharednew.ui.components.glass.WindowTopEdge
import com.sasch.cameragps.sharednew.ui.components.glass.rememberGlassSnackbarHostState
import com.sasch.cameragps.sharednew.ui.components.glass.windowTopEdge
import com.sasch.cameragps.sharednew.ui.components.motion.LocalSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKey
import com.sasch.cameragps.sharednew.ui.components.motion.capture
import com.sasch.cameragps.sharednew.ui.components.motion.sceneShellEndpoint
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import com.sasch.cameragps.sharednew.ui.remote.shouldAnnounceGpsRecovery
import com.sasch.cameragps.sharednew.ui.theme.AlphaShapes
import kotlin.time.Clock
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/** Device page with the host's toolbar and in-tree overlay host. */
@Composable
fun DeviceDetailContent(
    viewModel: DeviceDetailViewModel,
    deviceId: String,
    deviceName: String? = null,
    modifier: Modifier = Modifier,
    onDeviceReEnabled: (() -> Unit)? = null,
    onWifiRemote: (() -> Unit)? = null,
    onRemoteControl: (() -> Unit)? = null,
    gpsRecoveryBaseline: GpsRecoveryBaseline? = null,
    onGpsRecoveryResolved: () -> Unit = {},
    onOpenTroubleshooting: ((GuideTopic) -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    scrollState: ScrollState = rememberScrollState(),
    onConnectRequested: (() -> Unit)? = null,
    connectionAssociationId: Int? = null,
    bond: DeviceBondSnapshot? = null,
    keepPhotoWaitOnDispose: () -> Boolean = { false },
    photoHandoffKey: SceneKey.ToolShell? = null,
    remoteHandoffKey: SceneKey.ToolShell? = null,
    // Open the phone's Bluetooth / app settings from a link failure. Return false when the host
    // could not open them: the page then reports it instead of pretending the settings opened.
    onOpenBluetoothSettings: (() -> Boolean)? = null,
    onOpenAppSettings: (() -> Boolean)? = null,
    canCapturePhotoHandoff: () -> Boolean = { true },
) {
    // The session map is collected as one observable value and indexed for this camera in the
    // frame it is rendered: a page opened for a camera that already transmits starts on
    // "connected", and switching cameras never shows the previous camera's link in between.
    val sessions = viewModel.sessions.collectAsState()
    val session by remember(viewModel, deviceId) {
        derivedStateOf(structuralEqualityPolicy()) { sessions.value[deviceId.uppercase()] }
    }
    val status = deviceConnectionStatus(session)
    val connection by viewModel.connection.collectAsState()
    val photoTransfer by viewModel.photoTransfer.collectAsState()
    val toolPurpose by viewModel.toolPurpose.collectAsState()
    val live by remember(deviceId, viewModel) { viewModel.liveStatus(deviceId) }.collectAsState(initial = null)
    val phoneFix by viewModel.phoneLocation.collectAsState(initial = null)
    var now by remember(deviceId) { mutableLongStateOf(Clock.System.now().toEpochMilliseconds()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, deviceId) {
        lifecycle.runDeviceDisplayClock(
            rssiTimes = snapshotFlow { live?.rssiAtMillis },
            nowMillis = { Clock.System.now().toEpochMilliseconds() },
            update = { now = it },
            writeTimes = snapshotFlow { live?.lastWriteAtMillis },
        )
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshCameraSettings(deviceId)
    }

    // Signal polling only while the page is visible.
    LifecycleStartEffect(deviceId) {
        val release = viewModel.acquireSignalMonitoring(deviceId)
        onStopOrDispose { release() }
    }

    LaunchedEffect(viewModel, deviceId, deviceName) {
        viewModel.load(deviceId, deviceName, onDeviceReEnabled)
    }

    // Keep the camera's auto time/area settings on whenever the camera reports them off.
    LaunchedEffect(session?.phase, session?.autoTimeCorrection, session?.autoAreaAdjustment) {
        viewModel.enforceAutoCorrection(deviceId)
    }

    // Location linking after leaving the BLE shutter page: only camera-acknowledged new writes count.
    val snackbar = rememberGlassSnackbarHostState()
    val toolNotice by viewModel.toolNotice.collectAsState()
    val recovery by remember(deviceId, viewModel, gpsRecoveryBaseline, session) {
        derivedStateOf(structuralEqualityPolicy()) {
            val fix = phoneFix
            val hasRecentFix = fix != null && now - fix.timeMillis < RECENT_FIX_MILLIS
            evaluateGpsRecoveryStatus(gpsRecoveryBaseline, session, live, hasRecentFix)
        }
    }
    val restoredText = stringResource(Res.string.remote_gps_restored)
    LaunchedEffect(recovery, gpsRecoveryBaseline) {
        if (gpsRecoveryBaseline?.active == true) {
            gpsRecoveryBaseline.diagnostics?.record("GPS recovery=$recovery")
        }
        if (shouldAnnounceGpsRecovery(recovery)) {
            snackbar.show(restoredText)
            onGpsRecoveryResolved()
        }
    }

    // A tool tap that has to reach for Bluetooth explains itself in the bottom bar. While the link
    // is coming up the bar stays at one fixed place above the tool buttons, with an ✕ that only
    // puts the bar away: the request goes on and the tool opens when the link is up. There is no
    // third slot under the buttons, so the bar never changes height or jumps.
    val waitingTool by viewModel.toolWaiting.collectAsState()
    ToolWaitingNotice(waitingTool?.takeIf { status != DeviceConnectionStatus.Connected }, snackbar)
    val toolNoticeText = when (toolNotice?.kind) {
        ToolNoticeKind.Failed -> stringResource(Res.string.m2_photo_transfer_bt_failed)
        ToolNoticeKind.NeedsConnect -> stringResource(Res.string.m2_photo_transfer_connect_first)
        ToolNoticeKind.Disconnecting -> stringResource(Res.string.m2_bt_disconnecting)
        null -> null
    }
    // Keyed by the notice id: a second notice takes the place of the first instead of waiting
    // behind it. The notice is cleared once it is on screen; the bar owns the rest of its time.
    LaunchedEffect(toolNotice?.id) {
        val notice = toolNotice ?: return@LaunchedEffect
        val text = toolNoticeText ?: return@LaunchedEffect
        snackbar.show(text)
        viewModel.dismissToolNotice(notice.id)
    }

    val sceneHost = LocalSceneTransitionHost.current
    // The BLE receipt is asynchronous even when the camera is already connected. A restored
    // receipt can still open the route, but only a tap in this composition can supply its shell.
    var photoTapped by remember(viewModel, deviceId, photoHandoffKey) { mutableStateOf(false) }
    val openPhotos by rememberUpdatedState(onWifiRemote?.let { open ->
        {
            if (photoTapped && photoHandoffKey != null && canCapturePhotoHandoff()) {
                sceneHost?.capture(toolTransition(photoHandoffKey))
            }
            photoTapped = false
            open()
        }
    })
    val openRemote by rememberUpdatedState(onRemoteControl)
    val retainPhotoWait by rememberUpdatedState(keepPhotoWaitOnDispose)
    DisposableEffect(deviceId, viewModel) {
        onDispose { if (!retainPhotoWait()) viewModel.abandonPhotoTransfer() }
    }
    LaunchedEffect(lifecycle, viewModel, deviceId) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.photoReady.collect { event ->
                if (event == null) return@collect
                // A link asked for by Remote shooting opens that tool, not the browser.
                val open = if (viewModel.toolPurpose.value == ToolPurpose.Remote) openRemote else openPhotos
                if (open != null && viewModel.consumePhotoTransferReady(event)) open()
            }
        }
    }

    val presentation = devicePagePresentation(
        session = session,
        pending = connection.pending,
        requestFailure = connection.failure,
        live = live,
        phoneFix = phoneFix,
        nowMillis = now,
        bond = bond,
        remoteRecovery = recovery == GpsRecoveryStatus.DisabledByCamera,
        canOpenGuide = onOpenTroubleshooting != null,
        canOpenBluetoothSettings = onOpenBluetoothSettings != null,
        canOpenAppSettings = onOpenAppSettings != null,
    )
    val density = LocalDensity.current
    val toolbarHeight = with(density) { contentPadding.calculateTopPadding().toPx() }
    val pageTop = remember { mutableFloatStateOf(0f) }
    // Where the tool buttons start: the notice bar is placed against this edge instead of against
    // a measured height, so page insets cannot shift it.
    val entriesTop = remember { WindowTopEdge() }
    val settingsFailedText = stringResource(Res.string.review_phone_settings_failed)
    Box(modifier.fillMaxSize().onGloballyPositioned { pageTop.floatValue = it.boundsInRoot().top }) {
        val onRecovery: (DeviceRecoveryAction) -> Unit = { action ->
            when (action) {
                DeviceRecoveryAction.Connect ->
                    if (onConnectRequested != null) onConnectRequested() else viewModel.connect(deviceId, connectionAssociationId)
                DeviceRecoveryAction.Cancel -> viewModel.cancelConnecting(deviceId, connectionAssociationId)
                // Only the settings screen is opened here. A settings page that did not open is
                // reported in the page's own bar; no connection is requested on the user's behalf.
                DeviceRecoveryAction.OpenBluetoothSettings ->
                    if (onOpenBluetoothSettings?.invoke() != true) snackbar.show(settingsFailedText)
                DeviceRecoveryAction.OpenAppSettings ->
                    if (onOpenAppSettings?.invoke() != true) snackbar.show(settingsFailedText)
                is DeviceRecoveryAction.Troubleshoot -> onOpenTroubleshooting?.invoke(action.topic)
            }
        }
        DeviceHeroLayout(
            contentPadding = contentPadding,
            scrollState = scrollState,
            status = { DeviceResultCard(presentation, onRecovery) },
            camera = { CameraBody(presentation.state) },
            indicators = { DeviceIndicatorStrip(presentation, now, onRecovery) },
            entries = {
                Box(Modifier.fillMaxWidth().windowTopEdge(entriesTop)) {
                    DeviceTaskEntries(
                        // Each entry shows the progress of the request that belongs to it, never the other's.
                        photoTransfer = if (toolPurpose == ToolPurpose.Photo) photoTransfer else PhotoTransferEntry.Idle,
                        bluetoothReady = status == DeviceConnectionStatus.Connected,
                        disconnecting = connection.pending == PendingConnection.Disconnecting,
                        remoteEntry = if (toolPurpose == ToolPurpose.Remote) photoTransfer else PhotoTransferEntry.Idle,
                        photoRole = presentation.photoRole,
                        onPhotoTransfer = onWifiRemote?.let {
                            {
                                photoTapped = true
                                viewModel.requestPhotoTransfer(deviceId, connectionAssociationId)
                            }
                        },
                        onRemoteControl = onRemoteControl,
                        photoHandoffKey = photoHandoffKey,
                        remoteHandoffKey = remoteHandoffKey,
                        toolbarBottom = { pageTop.floatValue + toolbarHeight },
                    )
                }
            },
        )
        // A clear gap between the bar and the first tool button.
        GlassSnackbarHost(snackbar, above = entriesTop, gap = TOOL_NOTICE_GAP)
    }
}

/** Space between the notice bar and the tool buttons. */
private val TOOL_NOTICE_GAP = 24.dp

/**
 * While a tool tap waits on Bluetooth ([waiting] = which tool), the bottom bar says why and
 * stays until the request is over: a link can take a while and the button only spins meanwhile.
 * Its ✕ only puts the bar out of the way. The request is not the bar's to take back: a hint that
 * also cancelled the link and switched the camera off read as a bubble that would not go away.
 * The bar takes the place of the message on screen rather than queueing behind it, leaves as
 * soon as the wait ends, and goes with the page. A closed bar does not come back for the same
 * wait; it does for the next one.
 */
@Composable
internal fun ToolWaitingNotice(
    waiting: ToolPurpose?,
    snackbar: GlassSnackbarHostState,
) {
    val photoText = stringResource(Res.string.m2_photo_transfer_hint_bt_first)
    val remoteText = stringResource(Res.string.m2_tool_hint_bt_first)
    val dismissLabel = stringResource(Res.string.snackbar_dismiss)
    var shown by remember { mutableStateOf<GlassSnackbarData?>(null) }
    LaunchedEffect(waiting) {
        val tool = waiting
        // Only the end of the wait retires the bar. Switching tools takes its place directly, so
        // a message queued behind it (a restored fix, say) is not pulled out and thrown away.
        if (tool == null) {
            shown?.let(snackbar::dismiss)
            shown = null
            return@LaunchedEffect
        }
        shown = snackbar.replace(
            message = if (tool == ToolPurpose.Remote) remoteText else photoText,
            duration = GlassSnackbarDuration.Indefinite,
            dismissLabel = dismissLabel,
        )
    }
    DisposableEffect(Unit) {
        onDispose { shown?.let(snackbar::dismiss) }
    }
}

@Composable
internal fun DeviceTaskEntries(
    photoTransfer: PhotoTransferEntry,
    bluetoothReady: Boolean,
    disconnecting: Boolean,
    photoRole: CapsuleRole,
    onPhotoTransfer: (() -> Unit)?,
    onRemoteControl: (() -> Unit)?,
    remoteEntry: PhotoTransferEntry = PhotoTransferEntry.Idle,
    photoHandoffKey: SceneKey.ToolShell? = null,
    remoteHandoffKey: SceneKey.ToolShell? = null,
    toolbarBottom: () -> Float = { 0f },
) {
    Column(Modifier.fillMaxWidth().testTag("device_task_entries"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (onPhotoTransfer != null) {
            // Both entries are in place when the parent layout commits: neither waits for an
            // entrance of its own, which had the photo button arrive after the remote button.
            PhotoTransferEntryBlock(
                entry = if (disconnecting) PhotoTransferEntry.Disconnecting else photoTransfer,
                bluetoothReady = bluetoothReady,
                onClick = onPhotoTransfer,
                role = photoRole,
                modifier = Modifier.fillMaxWidth(),
                buttonSize = if (photoHandoffKey == null) CapsuleSize.Medium else CapsuleSize.Large,
                buttonModifier = Modifier.deviceToolShell(
                    photoHandoffKey,
                    toolbarBottom,
                    primary = photoRole == CapsuleRole.Primary || photoRole == CapsuleRole.GlassPrimary,
                ),
            )
        }
        if (onRemoteControl != null) {
            CapsuleButton(
                text = stringResource(Res.string.remote_entry),
                onClick = onRemoteControl,
                role = CapsuleRole.Secondary,
                size = if (remoteHandoffKey == null) CapsuleSize.Medium else CapsuleSize.Large,
                icon = painterResource(Res.drawable.camera_24px),
                enabled = !disconnecting,
                maxLines = 2,
                // The link this entry asked for is still coming up: no second request.
                loading = remoteEntry == PhotoTransferEntry.ConnectingBluetooth && !bluetoothReady,
                modifier = Modifier.fillMaxWidth().deviceToolShell(remoteHandoffKey, toolbarBottom),
            )
        }
    }
}

@Composable
private fun PhotoTransferEntryBlock(
    entry: PhotoTransferEntry,
    bluetoothReady: Boolean,
    onClick: () -> Unit,
    role: CapsuleRole,
    buttonSize: CapsuleSize,
    modifier: Modifier = Modifier,
    buttonModifier: Modifier = Modifier,
) {
    CapsuleButton(
        text = stringResource(Res.string.m2_photo_transfer),
        onClick = onClick,
        role = role,
        size = buttonSize,
        icon = painterResource(Res.drawable.m2_photo_library_24px),
        enabled = entry != PhotoTransferEntry.Opening && entry != PhotoTransferEntry.Disconnecting,
        maxLines = 2,
        loading = entry == PhotoTransferEntry.ConnectingBluetooth,
        modifier = modifier.fillMaxWidth().then(buttonModifier),
    )
}

@Composable
private fun Modifier.deviceToolShell(
    key: SceneKey.ToolShell?,
    toolbarBottom: () -> Float,
    primary: Boolean = false,
): Modifier {
    val host = LocalSceneTransitionHost.current ?: return this
    if (key == null) return this
    var belowToolbar by remember(host, key) { mutableStateOf(false) }
    return onGloballyPositioned {
        belowToolbar = it.boundsInRoot().top >= toolbarBottom()
    }.sceneShellEndpoint(key, AlphaShapes.capsule, primary = primary, enabled = belowToolbar)
        .drawWithContent { if (!host.hidesShell(key)) drawContent() }
}

@Composable
internal fun ageText(age: RelativeAge): String? = when (age) {
    RelativeAge.Never -> null
    RelativeAge.JustNow -> stringResource(Res.string.m2_age_just_now)
    is RelativeAge.Minutes -> stringResource(Res.string.m2_age_minutes, age.value.toInt())
    is RelativeAge.Hours -> stringResource(Res.string.m2_age_hours, age.value.toInt())
    is RelativeAge.Days -> stringResource(Res.string.m2_age_days, age.value.toInt())
}

/** Refresh ages immediately on START, then wake only for a display tick or RSSI expiry. */
internal suspend fun Lifecycle.runDeviceDisplayClock(
    rssiTimes: Flow<Long?>,
    nowMillis: () -> Long,
    update: (Long) -> Unit,
    writeTimes: Flow<Long?> = flowOf(null),
) = repeatOnLifecycle(Lifecycle.State.STARTED) {
    launch {
        while (true) {
            update(nowMillis())
            delay(TICK_MILLIS)
        }
    }
    launch {
        rssiTimes.collectLatest { recordedAt ->
            val wait = rssiStaleInMillis(recordedAt, nowMillis()) ?: return@collectLatest
            delay(wait)
            update(nowMillis())
        }
    }
    writeTimes.collectLatest { writtenAt ->
        if (writtenAt == null) return@collectLatest
        val current = nowMillis()
        update(current)
        val wait = writtenAt + JUST_NOW_MILLIS - current
        if (wait > 0) {
            delay(wait)
            update(nowMillis())
        }
    }
}

private const val TICK_MILLIS = 30_000L
private const val RECENT_FIX_MILLIS = 60_000L
