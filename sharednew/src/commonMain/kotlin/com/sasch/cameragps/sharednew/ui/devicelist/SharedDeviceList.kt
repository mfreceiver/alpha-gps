package com.sasch.cameragps.sharednew.ui.devicelist

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.camera_24px
import cameragps.sharednew.generated.resources.cancel
import cameragps.sharednew.generated.resources.device_delivery_waiting_write
import cameragps.sharednew.generated.resources.device_hero_expired
import cameragps.sharednew.generated.resources.device_hero_previous_write_line
import cameragps.sharednew.generated.resources.device_hero_waiting_for_phone
import cameragps.sharednew.generated.resources.device_hero_write_unknown
import cameragps.sharednew.generated.resources.q_alert_location_write_failed
import cameragps.sharednew.generated.resources.enable_pairing_mode_continue
import cameragps.sharednew.generated.resources.enable_pairing_mode_message
import cameragps.sharednew.generated.resources.enable_pairing_mode_title
import cameragps.sharednew.generated.resources.guide_open_button
import cameragps.sharednew.generated.resources.info_24px
import cameragps.sharednew.generated.resources.location_linking_disabled_by_camera
import cameragps.sharednew.generated.resources.m2_bluetooth_24px
import cameragps.sharednew.generated.resources.m2_list_section_paired
import cameragps.sharednew.generated.resources.m2_list_syncing_ago
import cameragps.sharednew.generated.resources.nearby_cameras
import cameragps.sharednew.generated.resources.not_paired_tap_to_pair_again
import cameragps.sharednew.generated.resources.q_list_info_a11y
import cameragps.sharednew.generated.resources.q_list_open_device
import cameragps.sharednew.generated.resources.review_location_idle
import cameragps.sharednew.generated.resources.review_location_sending
import cameragps.sharednew.generated.resources.tap_to_connect
import com.sasch.cameragps.sharednew.bluetooth.BluetoothDeviceInfo
import cameragps.sharednew.generated.resources.precision_approximate
import cameragps.sharednew.generated.resources.precision_unknown
import cameragps.sharednew.generated.resources.precision_excessive
import com.sasch.cameragps.sharednew.bluetooth.status.LocationDeliveryState
import com.sasch.cameragps.sharednew.ui.components.ScrollbarLazyColumn
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleButton
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleDialog
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleSize
import com.sasch.cameragps.sharednew.ui.components.glass.DialogAction
import com.sasch.cameragps.sharednew.ui.components.glass.GlassCard
import com.sasch.cameragps.sharednew.ui.components.glass.GlassIconButton
import com.sasch.cameragps.sharednew.ui.components.glass.GlassIconTile
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSurface
import com.sasch.cameragps.sharednew.ui.components.glass.InfoTag
import com.sasch.cameragps.sharednew.ui.components.glass.StatusLine
import com.sasch.cameragps.sharednew.ui.components.glass.StatusTone
import com.sasch.cameragps.sharednew.ui.device.ageText
import com.sasch.cameragps.sharednew.ui.device.nextAgeChangeMillis
import com.sasch.cameragps.sharednew.ui.device.relativeAge
import com.sasch.cameragps.sharednew.ui.components.motion.MotionEnter
import com.sasch.cameragps.sharednew.ui.components.motion.motionReplacement
import com.sasch.cameragps.sharednew.ui.components.motion.rememberCompositionSettled
import com.sasch.cameragps.sharednew.ui.components.motion.rememberSceneTitleEndpoint
import com.sasch.cameragps.sharednew.ui.components.motion.sceneTitleEndpoint
import com.sasch.cameragps.sharednew.ui.theme.AlphaDimens
import com.sasch.cameragps.sharednew.ui.theme.AlphaShapes
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import kotlinx.coroutines.delay
import kotlin.time.Clock
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * The shared device list (design v3): "Paired" / "Nearby" sections of glass rows (no divider) and
 * the tap-to-pair [CapsuleDialog]. A paired row opens its device page anywhere on the card; its
 * trailing ⓘ ([onOpenInfo]) opens the host's camera-info dialog, which is also where a camera is
 * removed (no swipe-to-delete).
 * Derived per-row state comes from [DeviceListItem]s looked up by uppercased identifier; platform
 * hosts own the surrounding empty states, navigation and callbacks.
 */
