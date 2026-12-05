package com.saschl.cameragps

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Bundle
import android.os.PowerManager
import android.view.HapticFeedbackConstants
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import com.sasch.cameragps.sharednew.ui.components.feedback.AlphaHaptics
import com.sasch.cameragps.sharednew.ui.components.feedback.HapticCue
import com.sasch.cameragps.sharednew.ui.components.feedback.LocalAlphaHaptics
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.motion.LocalSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.glass.glassContentSource
import com.sasch.cameragps.sharednew.ui.components.motion.BindBackdropFrameMetrics
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideBackdropMotion
import com.sasch.cameragps.sharednew.ui.logs.SharedLogViewerScreen
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.whatsnew.WhatsNewDialog
import com.sasch.cameragps.sharednew.whatsnew.rememberWhatsNewState
import com.saschl.cameragps.service.LocationSenderService
import com.saschl.cameragps.service.coordinator.DeviceConnectionSource
import com.saschl.cameragps.ui.device.startLocationForeground
import com.saschl.cameragps.ui.EnhancedLocationPermissionBox
import com.saschl.cameragps.ui.HelpScreen
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import com.saschl.cameragps.ui.TroubleshootingScreen
import com.saschl.cameragps.ui.WelcomeScreen
import com.saschl.cameragps.ui.device.CameraDeviceManager
import com.saschl.cameragps.ui.settings.BackgroundConditionsScreen
import com.saschl.cameragps.ui.nav.AlphaNavDisplay
import com.saschl.cameragps.ui.nav.captureNavigationTitleOnBack
import com.saschl.cameragps.ui.nav.rootEdgeSpec
import com.saschl.cameragps.ui.nav.flight
import com.saschl.cameragps.ui.nav.RootNavigationBackHandler
import com.saschl.cameragps.ui.settings.SettingsScreen
import com.sasch.cameragps.sharednew.ui.device.LocalOpenBackgroundConditions
import com.saschl.cameragps.service.FileTree
import com.saschl.cameragps.utils.PreferencesManager
import com.saschl.cameragps.utils.logging.AndroidLogFormatter
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import timber.log.Timber

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Restamp the activity before an old owner can deliver a late exit callback.
        AppServices.from(this).beginAppSession(this)

        val app = application as CameraGpsApplication
        var contentInstalled = false
        splash.setKeepOnScreenCondition { !contentInstalled }
        lifecycleScope.launch {
            app.preferencesLoaded.join()
            setContent {
                val activityState by lifecycle.currentStateFlow.collectAsState()
                ProvideAlphaMotion(visible = activityState.isAtLeast(Lifecycle.State.STARTED), platformScale = 1f) {
                    CameraGpsTheme {
                        val services = AppServices.from(LocalContext.current)
                        ProvideBackdropMotion(services.backdropClock) {
                            BindBackdropSignals(services)
                            val photoTransferAddress = rememberSaveable { mutableStateOf<String?>(null) }
                            // Routes opt into the shared content source. The photo grid and camera body
                            // sit outside every content source while keeping this backdrop and overlay host.
                            GlassBackground(contentIsBackdropSource = false) {
                                AppContent(photoTransferAddress)
                            }
                            val frameSource = remember(window) { BackdropWindowMetrics(window) }
                            BindBackdropFrameMetrics(services.backdropPerformance, frameSource)
                        }
                    }
                }
            }
            contentInstalled = true
        }
    }

    @Composable
    private fun BindBackdropSignals(services: AppServices) {
        val clock = services.backdropClock
        val windowInfo = LocalWindowInfo.current
        LaunchedEffect(services, windowInfo) {
            snapshotFlow { windowInfo.isWindowFocused }.collect { focused ->
                if (services.isCurrentActivity(this@MainActivity)) clock.setFocused(focused)
            }
        }

        DisposableEffect(services, windowInfo) {
            val context = applicationContext
            val processLifecycle = ProcessLifecycleOwner.get().lifecycle
            val activityLifecycle = lifecycle
            val powerManager = context.getSystemService<PowerManager>()
            val preferences = PreferencesManager.getPreferences(context)

            fun syncForeground() {
                if (services.isCurrentActivity(this@MainActivity)) {
                    clock.setForeground(
                        processLifecycle.currentState == Lifecycle.State.RESUMED &&
                            activityLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
                    )
                }
            }

            fun syncPowerSaver() {
                if (services.isCurrentActivity(this@MainActivity)) {
                    clock.allow("power_saver", powerManager?.isPowerSaveMode != true)
                }
            }

            fun syncPreference() {
                if (services.isCurrentActivity(this@MainActivity)) {
                    clock.allow("user", PreferencesManager.isDynamicBackgroundEnabled(context))
                }
            }

            val powerReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = syncPowerSaver()
            }
            ContextCompat.registerReceiver(
                context, powerReceiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == null || key == PreferencesManager.KEY_DYNAMIC_BACKGROUND_ENABLED) syncPreference()
            }
            preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
            syncPowerSaver()
            syncPreference()
            if (services.isCurrentActivity(this@MainActivity)) {
                clock.setFocused(windowInfo.isWindowFocused)
            }

            val lifecycleObserver = LifecycleEventObserver { source, event ->
                syncForeground()
                if (source.lifecycle === activityLifecycle && event == Lifecycle.Event.ON_STOP &&
                    !isChangingConfigurations && services.isCurrentActivity(this@MainActivity)
                ) {
                    services.backdropPerformance.markBackground()
                }
            }
            processLifecycle.addObserver(lifecycleObserver)
            activityLifecycle.addObserver(lifecycleObserver)
            syncForeground()

            onDispose {
                processLifecycle.removeObserver(lifecycleObserver)
                activityLifecycle.removeObserver(lifecycleObserver)
                context.unregisterReceiver(powerReceiver)
                preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
                if (services.isCurrentActivity(this@MainActivity)) {
                    clock.setForeground(false)
                    clock.setFocused(false)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        AppServices.from(this).setAppVisible(this, true)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) AppServices.from(this).setAppVisible(this, false)
    }

    /** Finishing ends only Wi-Fi; BLE/GPS and the foreground service remain alive. */
    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing && !isChangingConfigurations) {
            Timber.i("MainActivity finishing; ending Wi-Fi only")
            AppServices.from(this).disconnectAllOnExit(owner = this)
        }
    }

    @Composable
    private fun AppContent(photoTransferAddress: MutableState<String?>) {
        val context = LocalContext.current
        val logRepository = FileTree.logRepository
        val lifecycleState by ProcessLifecycleOwner.get().lifecycle.currentStateFlow.collectAsState()

        val preferences = PreferencesManager.getPreferences(context)
        val startDestination = remember {
            if (PreferencesManager.isFirstLaunch(preferences)) {
                AppDestination.Welcome
            } else {
                AppDestination.Devices
            }
        }
        val backStack = rememberNavBackStack(startDestination)
        // A pending "show the welcome screen again" request applies to the first navigation tree
        // of this process, before the first frame: whatever stack the system restored is replaced
        // by the welcome page, so the old destination is never drawn first.
        installWelcomeStart(
            backStack = backStack,
            preferences = preferences,
            gate = (context.applicationContext as CameraGpsApplication).welcomeColdStart,
        )
        val appVersion = remember(context) {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        }
        val whatsNew = rememberWhatsNewState(
            version = appVersion,
            previousVersion = PreferencesManager.getLastSeenReleaseVersion(context),
            firstLaunch = PreferencesManager.isFirstLaunch(preferences),
            saveVersion = { PreferencesManager.setLastSeenReleaseVersion(context, it) },
        )


        val view = LocalView.current
        val darkTheme = isSystemInDarkTheme()
        SideEffect {
            val window = (view.context as Activity).window
            WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars =
                !darkTheme
        }

        val titleHost = LocalSceneTransitionHost.current
        fun popBackStackIfPossible() {
            if (backStack.size > 1) {
                val previous = backStack[backStack.lastIndex - 1]
                rootEdgeSpec(backStack.last(), previous).flight?.let {
                    titleHost?.captureNavigationTitleOnBack(it.key, it.fallback)
                }
                backStack.removeAt(backStack.lastIndex)
            } else {
                titleHost?.cancel()
                // Explicit exit cancels even an in-flight download, before ON_STOP could
                // apply the ordinary background exception. BLE/GPS and the FGS stay alive.
                AppServices.from(this@MainActivity).disconnectAllOnExit(owner = this@MainActivity)
                finishAndRemoveTask()
            }
        }

        fun resetBackStackTo(destination: AppDestination) {
            if (backStack.isEmpty()) {
                backStack.add(destination)
                return
            }

            backStack[0] = destination
            while (backStack.size > 1) {
                backStack.removeAt(backStack.lastIndex)
            }
        }

        LaunchedEffect(lifecycleState) {
            when (lifecycleState) {
                Lifecycle.State.RESUMED -> {
                    Timber.d("App started, will resume transmission for configured devices")
                    if (!LocationSenderService.hasLocationPermission(context)) {
                        Timber.w("Location permission missing, not resuming transmission")
                        return@LaunchedEffect
                    }
                    val services = AppServices.from(context)
                    val requests = services.connectionRequests
                    val candidates = requests.snapshotRequests(DeviceConnectionSource.Resume)
                    for (device in services.deviceDao.getAllCameraDevices()) {
                        val address = device.mac.uppercase()
                        val request = candidates[address]?.copy(intentVersion = device.intentVersion) ?: continue
                        if (!device.deviceEnabled) continue
                        requests.submit(request) { approved ->
                            requests.deliver(approved) { context.startLocationForeground(it) }
                            true
                        }
                    }
                }

                else -> { /* No action needed */ }
            }
        }

        val haptics = remember(context, view) {
            androidAlphaHaptics(
                isEnabled = { PreferencesManager.isHapticsEnabled(context) },
                performFeedback = { view.performHapticFeedback(it) },
            )
        }
        CompositionLocalProvider(
            LocalAlphaHaptics provides haptics,
            // A double tap on a row must not stack the same page twice.
            LocalOpenBackgroundConditions provides {
                if (backStack.last() != AppDestination.BackgroundConditions) {
                    backStack.add(AppDestination.BackgroundConditions)
                }
            },
        ) {
            RootNavigationBackHandler(backStack) { popBackStackIfPossible() }
            AlphaNavDisplay(
                backStack = backStack,
                onBack = {
                    popBackStackIfPossible()
                },
                edgeSpec = ::rootEdgeSpec,
            ) { destination ->
                when (destination) {
                    AppDestination.Welcome -> {
                        glassNavEntry(AppDestination.Welcome) {
                            WelcomeScreen(
                                onGetStarted = {
                                    PreferencesManager.setFirstLaunchCompleted(context)
                                    resetBackStackTo(AppDestination.Devices)
                                    Timber.i("Welcome screen completed, navigating to main app")
                                }
                            )
                        }
                    }

                    AppDestination.Settings -> {
                        glassNavEntry(AppDestination.Settings) {
                            SettingsScreen(
                                whatsNew = whatsNew,
                                onBackClick = {
                                    popBackStackIfPossible()
                                },
                                // Help and the activity log are top-level destinations: Back from
                                // them returns to Settings.
                                onHelpClick = {
                                    if (backStack.last() == AppDestination.Settings) {
                                        backStack.add(AppDestination.Help)
                                    }
                                },
                                onLogsClick = {
                                    if (backStack.last() != AppDestination.Logs) {
                                        backStack.add(AppDestination.Logs)
                                    }
                                }
                            )
                        }
                    }

                    AppDestination.Help -> {
                        glassNavEntry(AppDestination.Help) {
                            HelpScreen(
                                onBackClick = {
                                    popBackStackIfPossible()
                                },
                                onTroubleshootingClick = {
                                    if (backStack.last() == AppDestination.Help) {
                                        backStack.add(AppDestination.Troubleshooting())
                                    }
                                },
                                troubleshootingTransition = rootEdgeSpec(destination, AppDestination.Troubleshooting()),
                            )
                        }
                    }

                    is AppDestination.Troubleshooting -> {
                        glassNavEntry(destination) {
                            TroubleshootingScreen(
                                onBackClick = {
                                    if (backStack.last() == destination) popBackStackIfPossible()
                                },
                                topic = destination.topic,
                                sceneKey = backStack.getOrNull(backStack.lastIndex - 1)?.let { previous ->
                                    rootEdgeSpec(previous, destination).flight?.key
                                },
                            )
                        }
                    }

                    AppDestination.BackgroundConditions -> {
                        glassNavEntry(AppDestination.BackgroundConditions) {
                            BackgroundConditionsScreen(onBackClick = { popBackStackIfPossible() })
                        }
                    }

                    AppDestination.Devices -> {
                        devicesNavEntry(photoTransferAddress) { address, route ->
                            EnhancedLocationPermissionBox {
                                CameraDeviceManager(
                                    photoTransferAddress = address,
                                    onPhotoTransferRoute = route,
                                    onSettingsClick = {
                                        if (backStack.last() != AppDestination.Settings) {
                                            backStack.add(AppDestination.Settings)
                                        }
                                    },
                                    onTroubleshootingClick = { topic ->
                                        val target = AppDestination.Troubleshooting(topic)
                                        if (backStack.last() != target) backStack.add(target)
                                    }
                                )
                            }
                        }
                    }

                    AppDestination.Logs -> {
                        glassNavEntry(AppDestination.Logs) {
                            val logFormatter =
                                remember(logRepository) { AndroidLogFormatter(logRepository) }
                            val context = LocalContext.current
                            var logLevel by remember { mutableIntStateOf(PreferencesManager.logLevel(context)) }
                            SharedLogViewerScreen(
                                logFormatter,
                                onBackClick = {
                                    popBackStackIfPossible()
                                },
                                // Moved here from the settings page: applied at once (file tree
                                // replanted with the new minimum) and stored under the same key.
                                logLevel = logLevel,
                                onLogLevelChange = { level ->
                                    logLevel = level
                                    PreferencesManager.setLogLevel(context, level)
                                    (application as CameraGpsApplication).logTree.setMinPriority(level)
                                },
                            )
                        }
                    }

                    else -> {
                        glassNavEntry(destination) {
                            // Unknown destination fallback
                        }
                    }
                }
            }
            // Release notes greet the first screen of a cold start, whichever screen that is
            // (v0.15.0); they used to wait in the camera list and never showed over a device.
            if (whatsNew.pending && lifecycleState == Lifecycle.State.RESUMED) {
                whatsNew.release?.let { WhatsNewDialog(it, onDismiss = whatsNew::dismiss) }
            }
        }
    }
}

