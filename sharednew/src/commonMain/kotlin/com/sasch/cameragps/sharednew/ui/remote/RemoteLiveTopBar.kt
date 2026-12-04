package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.arrow_back_24px
import cameragps.sharednew.generated.resources.back
import cameragps.sharednew.generated.resources.m2_battery_24px
import cameragps.sharednew.generated.resources.m2_photo_library_24px
import cameragps.sharednew.generated.resources.remote_mode_wifi_title
import cameragps.sharednew.generated.resources.remote_params_more_cd
import cameragps.sharednew.generated.resources.remote_status_remaining_shots
import cameragps.sharednew.generated.resources.review_viewfinder_battery
import cameragps.sharednew.generated.resources.settings_24px
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.ui.components.glass.GlassAnchorState
import com.sasch.cameragps.sharednew.ui.components.glass.GlassFloatingBar
import com.sasch.cameragps.sharednew.ui.components.glass.GlassIconButton
import com.sasch.cameragps.sharednew.ui.components.glass.GlassTopBar
import com.sasch.cameragps.sharednew.ui.components.glass.glassAnchor
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun RemoteLiveTopBar(
    state: WifiRemoteState,
    onBack: () -> Unit,
    onOpenMore: () -> Unit,
    moreAnchor: GlassAnchorState,
    modifier: Modifier,
) {
    val battery = state.cameraProperties.batteryPercent
    val shots = state.cameraProperties.remainingShots
    val fallbackTitle = stringResource(Res.string.remote_mode_wifi_title)
    val title = state.cameraName.ifBlank { fallbackTitle }
    val status: (@Composable () -> Unit)? = if (battery != null || shots != null) {
        { RemoteViewerTelemetry(battery = battery, shots = shots) }
    } else {
        null
    }
    GlassTopBar(
        title = title,
        modifier = modifier,
        navigationIcon = {
            GlassIconButton(
                icon = painterResource(Res.drawable.arrow_back_24px),
                contentDescription = stringResource(Res.string.back),
                onClick = onBack,
                container = GlassLevel.Viewer,
            )
        },
        actions = {
            GlassIconButton(
                icon = painterResource(Res.drawable.settings_24px),
                contentDescription = stringResource(Res.string.remote_params_more_cd),
                onClick = onOpenMore,
                modifier = Modifier.glassAnchor(moreAnchor),
                container = GlassLevel.Viewer,
            )
        },
        // The viewer shell already applies the safe area once for camera, shutter and controls.
        windowInsets = WindowInsets(0, 0, 0, 0),
        viewer = true,
        viewerStatus = status,
    )
}

@Composable
private fun RemoteViewerTelemetry(battery: Int?, shots: Int?) {
    val colors = AlphaTheme.colors
    // The merged utterance is pinned by RemoteLiveViewComposeTest; the visible battery label
    // spells the percentage out for sighted users while TalkBack keeps the short form.
    val batteryDescription = battery?.let { "$it%" }
    val shotsDescription = shots?.let {
        stringResource(Res.string.remote_status_remaining_shots, it)
    }
    val description = listOfNotNull(batteryDescription, shotsDescription).joinToString(", ")
    GlassFloatingBar(
        level = GlassLevel.Viewer,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.semantics(mergeDescendants = true) {
            contentDescription = description
        },
    ) {
        if (battery != null) {
            val warning = battery <= 15
            Row(
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    painter = painterResource(Res.drawable.m2_battery_24px),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    colorFilter = ColorFilter.tint(
                        if (warning) colors.onPhotoWarning else colors.onPhotoSecondary,
                    ),
                )
                Text(
                    text = stringResource(Res.string.review_viewfinder_battery, battery),
                    style = AlphaType.Caption,
                    color = if (warning) colors.onPhotoWarning else colors.onPhoto,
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
