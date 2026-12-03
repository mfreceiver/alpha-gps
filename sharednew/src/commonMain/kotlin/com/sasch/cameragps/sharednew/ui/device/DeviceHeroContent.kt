package com.sasch.cameragps.sharednew.ui.device

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.camera_body
import cameragps.sharednew.generated.resources.cancel
import cameragps.sharednew.generated.resources.device_connection_connect
import cameragps.sharednew.generated.resources.device_hero_auth_failed
import cameragps.sharednew.generated.resources.device_hero_battery
import cameragps.sharednew.generated.resources.device_hero_battery_age
import cameragps.sharednew.generated.resources.device_hero_bluetooth_off
import cameragps.sharednew.generated.resources.device_hero_bond_lost
import cameragps.sharednew.generated.resources.device_hero_connected_result
import cameragps.sharednew.generated.resources.device_hero_enable_location
import cameragps.sharednew.generated.resources.device_hero_fix_auth
import cameragps.sharednew.generated.resources.device_hero_fix_bluetooth
import cameragps.sharednew.generated.resources.device_hero_fix_bond
import cameragps.sharednew.generated.resources.device_hero_fix_permission
import cameragps.sharednew.generated.resources.device_hero_fix_range
import cameragps.sharednew.generated.resources.device_hero_fix_timeout
import cameragps.sharednew.generated.resources.device_hero_link_failed
import cameragps.sharednew.generated.resources.device_hero_link_timeout
import cameragps.sharednew.generated.resources.device_hero_no_permission
import cameragps.sharednew.generated.resources.device_hero_out_of_range
import cameragps.sharednew.generated.resources.device_hero_pair_instruction
import cameragps.sharednew.generated.resources.device_hero_pair_unknown
import cameragps.sharednew.generated.resources.device_hero_pairing
import cameragps.sharednew.generated.resources.device_hero_paused
import cameragps.sharednew.generated.resources.device_hero_previous_write
import cameragps.sharednew.generated.resources.device_hero_previous_write_line
import cameragps.sharednew.generated.resources.device_hero_retry
import cameragps.sharednew.generated.resources.device_hero_time_applied
import cameragps.sharednew.generated.resources.device_hero_time_applied_age
import cameragps.sharednew.generated.resources.device_hero_time_unconfirmed
import cameragps.sharednew.generated.resources.device_hero_time_unconfirmed_age
import cameragps.sharednew.generated.resources.device_hero_unknown
import cameragps.sharednew.generated.resources.device_hero_unpaired
import cameragps.sharednew.generated.resources.device_hero_waiting_for_camera
import cameragps.sharednew.generated.resources.device_hero_waiting_for_phone
import cameragps.sharednew.generated.resources.device_hero_write_count
import cameragps.sharednew.generated.resources.device_hero_write_unknown
import cameragps.sharednew.generated.resources.device_hero_written_ago
import cameragps.sharednew.generated.resources.device_hero_written_now
import cameragps.sharednew.generated.resources.m2_bluetooth_disabled_24px
import cameragps.sharednew.generated.resources.m2_bt_connected
import cameragps.sharednew.generated.resources.m2_bt_connecting
import cameragps.sharednew.generated.resources.m2_bt_disconnected
import cameragps.sharednew.generated.resources.m2_bt_disconnecting
import cameragps.sharednew.generated.resources.m2_error_24px
import cameragps.sharednew.generated.resources.m2_gps_fixed_24px
import cameragps.sharednew.generated.resources.m2_schedule_24px
import cameragps.sharednew.generated.resources.m2_upload_24px
import cameragps.sharednew.generated.resources.m2_warning_24px
import cameragps.sharednew.generated.resources.q_alert_location_write_failed
import cameragps.sharednew.generated.resources.q_alert_open_guide
import cameragps.sharednew.generated.resources.q_alert_signal_weak
import cameragps.sharednew.generated.resources.q_alert_time_sync_failed
import cameragps.sharednew.generated.resources.q_alert_time_sync_rejected
import cameragps.sharednew.generated.resources.q_cell_location_signal
import cameragps.sharednew.generated.resources.q_cell_location_writes
import cameragps.sharednew.generated.resources.q_location_accuracy
import cameragps.sharednew.generated.resources.remote_gps_disabled_by_camera
import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.bluetooth.status.BatteryFreshness
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleButton
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.components.glass.GlassCard
import com.sasch.cameragps.sharednew.ui.components.glass.GlassProgressCircle
import com.sasch.cameragps.sharednew.ui.components.glass.GlassProgressSize
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSurface
import com.sasch.cameragps.sharednew.ui.components.glass.StatusItem
import com.sasch.cameragps.sharednew.ui.components.glass.StatusRow
import com.sasch.cameragps.sharednew.ui.components.motion.MotionEnter
import com.sasch.cameragps.sharednew.ui.components.motion.motionReplacement
import com.sasch.cameragps.sharednew.ui.components.motion.rememberCompositionSettled
import com.sasch.cameragps.sharednew.ui.components.motion.rememberMotionFloat
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import com.sasch.cameragps.sharednew.ui.theme.AlphaShapes
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens.Pace
import com.sasch.cameragps.sharednew.ui.theme.cameraBodyGlow
import kotlin.math.roundToInt
import kotlin.reflect.KClass
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

