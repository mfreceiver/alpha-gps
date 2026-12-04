package com.sasch.cameragps.sharednew.ui.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.a1_bt_connected_short
import cameragps.sharednew.generated.resources.a1_bt_connecting_short
import cameragps.sharednew.generated.resources.a1_bt_disconnected_short
import cameragps.sharednew.generated.resources.a1_bt_disconnecting_short
import cameragps.sharednew.generated.resources.a1_setting_enabled
import cameragps.sharednew.generated.resources.a1_setting_off
import cameragps.sharednew.generated.resources.a1_setting_unknown
import cameragps.sharednew.generated.resources.a1_setting_unsupported
import cameragps.sharednew.generated.resources.bg_conditions_title
import cameragps.sharednew.generated.resources.cancel_button
import cameragps.sharednew.generated.resources.check_circle_24px
import cameragps.sharednew.generated.resources.delete_24px
import cameragps.sharednew.generated.resources.device_connection_connect
import cameragps.sharednew.generated.resources.device_info_bluetooth_address
import cameragps.sharednew.generated.resources.device_info_bluetooth_name
import cameragps.sharednew.generated.resources.device_info_firmware
import cameragps.sharednew.generated.resources.device_info_firmware_read
import cameragps.sharednew.generated.resources.device_info_keep_active
import cameragps.sharednew.generated.resources.device_info_last_read
import cameragps.sharednew.generated.resources.device_info_model
import cameragps.sharednew.generated.resources.device_info_title
import cameragps.sharednew.generated.resources.device_remove_confirm_message
import cameragps.sharednew.generated.resources.device_remove_confirm_title
import cameragps.sharednew.generated.resources.info_24px
import cameragps.sharednew.generated.resources.m2_bluetooth_disabled_24px
import cameragps.sharednew.generated.resources.m2_disconnect_bt_confirm
import cameragps.sharednew.generated.resources.m2_disconnect_bt_message
import cameragps.sharednew.generated.resources.m2_disconnect_bt_title
import cameragps.sharednew.generated.resources.m2_edit_24px
import cameragps.sharednew.generated.resources.m2_info_bluetooth
import cameragps.sharednew.generated.resources.m2_info_location
import cameragps.sharednew.generated.resources.m2_info_location_active
import cameragps.sharednew.generated.resources.m2_info_location_idle
import cameragps.sharednew.generated.resources.m2_info_remove
import cameragps.sharednew.generated.resources.m2_info_rename
import cameragps.sharednew.generated.resources.m2_rename_title
import cameragps.sharednew.generated.resources.m2_schedule_24px
import cameragps.sharednew.generated.resources.m2_warning_24px
import cameragps.sharednew.generated.resources.q_alert_time_sync_failed
import cameragps.sharednew.generated.resources.q_alert_time_sync_rejected
import cameragps.sharednew.generated.resources.q_info_auto_area_off
import cameragps.sharednew.generated.resources.q_info_auto_time_area
import cameragps.sharednew.generated.resources.q_info_auto_time_off
import cameragps.sharednew.generated.resources.q_info_time_sync
import cameragps.sharednew.generated.resources.q_info_time_sync_applied
import cameragps.sharednew.generated.resources.q_info_time_sync_unconfirmed
import cameragps.sharednew.generated.resources.remove
import cameragps.sharednew.generated.resources.rename_camera_hint
import cameragps.sharednew.generated.resources.rename_camera_label
import cameragps.sharednew.generated.resources.rename_camera_save
import cameragps.sharednew.generated.resources.review_cancel_disconnect
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSession
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSettingState
import com.sasch.cameragps.sharednew.bluetooth.status.TimeSyncOutcome
import com.sasch.cameragps.sharednew.bluetooth.status.TimeSyncStatus
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleButton
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleDialog
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleSize
import com.sasch.cameragps.sharednew.ui.components.glass.DialogAction
import com.sasch.cameragps.sharednew.ui.components.glass.GlassIconButton
import com.sasch.cameragps.sharednew.ui.components.glass.GlassInsetBlock
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSwitch
import com.sasch.cameragps.sharednew.ui.components.glass.GlassTextField
import com.sasch.cameragps.sharednew.ui.components.glass.IconEmphasis
import com.sasch.cameragps.sharednew.ui.components.glass.StatusTone
import com.sasch.cameragps.sharednew.ui.components.glass.statusToneColor
import com.sasch.cameragps.sharednew.ui.components.motion.MotionEnter
import com.sasch.cameragps.sharednew.ui.components.motion.motionReplacement
import com.sasch.cameragps.sharednew.ui.components.motion.rememberCompositionSettled
import com.sasch.cameragps.sharednew.ui.dialog.LocalDialogOverlayKey
import com.sasch.cameragps.sharednew.ui.theme.AlphaDimens
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import kotlin.time.Clock
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * The one dialog a device screen can show at a time. A single route instead of several booleans
 * means Info, Rename and the delete confirmation can never stack on top of each other.
 */