@Composable
fun SharedDeviceList(
    devices: List<BluetoothDeviceInfo>,
    items: Map<String, DeviceListItem>,
    contentPadding: PaddingValues = PaddingValues(top = 8.dp, bottom = 16.dp),
    onConnect: (BluetoothDeviceInfo) -> Unit,
    onOpenInfo: (BluetoothDeviceInfo) -> Unit,
    onOpenDetails: (BluetoothDeviceInfo) -> Unit,
    listState: LazyListState = rememberLazyListState(),
    titleSceneKey: (BluetoothDeviceInfo) -> Any? = { null },
    /**
     * False until [items] has been derived for the first time. A saved row then keeps its name,
     * ⓘ and tap but draws no status: a missing [DeviceListItem] must not read as "not sending".
     */
    statusReady: Boolean = true,
    onOpenTroubleshooting: () -> Unit,
    wallClock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    var deviceToPair by remember { mutableStateOf<BluetoothDeviceInfo?>(null) }

    // Pairing mode hint dialog for first-time connections
    deviceToPair?.let { device ->
        CapsuleDialog(
            onDismissRequest = { deviceToPair = null },
            title = stringResource(Res.string.enable_pairing_mode_title),
            message = stringResource(Res.string.enable_pairing_mode_message),
            icon = painterResource(Res.drawable.m2_bluetooth_24px),
            confirm = DialogAction(stringResource(Res.string.enable_pairing_mode_continue), onClick = {
                onConnect(device)
                deviceToPair = null
            }),
            dismiss = DialogAction(stringResource(Res.string.cancel), onClick = { deviceToPair = null }),
        )
    }

    val savedDevices = devices.filter { it.isSaved }
    val nearbyDevices = devices.filter { !it.isSaved }

    // The screen margin goes into the content padding (not an outer padding + scrollbar gutter):
    // cards then span exactly the width of "Add camera" and the other header elements, and the
    // scroll indicator is drawn inside the margin.
    ScrollbarLazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = withScreenMargin(contentPadding, LocalLayoutDirection.current),
        scrollbarGutter = 0.dp,
    ) {
        if (savedDevices.isNotEmpty()) {
            item(key = "header_saved") {
                SectionHeader(
                    title = stringResource(Res.string.m2_list_section_paired),
                    modifier = Modifier.hideSemanticsAboveHeader(listState, "header_saved"),
                )
            }
            items(savedDevices, key = { it.identifier }) { device ->
                DeviceCard(
                    device = device,
                    item = items[device.identifier.uppercase()],
                    onConnect = { onConnect(device) },
                    onOpenDetails = { onOpenDetails(device) },
                    titleSceneKey = titleSceneKey(device),
                    onOpenInfo = { onOpenInfo(device) },
                    statusReady = statusReady,
                    onOpenTroubleshooting = onOpenTroubleshooting,
                    wallClock = wallClock,
                    modifier = Modifier.hideSemanticsAboveHeader(listState, device.identifier),
                )
            }
        }

        if (nearbyDevices.isNotEmpty()) {
            item(key = "header_nearby") {
                // Spacing instead of a divider between the sections.
                SectionHeader(
                    title = stringResource(Res.string.nearby_cameras),
                    modifier = (if (savedDevices.isNotEmpty()) Modifier.padding(top = 12.dp) else Modifier)
                        .hideSemanticsAboveHeader(listState, "header_nearby"),
                )
            }
            items(nearbyDevices, key = { it.identifier }) { device ->
                DeviceCard(
                    device = device,
                    item = items[device.identifier.uppercase()],
                    onConnect = { deviceToPair = device },
                    onOpenDetails = { onOpenDetails(device) },
                    onOpenInfo = null,
                    onOpenTroubleshooting = onOpenTroubleshooting,
                    wallClock = wallClock,
                    modifier = Modifier.hideSemanticsAboveHeader(listState, device.identifier),
                )
            }
        }
    }
}

