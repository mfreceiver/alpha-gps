package com.saschl.cameragps

import android.Manifest
import android.app.ActivityManager
import android.app.AppOpsManager
import android.bluetooth.BluetoothManager
import android.companion.CompanionDeviceManager
import android.content.Context
import android.os.SystemClock
import androidx.core.content.getSystemService
import androidx.core.content.PermissionChecker
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionOrchestrator
import com.sasch.cameragps.sharednew.bluetooth.session.OrchestratorEvent
import com.sasch.cameragps.sharednew.bluetooth.session.PairingRetryPolicy
import com.sasch.cameragps.sharednew.database.LogDatabase
import com.sasch.cameragps.sharednew.database.devices.CameraDeviceDAO
import com.sasch.cameragps.sharednew.database.getDatabaseBuilder
import com.sasch.cameragps.sharednew.remote.wifi.createAndroidWifiRemoteController
import com.sasch.cameragps.sharednew.remote.wifi.createAndroidDownloadHistory
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropFrameReport
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropPerfMonitor
import com.saschl.cameragps.service.coordinator.AppExitCoordinator
import com.saschl.cameragps.service.coordinator.AppExitGate
import com.saschl.cameragps.service.coordinator.DeviceConnectionRequests
import com.saschl.cameragps.service.getCompanionAssociations
import com.saschl.cameragps.service.location.createLocationSource
import com.saschl.cameragps.service.transport.AndroidBleTransport
import com.saschl.cameragps.service.transport.CameraBleTransport
import com.saschl.cameragps.ui.pairing.readBondState
import com.saschl.cameragps.utils.PreferencesManager
import com.saschl.cameragps.utils.SharedPrefsCameraStatusPersistence
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.time.Clock
import timber.log.Timber

internal fun isLocationAppOpChange(op: String?, packageName: String?, ownPackage: String): Boolean =
    packageName == ownPackage && (op == AppOpsManager.OPSTR_FINE_LOCATION || op == AppOpsManager.OPSTR_COARSE_LOCATION)

/**
 * App-scoped BLE/location graph (manual wiring — no DI framework). Owns the
 * shared orchestrator so the UI can observe it directly; [LocationSenderService]
 * borrows it for the duration of a foreground session and still tears BLE down
 * in its onDestroy.
 *
 * BLE, Wi-Fi and activity ownership are confined to main. The companion service can acquire
 * the DAO on IO without starting the orchestrator or transport.
 */
/** Most frames of the window used the system deadline, else the display refresh rate, else 60 Hz. */
private fun BackdropFrameReport.budgetSource(): String = when {
    deadlineFrames > 0 && deadlineFrames * 2 >= window.sampleCount -> "deadline"
    budget.fromDisplay -> "display"
    else -> "fallback"
}

class AppServices(context: Context) {

    private val appContext = context.applicationContext

    /**
     * The platform's single confined dispatcher (threading rule) — deliberately
     * never cancelled; the orchestrator survives service restarts.
     */
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    init {
        DebugHooks.overrides?.initialize(appContext, scope)
    }