private data class DeviceStatusCategory(
    val state: DevicePageState,
    val receipt: KClass<out GpsReceipt>,
    val previousWrite: Boolean,
    val pairingUnknown: Boolean,
    val writeFailed: Boolean,
    val timeSync: TimeSyncInfoKind?,
    val weakSignal: Boolean,
    val linkFailure: BleFailureReason?,
    val recovery: DeviceRecoveryAction?,
)

/**
 * The result line of the camera page.
 *
 * While the camera is not connected the recovery action (Connect, Cancel) lives here instead of in
 * the indicator strip: that strip has no cells to show before the first confirmed write, and an
 * action alone left half of it empty.
 */
@Composable
internal fun DeviceResultCard(
    model: DevicePagePresentation,
    onRecovery: ((DeviceRecoveryAction) -> Unit)? = null,
) {
    val action = model.recovery.takeIf { !model.connected && onRecovery != null }
    val reflow = LocalDeviceReflow.current
    if (reflow != null) {
        SideEffect {
            reflow.statusCategory = DeviceStatusCategory(
                state = model.state,
                receipt = model.receipt::class,
                previousWrite = model.lastConfirmedWrite != RelativeAge.Never,
                pairingUnknown = model.pairingUnknown,
                writeFailed = model.writeFailed,
                timeSync = model.timeSync?.kind,
                weakSignal = model.weakSignal,
                linkFailure = model.linkFailure,
                recovery = model.recovery,
            )
        }
    }
    val actionAppeared = rememberRecoveryAppeared(action)
    GlassCard(Modifier.fillMaxWidth().testTag("device_status_card"), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // The result text keeps at least 150 dp beside the 48 dp icon slot; narrow windows and
            // large text move the action under the text instead of squeezing it.
            val actionBesideText = action != null && maxWidth >= 320.dp && LocalDensity.current.fontScale <= 1.25f
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DeviceResultRow(model, action, actionBesideText, onRecovery, actionAppeared)
                if (action != null && !actionBesideText && onRecovery != null) {
                    RecoveryButton(action, onRecovery, actionAppeared, Modifier.align(Alignment.End))
                }
            }
        }
    }
}

