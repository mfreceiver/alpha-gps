package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.c1_open_wifi_settings
import cameragps.sharednew.generated.resources.camera_24px
import cameragps.sharednew.generated.resources.cancel
import cameragps.sharednew.generated.resources.check_24px
import cameragps.sharednew.generated.resources.mw_connect_closing
import cameragps.sharednew.generated.resources.mw_connect_closing_hint
import cameragps.sharednew.generated.resources.mw_connect_dismiss
import cameragps.sharednew.generated.resources.mw_connect_failed
import cameragps.sharednew.generated.resources.mw_connect_grant
import cameragps.sharednew.generated.resources.mw_connect_ready
import cameragps.sharednew.generated.resources.mw_connect_ready_hint
import cameragps.sharednew.generated.resources.mw_connect_step_approve
import cameragps.sharednew.generated.resources.mw_connect_step_approve_hint
import cameragps.sharednew.generated.resources.mw_connect_step_catalog
import cameragps.sharednew.generated.resources.mw_connect_step_catalog_hint
import cameragps.sharednew.generated.resources.mw_connect_step_join
import cameragps.sharednew.generated.resources.mw_connect_step_join_hint
import cameragps.sharednew.generated.resources.mw_connect_step_prepare
import cameragps.sharednew.generated.resources.mw_connect_step_prepare_hint
import cameragps.sharednew.generated.resources.mw_connect_tap_to_return
import cameragps.sharednew.generated.resources.mw_connect_unsupported
import cameragps.sharednew.generated.resources.mw_error_24px
import cameragps.sharednew.generated.resources.mw_phonelink_24px
import cameragps.sharednew.generated.resources.mw_photo_library_24px
import cameragps.sharednew.generated.resources.mw_wifi_24px
import cameragps.sharednew.generated.resources.mw_wifi_off_24px
import cameragps.sharednew.generated.resources.remote_mode_wifi_title
import cameragps.sharednew.generated.resources.remote_wifi_live_unsupported
import cameragps.sharednew.generated.resources.remote_wifi_ready_hint
import cameragps.sharednew.generated.resources.wifi_connection_failed
import cameragps.sharednew.generated.resources.wifi_remote_address_failed
import cameragps.sharednew.generated.resources.wifi_remote_bluetooth_required
import cameragps.sharednew.generated.resources.wifi_remote_browse_unsupported
import cameragps.sharednew.generated.resources.wifi_remote_credentials_failed
import cameragps.sharednew.generated.resources.wifi_entry_interrupted
import cameragps.sharednew.generated.resources.wifi_remote_failed
import cameragps.sharednew.generated.resources.wifi_remote_invalid_ip
import cameragps.sharednew.generated.resources.wifi_remote_join_failed
import cameragps.sharednew.generated.resources.wifi_remote_initialization_timeout
import cameragps.sharednew.generated.resources.wifi_remote_join_wifi
import cameragps.sharednew.generated.resources.wifi_remote_location_required
import cameragps.sharednew.generated.resources.wifi_remote_lost
import cameragps.sharednew.generated.resources.wifi_remote_setup_failed
import cameragps.sharednew.generated.resources.wifi_remote_wifi_disabled
import cameragps.sharednew.generated.resources.wifi_remote_vpn_blocked
import cameragps.sharednew.generated.resources.wifi_remote_vpn_hint
import cameragps.sharednew.generated.resources.wifi_remote_vpn_settings
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteFailure
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteVisit
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleButton
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.components.glass.GlassProgressCircle
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSurface
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassDepth
import com.sasch.cameragps.sharednew.ui.components.glass.glassContentColor
import com.sasch.cameragps.sharednew.ui.components.glass.glassProgressColors
import com.sasch.cameragps.sharednew.ui.components.glass.overlayFocusLevel
import com.sasch.cameragps.sharednew.ui.components.verticalScrollbar
import com.sasch.cameragps.sharednew.ui.components.motion.ActivityIndicator
import com.sasch.cameragps.sharednew.ui.components.motion.HostedPageEnter
import com.sasch.cameragps.sharednew.ui.components.motion.LocalSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.MotionEnter
import com.sasch.cameragps.sharednew.ui.components.motion.SceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKey
import com.sasch.cameragps.sharednew.ui.components.motion.capture
import com.sasch.cameragps.sharednew.ui.components.motion.sceneFallbackMotion
import com.sasch.cameragps.sharednew.ui.device.toolTransition
import com.sasch.cameragps.sharednew.ui.components.motion.motionReplacement
import com.sasch.cameragps.sharednew.ui.components.motion.rememberCompositionSettled
import com.sasch.cameragps.sharednew.ui.components.motion.rememberMotionFloat
import com.sasch.cameragps.sharednew.ui.components.motion.sceneShellContent
import com.sasch.cameragps.sharednew.ui.components.motion.sceneShellEndpoint
import com.sasch.cameragps.sharednew.ui.theme.AlphaDimens
import com.sasch.cameragps.sharednew.ui.theme.AlphaShapes
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens.Pace
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

