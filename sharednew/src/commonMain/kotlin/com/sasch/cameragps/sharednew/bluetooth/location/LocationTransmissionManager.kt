package com.sasch.cameragps.sharednew.bluetooth.location

import com.diamondedge.logging.logging
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants
import com.sasch.cameragps.sharednew.bluetooth.coordinator.BleGattPort
import com.sasch.cameragps.sharednew.bluetooth.coordinator.LocationDataConfig
import com.sasch.cameragps.sharednew.bluetooth.coordinator.LocationPacketBuilder
import com.sasch.cameragps.sharednew.bluetooth.coordinator.PlatformTimeZoneInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds

enum class LocationFixAvailability { WaitingForFix, Fresh, Expired, ApproximateAuthorization, UnknownAccuracy, ExcessiveAccuracyRadius }

sealed interface LocationEvent {
    /** First fix of the session was accepted. */
    data object FirstFixAcquired : LocationEvent

    /** A periodic tick fired with no fix available. */
    data object NoLocationAvailable : LocationEvent
}

/**
 * Shared location transmission: freshness/accuracy gating, periodic resend and
 * send-to-ready-sessions. Unifies the former Android
 * `LocationTransmissionCoordinator` and iOS `IosLocationTransmissionManager`.
 *
 * All packet sends go through [port] (the queue-backed [BleGattPort]) so they
 * are serialized with every other BLE operation.
 */
