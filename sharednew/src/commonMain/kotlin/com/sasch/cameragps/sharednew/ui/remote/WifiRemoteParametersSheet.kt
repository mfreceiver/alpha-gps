package com.sasch.cameragps.sharednew.ui.remote

import com.sasch.cameragps.sharednew.ui.components.motion.BackdropPauseReason
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import cameragps.sharednew.generated.resources.remote_wifi_playback_hint
import cameragps.sharednew.generated.resources.review_property_writing
import cameragps.sharednew.generated.resources.review_select_first_option
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.baseline_view_list_24
import cameragps.sharednew.generated.resources.close_24px
import cameragps.sharednew.generated.resources.m0_dialog_close
import cameragps.sharednew.generated.resources.refresh_24px
import cameragps.sharednew.generated.resources.remote_params_applied
import cameragps.sharednew.generated.resources.remote_params_done
import cameragps.sharednew.generated.resources.remote_params_empty
import cameragps.sharednew.generated.resources.remote_params_readonly
import cameragps.sharednew.generated.resources.remote_params_refresh
import cameragps.sharednew.generated.resources.remote_params_rejected
import cameragps.sharednew.generated.resources.remote_params_title
import cameragps.sharednew.generated.resources.remote_params_write_failed
import cameragps.sharednew.generated.resources.remote_probe
import cameragps.sharednew.generated.resources.remote_probe_failed
import cameragps.sharednew.generated.resources.remote_probe_reading
import cameragps.sharednew.generated.resources.remote_probe_recorded
import cameragps.sharednew.generated.resources.remote_probe_unsupported
import cameragps.sharednew.generated.resources.remote_prop_aperture
import cameragps.sharednew.generated.resources.remote_prop_drive
import cameragps.sharednew.generated.resources.remote_prop_ev
import cameragps.sharednew.generated.resources.remote_prop_flash
import cameragps.sharednew.generated.resources.remote_prop_focus_mode
import cameragps.sharednew.generated.resources.remote_prop_iso
import cameragps.sharednew.generated.resources.remote_prop_metering
import cameragps.sharednew.generated.resources.remote_prop_mode
import cameragps.sharednew.generated.resources.remote_prop_shutter
import cameragps.sharednew.generated.resources.remote_prop_wb
import cameragps.sharednew.generated.resources.remote_val_auto
import cameragps.sharednew.generated.resources.remote_val_bulb
import cameragps.sharednew.generated.resources.remote_val_drive_cont_hi
import cameragps.sharednew.generated.resources.remote_val_drive_cont_hi_plus
import cameragps.sharednew.generated.resources.remote_val_drive_cont_lo
import cameragps.sharednew.generated.resources.remote_val_drive_cont_mid
import cameragps.sharednew.generated.resources.remote_val_drive_self_10
import cameragps.sharednew.generated.resources.remote_val_drive_self_2
import cameragps.sharednew.generated.resources.remote_val_drive_self_5
import cameragps.sharednew.generated.resources.remote_val_drive_single
import cameragps.sharednew.generated.resources.remote_val_flash_auto
import cameragps.sharednew.generated.resources.remote_val_flash_fill
import cameragps.sharednew.generated.resources.remote_val_flash_off
import cameragps.sharednew.generated.resources.remote_val_flash_rear
import cameragps.sharednew.generated.resources.remote_val_flash_slow
import cameragps.sharednew.generated.resources.remote_val_flash_wireless
import cameragps.sharednew.generated.resources.remote_val_iso_ext
import cameragps.sharednew.generated.resources.remote_val_meter_avg
import cameragps.sharednew.generated.resources.remote_val_meter_center
import cameragps.sharednew.generated.resources.remote_val_meter_highlight
import cameragps.sharednew.generated.resources.remote_val_meter_multi
import cameragps.sharednew.generated.resources.remote_val_meter_spot_large
import cameragps.sharednew.generated.resources.remote_val_meter_spot_std
import cameragps.sharednew.generated.resources.remote_val_mode_auto
import cameragps.sharednew.generated.resources.remote_val_mode_iauto
import cameragps.sharednew.generated.resources.remote_val_mode_movie
import cameragps.sharednew.generated.resources.remote_val_mode_mr
import cameragps.sharednew.generated.resources.remote_val_wb_awb
import cameragps.sharednew.generated.resources.remote_val_wb_cloudy
import cameragps.sharednew.generated.resources.remote_val_wb_ctemp
import cameragps.sharednew.generated.resources.remote_val_wb_custom
import cameragps.sharednew.generated.resources.remote_val_wb_daylight
import cameragps.sharednew.generated.resources.remote_val_wb_flash
import cameragps.sharednew.generated.resources.remote_val_wb_fluor_cool
import cameragps.sharednew.generated.resources.remote_val_wb_fluor_day_white
import cameragps.sharednew.generated.resources.remote_val_wb_fluor_daylight
import cameragps.sharednew.generated.resources.remote_val_wb_fluor_warm
import cameragps.sharednew.generated.resources.remote_val_wb_incandescent
import cameragps.sharednew.generated.resources.remote_val_wb_shade
import cameragps.sharednew.generated.resources.remote_val_wb_underwater
import com.sasch.cameragps.sharednew.remote.wifi.CameraPropertiesState
import com.sasch.cameragps.sharednew.remote.wifi.CameraShootingProperty
import com.sasch.cameragps.sharednew.remote.wifi.CameraShootingPropertyKey
import com.sasch.cameragps.sharednew.remote.wifi.PropertyProbeStatus
import com.sasch.cameragps.sharednew.remote.wifi.PropertyWriteStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiCaptureStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.ui.components.feedback.HapticCue
import com.sasch.cameragps.sharednew.ui.components.feedback.LocalAlphaHaptics
import com.sasch.cameragps.sharednew.ui.components.ScrollbarLazyColumn
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleButton
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleSize
import com.sasch.cameragps.sharednew.ui.components.glass.GlassAnchorState
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBottomSheet
import com.sasch.cameragps.sharednew.ui.components.glass.GlassIconButton
import com.sasch.cameragps.sharednew.ui.components.glass.GlassProgressCircle
import com.sasch.cameragps.sharednew.ui.components.glass.GlassProgressSize
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSurface
import com.sasch.cameragps.sharednew.ui.components.glass.InfoTag
import com.sasch.cameragps.sharednew.ui.components.glass.InfoTagStyle
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassOverlayEntry
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassOverlayHost
import com.sasch.cameragps.sharednew.ui.components.glass.LocalOverlayBackdropPauseReason
import com.sasch.cameragps.sharednew.ui.components.motion.LocalMotionPolicy
import com.sasch.cameragps.sharednew.ui.components.motion.MotionEnter
import com.sasch.cameragps.sharednew.ui.components.motion.motionReplacement
import com.sasch.cameragps.sharednew.ui.components.motion.rememberCompositionSettled
import com.sasch.cameragps.sharednew.ui.theme.AlphaDimens
import com.sasch.cameragps.sharednew.ui.theme.AlphaShapes
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import com.sasch.cameragps.sharednew.ui.theme.GlassTintRole
import com.sasch.cameragps.sharednew.ui.theme.GlassTints
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