@Composable
private fun DeviceResultRow(
    model: DevicePagePresentation,
    action: DeviceRecoveryAction?,
    actionBesideText: Boolean,
    onRecovery: ((DeviceRecoveryAction) -> Unit)?,
    actionAppeared: Boolean,
) {
    val colors = AlphaTheme.colors
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val icon = when (model.state) {
            DevicePageState.LocationPaused, DevicePageState.LocationWriteFailure ->
                Res.drawable.m2_warning_24px to colors.warningIcon
            DevicePageState.LinkFailure -> Res.drawable.m2_error_24px to colors.danger
            DevicePageState.Disconnected, DevicePageState.Unpaired, DevicePageState.Pairing ->
                Res.drawable.m2_bluetooth_disabled_24px to colors.textSecondary
            else -> null
        }
        Box(
            Modifier.size(48.dp).motionReplacement(icon?.first ?: model.connected),
            contentAlignment = Alignment.Center,
        ) {
            if (icon == null) {
                BluetoothSignalRing(model.connected, model.signal, stale = model.signalStale)
            } else {
                Image(
                    painterResource(icon.first),
                    contentDescription = null,
                    modifier = Modifier.size(26.dp),
                    colorFilter = ColorFilter.tint(icon.second),
                )
            }
        }
        // One result line sits level with the 48 dp icon slot instead of leaving the space under it empty.
        Box(Modifier.weight(1f).heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
            Column(
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val result = deviceResultText(model)
                // Relative age can change while the result still describes the same receipt.
                val resultKey = if (
                    (model.state == DevicePageState.Connected || model.state == DevicePageState.WeakSignal) &&
                    model.receipt is GpsReceipt.Written
                ) Res.string.device_hero_connected_result else result
                Text(result, Modifier.motionReplacement(resultKey), color = colors.textPrimary, style = AlphaType.Heading)
                val instruction = when (model.state) {
                    DevicePageState.LocationPaused -> {
                        val action = model.recovery as? DeviceRecoveryAction.Troubleshoot
                        stringResource(
                            if (action?.topic == GuideTopic.Remote)
                                Res.string.remote_gps_disabled_by_camera else Res.string.device_hero_enable_location,
                        )
                    }
                    DevicePageState.Unpaired -> stringResource(Res.string.device_hero_pair_instruction)
                    DevicePageState.LinkFailure -> linkFailureText(model.linkFailure, instruction = true)
                    else -> null
                }
                val instructionMotion = Modifier.motionReplacement(instruction)
                if (instruction != null) {
                    val tint = when (model.state) {
                        DevicePageState.LocationPaused -> colors.warningText
                        DevicePageState.LinkFailure -> colors.danger
                        else -> colors.textSecondary
                    }
                    Text(instruction, instructionMotion, style = AlphaType.Caption, color = tint)
                }
                val pairingMotion = Modifier.motionReplacement(model.pairingUnknown)
                if (model.pairingUnknown) {
                    Text(
                        stringResource(Res.string.device_hero_pair_unknown), pairingMotion,
                        style = AlphaType.Caption, color = colors.textSecondary,
                    )
                }
                val showWriteFailure = model.writeFailed && model.state != DevicePageState.LocationWriteFailure
                val writeFailureMotion = Modifier.motionReplacement(showWriteFailure)
                if (showWriteFailure) {
                    Text(
                        stringResource(Res.string.q_alert_location_write_failed), writeFailureMotion,
                        style = AlphaType.Caption, color = colors.warningText,
                    )
                }
                val showPreviousWrite = model.connected &&
                    (model.receipt !is GpsReceipt.Written || model.state == DevicePageState.LocationWriteFailure)
                val previousWrite = if (showPreviousWrite) ageText(model.lastConfirmedWrite) else null
                val previousWriteMotion = Modifier.motionReplacement(previousWrite != null)
                if (previousWrite != null) {
                    Text(
                        stringResource(Res.string.device_hero_previous_write_line, previousWrite), previousWriteMotion,
                        style = AlphaType.Caption, color = colors.textSecondary,
                    )
                }
                val timeSyncMotion = Modifier.motionReplacement(model.timeSync?.kind)
                model.timeSync?.let { sync ->
                    val age = ageText(sync.age)
                    val value = when (sync.kind) {
                        TimeSyncInfoKind.Applied -> if (age == null) stringResource(Res.string.device_hero_time_applied)
                            else stringResource(Res.string.device_hero_time_applied_age, age)
                        TimeSyncInfoKind.Unconfirmed -> if (age == null) stringResource(Res.string.device_hero_time_unconfirmed)
                            else stringResource(Res.string.device_hero_time_unconfirmed_age, age)
                        TimeSyncInfoKind.Failed -> stringResource(Res.string.q_alert_time_sync_failed)
                        TimeSyncInfoKind.Rejected -> stringResource(Res.string.q_alert_time_sync_rejected)
                    }
                    val tint = when (sync.kind) {
                        TimeSyncInfoKind.Applied -> colors.success
                        TimeSyncInfoKind.Unconfirmed -> colors.textSecondary
                        TimeSyncInfoKind.Failed, TimeSyncInfoKind.Rejected -> colors.warningText
                    }
                    Text(value, timeSyncMotion, style = AlphaType.Caption, color = tint)
                }
                val weakSignalMotion = Modifier.motionReplacement(model.weakSignal)
                if (model.weakSignal) {
                    Text(
                        stringResource(Res.string.q_alert_signal_weak), weakSignalMotion,
                        style = AlphaType.Caption, color = colors.warningText,
                    )
                }
            }
        }
        if (actionBesideText && action != null && onRecovery != null) {
            RecoveryButton(action, onRecovery, actionAppeared, Modifier.align(Alignment.CenterVertically))
        }
    }
}

