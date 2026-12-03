package com.saschl.cameragps.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.event_sounds_camera_connected
import cameragps.sharednew.generated.resources.event_sounds_camera_disconnected
import cameragps.sharednew.generated.resources.event_sounds_description
import cameragps.sharednew.generated.resources.event_sounds_enable_all
import cameragps.sharednew.generated.resources.event_sounds_location_acquired
import cameragps.sharednew.generated.resources.event_sounds_location_invalid
import com.sasch.cameragps.sharednew.ui.components.glass.GlassCard
import com.sasch.cameragps.sharednew.ui.components.motion.HostedPageEnter
import com.sasch.cameragps.sharednew.ui.components.motion.rememberHostedPageSettled
import com.sasch.cameragps.sharednew.ui.settings.SharedToggleRow
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.saschl.cameragps.service.TransmissionSoundEvent
import com.saschl.cameragps.utils.PreferencesManager
import org.jetbrains.compose.resources.stringResource

/**
 * Alert tones (v0.15.0): one master switch, and while it is on the per-event switches. An event
 * that is on plays the built-in tone and one that is off stays silent; there is no sound to pick.
 */
@Composable
internal fun EventSoundsSettingsCard() {
    val context = LocalContext.current

    val events = listOf(
        TransmissionSoundEvent.LOCATION_ACQUIRED to stringResource(Res.string.event_sounds_location_acquired),
        TransmissionSoundEvent.LOCATION_INVALID to stringResource(Res.string.event_sounds_location_invalid),
        TransmissionSoundEvent.CAMERA_CONNECTED to stringResource(Res.string.event_sounds_camera_connected),
        TransmissionSoundEvent.CAMERA_DISCONNECTED to stringResource(Res.string.event_sounds_camera_disconnected),
    )

    var enabled by remember {
        mutableStateOf(PreferencesManager.isTransmissionEventSoundsEnabled(context))
    }

    val eventEnabledStates = remember {
        mutableStateMapOf<TransmissionSoundEvent, Boolean>().apply {
            events.forEach { (event, _) ->
                this[event] = PreferencesManager.isTransmissionEventEnabled(context, event)
            }
        }
    }

    val settled = rememberHostedPageSettled()

    Column {
        Text(
            text = stringResource(Res.string.event_sounds_description),
            style = AlphaType.Body,
            color = AlphaTheme.colors.textSecondary,
            modifier = Modifier.padding(bottom = 12.dp)
        )

        SettingsListGroup {
            SharedToggleRow(
                title = stringResource(Res.string.event_sounds_enable_all),
                checked = enabled,
                onCheckedChange = { value ->
                    enabled = value
                    PreferencesManager.setTransmissionEventSoundsEnabled(context, value)
                }
            )
        }

        // The event switches are only composed while the tones are on; switching off takes the whole
        // group away at once instead of leaving four disabled rows on the page.
        if (enabled) {
            HostedPageEnter(settled, Modifier.fillMaxWidth()) {
                SettingsListGroup {
                    events.forEach { (event, title) ->
                        SharedToggleRow(
                            title = title,
                            checked = eventEnabledStates[event] == true,
                            onCheckedChange = { value ->
                                eventEnabledStates[event] = value
                                PreferencesManager.setTransmissionEventEnabled(context, event, value)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsListGroup(content: @Composable ColumnScope.() -> Unit) {
    GlassCard(modifier = Modifier.fillMaxWidth(), content = content)
}