internal fun cameraPropertyLabelRes(key: CameraShootingPropertyKey): StringResource = when (key) {
    CameraShootingPropertyKey.ExposureProgram -> Res.string.remote_prop_mode
    CameraShootingPropertyKey.ShutterSpeed -> Res.string.remote_prop_shutter
    CameraShootingPropertyKey.Aperture -> Res.string.remote_prop_aperture
    CameraShootingPropertyKey.Iso -> Res.string.remote_prop_iso
    CameraShootingPropertyKey.ExposureBias -> Res.string.remote_prop_ev
    CameraShootingPropertyKey.WhiteBalance -> Res.string.remote_prop_wb
    CameraShootingPropertyKey.FocusMode -> Res.string.remote_prop_focus_mode
    CameraShootingPropertyKey.MeteringMode -> Res.string.remote_prop_metering
    CameraShootingPropertyKey.FlashMode -> Res.string.remote_prop_flash
    CameraShootingPropertyKey.DriveMode -> Res.string.remote_prop_drive
}

/** Localized display label for a camera property value (Chinese / English via composeResources). */
@Composable
internal fun localizedPropertyValue(
    key: CameraShootingPropertyKey,
    raw: Long?,
    fallback: String,
    compact: Boolean = false,
): String {
    if (raw == null) return fallback
    return when (key) {
        CameraShootingPropertyKey.ShutterSpeed -> when (raw) {
            0L -> stringResource(Res.string.remote_val_bulb)
            else -> fallback
        }
        CameraShootingPropertyKey.Iso -> when {
            raw == 0x00ffffffL -> stringResource(Res.string.remote_val_auto)
            ((raw ushr 24) and 0xffL) == 0x10L ->
                stringResource(Res.string.remote_val_iso_ext, (raw and 0x00ffffffL).toInt())
            ((raw ushr 24) and 0xffL) == 0x20L -> fallback
            compact -> (raw and 0x00ffffffL).toString()
            else -> fallback
        }
        CameraShootingPropertyKey.ExposureBias -> if (compact) fallback.removeSuffix(" EV") else fallback
        CameraShootingPropertyKey.ExposureProgram -> when (raw.toInt()) {
            0x48000, 0x08000 -> stringResource(Res.string.remote_val_mode_auto)
            0x48001, 0x08001 -> stringResource(Res.string.remote_val_mode_iauto)
            0x78050 -> stringResource(Res.string.remote_val_mode_mr, 1)
            0x78051 -> stringResource(Res.string.remote_val_mode_mr, 2)
            0x78052 -> stringResource(Res.string.remote_val_mode_mr, 3)
            0x78053 -> stringResource(Res.string.remote_val_mode_mr, 4)
            0x80050, 0x98059 -> stringResource(Res.string.remote_val_mode_movie, "P")
            0x80051, 0x9805a -> stringResource(Res.string.remote_val_mode_movie, "A")
            0x80052, 0x9805b -> stringResource(Res.string.remote_val_mode_movie, "S")
            0x80053, 0x9805c -> stringResource(Res.string.remote_val_mode_movie, "M")
            else -> fallback
        }
        CameraShootingPropertyKey.WhiteBalance -> when (raw.toInt()) {
            0x0002 -> stringResource(Res.string.remote_val_wb_awb)
            0x0004 -> stringResource(Res.string.remote_val_wb_daylight)
            0x8011 -> stringResource(Res.string.remote_val_wb_shade)
            0x8010 -> stringResource(Res.string.remote_val_wb_cloudy)
            0x0006 -> stringResource(Res.string.remote_val_wb_incandescent)
            0x8001 -> stringResource(Res.string.remote_val_wb_fluor_warm)
            0x8002 -> stringResource(Res.string.remote_val_wb_fluor_cool)
            0x8003 -> stringResource(Res.string.remote_val_wb_fluor_day_white)
            0x8004 -> stringResource(Res.string.remote_val_wb_fluor_daylight)
            0x0007 -> stringResource(Res.string.remote_val_wb_flash)
            0x8030 -> stringResource(Res.string.remote_val_wb_underwater)
            0x8012 -> stringResource(Res.string.remote_val_wb_ctemp)
            0x8020 -> stringResource(Res.string.remote_val_wb_custom, 1)
            0x8021 -> stringResource(Res.string.remote_val_wb_custom, 2)
            0x8022 -> stringResource(Res.string.remote_val_wb_custom, 3)
            else -> fallback
        }
        CameraShootingPropertyKey.MeteringMode -> when (raw.toInt()) {
            0x8001 -> stringResource(Res.string.remote_val_meter_multi)
            0x8002 -> stringResource(Res.string.remote_val_meter_center)
            0x8003 -> stringResource(Res.string.remote_val_meter_avg)
            0x8004 -> stringResource(Res.string.remote_val_meter_spot_std)
            0x8005 -> stringResource(Res.string.remote_val_meter_spot_large)
            0x8006 -> stringResource(Res.string.remote_val_meter_highlight)
            else -> fallback
        }
        CameraShootingPropertyKey.FlashMode -> when (raw.toInt()) {
            0x0000, 0x0002 -> stringResource(Res.string.remote_val_flash_off)
            0x0001 -> stringResource(Res.string.remote_val_flash_auto)
            0x0003 -> stringResource(Res.string.remote_val_flash_fill)
            0x8001 -> stringResource(Res.string.remote_val_flash_slow)
            0x8003 -> stringResource(Res.string.remote_val_flash_rear)
            0x8004 -> stringResource(Res.string.remote_val_flash_wireless)
            else -> fallback
        }
        CameraShootingPropertyKey.DriveMode -> when (raw.toInt()) {
            0x00001 -> stringResource(Res.string.remote_val_drive_single)
            0x00002, 0x10002 -> stringResource(Res.string.remote_val_drive_cont_lo)
            0x18015 -> stringResource(Res.string.remote_val_drive_cont_mid)
            0x18010 -> stringResource(Res.string.remote_val_drive_cont_hi)
            0x18012 -> stringResource(Res.string.remote_val_drive_cont_hi_plus)
            0x38004 -> stringResource(Res.string.remote_val_drive_self_10)
            0x38003 -> stringResource(Res.string.remote_val_drive_self_5)
            0x38005 -> stringResource(Res.string.remote_val_drive_self_2)
            else -> fallback
        }
        CameraShootingPropertyKey.Aperture, CameraShootingPropertyKey.FocusMode -> fallback
    }
}