@OptIn(ExperimentalAtomicApi::class)
class LocationTransmissionManager(
    private val source: LocationSource,
    private val readySessions: () -> Set<String>,
    private val configFor: (String) -> LocationDataConfig?,
    private val port: BleGattPort,
    private val scope: CoroutineScope,
    /** Platform transmission and authorization gate. */
    private val isTransmissionAllowed: () -> Boolean = { true },
    /** Called with the device identifier each time a location packet was accepted into the BLE queue (never the packet). */
    private val onPacketQueued: (String) -> Unit = {},
    /**
     * Display only: called with the accuracy/time of every fix the source delivers (before any
     * gating) and with null on [shutdown]. Never influences what is sent or when.
     */
    private val onFixObserved: (PhoneLocationFix?) -> Unit = {},
    private val onFixAvailabilityChanged: (LocationFixAvailability) -> Unit = {},
    private val precisionRestrictionEnabled: () -> Boolean = { false },
) {
    private val log = logging("LocationTransmissionManager")

    private val _latestFix = MutableStateFlow<PhoneLocationFix?>(null)

    /**
     * Read-only quality of the phone's latest fix (accuracy radius + fix time, no coordinates),
     * whether or not the gating below used it. Display only; never read by the send logic.
     */
    val latestFix: StateFlow<PhoneLocationFix?> = _latestFix

    private val _events = Channel<LocationEvent>(Channel.UNLIMITED)
    val events: Flow<LocationEvent> = _events.receiveAsFlow()

    private val _isActive = MutableStateFlow(false)

    /** `true` while location updates and the periodic loop are running. */
    val isActive: StateFlow<Boolean> = _isActive

    private val _isTransmitting = MutableStateFlow(false)

    /** Tracking is active and at least one location packet has been accepted by the BLE queue. */
    val isTransmitting: StateFlow<Boolean> = _isTransmitting

    private var latest: GeoLocation? = null
    private var lastAvailability = LocationFixAvailability.WaitingForFix
    private var hasSessionLocation = false
    private var trackingRequested = false
    private var transmissionGeneration = 0L
    private data class AuthorizationBoundary(val elapsed: Long?, val wall: Long)
    private val authorizationBoundary = AtomicReference<AuthorizationBoundary?>(null)
    private val processedBoundary = AtomicReference<AuthorizationBoundary?>(null)
    private var authorizationLost = false
    private var restrictionActive = false
    private var retryJob: Job? = null
    private var collectJob: Job? = null
    private var periodicJob: Job? = null

    init {
        source.authorizationDenied?.let { denied ->
            scope.launch {
                denied.collect { if (it) stopForAuthorizationLoss() }
            }
        }
    }

    /** May be called on an AppOps binder thread, before the main-thread recheck. */
    fun onAppOpNotification() {
        markAuthorizationBoundary()
    }

    private fun markAuthorizationBoundary(): AuthorizationBoundary {
        val elapsed = source.elapsedRealtimeMillis()
        val wall = Clock.System.now().toEpochMilliseconds()
        while (true) {
            val previous = authorizationBoundary.load()
            val next = AuthorizationBoundary(
                if (elapsed != null && previous?.elapsed != null) maxOf(elapsed, previous.elapsed) else elapsed,
                maxOf(wall, previous?.wall ?: wall),
            )
            if (authorizationBoundary.compareAndSet(previous, next)) return next
        }
    }

    /** Process a previously recorded AppOp notification on the manager's owning thread. */
    fun onAppOpAuthorizationChanged() {
        val boundary = authorizationBoundary.load()
        if (boundary !== processedBoundary.load()) {
            stopUpdates()
            latest = null
            publishFix(null)
            processedBoundary.store(boundary)
        }
        onAuthorizationChanged()
    }

    /** Recheck after a platform authorization change or return from system settings. */
    fun onAuthorizationChanged() {
        if (isTransmissionAllowed()) {
            if (source.authorizationDenied?.value == true) stopForAuthorizationLoss()
            source.refreshAuthorization()
            authorizationLost = false
            if (trackingRequested) {
                updateTracking()
                onPrecisionPolicyChanged()
            }
        } else {
            stopForAuthorizationLoss()
        }
    }

    private fun stopForAuthorizationLoss() {
        if (!authorizationLost) {
            processedBoundary.store(markAuthorizationBoundary())
            authorizationLost = true
        }
        stopUpdates()
        latest = null
        publishFix(null)
    }

    private fun authorized() = isTransmissionAllowed() && source.authorizationDenied?.value != true

    /**
     * A device finished its handshake: make sure tracking runs and give the
     * camera a cached fix immediately instead of waiting for the next tick.
     */
    fun onDeviceReady(identifier: String) {
        trackingRequested = true
        startIfNeeded()
        publishAvailability()
        sendImmediateIfCached(identifier.uppercase())
    }

    /**
     * Re-evaluate whether tracking should run. Called after disconnects or
     * app-enable toggles; stops everything when no ready session remains.
     */
    fun updateTracking() {
        trackingRequested = readySessions().isNotEmpty()
        if (!authorized()) {
            stopForAuthorizationLoss()
        } else if (readySessions().isEmpty()) {
            stopUpdates()
        } else {
            startIfNeeded()
        }
    }

    /** Tear down all location state (service destroy / force shutdown). */
    fun shutdown() {
        trackingRequested = false
        stopUpdates()
        latest = null
        publishFix(null)
    }

    private fun publishFix(fix: PhoneLocationFix?) {
        _latestFix.value = fix
        // The observer is display only: a failing one must never stop collection or sending.
        try {
            onFixObserved(fix)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.w(e) { "Location fix observer failed, ignored" }
        }
    }

    private fun startIfNeeded() {
        if (!authorized()) return
        if (readySessions().isEmpty()) return
        if (retryJob != null || tryStart()) return
        if (!authorized()) return

        // Registration can fail while settings or permissions are changing. Only retry
        // while a ready camera still needs the source.
        log.w { "Location source unavailable; waiting to retry registration" }
        retryJob = scope.launch {
            while (isActive) {
                delay(SonyBluetoothConstants.LOCATION_UPDATE_INTERVAL_MS.milliseconds)
                if (readySessions().isEmpty() || !authorized() || tryStart()) break
            }
            retryJob = null
        }
    }

    private fun tryStart(): Boolean {
        if (_isActive.value) return true
        if (!source.start()) return false
        _isActive.value = true
        log.i { "Starting location transmission" }

        collectJob = scope.launch {
            source.locations.collect { onNewLocation(it) }
        }
        periodicJob = scope.launch {
            while (isActive) {
                delay(SonyBluetoothConstants.LOCATION_UPDATE_INTERVAL_MS.milliseconds)
                if (!authorized()) {
                    stopForAuthorizationLoss()
                    break
                }
                publishAvailability()
                val current = latest?.takeIf(::canSend)
                if (current != null) {
                    log.d { "Periodic timer – sending location to ready sessions" }
                    runCatching { sendToReadySessions(current) }
                        .onFailure { log.e(it, msg = { "Error sending location" }) }
                } else {
                    _isTransmitting.value = false
                    if (latest?.let(::isFreshFix) != true) {
                        log.w { "Periodic timer – no fresh location available to send" }
                        _events.trySend(LocationEvent.NoLocationAvailable)
                    }
                }
            }
        }
        return true
    }

    private fun stopUpdates() {
        transmissionGeneration++
        restrictionActive = false
        _isTransmitting.value = false
        retryJob?.cancel()
        retryJob = null
        if (_isActive.value) {
            source.stop()
            log.i { "Stopped location transmission" }
        }
        collectJob?.cancel()
        collectJob = null
        periodicJob?.cancel()
        periodicJob = null
        _isActive.value = false
        hasSessionLocation = false
        lastAvailability = LocationFixAvailability.WaitingForFix
        onFixAvailabilityChanged(lastAvailability)
    }

    /** Recheck immediately after a setting or authorization change. */
    fun onPrecisionPolicyChanged() {
        val previous = lastAvailability
        publishAvailability()
        val current = latest
        if (current != null && canSend(current)) {
            if (previous != LocationFixAvailability.Fresh) {
                if (!hasSessionLocation) {
                    hasSessionLocation = true
                    _events.trySend(LocationEvent.FirstFixAcquired)
                }
                sendToReadySessions(current)
            }
        } else _isTransmitting.value = false
    }

    private fun restriction(location: GeoLocation): LocationPrecisionRestriction? {
        if (!precisionRestrictionEnabled()) return null
        return locationPrecisionRestriction(true, source.hasPreciseAuthorization(), location.horizontalAccuracyMeters)
    }

    private fun onNewLocation(location: GeoLocation) {
        if (!afterAuthorizationBoundary(location)) return
        // The display reports what the phone delivered, independently of transmission.
        publishFix(PhoneLocationFix(location.horizontalAccuracyMeters, location.timestampMillis))
        if (!isTransmissionAllowed() || !isFreshFix(location)) return
        val current = latest
        publishAvailability()
        // Under the restriction a newer unusable fix must retire the old sendable fix.
        if (precisionRestrictionEnabled() && restriction(location) != null) {
            if (current != null && !isAtLeastAsNew(location, current)) return
            latest = location
            _isTransmitting.value = false
            publishAvailability()
            return
        }
        if (precisionRestrictionEnabled() && current != null && !isAtLeastAsNew(location, current)) return
        if (!shouldUpdateLocation(location, current) &&
            (!precisionRestrictionEnabled() || current == null || canSend(current))) return

        val hadSessionLocation = hasSessionLocation
        hasSessionLocation = true
        latest = location
        publishAvailability()

        // Send right away when there was no usable fix yet; otherwise the
        // periodic loop picks the new fix up on its next tick.
        if (current == null || !canSend(current)) {
            runCatching { sendToReadySessions(location) }
                .onFailure { log.e(it, msg = { "Error sending location" }) }
        }

        if (!hadSessionLocation) {
            _events.trySend(LocationEvent.FirstFixAcquired)
        }
    }

    internal fun publishAvailability() {
        val current = latest
        val availability = if (!_isActive.value && !(trackingRequested && authorized() && precisionRestrictionEnabled() && !source.hasPreciseAuthorization())) {
            LocationFixAvailability.WaitingForFix
        } else {
            val enabled = precisionRestrictionEnabled()
            val precise = !enabled || source.hasPreciseAuthorization()
            when {
                !precise -> LocationFixAvailability.ApproximateAuthorization
                !_isActive.value -> LocationFixAvailability.WaitingForFix
                current == null -> LocationFixAvailability.WaitingForFix
                !isTransmissionAllowed() || !isFreshFix(current) -> LocationFixAvailability.Expired
                else -> when (locationPrecisionRestriction(enabled, precise, current.horizontalAccuracyMeters)) {
                    LocationPrecisionRestriction.ApproximateAuthorization -> LocationFixAvailability.ApproximateAuthorization
                    LocationPrecisionRestriction.UnknownAccuracy -> LocationFixAvailability.UnknownAccuracy
                    LocationPrecisionRestriction.ExcessiveAccuracyRadius -> LocationFixAvailability.ExcessiveAccuracyRadius
                    null -> LocationFixAvailability.Fresh
                }
            }
        }
        setRestrictionActive(availability == LocationFixAvailability.ApproximateAuthorization ||
            availability == LocationFixAvailability.UnknownAccuracy ||
            availability == LocationFixAvailability.ExcessiveAccuracyRadius)
        lastAvailability = availability
        onFixAvailabilityChanged(availability)
    }

    private fun sendImmediateIfCached(identifier: String) {
        if (identifier !in readySessions()) return
        latest?.let { sendToDevice(identifier, it) }
    }

    private fun sendToReadySessions(location: GeoLocation) {
        readySessions().forEach { sendToDevice(it, location) }
    }

    private fun sendToDevice(identifier: String, location: GeoLocation) {
        if (!canSend(location)) return
        val config = configFor(identifier) ?: LocationDataConfig(shouldSendTimeZoneAndDst = false)
        val packet = LocationPacketBuilder.buildLocationDataPacket(
            config,
            location.latitude,
            location.longitude,
            PlatformTimeZoneInfo(),
        )
        val generation = transmissionGeneration
        val boundary = authorizationBoundary.load()
        val queued =
            port.writeLatestLocation(identifier, packet) {
                boundary === authorizationBoundary.load() && generation == transmissionGeneration &&
                    canSend(location) && generation == transmissionGeneration && boundary === authorizationBoundary.load()
            }
        if (queued) onPacketQueued(identifier)
        if (queued && _isActive.value) _isTransmitting.value = true
    }

    private fun isAtLeastAsNew(new: GeoLocation, current: GeoLocation): Boolean =
        if (new.elapsedRealtimeMillis != null && current.elapsedRealtimeMillis != null)
            new.elapsedRealtimeMillis >= current.elapsedRealtimeMillis
        else new.timestampMillis >= current.timestampMillis

    private fun shouldUpdateLocation(new: GeoLocation, current: GeoLocation?): Boolean {
        current ?: return true
        val newElapsed = new.elapsedRealtimeMillis
        val currentElapsed = current.elapsedRealtimeMillis
        val sampleDelta = if (newElapsed != null && currentElapsed != null) {
            newElapsed - currentElapsed
        } else {
            new.timestampMillis - current.timestampMillis
        }
        if (sampleDelta < 0) return false
        if (!isFreshFix(current)) return true
        if (new.horizontalAccuracyMeters < 0 || current.horizontalAccuracyMeters < 0) return true

        val accuracyDifference = new.horizontalAccuracyMeters - current.horizontalAccuracyMeters
        if (accuracyDifference <= SonyBluetoothConstants.ACCURACY_THRESHOLD_METERS) return true

        return sampleDelta > MAX_LOCATION_FIX_AGE_MS
    }

    private fun canSend(location: GeoLocation): Boolean {
        if (!_isActive.value || !authorized() || !isFreshFix(location) || !afterAuthorizationBoundary(location)) return false
        if (!precisionRestrictionEnabled()) return true
        // Each enqueue and each queue callback rechecks authorization independently.
        val precise = source.hasPreciseAuthorization()
        val restricted = locationPrecisionRestriction(true, precise, location.horizontalAccuracyMeters) != null ||
            latest?.let { locationPrecisionRestriction(true, precise, it.horizontalAccuracyMeters) != null } == true
        if (restricted) setRestrictionActive(true)
        return !restricted
    }

    private fun setRestrictionActive(active: Boolean) {
        if (active && !restrictionActive) transmissionGeneration++
        restrictionActive = active
    }

    private fun isFreshFix(location: GeoLocation): Boolean =
        source.isFresh(location, Clock.System.now().toEpochMilliseconds())

    private fun afterAuthorizationBoundary(location: GeoLocation): Boolean {
        val boundary = authorizationBoundary.load() ?: return true
        if (boundary !== processedBoundary.load()) return false
        val elapsed = location.elapsedRealtimeMillis
        return if (elapsed != null && boundary.elapsed != null) elapsed > boundary.elapsed
        else location.timestampMillis > boundary.wall
    }
}