enum class DeviceDialogRoute { None, Info, Rename, ConfirmDelete, ConfirmDisconnect }

@Composable
fun rememberDeviceDialogRoute(key: Any? = null): MutableState<DeviceDialogRoute> =
    rememberSaveable(
        key,
        stateSaver = Saver<DeviceDialogRoute, Any>(
            save = { it.ordinal },
            restore = { DeviceDialogRoute.entries[it as Int] },
        ),
    ) { mutableStateOf(DeviceDialogRoute.None) }

/** What a camera setting row says; the camera's own report decides, never an assumption. */
enum class SettingDisplay { Enabled, Off, Unsupported, Unknown }

fun settingDisplay(session: CameraSession?, state: CameraSettingState?): SettingDisplay = when {
    session == null || state == null -> SettingDisplay.Unknown
    state.supported == false -> SettingDisplay.Unsupported
    state.enabled == true -> SettingDisplay.Enabled
    state.enabled == false -> SettingDisplay.Off
    else -> SettingDisplay.Unknown
}

/** Whether the Ⓘ dialog may claim GPS is being written: only a fully set-up link writes. */
fun locationWritingActive(session: CameraSession?): Boolean = session?.phase == BleSessionPhase.Transmitting

/**
 * Info / Rename / delete- and disconnect-confirmation dialogs of a camera (design v3 "Ⓘ"): title and
 * ✕ share the header row; below it the name with ✎ (rename) on the left and the link control on the
 * right (Disconnect → confirmation → [DeviceDetailViewModel.disconnect], the same persisted manual
 * disconnect as before; Cancel while connecting; Connect when off), then text-only status rows —
 * Bluetooth state, GPS writing, the camera's auto time & area state in one row (read-only, the app
 * keeps them on) — the keep-active switch and "Remove camera". Camera identification is shown
 * below the name. Used by the device page and by the device list's ⓘ (also for a camera that is not
 * connected). Delete only ever goes through [onDelete] after the confirmation route; a null
 * [onDelete] hides it.
 *
 * [onConnectRequested] takes the Info dialog's Connect control over, e.g. to pair a camera whose
 * pairing was lost before it is connected; null keeps the direct manual connect.
 */