/**
 * Full-width evenly distributed HUD glass bar for read-only & low-frequency status values:
 * shooting mode, focus mode, metering, and drive mode (values only on screen; each value is named
 * when it is read out, as the strip is one control that opens the settings).
 */
@Composable
internal fun RemoteTopReadOnlyStrip(
    propertiesState: CameraPropertiesState,
    onOpenMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val settled = rememberCompositionSettled()
    val shown = listOf(
        CameraShootingPropertyKey.ExposureProgram,
        CameraShootingPropertyKey.FocusMode,
        CameraShootingPropertyKey.MeteringMode,
        CameraShootingPropertyKey.DriveMode,
    ).mapNotNull { propertiesState.byKey(it) }
    if (shown.isEmpty()) return
    MotionEnter(settled, modifier) {
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            level = GlassLevel.Viewer,
            shape = AlphaShapes.capsule,
            onClick = onOpenMore,
            onClickLabel = stringResource(Res.string.remote_params_title),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (prop in shown) {
                    val name = stringResource(cameraPropertyLabelRes(prop.key))
                    val value = localizedPropertyValue(prop.key, prop.rawValue, prop.displayValue, compact = true)
                    Text(
                        text = value,
                        style = AlphaType.Caption,
                        color = AlphaTheme.colors.onPhoto,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { contentDescription = "$name, $value" },
                    )
                }
            }
        }
    }
}

/**
 * High-frequency 5-cell exposure bar pinned to the top of the bottom liquid-glass dock:
 * Shutter · Aperture · ISO · EV · WB. Writable cells open the in-place horizontal ruler dial below.
 * A cell is read as one thing — property, value, and whether it is read-only or being written — and
 * only a cell that can change something has an action.
 */