@Composable
private fun deviceResultText(model: DevicePagePresentation): String = when (model.state) {
    DevicePageState.Connected, DevicePageState.WeakSignal -> {
        val result = when (val receipt = model.receipt) {
            is GpsReceipt.Written -> if (receipt.age == RelativeAge.JustNow) {
                stringResource(Res.string.device_hero_written_now)
            } else {
                stringResource(Res.string.device_hero_written_ago, ageText(receipt.age).orEmpty())
            }
            GpsReceipt.WaitingForCamera -> stringResource(Res.string.device_hero_waiting_for_camera)
            GpsReceipt.WaitingForPhone -> stringResource(Res.string.device_hero_waiting_for_phone)
            GpsReceipt.Unknown -> stringResource(Res.string.device_hero_write_unknown)
        }
        stringResource(Res.string.device_hero_connected_result, stringResource(Res.string.m2_bt_connected), result)
    }
    DevicePageState.Connecting -> stringResource(Res.string.m2_bt_connecting)
    DevicePageState.Disconnecting -> stringResource(Res.string.m2_bt_disconnecting)
    DevicePageState.Disconnected -> stringResource(Res.string.m2_bt_disconnected)
    DevicePageState.LinkFailure -> linkFailureText(model.linkFailure, instruction = false)
    DevicePageState.LocationPaused -> stringResource(Res.string.device_hero_paused)
    DevicePageState.LocationWriteFailure -> stringResource(Res.string.q_alert_location_write_failed)
    DevicePageState.Unpaired -> stringResource(Res.string.device_hero_unpaired)
    DevicePageState.Pairing -> stringResource(Res.string.device_hero_pairing)
}

@Composable
private fun linkFailureText(reason: BleFailureReason?, instruction: Boolean): String = stringResource(
    when (reason) {
        BleFailureReason.BondLost -> if (instruction) Res.string.device_hero_fix_bond else Res.string.device_hero_bond_lost
        BleFailureReason.AuthenticationFailed -> if (instruction) Res.string.device_hero_fix_auth else Res.string.device_hero_auth_failed
        BleFailureReason.Timeout -> if (instruction) Res.string.device_hero_fix_timeout else Res.string.device_hero_link_timeout
        BleFailureReason.OutOfRange -> if (instruction) Res.string.device_hero_fix_range else Res.string.device_hero_out_of_range
        BleFailureReason.BluetoothOff -> if (instruction) Res.string.device_hero_fix_bluetooth else Res.string.device_hero_bluetooth_off
        BleFailureReason.PermissionMissing -> if (instruction) Res.string.device_hero_fix_permission else Res.string.device_hero_no_permission
        BleFailureReason.GattFailure, BleFailureReason.Unknown, null ->
            if (instruction) Res.string.device_hero_retry else Res.string.device_hero_link_failed
    },
)

private data class DeviceIndicatorCategory(val itemCount: Int, val action: DeviceRecoveryAction?, val battery: Boolean)