@Composable
fun DeviceDialogs(
    route: DeviceDialogRoute,
    onRoute: (DeviceDialogRoute) -> Unit,
    viewModel: DeviceDetailViewModel,
    deviceId: String,
    deviceName: String,
    bluetoothName: String,
    deviceRecord: CameraDevice?,
    onDelete: (() -> Unit)?,
    onConnectRequested: (() -> Unit)? = null,
    connectionAssociationId: Int? = null,
) {
    val overlayKey = remember(deviceId, connectionAssociationId) { Any() }
    CompositionLocalProvider(LocalDialogOverlayKey provides overlayKey) {
        when (route) {
            DeviceDialogRoute.None -> Unit
            DeviceDialogRoute.Info -> {
                val state = viewModel.uiState.collectAsState().value
                val sessions by viewModel.sessions.collectAsState()
                val connection by viewModel.connection.collectAsState()
                val session = sessions[deviceId.uppercase()]
                val live by remember(deviceId) { viewModel.liveStatus(deviceId) }.collectAsState(initial = null)
                val now by rememberTickingNowMillis()
                val openBackgroundConditions = LocalOpenBackgroundConditions.current
                DeviceInfoDialog(
                    deviceName = deviceName,
                    bluetoothName = bluetoothName,
                    deviceId = deviceId,
                    deviceRecord = deviceRecord,
                    session = session,
                    pending = connection.pending,
                    timeSync = live?.timeSync,
                    nowMillis = now,
                    onOpenBackgroundConditions = openBackgroundConditions?.let { open ->
                        {
                            // Leave the dialog first so Back from the explainer returns to the page.
                            onRoute(DeviceDialogRoute.None)
                            open()
                        }
                    },
                    // The dialog's Connect control. The host may take it over, e.g. to pair a camera
                    // whose pairing was lost first; null keeps the direct manual connect.
                    onConnect = onConnectRequested ?: { viewModel.connect(deviceId, connectionAssociationId) },
                    onCancelConnecting = { viewModel.cancelConnecting(deviceId, connectionAssociationId) },
                    onDisconnect = { onRoute(DeviceDialogRoute.ConfirmDisconnect) },
                    keepActive = state.isAlwaysOnEnabled,
                    onKeepActiveChange = { viewModel.setAlwaysOnEnabled(it, deviceId) },
                    onClose = { onRoute(DeviceDialogRoute.None) },
                    onRename = { onRoute(DeviceDialogRoute.Rename) },
                    onRemove = if (onDelete != null) {
                        { onRoute(DeviceDialogRoute.ConfirmDelete) }
                    } else {
                        null
                    },
                )
            }

            DeviceDialogRoute.Rename -> RenameCameraDialog(
                currentName = deviceName,
                onDismiss = { onRoute(DeviceDialogRoute.Info) },
                onConfirm = { newName ->
                    viewModel.renameDevice(deviceId, newName)
                    onRoute(DeviceDialogRoute.Info)
                },
            )

            DeviceDialogRoute.ConfirmDelete -> CapsuleDialog(
                onDismissRequest = { onRoute(DeviceDialogRoute.Info) },
                title = stringResource(Res.string.device_remove_confirm_title),
                message = stringResource(Res.string.device_remove_confirm_message, deviceName),
                icon = painterResource(Res.drawable.delete_24px),
                destructive = true,
                confirm = DialogAction(stringResource(Res.string.remove), onClick = {
                    onRoute(DeviceDialogRoute.None)
                    onDelete?.invoke()
                }),
                dismiss = DialogAction(stringResource(Res.string.cancel_button), onClick = {
                    onRoute(DeviceDialogRoute.Info)
                }),
            )

            // Back to Ⓘ either way: it then shows "Disconnecting…" / the unchanged state.
            DeviceDialogRoute.ConfirmDisconnect -> CapsuleDialog(
                onDismissRequest = { onRoute(DeviceDialogRoute.Info) },
                title = stringResource(Res.string.m2_disconnect_bt_title),
                message = stringResource(Res.string.m2_disconnect_bt_message),
                icon = painterResource(Res.drawable.m2_bluetooth_disabled_24px),
                destructive = true,
                confirm = DialogAction(stringResource(Res.string.m2_disconnect_bt_confirm), onClick = {
                    viewModel.disconnect(deviceId, connectionAssociationId)
                    onRoute(DeviceDialogRoute.Info)
                }),
                dismiss = DialogAction(stringResource(Res.string.cancel_button), onClick = {
                    onRoute(DeviceDialogRoute.Info)
                }),
            )
        }
    }
}