@Composable
internal fun RemoteExposureBar(
    propertiesState: CameraPropertiesState,
    activeDialKey: CameraShootingPropertyKey?,
    onSelectKey: (CameraShootingPropertyKey) -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = propertiesState.properties.filter { it.key.primaryBar }
    if (primary.isEmpty()) return
    val colors = AlphaTheme.colors
    val accentTint = GlassTints.of(GlassTintRole.Accent, colors).tint
    val neutralTint = GlassTints.of(GlassTintRole.Neutral, colors).tint
    val readOnlyLabel = stringResource(Res.string.remote_params_readonly)
    val writingLabel = stringResource(Res.string.review_property_writing)
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (prop in primary) {
            val active = activeDialKey == prop.key
            val writing = propertiesState.writingKey == prop.key
            val label = stringResource(cameraPropertyLabelRes(prop.key))
            val value = localizedPropertyValue(prop.key, prop.rawValue, prop.displayValue, compact = true)
            if (prop.writable) {
                GlassSurface(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = AlphaDimens.minTouchTarget)
                        // The action opens the dial; a write in flight is said with the value.
                        .semantics(mergeDescendants = true) { if (writing) stateDescription = writingLabel },
                    level = GlassLevel.Viewer,
                    shape = AlphaShapes.inset,
                    tint = if (active) accentTint else neutralTint,
                    onClick = { onSelectKey(prop.key) },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    ExposureCellContent(
                        label = label,
                        value = value,
                        active = active,
                        writable = true,
                        writing = writing,
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = AlphaDimens.minTouchTarget)
                        // Property, value and "read-only" as one thing, with nothing to press.
                        .semantics(mergeDescendants = true) { stateDescription = readOnlyLabel }
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    ExposureCellContent(
                        label = label,
                        value = value,
                        active = false,
                        writable = false,
                        writing = writing,
                    )
                }
            }
        }
    }
}

@Composable
private fun ExposureCellContent(
    label: String,
    value: String,
    active: Boolean,
    writable: Boolean,
    writing: Boolean,
) {
    val colors = AlphaTheme.colors
    val valueHeight = with(LocalDensity.current) { AlphaType.Label.lineHeight.toDp() }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = label,
            style = AlphaType.Tag,
            color = if (active) colors.onPhoto else colors.onPhotoMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Box(
            Modifier.heightIn(min = maxOf(valueHeight, GlassProgressSize.Small.diameter)),
            contentAlignment = Alignment.Center,
        ) {
            val replacement = Modifier.motionReplacement(if (writing) null else value)
            if (writing) {
                GlassProgressCircle(modifier = replacement, onPhoto = true, size = GlassProgressSize.Small)
            } else {
                Text(
                    text = value,
                    style = AlphaType.Label,
                    color = if (active || writable) colors.onPhoto else colors.onPhotoMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = replacement,
                )
            }
        }
    }
}

/**
 * In-place horizontal physical-style ruler dial ("fixed center needle, moving scale") replacing the
 * shutter row when adjusting Aperture / ISO / EV / WB.
 * - Fixed center pointer stays anchored at the horizontal center.
 * - Half-viewport start/end padding ensures every stop (including first and last) centers under the needle.
 * - Dragging scrubs with haptic detents and commits on settle; tapping left/right stops nudges smoothly.
 *
 * A value reaches [onSetProperty] only through what the user asked for: a drag the pointer started, a
 * tap on a stop, an arrow key or an accessibility adjustment of the scale. The scale follows the
 * camera silently — when the deck opens, when the camera answers or refuses, or when the stops change
 * — so a camera value outside the offered stops is shown as it is and is never replaced by the first
 * stop. The readout is the camera's value, except while the pointer or a write in flight owns the scale.
 */
