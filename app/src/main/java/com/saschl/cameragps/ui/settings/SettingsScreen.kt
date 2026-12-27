package com.saschl.cameragps.ui.settings

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import cameragps.sharednew.generated.resources.history_title
import cameragps.sharednew.generated.resources.history_description
import cameragps.sharednew.generated.resources.history_clear
import cameragps.sharednew.generated.resources.history_clear_description
import cameragps.sharednew.generated.resources.history_error
import cameragps.sharednew.generated.resources.history_cleared
import com.sasch.cameragps.sharednew.ui.components.glass.rememberGlassSnackbarHostState
import com.sasch.cameragps.sharednew.ui.components.glass.isScrolledUnderTopBar
import com.sasch.cameragps.sharednew.ui.settings.SharedLanguageSettingsCard
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsColumn
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsGroup
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsNavRow
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsScreen
import com.sasch.cameragps.sharednew.ui.settings.SharedToggleRow
import com.sasch.cameragps.sharednew.remote.wifi.DownloadHistoryControl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.sasch.cameragps.sharednew.whatsnew.WhatsNewSettingsRow
import com.sasch.cameragps.sharednew.whatsnew.WhatsNewState
import com.saschl.cameragps.DebugHooks
import com.saschl.cameragps.ui.nav.AlphaNavDisplay
import com.saschl.cameragps.ui.nav.settingsEdgeSpec
import kotlinx.serialization.Serializable
import org.jetbrains.compose.resources.stringResource

@Composable
fun SettingsScreen(
    whatsNew: WhatsNewState,
    downloadHistory: DownloadHistoryControl,
    onBackClick: () -> Unit,
    onHelpClick: () -> Unit = {},
    onLogsClick: () -> Unit = {},
) {
    val settingsBackStack = rememberNavBackStack(SettingsDestination.Overview)

    fun navigateBack(expected: NavKey? = null) {
        val current = settingsBackStack.last()
        if (expected != null && current != expected) return
        if (settingsBackStack.lastIndex > 0) {
            settingsBackStack.removeAt(settingsBackStack.lastIndex)
        } else {
            onBackClick()
        }
    }

    // Same as the help stack: a key outside the hierarchy above fails with its type instead of
    // opening a blank page.
    AlphaNavDisplay(
        backStack = settingsBackStack,
        onBack = { navigateBack() },
        edgeSpec = ::settingsEdgeSpec,
    ) { destination ->
        when (destination) {
            SettingsDestination.Overview -> {
                NavEntry(SettingsDestination.Overview) {
                    SettingsOverviewScreen(
                        whatsNew = whatsNew,
                        downloadHistory = downloadHistory,
                        onBackClick = { navigateBack(SettingsDestination.Overview) },
                        onHelpClick = onHelpClick,
                        onLogsClick = onLogsClick,
                        onOpenDestination = { nextDestination ->
                            if (settingsBackStack.last() == SettingsDestination.Overview) {
                                settingsBackStack.add(nextDestination)
                            }
                        }
                    )
                }
            }

            SettingsDestination.EventSounds -> {
                NavEntry(SettingsDestination.EventSounds) {
                    EventSoundsScreen(onBackClick = { navigateBack(destination) })
                }
            }

            SettingsDestination.BatteryOptimization -> {
                NavEntry(SettingsDestination.BatteryOptimization) {
                    BatteryOptimizationSettingsScreen(onBackClick = { navigateBack(destination) })
                }
            }

            SettingsDestination.BackgroundConditions -> {
                NavEntry(SettingsDestination.BackgroundConditions) {
                    BackgroundConditionsScreen(onBackClick = { navigateBack(destination) })
                }
            }

            else -> throw IllegalStateException(
                "No settings page for ${destination::class.qualifiedName}"
            )
        }
    }
}

@Composable
private fun SettingsOverviewScreen(
    whatsNew: WhatsNewState,
    downloadHistory: DownloadHistoryControl,
    onBackClick: () -> Unit,
    onHelpClick: () -> Unit,
    onLogsClick: () -> Unit,
    onOpenDestination: (SettingsDestination) -> Unit,
) {
    val scrollState = rememberScrollState()
    val snackbar = rememberGlassSnackbarHostState()
    SharedSettingsScreen(
        title = stringResource(Res.string.settings),
        onBackClick = onBackClick,
        scrolled = scrollState.isScrolledUnderTopBar,
        snackbar = snackbar,
    ) { paddingValues ->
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
                PreciseLocationOnlyRow()
                ResetWelcomeButton(snackbar)
            }
            SharedSettingsGroup(title = stringResource(Res.string.m9_photo_transfer_title)) {
                DownloadFormatSettingsRows()
                val historyEnabled by downloadHistory.enabled.collectAsState()
                var historyBusy by remember { mutableStateOf(false) }
                val scope = rememberCoroutineScope()
                val error = stringResource(Res.string.history_error)
                val cleared = stringResource(Res.string.history_cleared)
                SharedToggleRow(
                    title = stringResource(Res.string.history_title),
                    description = stringResource(Res.string.history_description),
                    checked = historyEnabled,
                    enabled = !historyBusy,
                    onCheckedChange = { enabled ->
                        historyBusy = true
                        scope.launch {
                            try { downloadHistory.setEnabled(enabled) }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { snackbar.show(error) }
                            finally { historyBusy = false }
                        }
                    },
                )
                SharedSettingsNavRow(
                    title = stringResource(Res.string.history_clear),
                    description = stringResource(Res.string.history_clear_description),
                    onClick = {
                        if (!historyBusy) {
                            historyBusy = true
                            scope.launch {
                                try { downloadHistory.clear(); snackbar.show(cleared) }
                                catch (e: CancellationException) { throw e }
                                catch (_: Exception) { snackbar.show(error) }
                                finally { historyBusy = false }
                            }
                        }
                    },
                )
            }
            SharedSettingsGroup(title = stringResource(Res.string.r_settings_group_background)) {
                SharedSettingsNavRow(
                    title = stringResource(Res.string.event_sounds_title),
                    description = stringResource(Res.string.event_sounds_open_section_description),
                    onClick = { onOpenDestination(SettingsDestination.EventSounds) },
                )
                SharedSettingsNavRow(
                    title = stringResource(Res.string.battery_optimization_settings_title),
                    onClick = { onOpenDestination(SettingsDestination.BatteryOptimization) },
                )
                SharedSettingsNavRow(
                    title = stringResource(Res.string.bg_conditions_title),
                    description = stringResource(Res.string.bg_conditions_desc),
                    onClick = { onOpenDestination(SettingsDestination.BackgroundConditions) },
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
            DebugHooks.overrides?.settingsGroup?.invoke()
        }
    }
}

@Composable
private fun BatteryOptimizationSettingsScreen(onBackClick: () -> Unit) {
    val snackbar = rememberGlassSnackbarHostState()
    SettingsSectionScreen(
        title = stringResource(Res.string.battery_optimization_settings_title),
        onBackClick = onBackClick,
        snackbar = snackbar,
    ) {
        BatteryOptimizationCard(snackbar)
    }
}

internal sealed interface SettingsDestination : NavKey {
    @Serializable
    data object Overview : SettingsDestination

    sealed interface Section : SettingsDestination {
        val id: String
    }

    @Serializable
    data object EventSounds : Section {
        override val id: String get() = "event_sounds"
    }

    @Serializable
    data object BatteryOptimization : Section {
        override val id: String get() = "battery_optimization"
    }

    @Serializable
    data object BackgroundConditions : Section {
        override val id: String get() = "background_conditions"
    }
}
