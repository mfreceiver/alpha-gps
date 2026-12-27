package com.saschl.cameragps.debug

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.collectAsState
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleButton
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleDialog
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.components.glass.DialogAction
import com.sasch.cameragps.sharednew.ui.components.glass.GlassCard
import com.sasch.cameragps.sharednew.ui.components.glass.GlassMenu
import com.sasch.cameragps.sharednew.ui.components.glass.GlassMenuItem
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSegmented
import com.sasch.cameragps.sharednew.ui.components.glass.GlassTextField
import com.sasch.cameragps.sharednew.ui.components.glass.StatusLine
import com.sasch.cameragps.sharednew.ui.components.glass.StatusTone
import com.sasch.cameragps.sharednew.ui.components.glass.glassAnchor
import com.sasch.cameragps.sharednew.ui.components.glass.rememberGlassAnchor
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsGroup
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.saschl.cameragps.AppServices
import com.saschl.cameragps.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import timber.log.Timber

@Composable
internal fun VirtualCameraPanel(controller: VirtualCameraController) {
    val cameras by controller.cameras.collectAsState()
    val context = LocalContext.current.applicationContext
    val resources = LocalResources.current
    val services = remember(context) { AppServices.from(context) }
    var name by rememberSaveable { mutableStateOf("") }
    var removeMac by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var actionFailed by remember { mutableStateOf(false) }

    fun runAction(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        actionFailed = false
        services.scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Virtual camera panel action failed")
                actionFailed = true
            } finally {
                busy = false
            }
        }
    }

    SharedSettingsGroup(title = stringResource(R.string.debug_virtual_title)) {
        GlassTextField(
            value = name,
            onValueChange = { name = it },
            label = stringResource(R.string.debug_virtual_name),
            placeholder = stringResource(R.string.debug_virtual_name_hint),
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy,
        )
        CapsuleButton(
            text = stringResource(R.string.debug_virtual_add),
            enabled = !busy,
            onClick = {
                runAction {
                    controller.add(name) { index ->
                        resources.getString(R.string.debug_virtual_default_name, index)
                    }
                    name = ""
                }
            },
        )
        PanelCaption(stringResource(R.string.debug_virtual_location_hint))
        if (actionFailed) {
            StatusLine(stringResource(R.string.debug_virtual_action_failed), StatusTone.Error)
        }
        for (camera in cameras) {
            key(camera.mac) {
                VirtualCameraCard(
                    camera = camera,
                    enabled = !busy,
                    onToggleLink = {
                        runAction {
                            services.orchestrator
                            if (camera.canDisconnect) controller.disconnect(camera.mac)
                            else controller.connect(camera.mac)
                        }
                    },
                    onDrop = { runAction { controller.drop(camera.mac) } },
                    onRemove = { removeMac = camera.mac },
                    onLatency = { runAction { controller.set(camera.mac, it, null, null) } },
                    onBattery = { runAction { controller.set(camera.mac, null, it, null) } },
                    onPhotos = { runAction { controller.set(camera.mac, photos = it) } },
                    onFailure = { runAction { controller.set(camera.mac, null, null, it) } },
                )
            }
        }
    }

    val target = cameras.firstOrNull { it.mac == removeMac }
    if (target != null) {
        CapsuleDialog(
            onDismissRequest = { removeMac = null },
            title = stringResource(R.string.debug_virtual_remove_title),
            message = stringResource(R.string.debug_virtual_remove_message, target.name),
            destructive = true,
            dismiss = DialogAction(stringResource(R.string.debug_virtual_cancel), { removeMac = null }),
            confirm = DialogAction(stringResource(R.string.debug_virtual_remove), {
                removeMac = null
                runAction { removeVirtualCamera(context, services, controller, target) }
            }),
        )
    }
}