@Composable
internal fun RemoteHorizontalDialDeck(
    property: CameraShootingProperty,
    propertiesState: CameraPropertiesState,
    onSetProperty: (CameraShootingPropertyKey, Long) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    key(property.key) {
        val colors = AlphaTheme.colors
        val haptics = LocalAlphaHaptics.current
        val scope = rememberCoroutineScope()
        val animated = LocalMotionPolicy.current.animate
        val options = property.options
        val propertyLabel = stringResource(cameraPropertyLabelRes(property.key))
        val firstSelectable = stringResource(Res.string.review_select_first_option)
        // Where the camera's value sits on the scale, or -1 when the camera reports a stop that is
        // not offered. The scale still opens on the first stop; nothing follows or writes for -1.
        val actualIndex = options.indexOfFirst { it.rawValue == property.rawValue }
        val startIndex = actualIndex.coerceAtLeast(0)
        val listState = rememberLazyListState(initialFirstVisibleItemIndex = startIndex)
        val fling = rememberSnapFlingBehavior(lazyListState = listState)
        // Set by a drag the pointer started, cleared once the scale comes to rest. Only then may a
        // value be committed: programmatic follows and accessibility scrolls never set it.
        var userDrag by remember { mutableStateOf(false) }
        var lastHapticIndex by remember { mutableIntStateOf(startIndex) }
        val writing = propertiesState.writingKey == property.key
        val busy = propertiesState.writingKey != null || propertiesState.loading
        val adjustable = property.writable && !busy && options.size >= 2

        val centeredIndex by remember(options.size, startIndex) {
            derivedStateOf {
                val info = listState.layoutInfo
                if (info.visibleItemsInfo.isEmpty()) {
                    startIndex
                } else {
                    val viewportCenter = (info.viewportStartOffset + info.viewportEndOffset) / 2
                    info.visibleItemsInfo.minByOrNull { item ->
                        abs((item.offset + item.size / 2) - viewportCenter)
                    }?.index ?: startIndex
                }
            }
        }

        LaunchedEffect(listState) {
            listState.interactionSource.interactions.collect { interaction ->
                if (interaction is DragInteraction.Start) userDrag = true
            }
        }

        LaunchedEffect(centeredIndex) {
            if (userDrag && listState.isScrollInProgress && centeredIndex != lastHapticIndex) {
                lastHapticIndex = centeredIndex
                haptics.perform(HapticCue.Tick)
            } else {
                lastHapticIndex = centeredIndex
            }
        }

        // A drag the pointer started commits the stop under the needle once the scale rests.
        LaunchedEffect(listState, options, busy) {
            snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
                if (scrolling || !userDrag) return@collect
                userDrag = false
                if (busy || !property.writable) return@collect
                val target = options.getOrNull(centeredIndex) ?: return@collect
                if (target.rawValue != property.rawValue) {
                    delay(DialSettleCommitMillis)
                    // A drag that began during the pause owns the scale again.
                    if (!userDrag) onSetProperty(property.key, target.rawValue)
                }
            }
        }

        // Silent follow of the camera's value: when the deck opens, when the camera answers or
        // refuses, or when the stops change. Never while the pointer owns the scale, never for a
        // value outside the stops, and never a write.
        LaunchedEffect(actualIndex, options, propertiesState.writeStatus, animated) {
            if (actualIndex < 0 || userDrag) return@LaunchedEffect
            if (animated) listState.animateScrollToItem(actualIndex) else listState.scrollToItem(actualIndex)
        }

        // Moves the scale to a stop. Programmatic, whatever asks for it: it commits nothing.
        val moveTo: (Int) -> Unit = { index ->
            scope.launch {
                if (animated) listState.animateScrollToItem(index) else listState.scrollToItem(index)
            }
        }
        // What a tap on a stop, an arrow key and the accessibility adjustment do: at most one
        // write, and only for a value the camera is not on yet.
        val select: (Int) -> Unit = { index ->
            options.getOrNull(index)?.let { target ->
                moveTo(index)
                if (target.rawValue != property.rawValue && property.writable && !busy) {
                    onSetProperty(property.key, target.rawValue)
                }
            }
        }

        val quickResetRaw = when (property.key) {
            CameraShootingPropertyKey.Iso -> 0x00ffffffL.takeIf { raw -> options.any { it.rawValue == raw } }
            CameraShootingPropertyKey.ExposureBias -> 0L.takeIf { raw -> options.any { it.rawValue == raw } }
            CameraShootingPropertyKey.WhiteBalance -> 0x0002L.takeIf { raw -> options.any { it.rawValue == raw } }
            else -> null
        }
        val settled = rememberCompositionSettled()
        val centeredOption = options.getOrNull(centeredIndex)
        // The readout is the camera's value, except while the pointer or a write in flight owns the
        // scale: then it is the stop under the needle.
        val cameraReadout = localizedPropertyValue(
            property.key, property.rawValue, property.displayValue, compact = true,
        )
        val liveReadout = if (userDrag || writing) {
            centeredOption?.let {
                localizedPropertyValue(property.key, it.rawValue, it.label, compact = true)
            } ?: cameraReadout
        } else {
            cameraReadout
        }

        val itemWidth = when (property.key) {
            CameraShootingPropertyKey.WhiteBalance -> 84.dp
            else -> 64.dp
        }

        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = propertyLabel,
                        style = AlphaType.Caption,
                        color = colors.onPhotoSecondary,
                        maxLines = 1,
                    )
                    val statusText = when (propertiesState.writeStatus) {
                        PropertyWriteStatus.Applied -> stringResource(Res.string.remote_params_applied)
                        PropertyWriteStatus.Rejected, PropertyWriteStatus.Unsupported ->
                            stringResource(Res.string.remote_params_rejected)
                        PropertyWriteStatus.Failed -> stringResource(Res.string.remote_params_write_failed)
                        else -> null
                    }
                    val statusColor = when (propertiesState.writeStatus) {
                        PropertyWriteStatus.Applied -> colors.onPhotoSecondary
                        PropertyWriteStatus.Rejected, PropertyWriteStatus.Unsupported -> colors.onPhotoWarning
                        else -> colors.onPhotoDanger
                    }
                    val statusHeight = with(LocalDensity.current) { AlphaType.Tag.lineHeight.toDp() }
                    val replacement = Modifier.motionReplacement(statusText?.let { propertiesState.writeStatus })
                    Box(Modifier.heightIn(min = statusHeight)) {
                        if (statusText != null) {
                            Text(
                                text = statusText,
                                style = AlphaType.Tag,
                                color = statusColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = replacement.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    }
                }
                if (quickResetRaw != null) {
                    val quickLabel = localizedPropertyValue(
                        property.key,
                        quickResetRaw,
                        options.first { it.rawValue == quickResetRaw }.label,
                        compact = true,
                    )
                    val labelWidth = rememberTextMeasurer().measure(quickLabel, AlphaType.Label, maxLines = 1).size.width
                    val slotWidth = with(LocalDensity.current) { labelWidth.toDp() } + CapsuleSize.Regular.horizontalPadding * 2
                    Box(Modifier.width(slotWidth.coerceAtLeast(AlphaDimens.minTouchTarget))) {
                        if (property.rawValue != quickResetRaw) MotionEnter(settled) {
                            CapsuleButton(
                                text = quickLabel,
                                onClick = { onSetProperty(property.key, quickResetRaw) },
                                role = CapsuleRole.Tonal,
                                size = CapsuleSize.Regular,
                                glass = true,
                                glassLevel = GlassLevel.Viewer,
                                enabled = !busy,
                            )
                        }
                    }
                }
                CapsuleButton(
                    text = stringResource(Res.string.remote_params_done),
                    onClick = onClose,
                    role = CapsuleRole.GlassPrimary,
                    size = CapsuleSize.Regular,
                    glassLevel = GlassLevel.Viewer,
                )
            }

            // The readout has its own centred line under the actions and wraps; it never shares the
            // line with them. Read out once per new camera value, not per stop while scrubbing.
            Text(
                text = liveReadout,
                style = AlphaType.Heading,
                color = colors.onPhoto,
                textAlign = TextAlign.Center,
                // One node: the words stay measurable, the camera's value is what is read out.
                modifier = Modifier.fillMaxWidth().semantics {
                    contentDescription = cameraReadout
                    liveRegion = LiveRegionMode.Polite
                },
            )

            // Recessed glass ruler trough with fixed center indicator needle and moving scale.
            GlassSurface(
                modifier = Modifier.fillMaxWidth().height(68.dp),
                level = GlassLevel.Viewer,
                shape = AlphaShapes.inset,
                tint = GlassTints.of(GlassTintRole.Neutral, colors).tint,
            ) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val sidePadding = ((maxWidth - itemWidth) / 2).coerceAtLeast(0.dp)
                    // One stop along the scale, counted from the camera's value.
                    val step: (Int) -> Unit = { delta ->
                        if (actualIndex >= 0) select(actualIndex + delta)
                    }
                    LazyRow(
                        state = listState,
                        flingBehavior = fling,
                        contentPadding = PaddingValues(horizontal = sidePadding),
                        verticalAlignment = Alignment.Bottom,
                        modifier = Modifier
                            .fillMaxSize()
                            .onKeyEvent { event ->
                                if (event.type != KeyEventType.KeyUp || !adjustable) {
                                    false
                                } else {
                                    when (event.key) {
                                        Key.DirectionRight -> { step(1); true }
                                        Key.DirectionLeft -> { step(-1); true }
                                        else -> false
                                    }
                                }
                            }
                            .focusable()
                            // The whole scale is the one adjustable control of the dial: its name,
                            // the camera's value and the range of stops. The stops are drawn, not
                            // announced one by one.
                            .semantics {
                                testTag = RemoteDialScaleTag
                                contentDescription = propertyLabel
                                stateDescription = cameraReadout
                                if (adjustable && actualIndex >= 0) {
                                    progressBarRangeInfo = ProgressBarRangeInfo(
                                        actualIndex.toFloat(),
                                        0f..options.lastIndex.toFloat(),
                                        steps = (options.size - 2).coerceAtLeast(0),
                                    )
                                    setProgress { value ->
                                        val index = value.roundToInt()
                                        if (index !in options.indices) {
                                            false
                                        } else {
                                            select(index)
                                            true
                                        }
                                    }
                                }
                                // A camera value outside the stops has no position on the scale: say
                                // the value, and offer the first stop instead of pretending a position.
                                if (adjustable && actualIndex < 0) {
                                    customActions = listOf(
                                        CustomAccessibilityAction(firstSelectable) {
                                            onSetProperty(property.key, options.first().rawValue)
                                            true
                                        },
                                    )
                                }
                            },
                    ) {
                        itemsIndexed(options, key = { _, item -> item.rawValue }) { index, option ->
                            val isCentered = index == centeredIndex
                            val distance = remember(listState, index) {
                                derivedStateOf {
                                    val info = listState.layoutInfo
                                    val item = info.visibleItemsInfo.firstOrNull { it.index == index }
                                    val center = (info.viewportStartOffset + info.viewportEndOffset) / 2f
                                    if (item == null || item.size == 0) 3f
                                    else abs(item.offset + item.size / 2f - center) / item.size
                                }
                            }
                            val text = localizedPropertyValue(property.key, option.rawValue, option.label, compact = true)
                            Column(
                                modifier = Modifier
                                    .width(itemWidth)
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        val stops = distance.value
                                        alpha = when {
                                            stops < 1f -> lerp(1f, 0.82f, stops)
                                            stops < 2f -> lerp(0.82f, 0.52f, stops - 1f)
                                            else -> lerp(0.52f, 0.28f, (stops - 2f).coerceAtMost(1f))
                                        }
                                    }
                                    .clickable(enabled = !busy) {
                                        if (option.rawValue != property.rawValue) {
                                            haptics.perform(HapticCue.Tick)
                                        }
                                        select(index)
                                    }
                                    // A stop is for the pointer and the eye; the scale above speaks for it.
                                    .clearAndSetSemantics { testTag = "$RemoteDialStopTagPrefix$index" }
                                    .padding(top = 12.dp, bottom = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.SpaceBetween,
                            ) {
                                // Engraved tick marks: minor - major - minor.
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    Box(
                                        Modifier
                                            .width(1.dp)
                                            .height(7.dp)
                                            .background(colors.onPhotoMuted.copy(alpha = 0.45f)),
                                    )
                                    Box(
                                        Modifier
                                            .width(2.dp)
                                            .height(16.dp)
                                            .drawBehind {
                                                val stops = distance.value
                                                val emphasis = 1f - stops.coerceAtMost(1f)
                                                val width = lerp(1.5f, 2f, emphasis).dp.toPx()
                                                drawRect(
                                                    color = if (stops < 0.5f) colors.onPhoto else colors.onPhotoSecondary,
                                                    topLeft = Offset((size.width - width) / 2f, 0f),
                                                    size = Size(width, lerp(12f, 16f, emphasis).dp.toPx()),
                                                )
                                            },
                                    )
                                    Box(
                                        Modifier
                                            .width(1.dp)
                                            .height(7.dp)
                                            .background(colors.onPhotoMuted.copy(alpha = 0.45f)),
                                    )
                                }
                                Text(
                                    text = text,
                                    style = if (isCentered) AlphaType.Label else AlphaType.Caption,
                                    color = if (isCentered) colors.onPhoto else colors.onPhotoSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }

                    // Fixed center pointer (stationary needle anchored at dead center).
                    val pointerColor = colors.accent
                    Column(
                        modifier = Modifier.align(Alignment.TopCenter),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Canvas(Modifier.width(10.dp).height(6.dp)) {
                            val triangle = Path().apply {
                                moveTo(0f, 0f)
                                lineTo(size.width, 0f)
                                lineTo(size.width / 2f, size.height)
                                close()
                            }
                            drawPath(triangle, color = pointerColor)
                        }
                        Box(
                            Modifier
                                .width(2.dp)
                                .height(22.dp)
                                .background(pointerColor),
                        )
                    }
                }
            }
        }
    }
}

