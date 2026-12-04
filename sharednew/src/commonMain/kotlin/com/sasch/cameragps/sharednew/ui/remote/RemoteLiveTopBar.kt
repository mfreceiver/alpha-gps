package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.arrow_back_24px
import cameragps.sharednew.generated.resources.back
import cameragps.sharednew.generated.resources.m2_battery_24px
import cameragps.sharednew.generated.resources.m2_photo_library_24px
import cameragps.sharednew.generated.resources.remote_params_more_cd
import cameragps.sharednew.generated.resources.remote_status_remaining_shots
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.settings_24px
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.ui.components.glass.glassAnchor
import com.sasch.cameragps.sharednew.ui.components.glass.GlassAnchorState
import com.sasch.cameragps.sharednew.ui.components.glass.GlassFloatingBar
import com.sasch.cameragps.sharednew.ui.components.glass.GlassIconButton
import com.sasch.cameragps.sharednew.ui.components.motion.MotionEnter
import com.sasch.cameragps.sharednew.ui.components.motion.rememberCompositionSettled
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
