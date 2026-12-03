package com.sasch.cameragps.sharednew.ui.device

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.arrow_back_24px
import cameragps.sharednew.generated.resources.back
import cameragps.sharednew.generated.resources.device_info_firmware
import cameragps.sharednew.generated.resources.device_info_title
import cameragps.sharednew.generated.resources.info_24px
import com.sasch.cameragps.sharednew.ui.components.glass.GlassIconButton
import com.sasch.cameragps.sharednew.ui.components.glass.GlassTopBar
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

internal fun deviceDetailSubtitle(
    model: String?,
    firmware: String?,
    bluetoothName: String,
    title: String,
    firmwareLabel: String,
): String? {
    val identity = listOfNotNull(
        model?.takeIf { it.isNotBlank() },
        firmware?.takeIf { it.isNotBlank() }?.let { "${firmwareLabel} $it" },
    )
    return if (identity.isNotEmpty()) identity.joinToString(" · ")
    else bluetoothName.takeIf { it.isNotBlank() && it != title }
}

@Composable
fun DeviceDetailTopBar(
    title: String,
    bluetoothName: String,
    model: String?,
    firmware: String?,
    scrolled: Boolean = false,
    onBack: () -> Unit,
    onInfo: () -> Unit,
    titleModifier: Modifier = Modifier,
    collapsedState: State<Boolean>? = null,
) {
    GlassTopBar(
        title = title,
        subtitle = deviceDetailSubtitle(
            model, firmware, bluetoothName, title, stringResource(Res.string.device_info_firmware),
        ),
        titleModifier = titleModifier,
        collapsedState = collapsedState ?: rememberUpdatedState(scrolled),
        navigationIcon = {
            GlassIconButton(
                icon = painterResource(Res.drawable.arrow_back_24px),
                contentDescription = stringResource(Res.string.back),
                onClick = onBack,
            )
        },
        actions = {
            GlassIconButton(
                icon = painterResource(Res.drawable.info_24px),
                contentDescription = stringResource(Res.string.device_info_title),
                onClick = onInfo,
            )
        },
    )
}