/** Pause between the scale coming to rest and the write that rest commits. */
private const val DialSettleCommitMillis = 120L

/** [testTag] of the ruler scale: the dial's one adjustable control for pointer and accessibility. */
internal const val RemoteDialScaleTag = "remote_dial_scale"

/** [testTag] prefix of the stops on the scale, followed by the stop's index in the property's options. */
internal const val RemoteDialStopTagPrefix = "remote_dial_stop_"

/** Hosted viewer sheet for low-frequency and read-only camera settings. */
@Composable
internal fun RemoteMoreSettingsDrawer(
    visible: Boolean,
    state: WifiRemoteState,
    onSetProperty: (CameraShootingPropertyKey, Long) -> Unit,
    onRefresh: () -> Unit,
    onProbe: (() -> Unit)?,
    onDismiss: () -> Unit,
    anchor: GlassAnchorState? = null,
) {
    if (!visible) return
    val title = stringResource(Res.string.remote_params_title)
    // The panel's own overlay entry holds the pause from registration until it is really removed,
    // so the exiting shell still sits on a still backdrop. The reason is declared here, where the
    // sheet is declared; the body and other overlays do not inherit it.
    CompositionLocalProvider(LocalOverlayBackdropPauseReason provides BackdropPauseReason.MoreSettings) {
        RemoteMoreSettingsSheet(visible, state, onSetProperty, onRefresh, onProbe, onDismiss, title, anchor)
    }
}