@Composable
private fun VirtualCameraCard(
    camera: VirtualCamera,
    enabled: Boolean,
    onToggleLink: () -> Unit,
    onDrop: () -> Unit,
    onRemove: () -> Unit,
    onLatency: (Int) -> Unit,
    onBattery: (Int) -> Unit,
    onPhotos: (PhotoLibrarySize) -> Unit,
    onFailure: (VirtualFailure) -> Unit,
) {
    GlassCard(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(camera.name, style = AlphaType.Heading, color = AlphaTheme.colors.textPrimary)
        PanelCaption(camera.mac)
        StatusLine(
            title = stringResource(camera.link.label),
            tone = when {
                camera.failure != null -> StatusTone.Error
                camera.link == VirtualLink.Connected -> StatusTone.Success
                camera.link == VirtualLink.Connecting -> StatusTone.Active
                else -> StatusTone.Neutral
            },
            supportingText = stringResource(R.string.debug_virtual_phase, stringResource(phaseLabel(camera.phase))),
        )
        camera.failure?.let {
            PanelCaption(stringResource(R.string.debug_virtual_last_error, stringResource(it.reason.label)))
        }
        val readiness = stringResource(
            if (camera.locationReady) R.string.debug_virtual_ready else R.string.debug_virtual_not_ready,
        )
        PanelCaption(stringResource(R.string.debug_virtual_location_status, readiness, camera.packets))
        val fix = camera.lastFix
        PanelCaption(
            if (fix == null) stringResource(R.string.debug_virtual_no_fix)
            else stringResource(R.string.debug_virtual_fix, fix.latitude, fix.longitude),
        )

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val linkAction = if (camera.canDisconnect) R.string.debug_virtual_disconnect else R.string.debug_virtual_connect
            CapsuleButton(stringResource(linkAction), onToggleLink, enabled = enabled)
            CapsuleButton(stringResource(R.string.debug_virtual_drop), onDrop, role = CapsuleRole.Secondary,
                enabled = enabled && camera.link == VirtualLink.Connected)
            CapsuleButton(stringResource(R.string.debug_virtual_remove), onRemove, role = CapsuleRole.DangerOutlined,
                enabled = enabled)
        }

        PresetControl(R.string.debug_virtual_latency, latencyPresets, camera.latencyMs, enabled, onLatency)
        PresetControl(R.string.debug_virtual_battery, batteryPresets, camera.battery, enabled, onBattery)
        PanelCaption(stringResource(R.string.debug_virtual_photos))
        GlassSegmented(
            options = listOf(
                stringResource(R.string.debug_virtual_photos_off),
                stringResource(R.string.debug_virtual_photos_small),
                stringResource(R.string.debug_virtual_photos_large),
            ),
            selectedIndex = camera.photos.ordinal,
            onSelect = { onPhotos(PhotoLibrarySize.entries[it]) },
            height = 54.dp,
            enabled = enabled,
        )
        FailureControl(camera.failureMode, enabled, onFailure)
    }
}

@Composable
private fun PresetControl(label: Int, presets: List<Int>, current: Int, enabled: Boolean, onSelect: (Int) -> Unit) {
    // Keep values set via adb visible and selected even when they fall between the panel presets.
    val options = presetOptions(presets, current)
    PanelCaption(stringResource(label, current))
    GlassSegmented(
        options = options.map(Int::toString),
        selectedIndex = options.indexOf(current),
        onSelect = { onSelect(options[it]) },
        height = 54.dp,
        enabled = enabled,
    )
}

@Composable
private fun FailureControl(current: VirtualFailure, enabled: Boolean, onSelect: (VirtualFailure) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val anchor = rememberGlassAnchor()
    val title = stringResource(R.string.debug_virtual_failure_mode, stringResource(current.label))
    CapsuleButton(
        text = title,
        onClick = { expanded = true },
        role = CapsuleRole.Secondary,
        enabled = enabled,
        modifier = Modifier.glassAnchor(anchor),
    )
    GlassMenu(
        expanded = expanded,
        onDismissRequest = { expanded = false },
        anchor = anchor,
        paneTitle = title,
        items = VirtualFailure.entries.map { mode ->
            GlassMenuItem(stringResource(mode.label), { onSelect(mode) }, selected = mode == current)
        },
    )
}

@Composable
private fun PanelCaption(text: String) {
    Text(text, style = AlphaType.Caption, color = AlphaTheme.colors.textSecondary)
}