private val CardMaxWidth = 360.dp
private val CardHeight = 320.dp
private val IconSlot = 144.dp
private val TextSlot = 84.dp
private val ActionSlot = 48.dp

private val LocalToolHandoffKey = compositionLocalOf<SceneKey.ToolShell?> { null }

@Composable
fun ToolHandoffPage(
    settled: Boolean,
    openingKey: SceneKey.ToolShell? = null,
    returnKeys: Set<SceneKey.ToolShell> = emptySet(),
    content: @Composable () -> Unit,
) {
    val host = LocalSceneTransitionHost.current
    // Sampled once per mount: a page that is not taken over by a waiting scene enters in place,
    // unless the policy or an overlay refused that scene, in which case it lands at once.
    val (request, blocked) = remember(host, openingKey, returnKeys) {
        Snapshot.withoutReadObservation {
            val waiting = host?.pending?.value?.takeIf {
                if (it.returning) it.key in returnKeys else it.key == openingKey
            }
            waiting?.let { it.key to it.returning } to (host?.blockedReason() != null)
        }
    }
    CompositionLocalProvider(LocalToolHandoffKey provides openingKey) {
        if (request == null) {
            HostedPageEnter(
                settled && !blocked,
                Modifier.fillMaxSize(),
                shiftY = MotionTokens.PanelShift,
                content = content,
            )
        } else {
            val (key, returning) = request
            Box(Modifier.fillMaxSize().sceneFallbackMotion(key, returning), content = { content() })

        }
    }
}

internal fun WifiConnectionFrame?.isToolConnectionCard(): Boolean =
    this is WifiConnectionFrame.Progress || this == WifiConnectionFrame.Ready

/** A card can claim a pending shell as long as the opening request is still waiting. */
@Composable
internal fun rememberToolConnectionHandoff(
    visit: WifiRemoteVisit,
    cardVisible: Boolean,
): SceneKey.ToolShell? {
    val host = LocalSceneTransitionHost.current ?: return null
    val entryKey = LocalToolHandoffKey.current ?: return null
    val visible = cardVisible && !visit.isRetired
    var bound by remember(host, entryKey, visit) { mutableStateOf(false) }
    var retired by remember(host, entryKey, visit) { mutableStateOf(false) }
    val matching = host.pending.value?.let { it.key == entryKey && !it.returning } == true
    if (retired) return null
    if (!visible && bound) {
        SideEffect {
            retired = true
            host.cancelToolHandoff(entryKey)
        }
    }
    if (visible && matching && !bound) SideEffect { bound = true }
    return entryKey.takeIf { visible && (bound || matching) }
}

internal fun SceneTransitionHost?.cancelToolHandoff(key: SceneKey.ToolShell?) {
    if (key != null) this?.cancel(key)
}

