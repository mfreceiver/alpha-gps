package com.saschl.cameragps.service

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.companion.CompanionDeviceManager
import androidx.annotation.RequiresPermission
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants.locationTransmissionNotificationId
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionOrchestrator
import com.sasch.cameragps.sharednew.bluetooth.session.OrchestratorEvent
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.notification.TransmissionNotificationCoordinator
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionOutcome
import com.saschl.cameragps.AppServices
import com.saschl.cameragps.notification.AndroidTransmissionNotificationPublisher
import com.saschl.cameragps.notification.NotificationsHelper
import com.saschl.cameragps.service.coordinator.ConnectionDemandGate
import com.saschl.cameragps.service.coordinator.DeviceDisconnectCoordinator
import com.saschl.cameragps.service.coordinator.ServicePresenceCoordinator
import com.saschl.cameragps.service.coordinator.DeviceConnectionRequest
import com.saschl.cameragps.service.coordinator.DeviceConnectionSource
import com.saschl.cameragps.service.coordinator.ServiceConnectionRequests
import com.saschl.cameragps.service.coordinator.ServiceShutdownCoordinator
import com.saschl.cameragps.service.coordinator.watchDeviceConnection
import com.saschl.cameragps.service.transport.CameraBleTransport
import com.saschl.cameragps.service.transport.ConnectStartResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

/**
 * Thin Android lifecycle shell. Owns the foreground service, notifications,
 * sounds, intent routing and stopSelf(). All BLE/location/session logic lives
 * in the shared [CameraSessionOrchestrator]; the raw GATT/location plumbing in
 * [CameraBleTransport] and the flavor-provided
 * [com.sasch.cameragps.sharednew.bluetooth.location.LocationSource].
 */
class LocationSenderService : LifecycleService() {

    private var hasForegroundSession = false
    private lateinit var eventSoundPlayer: EventSoundPlayer
    private lateinit var bluetoothStateReceiver: BluetoothStateBroadcastReceiver
    private val commandMutex = Mutex()
    private val commandRouter = ServiceCommandRouter()
    private var transmissionNotificationJob: Job? = null
    private var lastHandledStartId = 0

    // The BLE/location graph is app-scoped (see [AppServices]); the service
    // borrows it for the duration of a foreground session.
    private val services get() = AppServices.from(this)
    private val orchestrator get() = services.orchestrator
    private val transport get() = services.transport
    private val bluetoothManager get() = services.bluetoothManager

    private val shutdownCoordinator by lazy {
        ServiceShutdownCoordinator(
            deviceDao = services.deviceDao,
            transport = services.transport,
            onShutdownRequested = { startId -> requestShutdown(startId) },
        )
    }

    /**
     * Single source of truth for "may the whole service end after a single-device exit"
     * (manual disconnect, refused legacy connect, presence loss). See [ConnectionDemandGate].
     */
    private val connectionDemandGate by lazy {
        ConnectionDemandGate(
            hasConnectionDemand = { transport.connectionCount() > 0 },
            hasKeepActiveDevices = { services.deviceDao.getKeepActiveDeviceCount() > 0 },
        )
    }

    private val serviceConnections by lazy {
        ServiceConnectionRequests(
            requests = services.connectionRequests,
            demand = connectionDemandGate,
            onFailure = orchestrator::onConnectFailed,
            hasConnection = transport::hasConnection,
            onExistingConnection = ::reuseDeviceConnection,
            connect = ::startDeviceConnection,
            stop = ::requestShutdown,
            watch = { address ->
                watchDeviceConnection(
                    lifecycleScope, orchestrator.registry, orchestrator.events, address,
                    services.connectionRequests.disconnectBelongsToAttempt(address),
                )
            },
        )
    }

    private val disconnectCoordinator by lazy {
        DeviceDisconnectCoordinator(
            closeWifi = { address -> services.closeWifiIfStarted(address) },
            closeLink = { address -> transport.disconnectDevice(address) },
        )
    }

    private val presenceCoordinator by lazy {
        ServicePresenceCoordinator(
            // Any live GATT handle counts — active links as well as connects still pending or
            // parked on autoConnect (which start out inactive) — so a reconnecting camera is
            // never mistaken for "no one connected". The coordinator retires the parked handle
            // of a camera that is absent with "keep active" off, so such a handle does not
            // count as demand forever (see ServicePresenceCoordinator).
            hasConnectedDevices = { transport.connectionCount() > 0 },
            // Only cameras whose "keep active" switch is on keep the service alive while away.
            hasAlwaysOnDevices = { services.deviceDao.getKeepActiveDeviceCount() > 0 },
            isHandleParked = { transport.isHandleParked(it) },
            isDeviceKeepActive = { services.deviceDao.isDeviceAlwaysOnEnabled(it) },
            retireParkedHandle = { address ->
                if (transport.retireParkedHandle(address)) services.connectionRequests.linkRetired(address)
            },
            onShutdownRequested = {
                Timber.i("No connected or saved cameras remain after presence loss; stopping service")
                requestShutdown(lastHandledStartId)
            },
        )
    }

