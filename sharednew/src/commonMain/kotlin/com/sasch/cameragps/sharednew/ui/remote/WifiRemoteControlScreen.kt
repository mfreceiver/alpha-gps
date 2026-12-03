package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import cameragps.sharednew.generated.resources.remote_wifi_playback_hint
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.arrow_back_24px
import cameragps.sharednew.generated.resources.back
import cameragps.sharednew.generated.resources.cancel_button
import cameragps.sharednew.generated.resources.m2_battery_24px
import cameragps.sharednew.generated.resources.m2_photo_library_24px
import cameragps.sharednew.generated.resources.refresh_24px
import cameragps.sharednew.generated.resources.remote_mode_wifi_desc
import cameragps.sharednew.generated.resources.remote_mode_wifi_title
import cameragps.sharednew.generated.resources.remote_shutter_cd
import cameragps.sharednew.generated.resources.remote_focus_action
import cameragps.sharednew.generated.resources.remote_focus_done
import cameragps.sharednew.generated.resources.remote_focus_rejected
import cameragps.sharednew.generated.resources.remote_focus_running
import cameragps.sharednew.generated.resources.remote_movie_action
import cameragps.sharednew.generated.resources.remote_movie_done
import cameragps.sharednew.generated.resources.remote_movie_rejected
import cameragps.sharednew.generated.resources.remote_movie_running
import cameragps.sharednew.generated.resources.remote_params_more_cd
import cameragps.sharednew.generated.resources.remote_status_remaining_shots
import cameragps.sharednew.generated.resources.settings_24px
import cameragps.sharednew.generated.resources.remote_wifi_capture_confirmed
import cameragps.sharednew.generated.resources.remote_wifi_capture_rejected
import cameragps.sharednew.generated.resources.remote_wifi_capture_uncertain
import cameragps.sharednew.generated.resources.remote_wifi_capture_unsupported
import cameragps.sharednew.generated.resources.remote_wifi_capture_shooting
import cameragps.sharednew.generated.resources.remote_wifi_download_busy
import cameragps.sharednew.generated.resources.remote_wifi_fallback_ble
import cameragps.sharednew.generated.resources.remote_wifi_live_cd
import cameragps.sharednew.generated.resources.remote_wifi_live_paused
import cameragps.sharednew.generated.resources.remote_wifi_live_retry
import cameragps.sharednew.generated.resources.remote_wifi_live_unsupported
import cameragps.sharednew.generated.resources.remote_wifi_live_waiting
import cameragps.sharednew.generated.resources.remote_wifi_switch_confirm
import cameragps.sharednew.generated.resources.remote_wifi_switch_message
import cameragps.sharednew.generated.resources.remote_wifi_switch_title
import cameragps.sharednew.generated.resources.wifi_remote_approval
import cameragps.sharednew.generated.resources.wifi_remote_blocked_heading
import cameragps.sharednew.generated.resources.wifi_remote_auto_connect
import cameragps.sharednew.generated.resources.wifi_remote_closing
import cameragps.sharednew.generated.resources.wifi_remote_connect
import cameragps.sharednew.generated.resources.wifi_remote_disconnect
import cameragps.sharednew.generated.resources.wifi_remote_ip
import cameragps.sharednew.generated.resources.wifi_remote_joining
import cameragps.sharednew.generated.resources.wifi_remote_lost
import cameragps.sharednew.generated.resources.wifi_remote_manual
import cameragps.sharednew.generated.resources.wifi_remote_opening
import cameragps.sharednew.generated.resources.wifi_remote_other_camera
import cameragps.sharednew.generated.resources.wifi_remote_permission
import cameragps.sharednew.generated.resources.wifi_remote_preparing
import cameragps.sharednew.generated.resources.wifi_remote_settings
import com.sasch.cameragps.sharednew.remote.wifi.CameraShootingPropertyKey
import com.sasch.cameragps.sharednew.remote.wifi.RemoteActionStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiCaptureStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiLiveViewFrame
import com.sasch.cameragps.sharednew.remote.wifi.WifiPreviewStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteController
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteVisit
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.remote.wifi.WifiSessionPurpose
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleButton
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleDialog
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleSize
import com.sasch.cameragps.sharednew.ui.components.glass.DialogAction
import com.sasch.cameragps.sharednew.ui.components.glass.GlassAnchorState
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.glass.GlassFloatingBar
import com.sasch.cameragps.sharednew.ui.components.glass.GlassIconButton
import com.sasch.cameragps.sharednew.ui.components.glass.GlassProgressCircle
import com.sasch.cameragps.sharednew.ui.components.glass.GlassProgressSize
import com.sasch.cameragps.sharednew.ui.components.glass.GlassShutterButton
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSurface
import com.sasch.cameragps.sharednew.ui.components.glass.GlassTopBar
import com.sasch.cameragps.sharednew.ui.components.glass.InfoTag
import com.sasch.cameragps.sharednew.ui.components.glass.InfoTagStyle
import com.sasch.cameragps.sharednew.ui.components.glass.glassAnchor
import com.sasch.cameragps.sharednew.ui.components.glass.rememberGlassAnchor
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropPause
import com.sasch.cameragps.sharednew.ui.components.motion.LocalSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.MotionEnter
import com.sasch.cameragps.sharednew.ui.components.motion.motionReplacement
import com.sasch.cameragps.sharednew.ui.components.motion.rememberCompositionSettled
import com.sasch.cameragps.sharednew.ui.components.motion.rememberEnterProgress
import com.sasch.cameragps.sharednew.ui.theme.AlphaShapes
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import com.sasch.cameragps.sharednew.ui.theme.LocalGlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import com.sasch.cameragps.sharednew.ui.theme.WindowClass
import com.sasch.cameragps.sharednew.ui.theme.windowClassOf
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource


/** Whether the live-view overlay should show the neutral "paused" label with its retry action. */
internal fun wifiLiveViewNeedsRetry(state: WifiRemoteState): Boolean =
    state.isControlReady && state.supportsLiveView && (state.liveViewPaused || state.preview == WifiPreviewStatus.Failed)

/** The shutter is usable whenever the control channel is ready; live-view state does not matter. */
internal fun wifiShutterEnabled(state: WifiRemoteState): Boolean =
    state.isControlReady && state.canCaptureStill && state.capture != WifiCaptureStatus.Shooting

/**
 * R2 · Wi-Fi live view + single shot. Builds a [WifiSessionPurpose.RemoteControl] session through
 * [WifiRemoteController.switchPurpose] (a running Browse session is switched only after an in-page
 * confirmation, never over an accepted download), shows the connection overlay while connecting
 * (with a manual-IP fallback page) and then only the live image, the shutter and the single-shot
 * status. No R3 parameter controls live here.
 *
 * [onConnect] asks the platform to start the remote-shooting entry for this host.
 */
@Composable
fun WifiRemoteControlScreen(
    identifier: String,
    controller: WifiRemoteController,
    hapticsEnabled: Boolean,
    onConnect: (host: String?) -> Unit,
    onWifiSettings: () -> Unit,
    onClose: () -> Unit,
    onFallbackToBle: (() -> Unit)? = null,
    onAppSettings: (() -> Unit)? = null,
    onVpnSettings: (() -> Unit)? = null,
    networkPermissionMessage: String = stringResource(Res.string.wifi_remote_permission),
    visit: WifiRemoteVisit = remember(identifier) { WifiRemoteVisit(identifier, WifiSessionPurpose.RemoteControl) },
) {
    val id = visit.identifier
    val sessions by controller.sessions.collectAsState()
    val owner by controller.owner.collectAsState()
    val published = sessions[id]?.wifiRemote ?: WifiRemoteState()
    val entryState = controller.entryState(id, published)
    val state = published.takeIf { it.purpose == WifiSessionPurpose.RemoteControl } ?: WifiRemoteState()
    val entryAction = wifiRemoteEntryAction(entryState, owner, id)
    val blockedMessage = when (entryAction) {
        WifiRemoteEntryAction.BlockedOtherCamera -> stringResource(Res.string.wifi_remote_other_camera)
        WifiRemoteEntryAction.BlockedDownload -> stringResource(Res.string.remote_wifi_download_busy)
        else -> null
    }
    var handled by rememberSaveable(id) { mutableStateOf(false) }
    var confirmSwitch by rememberSaveable(id) { mutableStateOf(false) }
    var confirmHost by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var host by rememberSaveable(id) { mutableStateOf("") }
    var manual by rememberSaveable(id) { mutableStateOf(false) }
    // Scoped to one failure episode: leaving Failed, or failing again with another reason, re-arms
    // the overlay. A stopped attempt must not resurrect the failure the user already dismissed.
    var failureDismissed by remember(state.phase, state.failure) { mutableStateOf(false) }

    fun requestConnection(hostArg: String?) {
        // Any explicit request owns the entry from now on; a later Wait -> Start transition must
        // not fire a second, automatic request on top of it.
        handled = true
        val current = controller.sessions.value[id]?.wifiRemote ?: WifiRemoteState()
        val decision = wifiRemoteEntryAction(controller.entryState(id, current), controller.owner.value, id)
        if (decision == WifiRemoteEntryAction.ConfirmSwitch) {
            confirmHost = hostArg
            confirmSwitch = true
        } else {
            onConnect(hostArg)
        }
    }

    // A restored confirmation without the Browse session it referred to (process death) would offer
    // to close a session that no longer exists.
    LaunchedEffect(entryState.phase) {
        if (entryState.phase == WifiRemotePhase.Idle || entryState.phase == WifiRemotePhase.Failed) {
            confirmSwitch = false
        }
    }

    LaunchedEffect(entryAction) {
        if (handled || entryAction == WifiRemoteEntryAction.Wait) return@LaunchedEffect
        handled = true
        when (entryAction) {
            WifiRemoteEntryAction.Start ->
                if (controller.supportsAutomaticConnection || controller.supportsManualSetup) requestConnection(null)
                else manual = true
            WifiRemoteEntryAction.ConfirmSwitch -> confirmSwitch = true
            WifiRemoteEntryAction.Reuse -> controller.reuseVisit(visit)
            else -> Unit
        }
    }

    val ready = state.phase == WifiRemotePhase.Ready
    val showLiveView = ready && !confirmSwitch
    val frame = if (ready || confirmSwitch || !controller.supportsAutomaticConnection) null else wifiConnectionFrame(
        state,
        awaitingAutoConnect = !handled && entryAction == WifiRemoteEntryAction.Start,
        catalogShown = true,
    )?.takeUnless { failureDismissed && state.phase == WifiRemotePhase.Failed }

    val handoffKey = rememberToolConnectionHandoff(
        visit = visit,
        cardVisible = frame.isToolConnectionCard() && blockedMessage == null,
        automaticEntry = !handled && entryAction == WifiRemoteEntryAction.Start,
    )
    val sceneHost = LocalSceneTransitionHost.current
    val close = {
        val ownedVisit = controller.ownsVisit(visit)
        controller.exitVisit(visit)
        sceneHost.closeToolHandoff(handoffKey, ownedVisit, onClose)
    }
    val cancelSwitch = {
        confirmSwitch = false
        close()
    }
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = true,
        onBackCompleted = if (confirmSwitch) cancelSwitch else close,
    )

    GlassBackground(contentIsBackdropSource = !showLiveView) {
        val settled = rememberCompositionSettled()
        if (confirmSwitch) {
            CapsuleDialog(
                onDismissRequest = cancelSwitch,
                title = stringResource(Res.string.remote_wifi_switch_title),
                message = stringResource(Res.string.remote_wifi_switch_message),
                dismiss = DialogAction(stringResource(Res.string.cancel_button), cancelSwitch),
                confirm = DialogAction(stringResource(Res.string.remote_wifi_switch_confirm), onClick = {
                    confirmSwitch = false
                    onConnect(confirmHost)
                }),
            )
        }
        when {
            frame != null -> WifiConnectionOverlay(
                frame = frame,
                enterCard = settled,
                networkPermissionMessage = networkPermissionMessage,
                onCancel = {
                    val ownedVisit = controller.ownsVisit(visit)
                    controller.exitVisit(visit, userCancelledConnection = true)
                    sceneHost.closeToolHandoff(handoffKey, ownedVisit, onClose)
                },
                onDismiss = {
                    if (state.phase == WifiRemotePhase.Failed) failureDismissed = true else close()
                },
                onAppSettings = onAppSettings,
                onWifiSettings = onWifiSettings,
                onVpnSettings = onVpnSettings,
                fallbackActionLabel = onFallbackToBle?.let { stringResource(Res.string.remote_wifi_fallback_ble) },
                onFallbackAction = onFallbackToBle?.let { fallback ->
                    {
                        controller.exitVisit(visit)
                        fallback()
                    }
                },
                modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
                handoffKey = handoffKey,
            )
            showLiveView -> RemoteLiveView(
                state = state,
                frame = controller.liveViewFrame.collectAsState(),
                hapticsEnabled = hapticsEnabled,
                onBack = close,
                onShutter = { if (controller.ownsVisit(visit)) controller.capture(id) },
                onRetryLiveView = { if (controller.ownsVisit(visit)) controller.retryLiveView(id) },
                onProbe = { if (controller.ownsVisit(visit)) controller.probeProperties(id) },
                onFocus = { if (controller.ownsVisit(visit)) controller.focus(id) },
                onToggleMovie = { if (controller.ownsVisit(visit)) controller.toggleMovieRecord(id) },
                onRefreshProperties = { if (controller.ownsVisit(visit)) controller.refreshProperties(id) },
                onSetProperty = { key, raw -> if (controller.ownsVisit(visit)) controller.setCameraProperty(id, key, raw) },
                onClearWriteStatus = { if (controller.ownsVisit(visit)) controller.clearPropertyWriteStatus(id) },
                settled = settled,
            )
            else -> RemoteConnectControls(
                state = state,
                controller = controller,
                blockedMessage = blockedMessage,
                host = host,
                onHostChange = { host = it.take(64) },
                manual = manual,
                onToggleManual = { manual = !manual },
                onAutoConnect = { requestConnection(null) },
                onManualConnect = { requestConnection(host) },
                onWifiSettings = onWifiSettings,
                onContinueManualJoin = { controller.continueManualConnection(visit) },
                onDisconnect = close,
                onBack = close,
                networkPermissionMessage = networkPermissionMessage,
                onAppSettings = onAppSettings,
                onVpnSettings = onVpnSettings,
            )
        }
    }
}