@Composable
internal fun DeviceInfoDialog(
    deviceName: String,
    bluetoothName: String,
    deviceId: String,
    deviceRecord: CameraDevice? = null,
    session: CameraSession?,
    pending: PendingConnection,
    onConnect: () -> Unit,
    onCancelConnecting: () -> Unit,
    onDisconnect: () -> Unit,
    keepActive: Boolean,
    onKeepActiveChange: (Boolean) -> Unit,
    onClose: () -> Unit,
    onRename: () -> Unit,
    onRemove: (() -> Unit)?,
    timeSync: TimeSyncStatus? = null,
    nowMillis: Long = 0L,
    /** Opens the "Background & running conditions" explainer; null hides the link. */
    onOpenBackgroundConditions: (() -> Unit)? = null,
) {
    val colors = AlphaTheme.colors
    CapsuleDialog(
        onDismissRequest = onClose,
        confirm = null,
        dismiss = null,
        title = stringResource(Res.string.device_info_title),
        onClose = onClose,
    ) {
        val settled = rememberCompositionSettled()
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            val status = deviceConnectionStatus(session)
            val headline = connectionHeadline(status, pending)
            val action = connectionAction(status, pending)
            val control = when (action) {
                ConnectionAction.Disconnect -> InfoLinkControl(
                    label = stringResource(Res.string.m2_disconnect_bt_confirm),
                    role = CapsuleRole.DangerOutlined,
                    onClick = onDisconnect,
                )
                // Cancelling a pending connection also disables the camera: the label says so, unlike
                // the Cancel of a dialog that only closes the dialog.
                ConnectionAction.CancelConnecting -> InfoLinkControl(
                    label = stringResource(Res.string.review_cancel_disconnect),
                    role = CapsuleRole.Secondary,
                    onClick = onCancelConnecting,
                )
                ConnectionAction.Connect -> InfoLinkControl(
                    label = stringResource(Res.string.device_connection_connect),
                    role = CapsuleRole.Tonal,
                    onClick = onConnect,
                )
                ConnectionAction.None -> null
            }

            // Name with ✎ right beside it, the link control next to it. A long name is cut with an
            // ellipsis. The control may wrap onto two lines, but it never takes the width the name
            // and its rename button need: beside the name it only goes where its label really fits
            // in two lines next to the name's share; otherwise (large text, or a long label such as
            // "Cancel and disconnect" on a narrow dialog) it moves under the name row with the full
            // width. The type never shrinks.
            val largeText = LocalDensity.current.fontScale > 1.25f
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val actionRoom = (maxWidth - InfoHeaderNameMinWidth).coerceAtLeast(0.dp)
                val actionBesideName = control != null && !largeText && labelFitsBesideName(control.label, actionRoom)
                Column(verticalArrangement = Arrangement.spacedBy(InfoHeaderGap)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                deviceName,
                                style = AlphaType.Heading,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false).motionReplacement(deviceName),
                            )
                            GlassIconButton(
                                icon = painterResource(Res.drawable.m2_edit_24px),
                                contentDescription = stringResource(Res.string.m2_info_rename),
                                onClick = onRename,
                                emphasis = IconEmphasis.Primary,
                                touchTarget = AlphaDimens.minDenseTouchTarget + 4.dp,
                            )
                        }
                        if (control != null && actionBesideName) {
                            InfoLinkAction(control, maxLines = 2, modifier = Modifier.widthIn(max = actionRoom))
                        }
                    }
                    if (control != null && !actionBesideName) {
                        // Full width here: the label fits in the lines it needs.
                        InfoLinkAction(control, maxLines = Int.MAX_VALUE, modifier = Modifier.align(Alignment.End))
                    }
                }
            }

            // One evenly pitched list: every row is at least [InfoRowHeight] tall and the rows are
            // stacked without extra spacing. The name and the link state are already in the header,
            // so they are repeated only where the header cannot show them (a custom nickname hides
            // the Bluetooth name; a pending disconnect hides the action chip).
            Column(Modifier.fillMaxWidth()) {
                CameraIdentityRows(bluetoothName, deviceId, deviceRecord)

                if (action == ConnectionAction.None) {
                    InfoRow(stringResource(Res.string.m2_info_bluetooth)) {
                        InfoStatusValue(
                            text = stringResource(
                                when (headline) {
                                    ConnectionHeadline.Connected -> Res.string.a1_bt_connected_short
                                    ConnectionHeadline.Connecting -> Res.string.a1_bt_connecting_short
                                    ConnectionHeadline.Disconnecting -> Res.string.a1_bt_disconnecting_short
                                    ConnectionHeadline.Disconnected -> Res.string.a1_bt_disconnected_short
                                },
                            ),
                            tone = connectionTone(headline),
                            confirmed = headline == ConnectionHeadline.Connected,
                        )
                    }
                }

                InfoRow(stringResource(Res.string.m2_info_location)) {
                    val writing = locationWritingActive(session)
                    InfoStatusValue(
                        stringResource(if (writing) Res.string.m2_info_location_active else Res.string.m2_info_location_idle),
                        tone = if (writing) StatusTone.Success else StatusTone.Neutral,
                        confirmed = writing,
                    )
                }
                InfoRow(stringResource(Res.string.q_info_auto_time_area)) {
                    AutoCorrectionValue(autoCorrectionSummary(session))
                }
                // Positive / neutral confirmation of the last time correction (the warning cases
                // reuse the status card's wording).
                timeSyncInfo(timeSync, nowMillis)?.let { info ->
                    MotionEnter(settled, Modifier.fillMaxWidth()) {
                        InfoRow(stringResource(Res.string.q_info_time_sync)) { TimeSyncValue(info) }
                    }
                }
            }

            GlassInsetBlock(modifier = Modifier.fillMaxWidth()) {
                // One row (v0.15.0): the whole row is the toggle (one target, one announcement) and the
                // switch only draws. The explainer is a button right after the label; it consumes its
                // own tap, which therefore never flips the switch.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = AlphaDimens.minTouchTarget)
                        .toggleable(
                            value = keepActive,
                            role = Role.Switch,
                            onValueChange = onKeepActiveChange,
                        ),
                ) {
                    // The label and its explainer share the flexible part; the label wraps only when it must.
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(Res.string.device_info_keep_active),
                            style = AlphaType.Label,
                            color = colors.textPrimary,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (onOpenBackgroundConditions != null) {
                            GlassIconButton(
                                icon = painterResource(Res.drawable.info_24px),
                                contentDescription = stringResource(Res.string.bg_conditions_title),
                                onClick = onOpenBackgroundConditions,
                                modifier = Modifier.padding(start = 4.dp),
                                emphasis = IconEmphasis.Subtle,
                                touchTarget = AlphaDimens.minDenseTouchTarget,
                            )
                        }
                    }
                    GlassSwitch(checked = keepActive, onCheckedChange = null)
                }
            }

            if (onRemove != null) {
                CapsuleButton(
                    text = stringResource(Res.string.m2_info_remove),
                    onClick = onRemove,
                    role = CapsuleRole.DangerOutlined,
                    icon = painterResource(Res.drawable.delete_24px),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun CameraIdentityRows(bluetoothName: String, deviceId: String, device: CameraDevice?) {
    val model = device?.model?.takeIf { it.isNotBlank() }
    val firmware = device?.firmware?.takeIf { it.isNotBlank() }
    val readAt = device?.deviceInfoReadAtMillis
    val readTime = if (readAt != null && (model != null || firmware != null)) {
        formatDeviceInfoReadTime(readAt)
    } else null

    Column {
        // The header shows the Bluetooth name unless the owner gave the camera a nickname; only then
        // is the Bluetooth name worth a row of its own.
        if (device?.deviceNameIsCustom == true) {
            IdentityRow(stringResource(Res.string.device_info_bluetooth_name), bluetoothName)
        }
        if (model != null) IdentityRow(stringResource(Res.string.device_info_model), model)
        if (firmware != null) {
            val value = if (readTime != null) {
                stringResource(Res.string.device_info_firmware_read, firmware, readTime)
            } else firmware
            IdentityRow(stringResource(Res.string.device_info_firmware), value, replacementKey = firmware)
        } else if (readTime != null) {
            IdentityRow(stringResource(Res.string.device_info_last_read), readTime, replacementKey = null)
        }
        IdentityRow(stringResource(Res.string.device_info_bluetooth_address), deviceId)
    }
}

/** Minimum height of one row in the dialog's list; every row shares it so the list keeps one pitch. */
private val InfoRowHeight = 40.dp

/**
 * Width the header keeps for the name and its rename button while the link control sits beside
 * them: the button and a name of about eleven characters, uncut.
 */
private val InfoHeaderNameMinWidth = 144.dp

/**
 * Whether a link label laid out in [room] (capsule included) needs no more than its two lines.
 * Measured with the label's real type, so a long label moves the control under the name row
 * instead of squeezing the name or clipping itself.
 */
@Composable
private fun labelFitsBesideName(label: String, room: Dp): Boolean {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(label, room, density) {
        val textWidth = with(density) {
            (room - CapsuleSize.Small.horizontalPadding * 2).coerceAtLeast(0.dp).roundToPx()
        }
        !measurer.measure(
            label,
            style = AlphaType.Label,
            maxLines = 2,
            constraints = Constraints(maxWidth = textWidth),
        ).hasVisualOverflow
    }
}

/** Gap between the name row and a link control that moved under it (large text). */
private val InfoHeaderGap = 8.dp

@Composable
private fun IdentityRow(label: String, value: String, replacementKey: String? = value) {
    // The label takes the width it needs (at most half the row) so short labels such as "Bluetooth
    // address" stay on one line; the value gets the rest and is right-aligned.
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val labelMaxWidth = maxWidth / 2
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = InfoRowHeight),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                Modifier.widthIn(max = labelMaxWidth),
                style = AlphaType.Body,
                color = AlphaTheme.colors.textSecondary,
            )
            Text(
                value,
                modifier = Modifier.weight(1f).motionReplacement(replacementKey),
                style = AlphaType.Body,
                color = AlphaTheme.colors.textPrimary,
                textAlign = TextAlign.End,
            )
        }
    }
}