@Composable
internal fun DeviceIndicatorStrip(
    model: DevicePagePresentation,
    nowMillis: Long,
    onRecovery: (DeviceRecoveryAction) -> Unit,
) {
    val items = if (model.connected) {
        val unknown = stringResource(Res.string.device_hero_unknown)
        val accuracy = model.phoneAccuracyMeters
        listOf(
            StatusItem(
                label = stringResource(Res.string.q_cell_location_signal),
                value = accuracy?.let { stringResource(Res.string.q_location_accuracy, it.roundToInt().coerceAtLeast(1)) }
                    ?: unknown,
                icon = painterResource(Res.drawable.m2_gps_fixed_24px),
                iconTone = locationSignalTone(model.phoneLocationLevel),
            ),
            StatusItem(
                label = stringResource(Res.string.q_cell_location_writes),
                value = model.writesThisLink?.let { stringResource(Res.string.device_hero_write_count, it) } ?: unknown,
                icon = painterResource(Res.drawable.m2_upload_24px),
                iconTone = WrittenMetricTone,
            ),
        )
    } else {
        ageText(model.lastConfirmedWrite)?.let { age ->
            listOf(StatusItem(stringResource(Res.string.device_hero_previous_write), age,
                painterResource(Res.drawable.m2_schedule_24px), iconTone = LastWriteMetricTone))
        }.orEmpty()
    }
    // A recovery action for a connected camera (Fix steps) belongs beside the cells. The Connect and
    // Cancel actions are rendered by the result card instead.
    val action = model.recovery.takeIf { model.connected }
    val settled = rememberCompositionSettled()
    val visible = items.isNotEmpty() || action != null || model.battery != null
    val reflow = LocalDeviceReflow.current
    if (reflow != null) {
        SideEffect { reflow.indicatorCategory = DeviceIndicatorCategory(items.size, action, model.battery != null) }
    }
    if (!visible) return

    MotionEnter(settled, Modifier.fillMaxWidth()) {
        IndicatorStripContent(model, items, action, nowMillis, onRecovery)
    }
}

@Composable
private fun IndicatorStripContent(
    model: DevicePagePresentation,
    items: List<StatusItem>,
    action: DeviceRecoveryAction?,
    nowMillis: Long,
    onRecovery: (DeviceRecoveryAction) -> Unit,
) {
    val colors = AlphaTheme.colors
    val actionAppeared = rememberRecoveryAppeared(action)
    GlassSurface(
        Modifier.fillMaxWidth().testTag("device_indicator_strip"),
        level = GlassLevel.Card,
        contentPadding = PaddingValues(10.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val largeText = LocalDensity.current.fontScale > 1.25f
            // Two cells plus a recovery button need more room than the cells alone.
            val wide = maxWidth >= if (action != null && items.size >= 2) 340.dp else 304.dp
            // The column spans the strip so an action below the cells can sit at the trailing edge.
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (action != null && !largeText && wide && items.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        StatusRow(items, Modifier.weight(1f))
                        RecoveryButton(action, onRecovery, actionAppeared)
                    }
                } else {
                    if (largeText) items.forEach { StatusRow(listOf(it)) }
                    else if (items.isNotEmpty()) StatusRow(items)
                    if (action != null) {
                        RecoveryButton(action, onRecovery, actionAppeared, Modifier.align(Alignment.End))
                    }
                }
                model.battery?.let { battery ->
                    val stale = battery.freshness(nowMillis) == BatteryFreshness.Stale
                    val text = if (stale) {
                        val age = ageText(relativeAge(battery.obtainedAtMillis, nowMillis)).orEmpty()
                        stringResource(Res.string.device_hero_battery_age, "${battery.percent}%", age)
                    } else {
                        stringResource(Res.string.device_hero_battery, "${battery.percent}%")
                    }
                    Text(
                        text,
                        style = AlphaType.Caption,
                        color = if (stale) colors.textMuted else colors.textSecondary,
                    )
                }
            }
        }
    }
}

/** Moving an existing action between width-dependent slots is an immediate layout change. */
@Composable
private fun rememberRecoveryAppeared(action: DeviceRecoveryAction?): Boolean {
    val previous = remember { mutableStateOf(action) }
    val appeared = previous.value != action
    SideEffect { previous.value = action }
    return appeared
}