internal fun androidAlphaHaptics(
    isEnabled: () -> Boolean,
    performFeedback: (Int) -> Unit,
): AlphaHaptics = AlphaHaptics { cue ->
    if (isEnabled()) {
        performFeedback(
            when (cue) {
                HapticCue.RemoteAction -> HapticFeedbackConstants.LONG_PRESS
                HapticCue.Tick -> HapticFeedbackConstants.TEXT_HANDLE_MOVE
            },
        )
    }
}

private fun glassNavEntry(key: NavKey, content: @Composable () -> Unit): NavEntry<NavKey> =
    NavEntry(key) { Box(Modifier.fillMaxSize().glassContentSource()) { content() } }

/**
 * The stack a navigation tree shows on its first frame.
 *
 * Only the first tree of a process acts on a pending redisplay request: it turns the request into
 * ordinary unfinished onboarding and returns the welcome page as the root. Every later tree of the
 * process — a rotation, a return from system settings, a second activity — keeps [restored], and a
 * pending request waits for the next cold start. Unfinished onboarding also wins over a restored
 * stack, so a process that dies right after the decision still lands on the welcome page.
 */
internal fun welcomeStartStack(
    preferences: SharedPreferences,
    gate: WelcomeColdStartGate,
    restored: List<NavKey>,
): List<NavKey> {
    val onboarded = !PreferencesManager.isFirstLaunch(preferences)
    if (!gate.claim()) {
        return restored.ifEmpty { listOf(if (onboarded) AppDestination.Devices else AppDestination.Welcome) }
    }
    val requested = PreferencesManager.isWelcomeRedisplayPending(preferences)
    if (requested) {
        PreferencesManager.consumeWelcomeRedisplay(preferences)
    }
    return if (requested || !onboarded) {
        listOf(AppDestination.Welcome)
    } else {
        restored.ifEmpty { listOf(AppDestination.Devices) }
    }
}

