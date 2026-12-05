package com.sasch.cameragps.sharednew.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.battery_optimization_open_app_settings
import cameragps.sharednew.generated.resources.battery_optimization_open_autostart
import cameragps.sharednew.generated.resources.battery_optimization_open_settings
import cameragps.sharednew.generated.resources.battery_optimization_settings_description
import cameragps.sharednew.generated.resources.battery_optimization_settings_title
import cameragps.sharednew.generated.resources.learn_more
import cameragps.sharednew.generated.resources.show_less
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleButton
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.components.motion.MotionEnter
import com.sasch.cameragps.sharednew.ui.components.motion.motionReplacement
import com.sasch.cameragps.sharednew.ui.components.motion.motionTextReveal
import com.sasch.cameragps.sharednew.ui.components.motion.rememberCompositionSettled
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import org.jetbrains.compose.resources.stringResource

@Composable
fun SharedBatteryOptimizationCard(
    shortDescription: AnnotatedString,
    expandIcon: @Composable (expanded: Boolean) -> Painter,
    onOpenOptimizationSettings: () -> Unit,
    onOpenAutostart: (() -> Unit)?,
    onOpenAppSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val settled = rememberCompositionSettled()
    SharedSettingsCard(
        title = stringResource(Res.string.battery_optimization_settings_title),
        modifier = modifier,
    ) {
        Text(shortDescription, style = AlphaType.Body, color = AlphaTheme.colors.textSecondary)
        Row(
            modifier = Modifier.fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button) { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = expandIcon(expanded),
                contentDescription = null,
                tint = AlphaTheme.colors.accent,
                modifier = Modifier.size(20.dp).motionReplacement(expanded),
            )
            Text(
                text = stringResource(if (expanded) Res.string.show_less else Res.string.learn_more),
                style = AlphaType.Label,
                color = AlphaTheme.colors.accent,
                modifier = Modifier.padding(start = 4.dp).motionReplacement(expanded),
            )
        }

        if (expanded) {
            Text(
                text = stringResource(Res.string.battery_optimization_settings_description),
                style = AlphaType.Body,
                color = AlphaTheme.colors.textSecondary,
                modifier = Modifier.padding(top = 8.dp).motionTextReveal(settled),
            )
        }

        CapsuleButton(
            text = stringResource(Res.string.battery_optimization_open_settings),
            onClick = onOpenOptimizationSettings,
            role = CapsuleRole.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )

        if (onOpenAutostart != null) {
            MotionEnter(settled, Modifier.fillMaxWidth()) {
                CapsuleButton(
                    text = stringResource(Res.string.battery_optimization_open_autostart),
                    onClick = onOpenAutostart,
                    role = CapsuleRole.Secondary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        CapsuleButton(
            text = stringResource(Res.string.battery_optimization_open_app_settings),
            onClick = onOpenAppSettings,
            role = CapsuleRole.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