@Composable
private fun RecoveryButton(
    action: DeviceRecoveryAction,
    onRecovery: (DeviceRecoveryAction) -> Unit,
    appeared: Boolean,
    modifier: Modifier = Modifier,
) {
    val label = when (action) {
        DeviceRecoveryAction.Connect -> Res.string.device_connection_connect
        DeviceRecoveryAction.Cancel -> Res.string.cancel
        is DeviceRecoveryAction.Troubleshoot -> Res.string.q_alert_open_guide
    }
    key(label) {
        MotionEnter(appeared, modifier.deviceReflow(action).testTag("device_recovery_slot")) {
            CapsuleButton(
                text = stringResource(label),
                onClick = { onRecovery(action) },
                role = if (action == DeviceRecoveryAction.Cancel) CapsuleRole.Secondary else CapsuleRole.Primary,
                maxLines = 2,
            )
        }
    }
}

private val CameraBodyGrayscale = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

private enum class CameraBadge { Waiting, Paused, Failed }

@Composable
internal fun CameraBody(state: DevicePageState) {
    val painter = painterResource(Res.drawable.camera_body)
    val ratio = painter.intrinsicSize.width / painter.intrinsicSize.height
    val colors = AlphaTheme.colors
    val dimmed = state == DevicePageState.Disconnected || state == DevicePageState.Unpaired ||
        state == DevicePageState.Pairing || state == DevicePageState.LinkFailure
    BoxWithConstraints(Modifier.widthIn(max = 336.dp), contentAlignment = Alignment.Center) {
        val width = minOf(maxWidth, maxHeight * ratio)
        val height = width / ratio
        if (width < 32.dp || height < 32.dp) return@BoxWithConstraints
        Box(Modifier.size(width, height).deviceReflow()) {
            val opacity = rememberMotionFloat(if (dimmed) MotionTokens.MutedImageAlpha else 1f, Pace.Short, "bodyAlpha")
            if (colors.isDark) {
                Canvas(Modifier.matchParentSize()) {
                    val center = Offset(size.width * 0.56f, size.height * 0.60f)
                    val radius = size.width * 0.61f
                    drawCircle(
                        brush = Brush.radialGradient(listOf(cameraBodyGlow, cameraBodyGlow.copy(alpha = 0f)), center, radius),
                        radius = radius,
                        center = center,
                    )
                }
            }
            Image(
                painter, contentDescription = null,
                modifier = Modifier.matchParentSize().testTag("camera_body").graphicsLayer { alpha = opacity.value },
                contentScale = ContentScale.Fit,
                colorFilter = if (dimmed) CameraBodyGrayscale else null,
            )
            val settled = rememberCompositionSettled()
            val badge = when (state) {
                DevicePageState.Connecting, DevicePageState.Disconnecting, DevicePageState.Pairing -> CameraBadge.Waiting
                DevicePageState.LocationPaused -> CameraBadge.Paused
                DevicePageState.LinkFailure -> CameraBadge.Failed
                else -> null
            }
            if (badge != null) {
                Box(Modifier.align(Alignment.BottomEnd).offset(7.dp, 4.dp).size(28.dp).clearAndSetSemantics {}) {
                    val badgeMotion = Modifier.motionReplacement(badge)
                    MotionEnter(settled, Modifier.matchParentSize()) {
                        GlassSurface(
                            modifier = Modifier.size(28.dp),
                            level = GlassLevel.Float,
                            shape = AlphaShapes.capsule,
                            contentAlignment = Alignment.Center,
                        ) {
                            if (badge == CameraBadge.Waiting) {
                                GlassProgressCircle(size = GlassProgressSize.Small, modifier = badgeMotion)
                            }
                        }
                    }
                    // The paused and failed glyphs stay readable even during the shell's entrance.
                    Box(
                        Modifier.matchParentSize().then(badgeMotion),
                        contentAlignment = Alignment.Center,
                    ) {
                        when (badge) {
                            CameraBadge.Paused -> Canvas(Modifier.size(14.dp)) {
                                for (x in listOf(0.34f, 0.66f)) {
                                    val offset = size.width * x
                                    drawLine(colors.warningIcon, Offset(offset, size.height * 0.19f),
                                        Offset(offset, size.height * 0.81f), 2.dp.toPx(), StrokeCap.Round)
                                }
                            }
                            CameraBadge.Failed -> Image(
                                painterResource(Res.drawable.m2_error_24px), null, Modifier.size(16.dp),
                                colorFilter = ColorFilter.tint(colors.danger),
                            )
                            CameraBadge.Waiting -> Unit
                        }
                    }
                }
            }
        }
    }
}