@Composable
internal expect fun formatDeviceInfoReadTime(readAtMillis: Long): String

private val InfoValueStyle = AlphaType.Body

/**
 * Opens the app's "Background & running conditions" explainer. Provided by the host (the page lives
 * in the app module); null = no such page, the dialog shows no link.
 */
val LocalOpenBackgroundConditions = staticCompositionLocalOf<(() -> Unit)?> { null }

/** Wall clock that refreshes every [tickMillis] so relative ages in a dialog do not freeze. */
@Composable
internal fun rememberTickingNowMillis(tickMillis: Long = 30_000L): State<Long> =
    produceState(Clock.System.now().toEpochMilliseconds()) {
        while (true) {
            delay(tickMillis)
            value = Clock.System.now().toEpochMilliseconds()
        }
    }

@Composable
private fun InfoRow(label: String, value: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = InfoRowHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = AlphaType.Body,
            color = AlphaTheme.colors.textSecondary,
            modifier = Modifier.weight(1f).padding(end = 8.dp),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) { value() }
    }
}

/** Confirmed values use an accessible icon; other values retain their text. */
@Composable
private fun InfoStatusValue(text: String, tone: StatusTone, confirmed: Boolean = false) {
    val motion = Modifier.motionReplacement(text to confirmed)
    if (confirmed) {
        Icon(
            painterResource(Res.drawable.check_circle_24px), contentDescription = text,
            tint = AlphaTheme.colors.success, modifier = motion.size(20.dp),
        )
    } else {
        // One line in the row's value slot: a long value is cut with an ellipsis, not hard-clipped.
        Text(
            text,
            motion,
            style = InfoValueStyle,
            color = statusToneColor(tone, AlphaTheme.colors),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** What the info dialog's time-sync row shows; [atMillis] is when the outcome was reached. */
internal enum class TimeSyncInfoKind { Applied, Unconfirmed, Rejected, Failed }

internal data class TimeSyncInfo(val kind: TimeSyncInfoKind, val age: RelativeAge)

/** Outcomes that never ran, are still running or are unsupported say nothing and hide the row. */
internal fun timeSyncInfo(status: TimeSyncStatus?, nowMillis: Long): TimeSyncInfo? {
    val kind = when (status?.outcome) {
        TimeSyncOutcome.Applied -> TimeSyncInfoKind.Applied
        TimeSyncOutcome.Unconfirmed -> TimeSyncInfoKind.Unconfirmed
        TimeSyncOutcome.Rejected -> TimeSyncInfoKind.Rejected
        TimeSyncOutcome.Failed -> TimeSyncInfoKind.Failed
        else -> return null
    }
    return TimeSyncInfo(kind, relativeAge(status.atMillis, nowMillis))
}

/** Icon beside the text (never colour alone): applied = check, unconfirmed = neutral clock, errors = warning. */
@Composable
private fun TimeSyncValue(info: TimeSyncInfo) {
    val colors = AlphaTheme.colors
    val age = ageText(info.age)
    val text = when (info.kind) {
        TimeSyncInfoKind.Applied -> stringResource(Res.string.q_info_time_sync_applied, age ?: "")
        TimeSyncInfoKind.Unconfirmed -> stringResource(Res.string.q_info_time_sync_unconfirmed, age ?: "")
        TimeSyncInfoKind.Rejected -> stringResource(Res.string.q_alert_time_sync_rejected)
        TimeSyncInfoKind.Failed -> stringResource(Res.string.q_alert_time_sync_failed)
    }.removeSuffix(" · ").trim()
    val tint = when (info.kind) {
        TimeSyncInfoKind.Applied -> colors.success
        TimeSyncInfoKind.Unconfirmed -> colors.textSecondary
        TimeSyncInfoKind.Rejected, TimeSyncInfoKind.Failed -> statusToneColor(StatusTone.Warning, colors)
    }
    val icon = when (info.kind) {
        TimeSyncInfoKind.Applied -> Res.drawable.check_circle_24px
        TimeSyncInfoKind.Unconfirmed -> Res.drawable.m2_schedule_24px
        TimeSyncInfoKind.Rejected, TimeSyncInfoKind.Failed -> Res.drawable.m2_warning_24px
    }
    val motion = Modifier.motionReplacement(info.kind)
    Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = motion.size(18.dp))
    Text(text, motion, style = InfoValueStyle, color = tint)
}

/** The one link control the header offers, chosen by the connection state. */
private class InfoLinkControl(val label: String, val role: CapsuleRole, val onClick: () -> Unit)

/** The header's link control (32 dp capsule, 48 dp touch target); [maxLines] lets its label wrap. */
@Composable
private fun InfoLinkAction(control: InfoLinkControl, maxLines: Int, modifier: Modifier = Modifier) {
    Box(modifier.motionReplacement(control.label)) {
        InfoChip(text = control.label, role = control.role, onClick = control.onClick, maxLines = maxLines)
    }
}

/** Compact in-row action (32 dp capsule, 48 dp touch target). */
@Composable
private fun InfoChip(text: String, role: CapsuleRole, onClick: () -> Unit, maxLines: Int) {
    CapsuleButton(text = text, onClick = onClick, role = role, size = CapsuleSize.Small, maxLines = maxLines)
}

@Composable
private fun AutoCorrectionValue(summary: AutoCorrectionSummary) {
    InfoStatusValue(
        text = stringResource(
            when (summary) {
                AutoCorrectionSummary.Enabled -> Res.string.a1_setting_enabled
                AutoCorrectionSummary.TimeNotEnabled -> Res.string.q_info_auto_time_off
                AutoCorrectionSummary.AreaNotEnabled -> Res.string.q_info_auto_area_off
                AutoCorrectionSummary.NeitherEnabled -> Res.string.a1_setting_off
                AutoCorrectionSummary.Unsupported -> Res.string.a1_setting_unsupported
                AutoCorrectionSummary.Unknown -> Res.string.a1_setting_unknown
            },
        ),
        tone = autoCorrectionTone(summary),
        confirmed = summary == AutoCorrectionSummary.Enabled,
    )
}

/** In-app rename (CapsuleDialog form). A blank name would erase the camera's identity in the list. */
@Composable
internal fun RenameCameraDialog(
    currentName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember(currentName) { mutableStateOf(currentName) }
    CapsuleDialog(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.m2_rename_title),
        confirm = DialogAction(
            stringResource(Res.string.rename_camera_save),
            onClick = { onConfirm(text) },
            enabled = text.isNotBlank(),
        ),
        dismiss = DialogAction(stringResource(Res.string.cancel_button), onClick = onDismiss),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                label = stringResource(Res.string.rename_camera_label),
                supportingText = stringResource(Res.string.rename_camera_hint),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