    val backdropClock = BackdropClock()
    internal val backdropPerformance = run {
        val lowRam = appContext.getSystemService<ActivityManager>()?.isLowRamDevice == true
        var previousPlayback = backdropClock.playback.value
        BackdropPerfMonitor(backdropClock, lowRam, SystemClock::uptimeMillis, onPlaybackChange = { next ->
            // One line whenever playback starts or stops, so the run log explains a still backdrop.
            // Gate changes while the state stays the same are silent: after a freeze every page
            // change would otherwise log a line that reads like a state change.
            val before = previousPlayback
            previousPlayback = next
            if (before.running == next.running || before.fpsCap != next.fpsCap) return@BackdropPerfMonitor
            val reasons = buildList {
                addAll(next.deniedBy - before.deniedBy)
                addAll(next.pausedBy - before.pausedBy)
                if (next.locked && !before.locked) add("phase_lock")
                if (before.foreground != next.foreground) add(if (next.foreground) "foreground" else "background")
                if (before.focused != next.focused) add(if (next.focused) "focused" else "unfocused")
                if (isEmpty()) add("released")
            }
            // What still holds playback back once it has stopped; "-" while it is running.
            val blockers = if (next.running) "-" else buildList {
                addAll(next.deniedBy)
                addAll(next.pausedBy)
                if (next.locked) add("phase_lock")
                if (!next.foreground) add("background")
                if (!next.focused) add("unfocused")
                if (next.fpsCap == 0) add("cap")
            }.joinToString(",").ifEmpty { "-" }
            Timber.tag("AlphaBackdrop").i(
                "running=%s→%s reason=%s blocked=%s fpsCap=%d",
                before.running, next.running, reasons.joinToString(","), blockers, next.fpsCap,
            )
        }) { change, report, budget ->
            val stats = report?.window
            val source = report?.budgetSource()
            // Ratios measured against the per-frame deadline cannot be converted with the display
            // refresh budget (they differ on variable-refresh panels), so the dimensionless ratio
            // is logged and the milliseconds use whichever budget the window was measured against.
            val measuredMillis = report
                ?.takeIf { it.budgetSource() == "deadline" && it.deadlineNanos > 0L }
                ?.let { it.deadlineNanos / 1_000_000.0 }
                ?: budget.millis
            val p95Ratio = stats?.p95Ratio?.let { String.format(Locale.ROOT, "%.2f", it) } ?: "-"
            val p95Ms = stats?.p95Ratio?.let { String.format(Locale.ROOT, "%.2f", it * measuredMillis) } ?: "-"
            val latePct = stats?.takeIf { it.sampleCount > 0 }?.let {
                String.format(Locale.ROOT, "%.2f", it.lateFraction * 100)
            } ?: "-"
            Timber.tag("AlphaBackdrop").i(
                String.format(
                    Locale.ROOT,
                    "running=%s→%s from=%s to=%s reason=%s fpsCap=%d refreshHz=%.2f budget=%s " +
                        "n=%d p95Ratio=%s p95Ms=%s budgetMs=%.2f latePct=%s lowRam=%s",
                    change.from.fps > 0, change.to.fps > 0, change.from.logValue, change.to.logValue,
                    change.reason.logValue, change.to.fps, budget.refreshHz,
                    source ?: "none", stats?.sampleCount ?: 0,
                    p95Ratio, p95Ms, measuredMillis, latePct, lowRam,
                )
            )
        }
    }

    val deviceDao: CameraDeviceDAO by lazy {
        LogDatabase.getRoomDatabase(getDatabaseBuilder(appContext)).cameraDeviceDao()
    }

    internal val connectionRequests by lazy {
        DeviceConnectionRequests(
            devices = deviceDao,
            associations = {
                appContext.getSystemService<CompanionDeviceManager>().getCompanionAssociations()
                    .associate { it.address.uppercase() to it.id }
            },
            bondState = { readBondState(appContext, it) },
            appEnabled = { PreferencesManager.isAppEnabled(appContext) },
            linkEpoch = { transport.linkEpoch(it) },
            linkUp = { transport.isConnected(it) },
            isConnectionReady = {
                transport.isConnected(it) && orchestrator.registry.get(it)?.isLocationReady == true
            },
            retireConnectingHandle = {
                transport.retireConnectingHandle(it) { address ->
                    transport.isConnected(address) &&
                        orchestrator.registry.get(address)?.isLocationReady == true
                }
            },
        )
    }

    val bluetoothManager: BluetoothManager by lazy { appContext.getSystemService()!! }

    val transport: CameraBleTransport by lazy {
        val real by lazy { AndroidBleTransport(appContext, bluetoothManager) }
        DebugHooks.overrides?.createTransport(appContext, bluetoothManager) { real } ?: real
    }

    private val orchestratorDelegate = lazy {
        val locationSource = createLocationSource(appContext)
        CameraSessionOrchestrator(
            transport = transport,
            locationSource = locationSource,
            deviceDao = deviceDao,
            scope = scope,
            isTransmissionAllowed = {
                // LocationManager registers with fine access when the runtime grant includes it.
                // A denied fine AppOp must not be masked by an allowed coarse AppOp.
                val permission = locationSource.requiredPermission()
                permission != null && PermissionChecker.checkSelfPermission(appContext, permission) == PermissionChecker.PERMISSION_GRANTED
            },
            // On Android the first auth error can mean encryption is still re-establishing.
            pairingPolicy = PairingRetryPolicy(firstRetryDelayMs = 0),
            statusPersistence = SharedPrefsCameraStatusPersistence(appContext),
            precisionRestrictionEnabled = { PreferencesManager.isPreciseLocationOnly(appContext) },
        ).also { orchestrator ->
            val appOps = appContext.getSystemService(AppOpsManager::class.java)
            val listener = AppOpsManager.OnOpChangedListener { op, packageName ->
                if (isLocationAppOpChange(op, packageName, appContext.packageName)) {
                    orchestrator.locationManager.onAppOpNotification()
                    scope.launch { orchestrator.locationManager.onAppOpAuthorizationChanged() }
                }
            }
            appOps?.startWatchingMode(AppOpsManager.OPSTR_FINE_LOCATION, appContext.packageName, listener)
            appOps?.startWatchingMode(AppOpsManager.OPSTR_COARSE_LOCATION, appContext.packageName, listener)
            orchestrator.start()
            DebugHooks.overrides?.bindSession(orchestrator)
            scope.launch {
                orchestrator.events.collect { event ->
                    when (event) {
                        is OrchestratorEvent.PairingFailed ->
                            _pairingFailedDevice.value = event.identifier

                        is OrchestratorEvent.HandshakeCompleted ->
                            if (_pairingFailedDevice.value.equals(event.identifier, ignoreCase = true)) {
                                _pairingFailedDevice.value = null
                            }

                        else -> Unit
                    }
                }
            }
        }
    }

