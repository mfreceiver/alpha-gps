package com.saschl.cameragps.ui.settings

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.a1_settings_help_desc
import cameragps.sharednew.generated.resources.a1_settings_help_title
import cameragps.sharednew.generated.resources.a1_settings_logs_desc
import cameragps.sharednew.generated.resources.a1_settings_logs_title
import cameragps.sharednew.generated.resources.battery_optimization_settings_title
import cameragps.sharednew.generated.resources.bg_conditions_desc
import cameragps.sharednew.generated.resources.bg_conditions_title
import cameragps.sharednew.generated.resources.event_sounds_open_section_description
import cameragps.sharednew.generated.resources.event_sounds_title
import cameragps.sharednew.generated.resources.m9_photo_transfer_title
import cameragps.sharednew.generated.resources.r_settings_group_background
import cameragps.sharednew.generated.resources.r_settings_group_general
import cameragps.sharednew.generated.resources.r_settings_group_help
import cameragps.sharednew.generated.resources.settings
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHost
import com.sasch.cameragps.sharednew.ui.components.glass.rememberGlassSnackbarHostState
import com.sasch.cameragps.sharednew.ui.components.glass.isScrolledUnderTopBar
import com.sasch.cameragps.sharednew.ui.settings.SharedLanguageSettingsCard
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsColumn
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsGroup
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsNavRow
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsScreen
import com.sasch.cameragps.sharednew.whatsnew.WhatsNewSettingsRow
import com.sasch.cameragps.sharednew.whatsnew.WhatsNewState
import com.saschl.cameragps.ui.nav.AlphaNavDisplay
import kotlinx.serialization.Serializable
import org.jetbrains.compose.resources.stringResource

@Composable
fun SettingsScreen(
    whatsNew: WhatsNewState,
    onBackClick: () -> Unit,
    onHelpClick: () -> Unit = {},
    onLogsClick: () -> Unit = {},
) {
    val settingsBackStack = rememberNavBackStack(SettingsDestination.Overview)

    fun navigateBack() {
        if (settingsBackStack.lastIndex > 0) {
            settingsBackStack.removeAt(settingsBackStack.lastIndex)
        } else {
            onBackClick()
        }
    }

    AlphaNavDisplay(
        backStack = settingsBackStack,
        onBack = { navigateBack() },
        instantWhen = { from, to ->
            from == SettingsDestination.BackgroundConditions || to == SettingsDestination.BackgroundConditions
        },
    ) { destination ->
        when (destination) {
            SettingsDestination.Overview -> {
                NavEntry(SettingsDestination.Overview) {
                    SettingsOverviewScreen(
                        whatsNew = whatsNew,
                        onBackClick = { navigateBack() },
                        onHelpClick = onHelpClick,
                        onLogsClick = onLogsClick,
                        onOpenDestination = { nextDestination ->
                            settingsBackStack.add(nextDestination)
                        }
                    )
                }
            }

            SettingsDestination.EventSounds -> {
                NavEntry(SettingsDestination.EventSounds) {
                    EventSoundsScreen(onBackClick = { navigateBack() })
                }
            }

            SettingsDestination.BatteryOptimization -> {
                NavEntry(SettingsDestination.BatteryOptimization) {
                    BatteryOptimizationSettingsScreen(onBackClick = { navigateBack() })
                }
            }

            SettingsDestination.BackgroundConditions -> {
                NavEntry(SettingsDestination.BackgroundConditions) {
                    BackgroundConditionsScreen(onBackClick = { navigateBack() })
                }
            }

            else -> {
                NavEntry(destination) {}
            }
        }
    }
}

@Composable
private fun SettingsOverviewScreen(
    whatsNew: WhatsNewState,
    onBackClick: () -> Unit,
    onHelpClick: () -> Unit,
    onLogsClick: () -> Unit,
    onOpenDestination: (SettingsDestination) -> Unit,
) {
    val scrollState = rememberScrollState()
    SharedSettingsScreen(
        title = stringResource(Res.string.settings),
        onBackClick = onBackClick,
        scrolled = scrollState.isScrolledUnderTopBar,
    ) { paddingValues ->
        // In-page confirmation of "reset welcome" (no system Toast window).
        val snackbar = rememberGlassSnackbarHostState()
        GlassSnackbarHost(snackbar)
        SharedSettingsColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = paddingValues,
            state = scrollState,
        ) {
            SharedSettingsGroup(title = stringResource(Res.string.r_settings_group_general)) {
                AppEnabledRow()
                SharedLanguageSettingsCard()
                HapticsRow()
                DynamicBackgroundRow()
                ResetWelcomeButton(snackbar)
            }
            SharedSettingsGroup(title = stringResource(Res.string.m9_photo_transfer_title)) {
                DownloadFormatSettingsRows()
            }
            SharedSettingsGroup(title = stringResource(Res.string.r_settings_group_background)) {
                SharedSettingsNavRow(
                    title = stringResource(Res.string.event_sounds_title),
                    description = stringResource(Res.string.event_sounds_open_section_description),
                    onClick = { onOpenDestination(SettingsDestination.EventSounds) }
                )
                SharedSettingsNavRow(
                    title = stringResource(Res.string.battery_optimization_settings_title),
                    onClick = { onOpenDestination(SettingsDestination.BatteryOptimization) }
                )
                SharedSettingsNavRow(
                    title = stringResource(Res.string.bg_conditions_title),
                    description = stringResource(Res.string.bg_conditions_desc),
                    onClick = { onOpenDestination(SettingsDestination.BackgroundConditions) }
                )
                AutoStartAfterRebootRow()
            }
            // Help, the activity log (with its log level) and the release notes.
            SharedSettingsGroup(title = stringResource(Res.string.r_settings_group_help)) {
                SharedSettingsNavRow(
                    title = stringResource(Res.string.a1_settings_help_title),
                    description = stringResource(Res.string.a1_settings_help_desc),
                    onClick = onHelpClick
                )
                SharedSettingsNavRow(
                    title = stringResource(Res.string.a1_settings_logs_title),
                    description = stringResource(Res.string.a1_settings_logs_desc),
                    onClick = onLogsClick
                )
                WhatsNewSettingsRow(whatsNew)
            }
        }
    }
}

@Composable
private fun BatteryOptimizationSettingsScreen(onBackClick: () -> Unit) {
    SettingsSectionScreen(
        title = stringResource(Res.string.battery_optimization_settings_title),
        onBackClick = onBackClick
    ) {
        BatteryOptimizationCard()
    }
}


private sealed interface SettingsDestination : NavKey {
    @Serializable
    data object Overview : SettingsDestination

    @Serializable
    data object EventSounds : SettingsDestination

    @Serializable
    data object BatteryOptimization : SettingsDestination

    @Serializable
    data object BackgroundConditions : SettingsDestination

    @Serializable
    data object Language : SettingsDestination

}
