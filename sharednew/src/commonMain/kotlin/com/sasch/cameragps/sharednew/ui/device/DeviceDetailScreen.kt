package com.sasch.cameragps.sharednew.ui.device

import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.ble_failure_auth_failed
import cameragps.sharednew.generated.resources.ble_failure_bluetooth_off
import cameragps.sharednew.generated.resources.ble_failure_bond_lost
import cameragps.sharednew.generated.resources.ble_failure_gatt
import cameragps.sharednew.generated.resources.ble_failure_out_of_range
import cameragps.sharednew.generated.resources.ble_failure_permission_missing
import cameragps.sharednew.generated.resources.ble_failure_timeout
import cameragps.sharednew.generated.resources.ble_failure_unknown
import cameragps.sharednew.generated.resources.cancel
import cameragps.sharednew.generated.resources.device_connection_connect
import cameragps.sharednew.generated.resources.m2_age_days
import cameragps.sharednew.generated.resources.m2_age_hours
import cameragps.sharednew.generated.resources.m2_age_just_now
import cameragps.sharednew.generated.resources.m2_age_minutes
import cameragps.sharednew.generated.resources.m2_bt_connected
import cameragps.sharednew.generated.resources.m2_bt_connecting
import cameragps.sharednew.generated.resources.m2_bt_disconnected
import cameragps.sharednew.generated.resources.m2_bt_disconnecting
import cameragps.sharednew.generated.resources.m2_card_location
import cameragps.sharednew.generated.resources.m2_cell_last_write
import cameragps.sharednew.generated.resources.m2_error_24px
import cameragps.sharednew.generated.resources.m2_photo_library_24px
import cameragps.sharednew.generated.resources.m2_photo_transfer
import cameragps.sharednew.generated.resources.m2_photo_transfer_bt_failed
import cameragps.sharednew.generated.resources.m2_photo_transfer_connect_first
import cameragps.sharednew.generated.resources.m2_photo_transfer_hint
import cameragps.sharednew.generated.resources.m2_photo_transfer_hint_bt_first
import cameragps.sharednew.generated.resources.m2_schedule_24px
import cameragps.sharednew.generated.resources.m2_upload_24px
import cameragps.sharednew.generated.resources.m2_value_none
import cameragps.sharednew.generated.resources.camera_24px
import cameragps.sharednew.generated.resources.remote_entry
import cameragps.sharednew.generated.resources.remote_gps_disabled_by_camera
import cameragps.sharednew.generated.resources.remote_gps_restored
import cameragps.sharednew.generated.resources.m2_gps_fixed_24px
import cameragps.sharednew.generated.resources.q_alert_location_disabled
import cameragps.sharednew.generated.resources.q_alert_open_guide
import cameragps.sharednew.generated.resources.q_alert_signal_weak
import cameragps.sharednew.generated.resources.q_alert_location_write_failed
import cameragps.sharednew.generated.resources.q_alert_time_sync_failed
import cameragps.sharednew.generated.resources.q_alert_time_sync_rejected
import cameragps.sharednew.generated.resources.q_cell_location_signal
import cameragps.sharednew.generated.resources.q_cell_location_writes
import cameragps.sharednew.generated.resources.q_location_accuracy
import com.sasch.cameragps.sharednew.bluetooth.coordinator.GpsRecoveryBaseline
import com.sasch.cameragps.sharednew.bluetooth.coordinator.GpsRecoveryStatus
import com.sasch.cameragps.sharednew.bluetooth.coordinator.evaluateGpsRecoveryStatus
import com.sasch.cameragps.sharednew.bluetooth.location.PhoneLocationFix
import com.sasch.cameragps.sharednew.bluetooth.status.CameraLiveStatus
import com.sasch.cameragps.sharednew.bluetooth.status.SignalLevel
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleButton
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleSize
import com.sasch.cameragps.sharednew.ui.components.glass.GlassWarningCard
import com.sasch.cameragps.sharednew.ui.components.glass.GlassCard
import com.sasch.cameragps.sharednew.ui.components.glass.GlassProgressCircle
import com.sasch.cameragps.sharednew.ui.components.glass.GlassProgressSize
import com.sasch.cameragps.sharednew.ui.components.glass.overlayFocusLevel
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHost
import com.sasch.cameragps.sharednew.ui.components.glass.rememberGlassSnackbarHostState
import com.sasch.cameragps.sharednew.ui.remote.shouldAnnounceGpsRecovery
import com.sasch.cameragps.sharednew.ui.components.glass.StatusItem
import com.sasch.cameragps.sharednew.ui.components.glass.StatusRow
import com.sasch.cameragps.sharednew.ui.components.glass.StatusTone
import com.sasch.cameragps.sharednew.ui.components.glass.statusToneColor
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import com.sasch.cameragps.sharednew.ui.theme.AlphaDimens
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.WindowClass
import com.sasch.cameragps.sharednew.ui.theme.windowClassOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt
import kotlin.time.Clock