/** Empty / explanatory state: big camera icon, title, message and an optional primary action. */
@Composable
fun EmptyStateCard(
    title: String,
    message: String,
    /** Null hides the action button, for a card that only explains something. */
    actionLabel: String? = null,
    onAction: () -> Unit = {},
) {
    Box(
        modifier = Modifier.fillMaxSize().padding(horizontal = AlphaDimens.screenMargin),
        contentAlignment = Alignment.Center,
    ) {
        GlassCard(
            modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Image(
                    painterResource(Res.drawable.camera_24px),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(AlphaTheme.colors.accent),
                    modifier = Modifier.size(48.dp),
                )
                Text(
                    text = title,
                    style = AlphaType.Heading,
                    color = AlphaTheme.colors.textPrimary,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = message,
                    style = AlphaType.Body,
                    color = AlphaTheme.colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
                if (actionLabel != null) {
                    CapsuleButton(text = actionLabel, onClick = onAction, role = CapsuleRole.Primary)
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        style = AlphaType.Caption,
        color = AlphaTheme.colors.textSecondary,
        modifier = modifier
            .padding(start = 4.dp, top = 4.dp, bottom = 2.dp)
            .semantics { heading() },
    )
}

/** What a row's status line says. Also the key of its replacement animation. */
private enum class RowStatus { TapToConnect, Sending, Inactive, WaitingForFix, Expired, WaitingForWrite, Failed, Unknown, Approximate, AccuracyUnknown, AccuracyExcessive }

@Composable
internal fun DeviceCard(
    device: BluetoothDeviceInfo,
    item: DeviceListItem?,
    onConnect: () -> Unit,
    onOpenDetails: () -> Unit,
    /** Saved rows only: the trailing ⓘ (camera info dialog). Null = no trailing button. */
    onOpenInfo: (() -> Unit)?,
    onOpenTroubleshooting: () -> Unit,
    titleSceneKey: Any? = null,
    /** False while [item] is still unknown: a saved row then shows no status dot or line. */
    statusReady: Boolean = true,
    wallClock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    modifier: Modifier = Modifier,
) {
    val endpoint = rememberSceneTitleEndpoint(
        titleSceneKey, device.name, enabled = !device.name.equals(device.identifier, ignoreCase = true),
    )
    val colors = AlphaTheme.colors
    val isTransmissionActive = item?.isTransmissionActive == true
    val locationDisabled = item?.locationDisabledByCamera == true || item?.delivery == LocationDeliveryState.DisabledByCamera
    val hasProblem = !device.isPaired || locationDisabled
    val settled = rememberCompositionSettled()
    GlassSurface(
        modifier = modifier.fillMaxWidth().heightIn(min = 80.dp),
        shape = AlphaShapes.row,
        // Saved devices connect automatically; a tap opens their page. Unsaved devices keep tap-to-pair.
        onClick = { if (device.isSaved) onOpenDetails() else onConnect() },
        onClickLabel = if (device.isSaved) stringResource(Res.string.q_list_open_device) else null,
        contentPadding = PaddingValues(start = 16.dp, top = 12.dp, bottom = 12.dp, end = if (onOpenInfo != null) 4.dp else 16.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Icon tile: tinted by state (problem / connected / neutral).
            GlassIconTile(
                icon = painterResource(Res.drawable.camera_24px),
                tone = deviceTileTone(hasProblem = hasProblem, connected = device.isConnected),
            )
            Column(
                modifier = Modifier.weight(1f).padding(start = 14.dp, end = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = device.name,
                    modifier = Modifier.sceneTitleEndpoint(endpoint),
                    onTextLayout = endpoint?.onTextLayout,
                    style = AlphaType.Label,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val now = rememberMinuteClock(
                    atMillis = item?.lastWriteAtMillis,
                    enabled = device.isConnected && item?.lastWriteAtMillis != null,
                    wallClock = wallClock,
                )
                val writeAge = ageText(relativeAge(item?.lastWriteAtMillis, now))
                // A per-camera delivery state takes precedence over the global location source.
                // While items are unknown, saved rows make no claim; unsaved rows keep their hint.
                val status = when {
                    !device.isSaved -> RowStatus.TapToConnect
                    !statusReady || locationDisabled -> null
                    else -> when (item?.delivery) {
                        LocationDeliveryState.WaitingForFix -> RowStatus.WaitingForFix
                        LocationDeliveryState.Expired -> RowStatus.Expired
                        LocationDeliveryState.WaitingForWrite -> RowStatus.WaitingForWrite
                        LocationDeliveryState.Written -> RowStatus.Sending
                        LocationDeliveryState.WriteFailed -> RowStatus.Failed
                        LocationDeliveryState.DisabledByCamera -> null
                        null -> if (isTransmissionActive) RowStatus.Unknown else RowStatus.Inactive
                        LocationDeliveryState.ApproximateAuthorization -> RowStatus.Approximate
                        LocationDeliveryState.UnknownAccuracy -> RowStatus.AccuracyUnknown
                        LocationDeliveryState.ExcessiveAccuracyRadius -> RowStatus.AccuracyExcessive
                    }
                }
                val statusText = when (status) {
                    RowStatus.TapToConnect -> stringResource(Res.string.tap_to_connect)
                    RowStatus.Sending ->
                        writeAge?.let { stringResource(Res.string.m2_list_syncing_ago, it) }
                            ?: stringResource(Res.string.review_location_sending)
                    RowStatus.Inactive -> stringResource(Res.string.review_location_idle)
                    RowStatus.WaitingForFix -> stringResource(Res.string.device_hero_waiting_for_phone)
                    RowStatus.Expired -> stringResource(Res.string.device_hero_expired)
                    RowStatus.WaitingForWrite -> stringResource(Res.string.device_delivery_waiting_write)
                    RowStatus.Failed -> stringResource(Res.string.q_alert_location_write_failed)
                    RowStatus.Unknown -> stringResource(Res.string.device_hero_write_unknown)
                    RowStatus.Approximate -> stringResource(Res.string.precision_approximate)
                    RowStatus.AccuracyUnknown -> stringResource(Res.string.precision_unknown)
                    RowStatus.AccuracyExcessive -> stringResource(Res.string.precision_excessive)
                    null -> ""
                }
                // The replacement is keyed on the status, so an age update does not replay it.
                if (status != null) {
                    StatusLine(
                        title = statusText,
                        tone = when (status) {
                            RowStatus.Sending -> StatusTone.Success
                            RowStatus.Failed, RowStatus.Expired, RowStatus.Approximate, RowStatus.AccuracyUnknown, RowStatus.AccuracyExcessive -> StatusTone.Warning
                            else -> StatusTone.Neutral
                        },
                        modifier = Modifier.motionReplacement(status),
                        compact = true,
                    )
                }
                if (device.isConnected && statusReady && item != null && status != RowStatus.Sending && writeAge != null) {
                    Text(
                        stringResource(Res.string.device_hero_previous_write_line, writeAge),
                        style = AlphaType.Caption,
                        color = colors.textSecondary,
                    )
                }
                // A problem shows in the tile's colour; its explanation stays in a text colour, as on
                // the device page (not paired: secondary; paused by the camera: warning).
                if (!device.isPaired) {
                    MotionEnter(settled) {
                        Text(
                            text = stringResource(Res.string.not_paired_tap_to_pair_again),
                            style = AlphaType.Caption,
                            color = colors.textSecondary,
                        )
                    }
                }
                if (locationDisabled) {
                    MotionEnter(settled) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(Res.string.location_linking_disabled_by_camera),
                                style = AlphaType.Caption,
                                color = colors.warningText,
                            )
                            CapsuleButton(
                                text = stringResource(Res.string.guide_open_button),
                                onClick = onOpenTroubleshooting,
                                role = CapsuleRole.Tonal,
                                size = CapsuleSize.Small,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
            }
            if (onOpenInfo != null) {
                // Its own 48 dp target: consumes the tap, so the card (open page) does not fire.
                GlassIconButton(
                    icon = painterResource(Res.drawable.info_24px),
                    contentDescription = stringResource(Res.string.q_list_info_a11y, device.name),
                    onClick = onOpenInfo,
                )
            }
        }
    }
}

/**
 * Wall clock refreshed at the row's next relative-age boundary (capped at 30 s so a clock jump is
 * picked up) while [enabled]; static otherwise.
 */
@Composable
private fun rememberMinuteClock(atMillis: Long?, enabled: Boolean, wallClock: () -> Long): Long {
    var now by remember { mutableLongStateOf(wallClock()) }
    LaunchedEffect(enabled, atMillis) {
        if (enabled) {
            now = wallClock()
            while (true) {
                val nextChange = nextAgeChangeMillis(atMillis, now) ?: break
                val wait = nextChange - now
                delay(minOf(wait, 30_000L))
                now = wallClock()
            }
        }
    }
    return now
}

/** Tone of a device row's icon tile: a problem (unpaired / location off) wins over "connected". */
internal fun deviceTileTone(hasProblem: Boolean, connected: Boolean): StatusTone = when {
    hasProblem -> StatusTone.Error
    connected -> StatusTone.Active
    else -> StatusTone.Neutral
}

/**
 * [padding] plus the horizontal screen margin on both sides, so list rows line up with the
 * full-width header elements of the device list (they all sit at [AlphaDimens.screenMargin]).
 */
internal fun withScreenMargin(padding: PaddingValues, layoutDirection: LayoutDirection): PaddingValues =
    PaddingValues(
        start = padding.calculateStartPadding(layoutDirection) + AlphaDimens.screenMargin,
        top = padding.calculateTopPadding(),
        end = padding.calculateEndPadding(layoutDirection) + AlphaDimens.screenMargin,
        bottom = padding.calculateBottomPadding(),
    )

/**
 * Clears semantics for a row that has scrolled completely above the pinned header's bottom edge
 * while leaving its pixels drawn for the floating top bar's backdrop source.
 */
@Composable
private fun Modifier.hideSemanticsAboveHeader(
    listState: LazyListState,
    itemKey: Any,
): Modifier {
    val readHeaderBottom = LocalDeviceListHeaderBottomPx.current
    val occluded by remember(listState, itemKey, readHeaderBottom) {
        derivedStateOf {
            val threshold = readHeaderBottom()
            if (threshold <= 0) return@derivedStateOf false
            val layoutInfo = listState.layoutInfo
            val itemInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.key == itemKey }
                ?: return@derivedStateOf false
            val bottomInViewport = (itemInfo.offset + itemInfo.size) - layoutInfo.viewportStartOffset
            bottomInViewport <= threshold
        }
    }
    return if (occluded) clearAndSetSemantics {} else this
}
