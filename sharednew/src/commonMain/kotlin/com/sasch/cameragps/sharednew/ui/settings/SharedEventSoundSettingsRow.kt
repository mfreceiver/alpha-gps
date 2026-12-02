package com.sasch.cameragps.sharednew.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.event_sounds_choose_sound
import cameragps.sharednew.generated.resources.keyboard_arrow_right_24px
import com.sasch.cameragps.sharednew.ui.components.motion.MotionEnter
import com.sasch.cameragps.sharednew.ui.components.motion.rememberCompositionSettled
import com.sasch.cameragps.sharednew.ui.theme.AlphaDimens
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun SharedEventSoundSettingsRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    controlsEnabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onClick: () -> Unit,
) {
    val settled = rememberCompositionSettled()
    SharedToggleRow(
        title = title,
        description = subtitle,
        checked = checked,
        enabled = controlsEnabled,
        onCheckedChange = onCheckedChange,
    )

    if (controlsEnabled && checked) {
        MotionEnter(settled, Modifier.fillMaxWidth()) {
            SharedSoundSettingsActionRow(
                title = stringResource(Res.string.event_sounds_choose_sound),
                onClick = onClick,
            )
        }
    }
}

@Composable
fun SharedSoundSettingsActionRow(
    title: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = AlphaDimens.minTouchTarget)
            .clickable(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = AlphaType.Label,
            color = AlphaTheme.colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        Icon(
            painter = painterResource(Res.drawable.keyboard_arrow_right_24px),
            contentDescription = null,
            tint = AlphaTheme.colors.textSecondary,
        )
    }
}