/**
 * Shared device page body (design v3, task M2). The host draws the top bar (title = camera name,
 * Ⓘ) and the [com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground].
 *
 * - One status card (connection + location transfer as one unit, one glass level and spacing):
 *   the Bluetooth state as the title, with one warning line under it only when something is wrong
 *   ([statusCardAlert]); on the right the cached camera battery (hidden when unknown), the
 *   Bluetooth glyph in its signal ring, and "Cancel" while connecting / "Connect" when off
 *   ([connectionCardTrailing]); then the "Location transfer" caption over three tinted cells
 *   (phone location signal / location writes / last write). The manual disconnect lives in the Ⓘ
 *   dialog ([DeviceDialogs]) and is persisted by [DeviceDetailViewModel.disconnect]; nothing
 *   reconnects until the user taps Connect.
 * - "Photo transfer" pinned to the bottom (52 dp, aligned with the card edges): opens the Wi-Fi
 *   flow ([onWifiRemote]) once Bluetooth is ready, connecting Bluetooth first when needed
 *   ([DeviceDetailViewModel.requestPhotoTransfer]).
 *
 * - "Remote shooting" ([onRemoteControl], R1/R2) sits right under "Photo transfer" as a secondary action of the
 *   same level; it only opens the mode picker and never connects. After leaving the BLE shutter page the host
 *   passes a [gpsRecoveryBaseline]: a camera-acknowledged new write announces "location linking restored"
 *   ([onGpsRecoveryResolved] then clears it); a camera that still reports linking off keeps a warning with a
 *   Remote troubleshooting link.
 *
 * Auto time correction / auto area adjustment have no switches: they are kept on automatically
 * ([DeviceDetailViewModel.enforceAutoCorrection]). The page never opens a Wi-Fi session on its
 * own (the battery shown is whatever the last photo transfer cached).
 */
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
) {
    val session by remember(deviceId, viewModel) { viewModel.observeSession(deviceId) }
        .collectAsState(viewModel.sessions.value[deviceId.uppercase()])
    val status = deviceConnectionStatus(session)
    val pending by viewModel.pending.collectAsState()
    val photoTransfer by viewModel.photoTransfer.collectAsState()
    val live by remember(deviceId, viewModel) { viewModel.liveStatus(deviceId) }.collectAsState(initial = null)
    val phoneFix by viewModel.phoneLocation.collectAsState(initial = null)
    var now by remember(deviceId) { mutableLongStateOf(Clock.System.now().toEpochMilliseconds()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, deviceId) {
        lifecycle.runDeviceDisplayClock(
            rssiTimes = snapshotFlow { live?.rssiAtMillis },
            nowMillis = { Clock.System.now().toEpochMilliseconds() },
            update = { now = it },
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

    LaunchedEffect(deviceId, deviceName) {
        viewModel.load(deviceId, deviceName, onDeviceReEnabled)
    }

    // Keep the camera's auto time/area settings on whenever the camera reports them off.
    LaunchedEffect(session?.phase, session?.autoTimeCorrection, session?.autoAreaAdjustment) {
        viewModel.enforceAutoCorrection(deviceId)
    }

    // Location linking after leaving the BLE shutter page: only camera-acknowledged new writes count.
    val snackbar = rememberGlassSnackbarHostState()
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

    // Leaving the page drops a pending "connect, then open" (Bluetooth itself stays as it is).
    DisposableEffect(deviceId) {
        onDispose { viewModel.abandonPhotoTransfer() }
    }

    val statusCard: @Composable () -> Unit = {
        val headline = connectionHeadline(status, pending)
        DeviceStatusCard(
            headline = headline,
            trailing = connectionCardTrailing(status, pending),
            alert = statusCardAlert(
                headline = headline,
                locationDisabledByCamera = session?.locationDisabledByCamera == true,
                gps = live?.gps,
                timeSync = live?.timeSync?.outcome,
                weakSignal = isSignalWeak(live?.rssiDbm, live?.rssiAtMillis, now),
                bleFailure = session?.failure ?: live?.lastFailure,
            ).let { alert ->
                if (alert == StatusCardAlert.LocationDisabledByCamera && recovery == GpsRecoveryStatus.DisabledByCamera) {
                    StatusCardAlert.None
                } else alert
            },
            live = live,
            phoneFix = phoneFix,
            nowMillis = now,
            // The page's Connect button. The host may take it over, e.g. to pair a camera whose
            // pairing was lost first; null keeps the direct manual connect.
            onConnect = onConnectRequested ?: { viewModel.connect(deviceId) },
            onCancelConnecting = { viewModel.cancelConnecting(deviceId) },
            onOpenTroubleshooting = onOpenTroubleshooting,
        )
    }
    val recoveryNotice: @Composable () -> Unit = {
        if (recovery == GpsRecoveryStatus.DisabledByCamera) {
            GlassWarningCard(
                title = stringResource(Res.string.q_alert_location_disabled),
                message = stringResource(Res.string.remote_gps_disabled_by_camera),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                actionLabel = stringResource(Res.string.q_alert_open_guide),
                onAction = onOpenTroubleshooting?.let { openGuide -> { openGuide(GuideTopic.Remote) } },
            )
        }
    }
    // Bottom actions: "Photo transfer" (primary) with "Remote shooting" (secondary) at the same level.
    val photoEntry: @Composable (Modifier) -> Unit = { entryModifier ->
        if (onWifiRemote != null || onRemoteControl != null) {
            Column(entryModifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onWifiRemote != null) {
                    PhotoTransferEntryBlock(
                        entry = photoTransfer,
                        bluetoothReady = status == DeviceConnectionStatus.Connected,
                        onClick = { viewModel.requestPhotoTransfer(deviceId, onWifiRemote) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (onRemoteControl != null) {
                    CapsuleButton(
                        text = stringResource(Res.string.remote_entry),
                        onClick = onRemoteControl,
                        role = CapsuleRole.Secondary,
                        size = CapsuleSize.Medium,
                        icon = painterResource(Res.drawable.camera_24px),
                        enabled = pending != PendingConnection.Disconnecting,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val topInset = contentPadding.calculateTopPadding()
        val startInset = contentPadding.calculateStartPadding(LocalLayoutDirection.current)
        val endInset = contentPadding.calculateEndPadding(LocalLayoutDirection.current)
        val bottomInset = contentPadding.calculateBottomPadding()
        val windowClass = windowClassOf(
            (maxWidth - startInset - endInset).coerceAtLeast(0.dp).value,
            (maxHeight - topInset - bottomInset).coerceAtLeast(0.dp).value,
        )
        val framePadding = PaddingValues(start = startInset, end = endInset, bottom = bottomInset)
        if (windowClass == WindowClass.Landscape) {
            // C: cards on the left, the photo entry on the right (thumb reach on both sides).
            Row(
                Modifier.fillMaxSize().padding(framePadding).padding(horizontal = AlphaDimens.screenMargin).padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(AlphaDimens.screenMargin),
            ) {
                Column(
                    Modifier.weight(1.2f).fillMaxHeight().overlayFocusLevel().verticalScroll(scrollState)
                        .padding(top = topInset + 12.dp),
                    verticalArrangement = Arrangement.spacedBy(AlphaDimens.cardGap),
                ) {
                    statusCard()
                    recoveryNotice()
                }
                Box(Modifier.weight(1f).fillMaxHeight().padding(top = topInset + 12.dp), contentAlignment = Alignment.BottomCenter) {
                    photoEntry(Modifier.fillMaxWidth())
                }
            }
        } else {
            // A (portrait) / B (near square, width-limited and centred).
            val maxContentWidth = if (windowClass == WindowClass.NearSquare) 560.dp else maxWidth
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(framePadding)
                    .padding(horizontal = AlphaDimens.screenMargin)
                    .padding(bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(AlphaDimens.cardGap),
            ) {
                Column(
                    Modifier
                        .weight(1f)
                        .widthIn(max = maxContentWidth)
                        .fillMaxWidth()
                        .overlayFocusLevel()
                        .verticalScroll(scrollState)
                        .padding(top = topInset + 8.dp),
                    verticalArrangement = Arrangement.spacedBy(AlphaDimens.cardGap),
                ) {
                    statusCard()
                    recoveryNotice()
                }
                photoEntry(Modifier.widthIn(max = maxContentWidth).fillMaxWidth())
            }
        }
        GlassSnackbarHost(snackbar)
    }
}

/**
 * The page's one status card: connection state (+ one warning line only when something is wrong),
 * Bluetooth signal and link action on the right, then the location-transfer metrics. One glass
 * level, one padding and one caption style, so connection and transfer read as one unit.
 */
@Composable
private fun DeviceStatusCard(
    headline: ConnectionHeadline,
    trailing: ConnectionCardTrailing,
    alert: StatusCardAlert,
    live: CameraLiveStatus?,
    phoneFix: PhoneLocationFix?,
    nowMillis: Long,
    onConnect: () -> Unit,
    onCancelConnecting: () -> Unit,
    onOpenTroubleshooting: ((GuideTopic) -> Unit)?,
) {
    val colors = AlphaTheme.colors
    val connected = trailing == ConnectionCardTrailing.ConnectedIndicator
    GlassCard(Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(
                    when (headline) {
                        ConnectionHeadline.Connected -> Res.string.m2_bt_connected
                        ConnectionHeadline.Connecting -> Res.string.m2_bt_connecting
                        ConnectionHeadline.Disconnecting -> Res.string.m2_bt_disconnecting
                        ConnectionHeadline.Disconnected -> Res.string.m2_bt_disconnected
                    },
                ),
                style = AlphaType.Heading,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            )
            BluetoothSignalRing(
                connected = connected,
                level = if (connected && live?.connected == true) live.signalLevel else SignalLevel.Unknown,
                stale = isRssiStale(live?.rssiAtMillis, nowMillis),
            )
            ConnectionCardAction(trailing, onConnect, onCancelConnecting)
        }
        val alertText = statusCardAlertText(alert)
        if (alertText != null) {
            Text(
                alertText,
                style = AlphaType.Caption,
                color = statusToneColor(statusCardAlertTone(alert), colors),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        val topic = statusCardAlertTopic(alert)
        if (topic != null && onOpenTroubleshooting != null) {
            CapsuleButton(
                text = stringResource(Res.string.q_alert_open_guide),
                onClick = { onOpenTroubleshooting(topic) },
                role = CapsuleRole.Tonal,
                size = CapsuleSize.Small,
            )
        }
        LocationMetrics(live = live, phoneFix = phoneFix, nowMillis = nowMillis)
    }
}

@Composable
private fun ConnectionCardAction(
    trailing: ConnectionCardTrailing,
    onConnect: () -> Unit,
    onCancelConnecting: () -> Unit,
) {
    when (trailing) {
        ConnectionCardTrailing.ConnectedIndicator -> Unit
        ConnectionCardTrailing.CancelConnecting -> CapsuleButton(
            text = stringResource(Res.string.cancel),
            onClick = onCancelConnecting,
            role = CapsuleRole.Secondary,
        )
        ConnectionCardTrailing.Connect -> CapsuleButton(
            text = stringResource(Res.string.device_connection_connect),
            onClick = onConnect,
            role = CapsuleRole.Tonal,
        )
        ConnectionCardTrailing.Busy -> GlassProgressCircle(
            modifier = Modifier.padding(12.dp),
            size = GlassProgressSize.Medium,
            color = AlphaTheme.colors.textSecondary,
        )
    }
}

/**
 * "Location transfer" caption + three cells: the phone's location signal (fix accuracy radius,
 * [locationSignalLevel]), location writes, last write; icons tinted by meaning.
 */
@Composable
private fun LocationMetrics(live: CameraLiveStatus?, phoneFix: PhoneLocationFix?, nowMillis: Long) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(Res.string.m2_card_location),
            style = AlphaType.Caption,
            color = AlphaTheme.colors.textSecondary,
        )
        val none = stringResource(Res.string.m2_value_none)
        val fixLevel = locationSignalLevel(phoneFix?.accuracyMeters, phoneFix?.timeMillis, nowMillis)
        StatusRow(
            items = listOf(
                StatusItem(
                    label = stringResource(Res.string.q_cell_location_signal),
                    value = if (fixLevel == LocationSignalLevel.Unknown || phoneFix == null) {
                        none
                    } else {
                        stringResource(Res.string.q_location_accuracy, phoneFix.accuracyMeters.roundToInt().coerceAtLeast(1))
                    },
                    icon = painterResource(Res.drawable.m2_gps_fixed_24px),
                    iconTone = locationSignalTone(fixLevel),
                ),
                StatusItem(
                    label = stringResource(Res.string.q_cell_location_writes),
                    value = live?.gps?.writtenCount?.toString() ?: none,
                    icon = painterResource(Res.drawable.m2_upload_24px),
                    iconTone = WrittenMetricTone,
                ),
                StatusItem(
                    label = stringResource(Res.string.m2_cell_last_write),
                    value = ageText(relativeAge(live?.lastWriteAtMillis, nowMillis)) ?: none,
                    icon = painterResource(Res.drawable.m2_schedule_24px),
                    iconTone = LastWriteMetricTone,
                ),
            ),
        )
    }
}

@Composable
private fun PhotoTransferEntryBlock(
    entry: PhotoTransferEntry,
    bluetoothReady: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (entry == PhotoTransferEntry.Disconnecting) {
            Text(
                stringResource(Res.string.m2_bt_disconnecting),
                style = AlphaType.Caption,
                color = AlphaTheme.colors.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        } else if (entry == PhotoTransferEntry.Failed) {
            // Red icon + short text, no fill; tapping the button again is the retry.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                Image(
                    painterResource(Res.drawable.m2_error_24px),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(AlphaTheme.colors.danger),
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    stringResource(Res.string.m2_photo_transfer_bt_failed),
                    style = AlphaType.Caption,
                    color = AlphaTheme.colors.danger,
                )
            }
        } else if (entry == PhotoTransferEntry.NeedsConnect && !bluetoothReady) {
            // The camera is not switched on (manual disconnect or an unfinished pairing): the
            // photo entry never enables it by itself, so it points at the page's Connect button.
            Text(
                stringResource(Res.string.m2_photo_transfer_connect_first),
                style = AlphaType.Caption,
                color = AlphaTheme.colors.textSecondary,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        } else {
            Text(
                stringResource(
                    if (bluetoothReady) Res.string.m2_photo_transfer_hint else Res.string.m2_photo_transfer_hint_bt_first,
                ),
                style = AlphaType.Caption,
                color = AlphaTheme.colors.textSecondary,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        CapsuleButton(
            text = stringResource(Res.string.m2_photo_transfer),
            onClick = onClick,
            role = CapsuleRole.Primary,
            size = CapsuleSize.Medium,
            icon = painterResource(Res.drawable.m2_photo_library_24px),
            enabled = entry != PhotoTransferEntry.Opening,
            loading = entry == PhotoTransferEntry.ConnectingBluetooth,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun statusCardAlertTone(alert: StatusCardAlert): StatusTone = when (alert) {
    StatusCardAlert.BleBondLost,
    StatusCardAlert.BleAuthenticationFailed,
    StatusCardAlert.BleBluetoothOff,
    StatusCardAlert.BlePermissionMissing,
    StatusCardAlert.BleGattFailed,
    StatusCardAlert.BleUnknown -> StatusTone.Error
    else -> StatusTone.Warning
}

@Composable
private fun statusCardAlertText(alert: StatusCardAlert): String? = when (alert) {
    StatusCardAlert.None -> null
    StatusCardAlert.LocationDisabledByCamera -> stringResource(Res.string.q_alert_location_disabled)
    StatusCardAlert.LocationWriteFailing -> stringResource(Res.string.q_alert_location_write_failed)
    StatusCardAlert.TimeSyncFailed -> stringResource(Res.string.q_alert_time_sync_failed)
    StatusCardAlert.TimeSyncRejected -> stringResource(Res.string.q_alert_time_sync_rejected)
    StatusCardAlert.WeakSignal -> stringResource(Res.string.q_alert_signal_weak)
    StatusCardAlert.BleBondLost -> stringResource(Res.string.ble_failure_bond_lost)
    StatusCardAlert.BleAuthenticationFailed -> stringResource(Res.string.ble_failure_auth_failed)
    StatusCardAlert.BleTimeout -> stringResource(Res.string.ble_failure_timeout)
    StatusCardAlert.BleOutOfRange -> stringResource(Res.string.ble_failure_out_of_range)
    StatusCardAlert.BleBluetoothOff -> stringResource(Res.string.ble_failure_bluetooth_off)
    StatusCardAlert.BlePermissionMissing -> stringResource(Res.string.ble_failure_permission_missing)
    StatusCardAlert.BleGattFailed -> stringResource(Res.string.ble_failure_gatt)
    StatusCardAlert.BleUnknown -> stringResource(Res.string.ble_failure_unknown)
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
) = repeatOnLifecycle(Lifecycle.State.STARTED) {
    launch {
        while (true) {
            update(nowMillis())
            delay(TICK_MILLIS)
        }
    }
    rssiTimes.collectLatest { recordedAt ->
        val wait = rssiStaleInMillis(recordedAt, nowMillis()) ?: return@collectLatest
        delay(wait)
        update(nowMillis())
    }
}

private const val TICK_MILLIS = 30_000L
private const val RECENT_FIX_MILLIS = 60_000L