/** Applies [welcomeStartStack] to the live stack; only the first tree of a process writes. */
internal fun installWelcomeStart(
    backStack: MutableList<NavKey>,
    preferences: SharedPreferences,
    gate: WelcomeColdStartGate,
) {
    val start = welcomeStartStack(preferences, gate, backStack.toList())
    if (start == backStack.toList()) return
    if (backStack.isEmpty()) {
        backStack.add(start[0])
        return
    }
    backStack[0] = start[0]
    while (backStack.size > 1) {
        backStack.removeAt(backStack.lastIndex)
    }
}

/** Navigation 3 retains this entry until the back stack changes. Observe the route in its content. */
internal fun devicesNavEntry(
    route: MutableState<String?>,
    content: @Composable (String?, (String?) -> Unit) -> Unit,
): NavEntry<NavKey> = NavEntry(AppDestination.Devices) {
    content(route.value) { route.value = it }
}

internal sealed interface AppDestination : NavKey {
    @Serializable
    data object Welcome : AppDestination
    @Serializable
    data object Devices : AppDestination
    @Serializable
    data object Settings : AppDestination

    @Serializable
    data object Help : AppDestination

    @Serializable
    data class Troubleshooting(val topic: GuideTopic? = null) : AppDestination

    @Serializable
    data object Logs : AppDestination

    @Serializable
    data object BackgroundConditions : AppDestination
}
