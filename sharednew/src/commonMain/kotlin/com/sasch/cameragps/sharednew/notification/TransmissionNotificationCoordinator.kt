package com.sasch.cameragps.sharednew.notification

import com.sasch.cameragps.sharednew.bluetooth.session.CameraSession
import com.sasch.cameragps.sharednew.bluetooth.status.CameraLiveStatus
import com.sasch.cameragps.sharednew.bluetooth.status.LocationDeliveryState
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** One status notification, driven by session state rather than individual GPS updates. */
class TransmissionNotificationCoordinator(
    private val scope: CoroutineScope,
    sessions: StateFlow<Map<String, CameraSession>>,
    transmitting: StateFlow<Boolean>,
    // Android's foreground status is mandatory; iOS supplies its opt-in/permission gates.
    enabled: Flow<Boolean> = flowOf(true),
    authorized: Flow<Boolean> = flowOf(true),
    private val publisher: Publisher,
    // Resolved display names by uppercase MAC. Merged into the published status so a
    // rename of the single ready camera refreshes the notification without a count change.
    deviceNames: Flow<Map<String, String>> = flowOf(emptyMap()),
    connectedDevices: Flow<Set<String>> = flowOf(emptySet()),
    liveStatuses: Flow<Map<String, CameraLiveStatus>>? = null,
    private val linkLosses: Flow<String> = emptyFlow(),
) {
    interface Publisher {
        /** Replace the existing status notification; return after the native operation completes. */
        suspend fun show(cameraCount: Int)

        /**
         * Exactly one ready camera: render its display name when known. A null name
         * falls back to the platform's generic "camera" label.
         */
        suspend fun showSingleCamera(cameraCount: Int, cameraName: String?) = show(cameraCount)

        /** Platforms that render delivery details can override this without changing legacy callers. */
        suspend fun showDeliveryStatus(status: DeliveryStatus) {
            showStatus(status.connectedDevices.size, status.singleCameraName, status.connectedDevices)
        }

        /** A transport-confirmed link was lost; never inferred from a status snapshot. */
        suspend fun showDisconnect(status: Status) = Unit

        /** Android keeps a waiting foreground notification; iOS removes its status. */
        fun showIdle()

        /** A snapshot includes actual transport links, independently of the sending count. */
        suspend fun showStatus(cameraCount: Int, cameraName: String?, connectedDevices: Set<String>) {
            when (cameraCount) {
                0 -> showIdle()
                1 -> showSingleCamera(cameraCount, cameraName)
                else -> show(cameraCount)
            }
        }
    }

    /** What the status notification currently renders. Equality gates re-publishing. */
    data class DeliveryStatus(
        val connectedDevices: Set<String>,
        val singleCameraName: String?,
        val singleDelivery: LocationDeliveryState?,
        val confirmedCount: Int,
        val failedCount: Int = 0,
        val cameraDisabledCount: Int = 0,
        val restriction: LocationDeliveryState? = null,
    )

    data class Status(
        val cameraCount: Int,
        val singleCameraName: String?,
        val connectedDevices: Set<String> = emptySet(),
        val delivery: DeliveryStatus? = null,
    )

    val transmittingCameraCount: StateFlow<Int> =
        combine(sessions, transmitting) { current, active ->
            if (active) current.values.count { it.isLocationReady } else 0
        }.stateIn(scope, SharingStarted.Eagerly, 0)

    private val gates = combine(enabled, authorized) { isEnabled, isAuthorized -> isEnabled && isAuthorized }
    private val connectionStatus = combine(connectedDevices, liveStatuses ?: flowOf(null)) { connected, statuses ->
        connected to statuses
    }
    private val visibleStatus: StateFlow<Status> = combine(
        sessions, transmitting, gates, deviceNames, connectionStatus,
    ) { current, active, allowed, names, connection ->
        val (connected, statuses) = connection
        val visible = if (allowed && active) current.values.count { it.isLocationReady } else 0
        val singleName = if (visible == 1) {
            current.values.filter { it.isLocationReady }.singleOrNull()?.identifier
                ?.let { names[it] }
        } else null
        val delivery = if (allowed && statuses != null) {
            val singleId = connected.singleOrNull()
            DeliveryStatus(
                connected.toSet(),
                singleId?.let { names[it] },
                singleId?.let { statuses[it]?.delivery },
                connected.count { statuses[it]?.delivery == LocationDeliveryState.Written },
                connected.count { statuses[it]?.delivery == LocationDeliveryState.WriteFailed },
                connected.count { statuses[it]?.delivery == LocationDeliveryState.DisabledByCamera },
                connected.asSequence().mapNotNull { statuses[it]?.delivery }.firstOrNull {
                    it == LocationDeliveryState.ApproximateAuthorization ||
                        it == LocationDeliveryState.UnknownAccuracy || it == LocationDeliveryState.ExcessiveAccuracyRadius
                },
            )
        } else null
        if (delivery != null) Status(0, null, connected, delivery)
        else Status(visible, singleName, connected)
    }.stateIn(scope, SharingStarted.Eagerly, Status(0, null))

    val visibleCameraCount: StateFlow<Int> = combine(sessions, transmitting, gates) { current, active, allowed ->
        if (active && allowed) current.values.count { it.isLocationReady } else 0
    }.stateIn(scope, SharingStarted.Eagerly, 0)

    private var publishingJob: Job? = null

    /** Cancel the returned job before platform teardown to prevent further notification updates. */
    fun start(): Job {
        publishingJob?.let { return it }
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Finish an in-flight native post before showing idle on disconnect/disable,
            // otherwise that late post can overwrite the waiting state or reappear on iOS.
            val mutex = Mutex()
            launch(start = CoroutineStart.UNDISPATCHED) {
                linkLosses.collect {
                    mutex.withLock { publisher.showDisconnect(visibleStatus.value) }
                }
            }
            visibleStatus.collect { status ->
                mutex.withLock {
                    val delivery = status.delivery
                    if (delivery != null) publisher.showDeliveryStatus(delivery)
                    else publisher.showStatus(status.cameraCount, status.singleCameraName, status.connectedDevices)
                }
            }
        }.also { publishingJob = it }
    }
}