@Composable
internal fun RemoteLiveView(
    state: WifiRemoteState,
    frame: State<WifiLiveViewFrame?>,
    hapticsEnabled: Boolean,
    onBack: () -> Unit,
    onShutter: () -> Unit,
    onRetryLiveView: () -> Unit,
    onProbe: (() -> Unit)? = null,
    onFocus: (() -> Unit)? = null,
    onToggleMovie: (() -> Unit)? = null,
    onRefreshProperties: (() -> Unit)? = null,
    onSetProperty: ((CameraShootingPropertyKey, Long) -> Unit)? = null,
    onClearWriteStatus: (() -> Unit)? = null,
    settled: Boolean = false,
) {
    BackdropPause("live_view")
    val moreAnchor = rememberGlassAnchor()
    var moreDrawerOpen by remember { mutableStateOf(false) }
    var activeDialKey by remember { mutableStateOf<CameraShootingPropertyKey?>(null) }
    val activeDialProperty = activeDialKey?.let { key ->
        state.cameraProperties.byKey(key)?.takeIf { it.writable }
    }
    LaunchedEffect(activeDialProperty) {
        if (activeDialKey != null && activeDialProperty == null) activeDialKey = null
    }

    // Both chrome panels share the page entrance. The JPEG always draws in its final slot.
    val entrance = rememberEnterProgress(settled)
    val chromeEntrance = Modifier.graphicsLayer {
        val progress = entrance.value
        alpha = progress
        translationY = (1f - progress) * MotionTokens.PanelShift.toPx()
    }
    CameraGpsTheme(darkTheme = true, glassRenderMode = LocalGlassRenderMode.current) {
        ViewerStage(backdrop = null) {
            BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                val landscape = windowClassOf(maxWidth.value, maxHeight.value) == WindowClass.Landscape
                val landscapeControlsWidth = minOf(280.dp, maxWidth * 0.44f)
                if (landscape) {
                    Row(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f).fillMaxSize()) {
                            RemoteLiveImage(frame)
                            Column(
                                Modifier.fillMaxSize().then(chromeEntrance).padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                RemoteLiveTopBar(
                                    state = state,
                                    onBack = onBack,
                                    onOpenMore = { moreDrawerOpen = true },
                                    moreAnchor = moreAnchor,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                RemoteTopReadOnlyStrip(
                                    propertiesState = state.cameraProperties,
                                    onOpenMore = { moreDrawerOpen = true },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                RemoteLiveStatus(state, frame, onRetryLiveView, Modifier.weight(1f).fillMaxWidth())
                            }
                        }
                        GlassSurface(
                            modifier = Modifier
                                .width(landscapeControlsWidth)
                                .fillMaxSize()
                                .then(chromeEntrance)
                                .padding(top = 8.dp, bottom = 8.dp, end = 8.dp),
                            level = GlassLevel.Viewer,
                            shape = AlphaShapes.card,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.SpaceBetween,
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                RemoteExposureBar(
                                    propertiesState = state.cameraProperties,
                                    activeDialKey = activeDialKey,
                                    onSelectKey = { key ->
                                        activeDialKey = if (activeDialKey == key) null else key
                                        onClearWriteStatus?.invoke()
                                    },
                                )
                                Box(
                                    Modifier.fillMaxWidth().motionReplacement(activeDialProperty?.key),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (activeDialProperty != null) {
                                        RemoteHorizontalDialDeck(
                                            property = activeDialProperty,
                                            propertiesState = state.cameraProperties,
                                            hapticsEnabled = hapticsEnabled,
                                            onSetProperty = { key, raw -> onSetProperty?.invoke(key, raw) },
                                            onClose = {
                                                activeDialKey = null
                                                onClearWriteStatus?.invoke()
                                            },
                                        )
                                    } else {
                                        RemoteCaptureControls(
                                            state, hapticsEnabled, onShutter, onFocus, onToggleMovie,
                                            Modifier.fillMaxWidth(),
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            RemoteLiveImage(frame)
                            Column(
                                Modifier.fillMaxSize().then(chromeEntrance).padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                RemoteLiveTopBar(
                                    state = state,
                                    onBack = onBack,
                                    onOpenMore = { moreDrawerOpen = true },
                                    moreAnchor = moreAnchor,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                RemoteTopReadOnlyStrip(
                                    propertiesState = state.cameraProperties,
                                    onOpenMore = { moreDrawerOpen = true },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                RemoteLiveStatus(state, frame, onRetryLiveView, Modifier.weight(1f).fillMaxWidth())
                            }
                        }
                        GlassSurface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(chromeEntrance)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            level = GlassLevel.Viewer,
                            shape = AlphaShapes.card,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                RemoteExposureBar(
                                    propertiesState = state.cameraProperties,
                                    activeDialKey = activeDialKey,
                                    onSelectKey = { key ->
                                        activeDialKey = if (activeDialKey == key) null else key
                                        onClearWriteStatus?.invoke()
                                    },
                                )
                                Box(
                                    Modifier.fillMaxWidth().motionReplacement(activeDialProperty?.key),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (activeDialProperty != null) {
                                        RemoteHorizontalDialDeck(
                                            property = activeDialProperty,
                                            propertiesState = state.cameraProperties,
                                            hapticsEnabled = hapticsEnabled,
                                            onSetProperty = { key, raw -> onSetProperty?.invoke(key, raw) },
                                            onClose = {
                                                activeDialKey = null
                                                onClearWriteStatus?.invoke()
                                            },
                                        )
                                    } else {
                                        RemoteCaptureControls(
                                            state, hapticsEnabled, onShutter, onFocus, onToggleMovie,
                                            Modifier.widthIn(max = 360.dp).fillMaxWidth(),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                RemoteMoreSettingsDrawer(
                    visible = moreDrawerOpen,
                    state = state,
                    anchor = moreAnchor,
                    onSetProperty = { key, raw -> onSetProperty?.invoke(key, raw) },
                    onRefresh = { onRefreshProperties?.invoke() },
                    onProbe = onProbe,
                    onDismiss = {
                        moreDrawerOpen = false
                        onClearWriteStatus?.invoke()
                    },
                )
            }
        }
    }
}

@Composable
private fun RemoteLiveImage(frame: State<WifiLiveViewFrame?>) {
    Box(Modifier.fillMaxSize()) {
        frame.value?.let {
            Image(
                bitmap = it.image,
                contentDescription = stringResource(Res.string.remote_wifi_live_cd),
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun RemoteLiveTopBar(
    state: WifiRemoteState,
    onBack: () -> Unit,
    onOpenMore: () -> Unit,
    moreAnchor: GlassAnchorState,
    modifier: Modifier,
) {
    val settled = rememberCompositionSettled()
    val colors = AlphaTheme.colors
    val battery = state.cameraProperties.batteryPercent
    val shots = state.cameraProperties.remainingShots
    val shotsDesc = shots?.let { stringResource(Res.string.remote_status_remaining_shots, it) }
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassIconButton(
            icon = painterResource(Res.drawable.arrow_back_24px),
            contentDescription = stringResource(Res.string.back),
            onClick = onBack,
            container = GlassLevel.Viewer,
        )
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (state.cameraName.isNotEmpty()) MotionEnter(settled) {
                GlassFloatingBar(
                    level = GlassLevel.Viewer,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        state.cameraName,
                        style = AlphaType.Label,
                        color = colors.onPhoto,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (battery != null || shots != null) MotionEnter(settled) {
            val telemetryCd = listOfNotNull(battery?.let { "$it%" }, shotsDesc).joinToString(", ")
            GlassFloatingBar(
                level = GlassLevel.Viewer,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.semantics(mergeDescendants = true) {
                    contentDescription = telemetryCd
                },
            ) {
                if (battery != null) {
                    val batteryTint = if (battery <= 15) colors.onPhotoWarning else colors.onPhotoSecondary
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Image(
                            painter = painterResource(Res.drawable.m2_battery_24px),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            colorFilter = ColorFilter.tint(batteryTint),
                        )
                        Text(
                            text = "$battery%",
                            style = AlphaType.Caption,
                            color = if (battery <= 15) colors.onPhotoWarning else colors.onPhoto,
                            maxLines = 1,
                        )
                    }
                }
                if (shots != null) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Image(
                            painter = painterResource(Res.drawable.m2_photo_library_24px),
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            colorFilter = ColorFilter.tint(colors.onPhotoSecondary),
                        )
                        Text(
                            text = shots.toString(),
                            style = AlphaType.Caption,
                            color = colors.onPhoto,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        GlassIconButton(
            icon = painterResource(Res.drawable.settings_24px),
            contentDescription = stringResource(Res.string.remote_params_more_cd),
            onClick = onOpenMore,
            modifier = Modifier.glassAnchor(moreAnchor),
            container = GlassLevel.Viewer,
        )
    }
}

@Composable
private fun RemoteLiveStatus(
    state: WifiRemoteState,
    frame: State<WifiLiveViewFrame?>,
    onRetryLiveView: () -> Unit,
    modifier: Modifier,
) {
    val hasFrame by remember(frame) { derivedStateOf { frame.value != null } }
    val paused = wifiLiveViewNeedsRetry(state)
    val settled = rememberCompositionSettled()
    Box(modifier, contentAlignment = Alignment.Center) {
        if (paused || !hasFrame) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).semantics { liveRegion = LiveRegionMode.Polite },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val status = when {
                    paused -> Res.string.remote_wifi_live_paused
                    !state.supportsLiveView -> Res.string.remote_wifi_live_unsupported
                    else -> Res.string.remote_wifi_live_waiting
                }
                key(status) {
                    MotionEnter(settled) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (state.supportsLiveView && !paused) {
                                GlassProgressCircle(onPhoto = true, size = GlassProgressSize.Small)
                            }
                            InfoTag(stringResource(status), style = InfoTagStyle.OnPhoto, maxLines = 3)
                            if (paused) {
                                InfoTag(stringResource(Res.string.remote_wifi_playback_hint), style = InfoTagStyle.OnPhoto, maxLines = 4)
                            }
                        }
                    }
                }
                if (paused) {
                    CapsuleButton(
                        text = stringResource(Res.string.remote_wifi_live_retry),
                        onClick = onRetryLiveView,
                        role = CapsuleRole.GlassPrimary,
                        glassLevel = GlassLevel.Viewer,
                        icon = painterResource(Res.drawable.refresh_24px),
                        maxLines = 2,
                    )
                }
            }
        }
    }
}

@Composable
private fun RemoteCaptureControls(
    state: WifiRemoteState,
    hapticsEnabled: Boolean,
    onShutter: () -> Unit,
    onFocus: (() -> Unit)?,
    onToggleMovie: (() -> Unit)?,
    modifier: Modifier,
) {
    val colors = AlphaTheme.colors
    val haptics = LocalHapticFeedback.current
    val settled = rememberCompositionSettled()
    val shooting = state.capture == WifiCaptureStatus.Shooting
    val canShoot = wifiShutterEnabled(state)
    val actionBusy = shooting || state.focusStatus == RemoteActionStatus.Running ||
        state.movieActionStatus == RemoteActionStatus.Running
    val text = when {
        shooting -> stringResource(Res.string.remote_wifi_capture_shooting)
        !state.isControlReady -> stringResource(Res.string.wifi_remote_lost)
        !state.canCaptureStill -> stringResource(Res.string.remote_wifi_capture_unsupported)
        state.capture == WifiCaptureStatus.Captured -> stringResource(Res.string.remote_wifi_capture_confirmed)
        state.capture == WifiCaptureStatus.Uncertain -> stringResource(Res.string.remote_wifi_capture_uncertain)
        state.capture == WifiCaptureStatus.Rejected -> stringResource(Res.string.remote_wifi_capture_rejected)
        state.focusStatus == RemoteActionStatus.Running -> stringResource(Res.string.remote_focus_running)
        state.focusStatus == RemoteActionStatus.Done -> stringResource(Res.string.remote_focus_done)
        state.focusStatus == RemoteActionStatus.Rejected -> stringResource(Res.string.remote_focus_rejected)
        state.movieActionStatus == RemoteActionStatus.Running -> stringResource(Res.string.remote_movie_running)
        state.movieActionStatus == RemoteActionStatus.Done -> stringResource(Res.string.remote_movie_done)
        state.movieActionStatus == RemoteActionStatus.Rejected -> stringResource(Res.string.remote_movie_rejected)
        else -> ""
    }
    val color = when {
        !canShoot -> colors.onPhotoMuted
        state.capture == WifiCaptureStatus.Uncertain -> colors.onPhotoWarning
        state.capture == WifiCaptureStatus.Rejected ||
            state.focusStatus == RemoteActionStatus.Rejected ||
            state.movieActionStatus == RemoteActionStatus.Rejected -> colors.onPhotoDanger
        else -> colors.onPhoto
    }
    Column(
        modifier.verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // Compact 1-line status slot so the shutter stays fixed without wasting vertical space.
        Text(
            text,
            style = AlphaType.Caption,
            color = color,
            textAlign = TextAlign.Center,
            minLines = 1,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .padding(horizontal = 8.dp, vertical = 2.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }
                .motionReplacement(text),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                if (state.canRecordMovie && onToggleMovie != null) MotionEnter(settled) {
                    CapsuleButton(
                        text = stringResource(Res.string.remote_movie_action),
                        onClick = {
                            if (hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onToggleMovie()
                        },
                        role = CapsuleRole.Danger,
                        size = CapsuleSize.Small,
                        glass = true,
                        glassLevel = GlassLevel.Viewer,
                        enabled = state.isControlReady && !actionBusy,
                        loading = state.movieActionStatus == RemoteActionStatus.Running,
                    )
                }
            }
            GlassShutterButton(
                onClick = {
                    if (hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onShutter()
                },
                contentDescription = stringResource(Res.string.remote_shutter_cd),
                enabled = canShoot || shooting,
                pressing = shooting,
                onPhoto = true,
            )
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (state.canFocus && onFocus != null) MotionEnter(settled) {
                    CapsuleButton(
                        text = stringResource(Res.string.remote_focus_action),
                        onClick = {
                            if (hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onFocus()
                        },
                        role = CapsuleRole.GlassPrimary,
                        size = CapsuleSize.Small,
                        glassLevel = GlassLevel.Viewer,
                        enabled = state.isControlReady && !actionBusy,
                        loading = state.focusStatus == RemoteActionStatus.Running,
                    )
                }
            }
        }
    }
}

/**
 * Connection page outside the overlay: another camera / a download blocks the switch, the automatic
 * path failed and was dismissed (retry), or the manual-IP fallback (also the manual network join).
 */
@Composable
private fun RemoteConnectControls(
    state: WifiRemoteState,
    controller: WifiRemoteController,
    blockedMessage: String?,
    host: String,
    onHostChange: (String) -> Unit,
    manual: Boolean,
    onToggleManual: () -> Unit,
    onAutoConnect: () -> Unit,
    onManualConnect: () -> Unit,
    onWifiSettings: () -> Unit,
    onContinueManualJoin: () -> Unit,
    onDisconnect: () -> Unit,
    onBack: () -> Unit,
    networkPermissionMessage: String,
    onAppSettings: (() -> Unit)?,
    onVpnSettings: (() -> Unit)?,
) {
    val scroll = rememberScrollState()
    val scrolled by remember { derivedStateOf { scroll.value > 0 } }
    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            GlassTopBar(
                title = stringResource(Res.string.remote_mode_wifi_title),
                scrolled = scrolled,
                scrollEdge = false,
                windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                navigationIcon = {
                    GlassIconButton(
                        painterResource(Res.drawable.arrow_back_24px),
                        contentDescription = stringResource(Res.string.back),
                        onClick = onBack,
                    )
                },
            )
        },
    ) { padding ->
        WifiConnectFallbackContent(
            state = state,
            supportsAutomaticConnection = controller.supportsAutomaticConnection,
            supportsManualSetup = controller.supportsManualSetup,
            supportsAddressDiscovery = controller.supportsAddressDiscovery,
            host = host,
            onHostChange = onHostChange,
            manual = manual,
            onToggleManual = onToggleManual,
            onAutoConnect = onAutoConnect,
            onManualConnect = onManualConnect,
            onWifiSettings = onWifiSettings,
            onContinueManualJoin = onContinueManualJoin,
            onDisconnect = onDisconnect,
            networkPermissionMessage = networkPermissionMessage,
            modifier = Modifier.fillMaxSize().padding(padding),
            scrollState = scroll,
            notice = blockedMessage,
            connectionBlocked = blockedMessage != null,
            onAppSettings = onAppSettings,
            onVpnSettings = onVpnSettings,
        )
    }
}