@Composable
private fun RemoteMoreSettingsSheet(
    visible: Boolean,
    state: WifiRemoteState,
    onSetProperty: (CameraShootingPropertyKey, Long) -> Unit,
    onRefresh: () -> Unit,
    onProbe: (() -> Unit)?,
    onDismiss: () -> Unit,
    title: String,
    anchor: GlassAnchorState?,
) {
    GlassBottomSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        modifier = Modifier.widthIn(max = 560.dp),
        title = title,
        opaque = true,
        anchor = anchor,
    ) {
        val host = checkNotNull(LocalGlassOverlayHost.current)
        val entry = checkNotNull(LocalGlassOverlayEntry.current)
        val close = host.guardAction(entry, onDismiss)
        val colors = AlphaTheme.colors
        val secondary = state.cameraProperties.properties.filter { !it.key.primaryBar }
        val busy = state.cameraProperties.writingKey != null || state.cameraProperties.loading

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = AlphaType.Heading,
                color = colors.onPhoto,
                modifier = Modifier.weight(1f),
            )
            CapsuleButton(
                text = stringResource(Res.string.remote_params_refresh),
                onClick = onRefresh,
                role = CapsuleRole.Tonal,
                size = CapsuleSize.Small,
                glass = true,
                glassLevel = GlassLevel.Viewer,
                icon = painterResource(Res.drawable.refresh_24px),
                enabled = !busy,
                loading = state.cameraProperties.loading,
            )
            GlassIconButton(
                icon = painterResource(Res.drawable.close_24px),
                contentDescription = stringResource(Res.string.m0_dialog_close),
                onClick = close,
                container = GlassLevel.Viewer,
            )
        }

        ScrollbarLazyColumn(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(max = 440.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(stringResource(Res.string.remote_wifi_playback_hint), style = AlphaType.Body, color = colors.onPhotoSecondary)
            }
            item {
                Column(
                    Modifier.fillMaxWidth().motionReplacement(secondary.isEmpty()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (secondary.isEmpty()) {
                        Text(
                            text = stringResource(Res.string.remote_params_empty),
                            style = AlphaType.Body,
                            color = colors.onPhotoSecondary,
                        )
                    } else {
                        for (prop in secondary) {
                            key(prop.key) {
                                LowFreqPropertyBlock(
                                    property = prop,
                                    busy = busy,
                                    writingThis = state.cameraProperties.writingKey == prop.key,
                                    onPickOption = { raw -> onSetProperty(prop.key, raw) },
                                )
                            }
                        }
                    }
                }
            }

            if (onProbe != null) {
                item {
                    val probeText = when (state.propertyProbe) {
                        PropertyProbeStatus.Idle -> stringResource(Res.string.remote_probe)
                        PropertyProbeStatus.Reading -> stringResource(Res.string.remote_probe_reading)
                        PropertyProbeStatus.Recorded -> stringResource(Res.string.remote_probe_recorded, state.probeAttempt)
                        PropertyProbeStatus.Unsupported -> stringResource(Res.string.remote_probe_unsupported)
                        PropertyProbeStatus.Failed -> stringResource(Res.string.remote_probe_failed)
                    }
                    CapsuleButton(
                        text = probeText,
                        onClick = onProbe,
                        role = CapsuleRole.Tonal,
                        size = CapsuleSize.Regular,
                        glass = true,
                        glassLevel = GlassLevel.Viewer,
                        icon = painterResource(Res.drawable.baseline_view_list_24),
                        enabled = state.isControlReady && !state.photoBrowser.open &&
                            state.capture != WifiCaptureStatus.Shooting &&
                            state.propertyProbe != PropertyProbeStatus.Reading,
                        loading = state.propertyProbe == PropertyProbeStatus.Reading,
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 2,
                    )
                }
            }
        }
    }
}