    companion object {
        @Volatile
        var isRunning: Boolean = false

        /**
         * Check before every startForegroundService(): without a location grant,
         * startForeground() throws SecurityException, and stopping the service
         * then crashes with ForegroundServiceDidNotStartInTimeException.
         */
        fun hasLocationPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                    ) == PackageManager.PERMISSION_GRANTED
    }

    // ==================== Lifecycle ====================

    @SuppressLint("MissingPermission")
    override fun onCreate() {
        super.onCreate()
    }

    @SuppressLint("MissingPermission")
    private fun startForegroundSession(): BleFailureReason? {
        eventSoundPlayer = EventSoundPlayer(this)
        NotificationsHelper.createNotificationChannel(this)

        startAsForegroundService()?.let { return it }
        hasForegroundSession = true

        lifecycleScope.launch {
            orchestrator.events.collect { event -> handleEvent(event) }
        }
        transmissionNotificationJob = TransmissionNotificationCoordinator(
            scope = lifecycleScope,
            sessions = orchestrator.sessions,
            transmitting = orchestrator.locationManager.isTransmitting,
            connectedDevices = orchestrator.connectedDevices,
            linkLosses = orchestrator.linkLosses,
            liveStatuses = orchestrator.liveStatus.statuses,
            publisher = AndroidTransmissionNotificationPublisher(this),
            deviceNames = services.deviceDao.observeAllDevices().map { devices ->
                devices.mapNotNull { device ->
                    resolveCameraDisplayName(device)?.let { device.mac.uppercase() to it }
                }.toMap()
            },
        ).start()
        return null
    }

    /** Task removal cancels even a download, but BLE/GPS and this foreground service survive. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        Timber.i("Task removed; ending Wi-Fi only, keeping BLE/GPS foreground service")
        services.disconnectAllOnExit()
    }

    @SuppressLint("MissingPermission")
    override fun onDestroy() {
        isRunning = false
        // Stop publishing before shutdown clears sessions; teardown must not repost standby.
        transmissionNotificationJob?.cancel()
        super.onDestroy()
        runCatching {
            if (::bluetoothStateReceiver.isInitialized) unregisterReceiver(bluetoothStateReceiver)
        }.onFailure { e ->
            Timber.e(e, "Failed to unregister Bluetooth state receiver")
        }
        if (hasForegroundSession) {
            services.disconnectWifiIfStarted()
            orchestrator.shutdownAll(preserveFailures = true)
            transport.disconnectAll()
        }
        if (::eventSoundPlayer.isInitialized) eventSoundPlayer.release()
        Timber.i("Destroyed service")
    }

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)

        val command = commandRouter.route(intent)
        // A stop-related startService intent can create a new instance. There is no
        // foreground session to shut down in that case, so don't promote it.
        if ((command is ServiceCommand.Shutdown || command is ServiceCommand.DeviceDisappeared ||
                    command is ServiceCommand.Disconnect)
            && !hasForegroundSession
        ) {
            if (command is ServiceCommand.Disconnect) {
                services.connectionRequests.finishDelivery(command.request, DeviceConnectionOutcome.Disconnected)
            }
            Timber.i("Ignoring stop-related request because no foreground session is running")
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (!hasForegroundSession) {
            val failure = startForegroundSession()
            if (failure != null) {
                if (command is ServiceCommand.Connect) {
                    services.connectionRequests.finishDelivery(command.request, DeviceConnectionOutcome.Failed(failure))
                }
                return START_NOT_STICKY
            }
        }

        serviceConnections.receivedStart(startId)
        val request = when (command) {
            is ServiceCommand.Connect -> {
                val connect = command.request
                    ?: services.connectionRequests.request(command.address, DeviceConnectionSource.Legacy)
                serviceConnections.receivedConnect(connect, startId)
                connect
            }
            is ServiceCommand.Disconnect -> {
                serviceConnections.receivedDisconnect(command.address, startId)
                command.request ?: services.connectionRequests.request(command.address, DeviceConnectionSource.Disconnect)
            }
            is ServiceCommand.DeviceDisappeared -> {
                val loss = command.request
                    ?: services.connectionRequests.request(command.address, DeviceConnectionSource.PresenceLost)
                loss?.takeIf(services.connectionRequests::isAssociated)?.also {
                    serviceConnections.receivedDisappearance(it.address, startId)
                }
            }
            else -> null
        }
        val bootRequests = if (command == ServiceCommand.ReconnectAlwaysOn) {
            val candidates = intent?.bootConnectionRequests()
                ?: services.connectionRequests.snapshotRequests(DeviceConnectionSource.Boot)
            serviceConnections.receivedBatch(candidates, startId)
            candidates
        } else {
            emptyMap()
        }

        lifecycleScope.launch {
            commandMutex.withLock {
                lastHandledStartId = startId
                handleStartCommand(command, request, bootRequests, startId)
                Timber.i(
                    "processed start command $startId with intent action ${intent?.action} and address ${
                        intent?.getStringExtra(
                            "address"
                        )
                    }"
                )
            }
        }.invokeOnCompletion { cause ->
            if (cause != null) {
                services.connectionRequests.finishDelivery(request, DeviceConnectionOutcome.Cancelled)
            }
        }
        return START_REDELIVER_INTENT
    }

    @SuppressLint("MissingPermission")
    private fun handleEvent(event: OrchestratorEvent) {
        when (event) {
            is OrchestratorEvent.DeviceConnected -> {
                eventSoundPlayer.play(TransmissionSoundEvent.CAMERA_CONNECTED)
            }

            is OrchestratorEvent.DeviceDisconnected -> {
                eventSoundPlayer.play(TransmissionSoundEvent.CAMERA_DISCONNECTED)
                lifecycleScope.launch {
                    commandMutex.withLock {
                        presenceCoordinator.onDeviceDisconnected(event.identifier)
                    }
                }
            }

            is OrchestratorEvent.HandshakeCompleted -> {
                // Setup is done — the periodic location writes don't need the
                // short connection interval requested at connect.
                // The connect permission can be taken back before this call. That would end the
                // process outright if it escaped here: an exception from this collector is
                // uncaught, and every later event — the camera's disconnect included — would go
                // unhandled. The link keeps the interval the camera has. A later operation the
                // stack refuses fails through its own path (a refused discovery, for one, puts the
                // session in Error); disconnect and retirement still follow the usual callbacks,
                // timeouts or the user.
                try {
                    transport.relaxConnection(event.identifier)
                } catch (e: SecurityException) {
                    Timber.w(e, "Bluetooth permission lost before the connection priority could be relaxed for %s", event.identifier)
                }
            }

            is OrchestratorEvent.PairingFailed -> {
                // Pairing-failure UI state is tracked in AppServices
                Timber.e("Pairing failed for ${event.identifier}")
            }

            is OrchestratorEvent.FirstLocationAcquired -> {
                eventSoundPlayer.play(TransmissionSoundEvent.LOCATION_ACQUIRED)
            }

            is OrchestratorEvent.LocationUnavailable -> {
                eventSoundPlayer.play(TransmissionSoundEvent.LOCATION_INVALID)
            }
        }
    }

    // ==================== Command handling ====================

    @SuppressLint("MissingPermission")
    private suspend fun handleStartCommand(
        command: ServiceCommand,
        request: DeviceConnectionRequest?,
        bootRequests: Map<String, DeviceConnectionRequest>,
        startId: Int,
    ) {
        when (command) {
            is ServiceCommand.Ignore -> {
                Timber.w(command.reason)
            }

            is ServiceCommand.ReconnectAlwaysOn -> {
                serviceConnections.reconnect(bootRequests, services.deviceDao::getAllCameraDevices, startId)
            }

            is ServiceCommand.Shutdown -> {
                shutdownCoordinator.handleShutdownRequest(command.address, startId)
            }

            is ServiceCommand.DeviceDisappeared -> {
                if (request == null || !services.connectionRequests.isAssociated(request)) return
                Timber.i(
                    "Device presence lost for ${command.address}; GATT connected=${
                        transport.isConnected(
                            command.address
                        )
                    }"
                )
                presenceCoordinator.onDeviceDisappeared(
                    request.address,
                    associationIsCurrent = { services.connectionRequests.isAssociated(request) },
                    startIsCurrent = { serviceConnections.isCurrentDisappearance(request.address, startId) },
                )
            }

            is ServiceCommand.Disconnect -> {
                if (request == null) return
                val current = { serviceConnections.isCurrentDisconnect(command.address, startId) }
                if (!services.connectionRequests.disconnectIfCurrent(request, current) { true }) {
                    services.connectionRequests.finishDelivery(request, DeviceConnectionOutcome.Cancelled)
                    return
                }
                Timber.i("Manual disconnect of %s", command.address)
                disconnectCoordinator.disconnect(command.address) {
                    services.connectionRequests.finishDisconnect(request, current) {
                        orchestrator.onManualDisconnect(command.address)
                        transport.disconnectDevice(command.address)
                    }
                }
                serviceConnections.stopIfUnneeded(startId)
            }

            is ServiceCommand.Connect -> serviceConnections.connect(request, startId)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startDeviceConnection(address: String): BleFailureReason? {
        acceptDeviceConnection(address)
        orchestrator.onConnectRequested(address)
        val result = transport.connectWithResult(address)
        return result.takeIf { it != ConnectStartResult.Started }?.toFailureReason()
    }

    private fun reuseDeviceConnection(address: String) {
        acceptDeviceConnection(address)
        if (orchestrator.registry.get(address)?.phase ==
            BleSessionPhase.Error && transport.isConnected(address)
        ) {
            orchestrator.retryDiscoveryAndHandshake(address)
        }
    }

    private fun acceptDeviceConnection(address: String) {
        services.cancelPendingExit()
        presenceCoordinator.onDeviceAppeared(address)
        ensureBluetoothStateReceiver()
    }

    private fun ensureBluetoothStateReceiver() {
        if (!::bluetoothStateReceiver.isInitialized) {
            bluetoothStateReceiver = BluetoothStateBroadcastReceiver { enabled ->
                if (!enabled) {
                    Timber.w("Bluetooth turned off, will shutdown service")
                    orchestrator.registry.sessions.value.keys.forEach { address ->
                        orchestrator.onConnectFailed(address, BleFailureReason.BluetoothOff)
                    }
                    requestShutdown()
                }
            }
            val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
            ContextCompat.registerReceiver(
                this,
                bluetoothStateReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
    }

    private fun startAsForegroundService(): BleFailureReason? {
        try {
            ServiceCompat.startForeground(
                this,
                locationTransmissionNotificationId,
                NotificationsHelper.buildWaitingNotification(this),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } catch (e: android.app.ForegroundServiceStartNotAllowedException) {
            Timber.w(e, "Foreground service promotion restricted")
            isRunning = false
            stopSelf()
            return BleFailureReason.Unknown
        } catch (e: SecurityException) {
            Timber.e("Failed to start foreground service due to missing permissions: ${e.message}")
            isRunning = false
            stopSelf()
            return BleFailureReason.PermissionMissing
        }
        isRunning = true
        return null
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    /**
     * Best display name for the single-camera notification. Priority: a custom Room
     * name, the companion-device association name, the Bluetooth stack's name, then a
     * derived Room name; null makes the notification fall back to a generic "Camera".
     */
    @SuppressLint("MissingPermission")
    private fun resolveCameraDisplayName(device: CameraDevice): String? {
        fun String?.usable() = takeIf { !it.isNullOrBlank() && it != "N/A" }

        device.deviceName.takeIf { device.deviceNameIsCustom }?.usable()?.let { return it }

        val upperMac = device.mac.uppercase()
        val associatedName = runCatching {
            val cdm = getSystemService(CompanionDeviceManager::class.java) ?: return@runCatching null
            when (val read = cdm.getAssociatedDevices(this, bluetoothManager.adapter)) {
                is AssociatedDevicesRead.Loaded -> read.devices
                    .firstOrNull { it.address.equals(upperMac, ignoreCase = true) }
                    ?.name?.usable()
                AssociatedDevicesRead.PermissionMissing -> null
            }
        }.getOrNull()
        if (associatedName != null) return associatedName

        val bluetoothName = runCatching {
            // BLUETOOTH_CONNECT gates BluetoothDevice.name.
            val canConnect = checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
                    PackageManager.PERMISSION_GRANTED
            if (canConnect) bluetoothManager.adapter.getRemoteDevice(upperMac).name.usable() else null
        }.getOrNull()
        if (bluetoothName != null) return bluetoothName

        // Derived (non-custom) Room name: captured from the hardware earlier; better
        // than the generic label when the Bluetooth stack is unavailable right now.
        return device.deviceName.usable()
    }

    private fun requestShutdown(startId: Int? = null) {
        if (startId != null) stopSelf(startId) else stopSelf()
    }
}