fun SceneTransitionHost?.interruptToolOpening(key: SceneKey.ToolShell): Boolean {
    val interrupted = hasToolOpening(key)
    if (interrupted || this?.fallback?.value?.let { it.key == key && !it.returning } == true) {
        cancelToolHandoff(key)
    }
    return interrupted
}

private fun SceneTransitionHost?.hasToolOpening(key: SceneKey.ToolShell): Boolean =
    this?.active?.value?.let { it.key == key && !it.returning } == true ||
        this?.pending?.value?.let { it.key == key && !it.returning } == true

/** Call from the existing exit callback, after the return ladder has decided to leave. */
internal fun SceneTransitionHost?.closeToolHandoff(
    key: SceneKey.ToolShell?,
    ownedVisit: Boolean,
    onClose: () -> Unit,
) {
    val interrupted = key != null && hasToolOpening(key)
    if (!interrupted && key != null && ownedVisit) this?.capture(toolTransition(key, returning = true))
    // Let the device route detect an interrupted opening before retiring it.
    onClose()
    if (interrupted || !ownedVisit) cancelToolHandoff(key)
}

private val RingRadius = 46.dp
private val RingStroke = 4.dp
private val StepIcon = 40.dp
private val FailureIcon = 76.dp

/** The message of a failed attempt (the existing per-failure texts). */
@Composable
internal fun wifiFailureMessage(failure: WifiRemoteFailure?, networkPermissionMessage: String): String =
    if (failure == WifiRemoteFailure.NetworkPermissionDenied) networkPermissionMessage
    else stringResource(wifiFailureText(failure))

internal fun wifiFailureText(failure: WifiRemoteFailure?): StringResource = when (failure) {
    WifiRemoteFailure.EntryInterrupted -> Res.string.wifi_entry_interrupted
    WifiRemoteFailure.InvalidAddress -> Res.string.wifi_remote_invalid_ip
    WifiRemoteFailure.JoinCameraWifi -> Res.string.wifi_remote_join_wifi
    WifiRemoteFailure.NetworkConnectionFailed -> Res.string.wifi_connection_failed
    WifiRemoteFailure.NetworkBlockedByVpn -> Res.string.wifi_remote_vpn_blocked
    WifiRemoteFailure.InitializationTimeout -> Res.string.wifi_remote_initialization_timeout
    WifiRemoteFailure.NetworkLost -> Res.string.wifi_remote_lost
    WifiRemoteFailure.BluetoothRequired -> Res.string.wifi_remote_bluetooth_required
    WifiRemoteFailure.CameraSetupFailed -> Res.string.wifi_remote_setup_failed
    WifiRemoteFailure.CameraCredentialsUnavailable -> Res.string.wifi_remote_credentials_failed
    WifiRemoteFailure.NetworkJoinFailed -> Res.string.wifi_remote_join_failed
    WifiRemoteFailure.CameraAddressUnavailable -> Res.string.wifi_remote_address_failed
    WifiRemoteFailure.WifiDisabled -> Res.string.wifi_remote_wifi_disabled
    WifiRemoteFailure.LocationServicesRequired -> Res.string.wifi_remote_location_required
    else -> Res.string.wifi_remote_failed
}

/**
 * Full-screen connection overlay with reserved icon, text, and action slots. The remote path has
 * three steps. Photo transfer passes a fourth step for reading the catalog.
 *
 * Whole-page stages: the overlay covers the page while an attempt runs; a ready session shows the
 * green frame for its short hold and then the page takes over — the day list for photo transfer,
 * live view for remote control. A failed attempt ends on a card that keeps its settings actions;
 * photo transfer keeps that card until the user leaves, remote control also lets it time out
 * when it offers no action. Leaving the card by its background or its return button goes where
 * [dismissLabel] says; closing a failure on the remote page only reveals the connection controls.
 *
 * [onCancel] ends the active attempt. [onDismiss] leaves a failed or unsupported attempt via the
 * background or the existing timeout. A failure that needs a settings change waits for input.
 * [dismissLabel] names where [onDismiss] leads; it is read for the transparent area outside the
 * card and for the existing return button. [retryLabel] with [onRetry] adds one secondary action
 * to a failed card (an address submitted by hand: edit it and retry on the same page).
 */