/** Glass level for low-frequency property blocks inside the opaque dark viewer sheet. */
internal val LowFreqPropertyBlockLevel: GlassLevel = GlassLevel.Viewer

@Composable
private fun LowFreqPropertyBlock(
    property: CameraShootingProperty,
    busy: Boolean,
    writingThis: Boolean,
    onPickOption: (Long) -> Unit,
) {
    val colors = AlphaTheme.colors
    val accentTint = GlassTints.of(GlassTintRole.Accent, colors).tint
    val neutralTint = GlassTints.of(GlassTintRole.Neutral, colors).tint
    val currentText = localizedPropertyValue(property.key, property.rawValue, property.displayValue)
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        level = LowFreqPropertyBlockLevel,
        shape = AlphaShapes.card,
        contentPadding = PaddingValues(14.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(cameraPropertyLabelRes(property.key)),
                    style = AlphaType.Body,
                    color = colors.onPhoto,
                    modifier = Modifier.weight(1f),
                )
                if (writingThis) {
                    GlassProgressCircle(onPhoto = true, size = GlassProgressSize.Small)
                }
                if (!property.writable) {
                    InfoTag(
                        text = stringResource(Res.string.remote_params_readonly),
                        style = InfoTagStyle.OnPhoto,
                        contentColor = colors.onPhotoMuted,
                    )
                }
                Text(
                    text = currentText,
                    style = AlphaType.Label,
                    color = if (property.writable) colors.onPhoto else colors.onPhotoSecondary,
                    modifier = Modifier.motionReplacement(property.rawValue),
                )
            }
            if (property.writable && property.options.isNotEmpty()) {
                val rows = property.options.chunked(3)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (row in rows) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for (option in row) {
                                val selected = option.rawValue == property.rawValue
                                val optionText = localizedPropertyValue(property.key, option.rawValue, option.label)
                                GlassSurface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 40.dp)
                                        .semantics { this.selected = selected },
                                    level = GlassLevel.Viewer,
                                    shape = AlphaShapes.capsule,
                                    tint = if (selected) accentTint else neutralTint,
                                    enabled = !busy && !selected,
                                    onClick = { onPickOption(option.rawValue) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = optionText,
                                        style = if (selected) AlphaType.Label else AlphaType.Caption,
                                        color = if (selected) colors.onPhoto else colors.onPhotoSecondary,
                                        modifier = Modifier.motionReplacement(selected),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}
