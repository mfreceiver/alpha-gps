package com.saschl.cameragps.ui.settings

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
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
import com.sasch.cameragps.sharednew.ui.components.motion.LocalSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.settings.SharedLanguageSettingsCard
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsColumn
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsGroup
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsNavRow
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsScreen
import com.sasch.cameragps.sharednew.whatsnew.WhatsNewSettingsRow
import com.sasch.cameragps.sharednew.whatsnew.WhatsNewState
import com.saschl.cameragps.debug.DebugHooks
import com.saschl.cameragps.ui.nav.AlphaNavDisplay
import com.saschl.cameragps.ui.nav.captureNavigationTitleOnBack
import com.saschl.cameragps.ui.nav.settingsEdgeSpec
import com.saschl.cameragps.ui.nav.flight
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
    val titleHost = LocalSceneTransitionHost.current

    fun navigateBack(expected: NavKey? = null) {
        val current = settingsBackStack.last()
        if (expected != null && current != expected) return
        if (settingsBackStack.lastIndex > 0) {
            settingsEdgeSpec(current, settingsBackStack[settingsBackStack.lastIndex - 1]).flight?.let {
                titleHost?.captureNavigationTitleOnBack(it.key, it.fallback)
            }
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
                    CompositionLocalProvider(LocalSettingsSectionSceneKey provides sectionFlight(SettingsDestination.EventSounds).key) {
                        EventSoundsScreen(onBackClick = { navigateBack(destination) })
                    }
                }
            }

            SettingsDestination.BatteryOptimization -> {
                NavEntry(SettingsDestination.BatteryOptimization) {
                    BatteryOptimizationSettingsScreen(onBackClick = { navigateBack(destination) })
                }
            }

            SettingsDestination.BackgroundConditions -> {
                NavEntry(SettingsDestination.BackgroundConditions) {
                    CompositionLocalProvider(LocalSettingsSectionSceneKey provides sectionFlight(SettingsDestination.BackgroundConditions).key) {
                        BackgroundConditionsScreen(onBackClick = { navigateBack(destination) })
                    }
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
        val columnTop = remember { mutableFloatStateOf(0f) }
        val barHeight = with(LocalDensity.current) { paddingValues.calculateTopPadding().toPx() }
        val sceneTitleMinTop = { columnTop.floatValue + barHeight }
        SharedSettingsColumn(
            modifier = Modifier.fillMaxSize().onGloballyPositioned { columnTop.floatValue = it.positionInRoot().y },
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
                val soundsFlight = sectionFlight(SettingsDestination.EventSounds)
                SharedSettingsNavRow(
                    title = stringResource(Res.string.event_sounds_title),
                    description = stringResource(Res.string.event_sounds_open_section_description),
                    onClick = { onOpenDestination(SettingsDestination.EventSounds) },
                    sceneKey = soundsFlight.key,
                    sceneFallback = soundsFlight.fallback,
                    sceneTitleMinTop = sceneTitleMinTop,
                )
                val batteryFlight = sectionFlight(SettingsDestination.BatteryOptimization)
                SharedSettingsNavRow(
                    title = stringResource(Res.string.battery_optimization_settings_title),
                    onClick = { onOpenDestination(SettingsDestination.BatteryOptimization) },
                    sceneKey = batteryFlight.key,
                    sceneFallback = batteryFlight.fallback,
                    sceneTitleMinTop = sceneTitleMinTop,
                )
                val backgroundFlight = sectionFlight(SettingsDestination.BackgroundConditions)
                SharedSettingsNavRow(
                    title = stringResource(Res.string.bg_conditions_title),
                    description = stringResource(Res.string.bg_conditions_desc),
                    onClick = { onOpenDestination(SettingsDestination.BackgroundConditions) },
                    sceneKey = backgroundFlight.key,
                    sceneFallback = backgroundFlight.fallback,
                    sceneTitleMinTop = sceneTitleMinTop,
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
    SettingsSectionScreen(
        title = stringResource(Res.string.battery_optimization_settings_title),
        onBackClick = onBackClick,
        sceneKey = sectionFlight(SettingsDestination.BatteryOptimization).key,
    ) {
        BatteryOptimizationCard()
    }
}


private fun sectionFlight(section: SettingsDestination.Section) =
    checkNotNull(settingsEdgeSpec(SettingsDestination.Overview, section).flight)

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