    val orchestrator: CameraSessionOrchestrator by orchestratorDelegate

    fun refreshLocationPrecisionIfStarted() {
        if (orchestratorDelegate.isInitialized()) orchestrator.locationManager.onPrecisionPolicyChanged()
    }

    /**
     * Address of the last device whose pairing was rejected by the camera (auth
     * retries exhausted). The UI shows a troubleshooting dialog while non-null;
     * dialog dismissal is local UI state — only a later successful handshake
     * with the same device clears the source and re-arms the dialog.
     */
    private val _pairingFailedDevice = MutableStateFlow<String?>(null)
    val pairingFailedDevice: StateFlow<String?> = _pairingFailedDevice

    private var appVisible = true
    val downloadHistory by lazy { createAndroidDownloadHistory(appContext) }
    private val wifiRemoteDelegate = lazy {
        val deviceInfoWriteLock = Mutex()
        createAndroidWifiRemoteController(
            appContext, scope, orchestrator, virtualPhotos = DebugHooks.overrides?.let { it::virtualPhotos },
            downloadHistory = downloadHistory,
        ) { mac, model, firmware ->
            val readAtMillis = Clock.System.now().toEpochMilliseconds()
            scope.launch {
                try {
                    // Queue writes in read order even when Room is busy.
                    deviceInfoWriteLock.withLock {
                        withContext(Dispatchers.IO) {
                            deviceDao.setDeviceInfo(mac, model, firmware, readAtMillis)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Timber.w(failure, "Could not cache camera identification")
                }
            }
        }.also {
            it.onAppVisibilityChanged(appVisible)
        }
    }
    val wifiRemote by wifiRemoteDelegate

    suspend fun closeWifiIfStarted(address: String? = null) {
        if (wifiRemoteDelegate.isInitialized()) wifiRemote.closeAndJoin(address)
    }

    fun disconnectWifiIfStarted() {
        if (wifiRemoteDelegate.isInitialized()) wifiRemote.disconnect()
    }

    private val exitCoordinator = AppExitCoordinator(closeWifi = { closeWifiIfStarted() })

    /**
     * Explicit exit ends Wi-Fi even during downloads, never BLE/GPS or the foreground service.
     * [owner] rejects callbacks of a superseded activity via the unchanged [AppExitGate].
     */
    fun disconnectAllOnExit(owner: Any? = null) {
        exitGate.scheduleExit(owner, { exitCoordinator.disconnectEverything() }, {})
    }

    /**
     * A new app session started while an exit teardown was still running (quick relaunch,
     * or an incoming connect command from CDM/the notification): drop the rest of it,
     * otherwise a late Wi-Fi close could end the new session's photo transfer.
     */
    fun cancelPendingExit() = exitGate.cancelPendingExit()

    private var activityOwner: Any? = null

    internal fun isCurrentActivity(owner: Any): Boolean = activityOwner === owner

    /** A new foreground activity session started; voids exits of older sessions. */
    fun beginAppSession(owner: Any) {
        activityOwner = owner
        exitGate.beginSession(owner)
    }

    /** Immediate Activity ON_START/ON_STOP, ignoring configuration changes and stale owners. */
    fun setAppVisible(owner: Any, visible: Boolean) {
        if (activityOwner !== owner) return
        appVisible = visible
        if (visible && orchestratorDelegate.isInitialized()) orchestrator.locationManager.onAuthorizationChanged()
        if (wifiRemoteDelegate.isInitialized()) wifiRemote.onAppVisibilityChanged(visible)
    }

    private val exitGate = AppExitGate(scope)

    companion object {
        fun from(context: Context): AppServices =
            (context.applicationContext as CameraGpsApplication).services
    }
}