@Composable
internal fun WifiConnectionOverlay(
    frame: WifiConnectionFrame,
    networkPermissionMessage: String,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    onAppSettings: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onWifiSettings: (() -> Unit)? = null,
    onVpnSettings: (() -> Unit)? = null,
    totalSteps: Int = WifiConnectStep.ReadCatalog.ordinal,
    fallbackActionLabel: String? = null,
    onFallbackAction: (() -> Unit)? = null,
    enterCard: Boolean = false,
    handoffKey: Any? = null,
    dismissLabel: String? = null,
    retryLabel: String? = null,
    onRetry: (() -> Unit)? = null,
) {
    val ended = frame is WifiConnectionFrame.Failed || frame is WifiConnectionFrame.Unsupported
    val permission = frame.needsPermissionAction() && onAppSettings != null
    val wifiSettingsAction = frame is WifiConnectionFrame.Failed &&
        frame.failure == WifiRemoteFailure.WifiDisabled && onWifiSettings != null
    val vpnBlocked = frame is WifiConnectionFrame.Failed && frame.failure == WifiRemoteFailure.NetworkBlockedByVpn
    val hasFallback = ended && fallbackActionLabel != null && onFallbackAction != null
    val hasRetry = frame is WifiConnectionFrame.Failed && retryLabel != null && onRetry != null
    val waitsForSettings = permission || wifiSettingsAction || vpnBlocked || hasFallback
    val readsCatalog = totalSteps > WifiConnectStep.ReadCatalog.ordinal
    val presentedFrame = if (!readsCatalog && frame is WifiConnectionFrame.Progress && frame.step == WifiConnectStep.ReadCatalog) {
        WifiConnectionFrame.Progress(WifiConnectStep.JoinCamera)
    } else frame
    val actionsSettled = rememberCompositionSettled()
    val (title, hint) = frameTexts(presentedFrame, networkPermissionMessage, readsCatalog)
    val accessibilityEnabled = rememberAccessibilityEnabled()
    val autoDismissMs = connectionFailureAutoDismissMs(hint.length, accessibilityEnabled)
    val dismissNow by rememberUpdatedState(onDismiss)
    if (ended && !readsCatalog && !waitsForSettings && !hasRetry && autoDismissMs != null) {
        LaunchedEffect(frame, autoDismissMs) {
            delay(autoDismissMs)
            dismissNow()
        }
    }
    val dismissText = dismissLabel ?: stringResource(Res.string.mw_connect_dismiss)
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (ended) {
            Box(
                Modifier.matchParentSize().clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = dismissText,
                    onClick = onDismiss,
                ),
            )
        }
        val shellKey = handoffKey.takeIf { frame.isToolConnectionCard() }
        MotionEnter(
            settled = enterCard && shellKey == null,
            modifier = Modifier.padding(horizontal = AlphaDimens.screenMargin, vertical = 8.dp),
            shiftY = MotionTokens.PanelShift,
        ) {
            ConnectionCard(shellKey) {
                // The scroll viewport covers the card, including its padding, and owns hit-testing
                // there. The sibling behind it can only receive taps outside the card.
                val cardScroll = rememberScrollState()
                Column(
                    Modifier.fillMaxWidth().sceneShellContent(shellKey).clip(AlphaShapes.dialog)
                        .verticalScrollbar(cardScroll.scrollIndicatorState, verticalInset = 20.dp)
                        .overlayFocusLevel()
                        .verticalScroll(cardScroll)
                        .heightIn(min = CardHeight)
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.fillMaxWidth().height(IconSlot), contentAlignment = Alignment.Center) {
                        FrameIcon(presentedFrame, totalSteps)
                    }
                    Column(
                        Modifier.fillMaxWidth().heightIn(min = TextSlot)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            title, style = AlphaType.Heading, textAlign = TextAlign.Center,
                            color = if (ended) AlphaTheme.colors.danger else AlphaTheme.colors.textPrimary,
                            modifier = Modifier.motionReplacement(title),
                        )
                        Text(
                            hint, style = AlphaType.Body, textAlign = TextAlign.Center,
                            color = AlphaTheme.colors.textSecondary,
                            modifier = Modifier.motionReplacement(hint),
                        )
                    }
                    Box(
                        Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = ActionSlot),
                        contentAlignment = Alignment.Center,
                    ) {
                        FrameAction(
                            frame = frame,
                            settled = actionsSettled,
                            permission = permission,
                            onCancel = onCancel,
                            onDismiss = onDismiss,
                            onAppSettings = onAppSettings,
                            onWifiSettings = onWifiSettings,
                            onVpnSettings = onVpnSettings,
                            fallbackActionLabel = fallbackActionLabel.takeIf { hasFallback },
                            onFallbackAction = onFallbackAction.takeIf { hasFallback },
                            dismissLabel = dismissText,
                            retryLabel = retryLabel.takeIf { hasRetry },
                            onRetry = onRetry.takeIf { hasRetry },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionCard(shellKey: Any?, content: @Composable () -> Unit) {
    val host = LocalSceneTransitionHost.current
    Box(Modifier.widthIn(max = CardMaxWidth).fillMaxWidth()) {
        // This empty sibling paints the card material at the measured content bounds.
        // The scene can take its paint over without changing content layout or input.
        GlassSurface(
            modifier = Modifier.matchParentSize()
                .sceneShellEndpoint(shellKey, AlphaShapes.dialog)
                .drawWithContent {
                    if (shellKey == null || host?.hidesShell(shellKey) != true) drawContent()
                },
            level = GlassLevel.Modal,
            shape = AlphaShapes.dialog,
        ) {}
        CompositionLocalProvider(
            LocalContentColor provides glassContentColor(GlassLevel.Modal),
            LocalGlassDepth provides LocalGlassDepth.current + 1,
            content = content,
        )
    }
}

@Composable
private fun frameTexts(
    frame: WifiConnectionFrame,
    networkPermissionMessage: String,
    readsCatalog: Boolean,
): Pair<String, String> =
    when (frame) {
        is WifiConnectionFrame.Progress -> when (frame.step) {
            WifiConnectStep.PrepareCamera ->
                stringResource(Res.string.mw_connect_step_prepare) to stringResource(Res.string.mw_connect_step_prepare_hint)
            WifiConnectStep.ApproveNetwork ->
                stringResource(Res.string.mw_connect_step_approve) to stringResource(Res.string.mw_connect_step_approve_hint)
            WifiConnectStep.JoinCamera ->
                stringResource(Res.string.mw_connect_step_join) to stringResource(Res.string.mw_connect_step_join_hint)
            WifiConnectStep.ReadCatalog ->
                stringResource(Res.string.mw_connect_step_catalog) to stringResource(Res.string.mw_connect_step_catalog_hint)
        }
        WifiConnectionFrame.Ready ->
            stringResource(Res.string.mw_connect_ready) to stringResource(
                if (readsCatalog) Res.string.mw_connect_ready_hint
                else Res.string.remote_wifi_ready_hint,
            )
        WifiConnectionFrame.Closing ->
            stringResource(Res.string.mw_connect_closing) to stringResource(Res.string.mw_connect_closing_hint)
        WifiConnectionFrame.Unsupported -> if (readsCatalog) {
            stringResource(Res.string.mw_connect_unsupported) to stringResource(Res.string.wifi_remote_browse_unsupported)
        } else {
            stringResource(Res.string.remote_mode_wifi_title) to stringResource(Res.string.remote_wifi_live_unsupported)
        }
        is WifiConnectionFrame.Failed -> {
            val message = wifiFailureMessage(frame.failure, networkPermissionMessage)
            if (frame.failure == WifiRemoteFailure.NetworkBlockedByVpn) {
                message to stringResource(Res.string.wifi_remote_vpn_hint)
            } else {
                stringResource(Res.string.mw_connect_failed) to message
            }
        }
    }

@Composable
private fun FrameIcon(frame: WifiConnectionFrame, totalSteps: Int) {
    val colors = AlphaTheme.colors
    // Remaining segments use the GlassProgress track so the ring reads as the same progress family.
    val todo = glassProgressColors(colors, onPhoto = false).first
    val iconMotion = Modifier.motionReplacement(
        when (frame) {
            is WifiConnectionFrame.Progress -> frame.step
            is WifiConnectionFrame.Failed -> WifiConnectionFrame.Unsupported
            else -> frame
        }
    )
    when (frame) {
        is WifiConnectionFrame.Failed, WifiConnectionFrame.Unsupported -> Icon(
            painterResource(Res.drawable.mw_error_24px), contentDescription = null,
            tint = colors.danger, modifier = iconMotion.size(FailureIcon)
        )
        WifiConnectionFrame.Closing -> {
            // Neutral indeterminate ring at the step ring's size (N8 GlassProgressCircle).
            GlassProgressCircle(
                Modifier.size(RingRadius * 2 + RingStroke), color = colors.textMuted, strokeWidth = RingStroke,
            )
            Icon(
                painterResource(Res.drawable.mw_wifi_off_24px), null,
                tint = colors.textSecondary, modifier = iconMotion.size(StepIcon)
            )
        }
        WifiConnectionFrame.Ready -> {
            StepRing(done = totalSteps, current = null, doneColor = colors.success, todo = todo, totalSteps = totalSteps)
            Icon(painterResource(Res.drawable.check_24px), null, tint = colors.success, modifier = iconMotion.size(StepIcon))
        }
        is WifiConnectionFrame.Progress -> {
            StepRing(
                done = frame.step.ordinal, current = frame.step.ordinal, doneColor = colors.accent,
                todo = todo, totalSteps = totalSteps,
            )
            Icon(stepIcon(frame.step), null, tint = colors.accent, modifier = iconMotion.size(StepIcon))
        }
    }
}

@Composable
private fun stepIcon(step: WifiConnectStep): Painter = painterResource(
    when (step) {
        WifiConnectStep.PrepareCamera -> Res.drawable.camera_24px
        WifiConnectStep.ApproveNetwork -> Res.drawable.mw_phonelink_24px
        WifiConnectStep.JoinCamera -> Res.drawable.mw_wifi_24px
        WifiConnectStep.ReadCatalog -> Res.drawable.mw_photo_library_24px
    }
)

/** The current and completed arcs reflect the real step; only the dot's halo pulses. */
@Composable
private fun StepRing(
    done: Int, current: Int?, doneColor: Color, todo: Color, totalSteps: Int = WifiConnectStep.entries.size,
) {
    ActivityIndicator(Modifier.size(RingRadius * 2 + RingStroke), active = current != null) { modifier, phase ->
        Canvas(modifier) {
            val stroke = RingStroke.toPx()
            val diameter = RingRadius.toPx() * 2
            val topLeft = Offset((size.width - diameter) / 2, (size.height - diameter) / 2)
            val gap = 10f
            val sweep = 360f / totalSteps
            for (i in 0 until totalSteps) {
                val color = if (i == current || i < done) doneColor else todo
                drawArc(
                    color, startAngle = -90f + i * sweep + gap / 2, sweepAngle = sweep - gap, useCenter = false,
                    topLeft = topLeft, size = Size(diameter, diameter), style = Stroke(stroke, cap = StrokeCap.Round)
                )
            }
            if (current != null) {
                val angle = (-90f + (current + 0.5f) * sweep) * PI / 180
                val radius = RingRadius.toPx() - 8.dp.toPx()
                val dot = center + Offset(cos(angle).toFloat() * radius, sin(angle).toFloat() * radius)
                phase?.value?.let { cycle ->
                    val pulse = (1 - cos(2 * PI * cycle)).toFloat() / 2f
                    val scale = 1f + (MotionTokens.ActivityPeakScale - 1f) * pulse
                    drawCircle(doneColor.copy(alpha = 0.35f), 4.dp.toPx() * scale, dot)
                }
                drawCircle(doneColor, 2.dp.toPx(), dot)
            }
        }
    }
}

@Composable
private fun FrameAction(
    frame: WifiConnectionFrame,
    settled: Boolean,
    permission: Boolean,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    onAppSettings: (() -> Unit)?,
    onWifiSettings: (() -> Unit)?,
    onVpnSettings: (() -> Unit)?,
    fallbackActionLabel: String?,
    onFallbackAction: (() -> Unit)?,
    dismissLabel: String,
    retryLabel: String?,
    onRetry: (() -> Unit)?,
) {
    when (frame) {
        is WifiConnectionFrame.Progress, WifiConnectionFrame.Ready -> {
            // Ready removes the action immediately and keeps its visual slot while it fades.
            val ready = frame == WifiConnectionFrame.Ready
            val opacity = rememberMotionFloat(if (ready) 0f else 1f, Pace.Short, label = "connection cancel")
            val hiddenSemantics = if (ready) Modifier.clearAndSetSemantics { hideFromAccessibility() } else Modifier
            Box(hiddenSemantics) {
                CapsuleButton(
                    text = stringResource(Res.string.cancel), onClick = onCancel.takeUnless { ready },
                    role = CapsuleRole.Secondary, enabled = !ready,
                    modifier = Modifier.fillMaxWidth().graphicsLayer { alpha = opacity.value },
                )
            }
        }
        is WifiConnectionFrame.Failed, WifiConnectionFrame.Unsupported -> {
            val hasFallback = fallbackActionLabel != null && onFallbackAction != null
            key(frame, permission, onWifiSettings != null, onVpnSettings != null, hasFallback, retryLabel != null) {
                MotionEnter(settled, Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        when {
                            permission && onAppSettings != null -> CapsuleButton(
                                text = stringResource(Res.string.mw_connect_grant), onClick = onAppSettings,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            frame is WifiConnectionFrame.Failed && frame.failure == WifiRemoteFailure.WifiDisabled &&
                                onWifiSettings != null -> CapsuleButton(
                                text = stringResource(Res.string.c1_open_wifi_settings), onClick = onWifiSettings,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            else -> {
                                if (frame is WifiConnectionFrame.Failed && frame.failure == WifiRemoteFailure.NetworkBlockedByVpn &&
                                    onVpnSettings != null
                                ) {
                                    CapsuleButton(
                                        text = stringResource(Res.string.wifi_remote_vpn_settings), onClick = onVpnSettings,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                if (!hasFallback) {
                                    Text(
                                        stringResource(Res.string.mw_connect_tap_to_return), style = AlphaType.Body,
                                        textAlign = TextAlign.Center,
                                        color = AlphaTheme.colors.textSecondary,
                                    )
                                }
                            }
                        }
                        // Same slot as the settings and fallback actions; the card keeps its return.
                        if (retryLabel != null && onRetry != null) {
                            CapsuleButton(
                                text = retryLabel,
                                onClick = onRetry,
                                role = CapsuleRole.Secondary,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (hasFallback) {
                            CapsuleButton(
                                text = fallbackActionLabel,
                                onClick = onFallbackAction,
                                role = CapsuleRole.Tonal,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            CapsuleButton(
                                text = dismissLabel,
                                onClick = onDismiss,
                                role = CapsuleRole.Secondary,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
        WifiConnectionFrame.Closing -> Unit
    }
}
