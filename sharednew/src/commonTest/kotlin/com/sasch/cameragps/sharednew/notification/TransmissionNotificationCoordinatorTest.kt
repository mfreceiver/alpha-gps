package com.sasch.cameragps.sharednew.notification

import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSession
import com.sasch.cameragps.sharednew.bluetooth.status.CameraLiveStatus
import com.sasch.cameragps.sharednew.bluetooth.status.LocationDeliveryState
import com.sasch.cameragps.sharednew.bluetooth.status.GpsWriteStats
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

@OptIn(ExperimentalCoroutinesApi::class)
class TransmissionNotificationCoordinatorTest {
    @Test
    fun noStatusWhileConnectingHandshakingOrWaitingForLocation() = runTest {
        val f = Fixture(backgroundScope)
        runCurrent()
        for (phase in BleSessionPhase.entries) {
            f.sessions.value = mapOf("A" to CameraSession("A", phase))
            runCurrent()
        }
        assertEquals(listOf(0), f.publisher.updates)
        f.transmitting.value = true
        f.sessions.value = mapOf("A" to CameraSession("A", BleSessionPhase.Connecting))
        runCurrent()
        assertEquals(listOf(0), f.publisher.updates)
    }

    @Test
    fun countsOnlyTransmittingCamerasAndRemovesStatusAfterLastDisconnect() = runTest {
        val f = Fixture(backgroundScope)
        runCurrent()
        f.transmitting.value = true
        f.sessions.value = mapOf("A" to ready("A"), "B" to CameraSession("B"))
        runCurrent()
        f.sessions.value = mapOf("A" to ready("A"), "B" to ready("B"))
        runCurrent()
        // Unrelated session updates must not post another notification.
        f.sessions.value = f.sessions.value + ("A" to ready("A").copy(remoteFeatureActive = true))
        runCurrent()
        f.sessions.value = mapOf("B" to ready("B"))
        runCurrent()
        f.sessions.value = emptyMap()
        runCurrent()
        assertEquals(listOf(0, 1, 2, 1, 0), f.publisher.updates)
    }

    @Test
    fun advisoryCameraStatusDoesNotChangeTransmittingCount() = runTest {
        val f = Fixture(backgroundScope)
        runCurrent()
        f.transmitting.value = true
        f.sessions.value = mapOf("A" to ready("A"), "B" to ready("B"))
        runCurrent()
        f.sessions.value = f.sessions.value +
                ("A" to ready("A").copy(
                    locationDisabledByCamera = true,
                    remoteFeatureActive = true
                ))
        runCurrent()
        assertEquals(2, f.coordinator.transmittingCameraCount.value)
        f.sessions.value = f.sessions.value +
                ("B" to ready("B").copy(locationDisabledByCamera = true))
        runCurrent()
        assertEquals(listOf(0, 2), f.publisher.updates)
    }

    @Test
    fun disablingTransmissionPreferenceOrPermissionClearsStatus() = runTest {
        val f = Fixture(backgroundScope)
        runCurrent()
        f.sessions.value = mapOf("A" to ready("A"))
        f.transmitting.value = true
        runCurrent()
        f.enabled.value = false
        runCurrent()
        f.enabled.value = true
        runCurrent()
        f.authorized.value = false
        runCurrent()
        f.authorized.value = true
        runCurrent()
        f.transmitting.value = false
        runCurrent()
        assertEquals(listOf(0, 1, 0, 1, 0, 1, 0), f.publisher.updates)
    }

    @Test
    fun lateNativePostCannotResurrectNotificationAfterDisabling() = runTest {
        val f = Fixture(backgroundScope)
        val posted = CompletableDeferred<Unit>()
        f.publisher.beforeShow = { posted.await() }
        runCurrent()
        f.sessions.value = mapOf("A" to ready("A"))
        f.transmitting.value = true
        runCurrent()
        f.enabled.value = false
        runCurrent()
        assertEquals(0, f.coordinator.visibleCameraCount.value)
        posted.complete(Unit)
        runCurrent()
        assertEquals(listOf(0, 1, 0), f.publisher.updates)
    }

    @Test
    fun foregroundStatusWaitsForLocationAndReturnsToIdleWhenTrackingStops() = runTest {
        val sessions = MutableStateFlow(mapOf("A" to ready("A")))
        val transmitting = MutableStateFlow(false)
        val publisher = FakePublisher()
        // Android supplies no opt-in or notification-permission gate: its service
        // always needs an ongoing notification, including the idle/waiting state.
        TransmissionNotificationCoordinator(
            backgroundScope, sessions, transmitting, publisher = publisher,
        ).start()
        runCurrent()
        assertEquals(listOf(0), publisher.updates)
        transmitting.value = true
        runCurrent()
        transmitting.value = false
        runCurrent()
        sessions.value = emptyMap()
        runCurrent()
        assertEquals(listOf(0, 1, 0), publisher.updates)
    }

    @Test
    fun serviceTeardownDoesNotRepostWaitingAfterPublishingIsCancelled() = runTest {
        val f = Fixture(backgroundScope)
        val publishingJob = f.coordinator.start()
        assertSame(publishingJob, f.coordinator.start())
        runCurrent()
        f.sessions.value = mapOf("A" to ready("A"))
        f.transmitting.value = true
        runCurrent()
        publishingJob.cancel()
        f.transmitting.value = false
        f.sessions.value = emptyMap()
        runCurrent()
        assertEquals(listOf(0, 1), f.publisher.updates)
    }

    @Test
    fun singleCameraRendersNameAndRenameRefreshesNotification() = runTest {
        val f = NamedFixture(backgroundScope)
        runCurrent()
        f.transmitting.value = true
        f.sessions.value = mapOf("AA:BB" to ready("AA:BB"))
        runCurrent()
        // Name appears once known — no count change in between.
        f.names.value = mapOf("AA:BB" to "Alpha 7 IV")
        runCurrent()
        // A rename of the single camera re-publishes.
        f.names.value = mapOf("AA:BB" to "Holiday Cam")
        runCurrent()
        // Unrelated name-table updates (other cameras) must not re-publish.
        f.names.value = mapOf("AA:BB" to "Holiday Cam", "CC:DD" to "Other")
        runCurrent()
        assertEquals(
            listOf(null, "Alpha 7 IV", "Holiday Cam"),
            f.publisher.singleUpdates,
        )
        assertEquals(listOf(0), f.publisher.multiUpdates)
    }

    @Test
    fun multiCameraKeepsCountStyleAndBlankSingleNameFallsBack() = runTest {
        val f = NamedFixture(backgroundScope)
        runCurrent()
        f.transmitting.value = true
        // Two ready cameras: count style regardless of names.
        f.names.value = mapOf("AA:BB" to "Alpha 7 IV", "CC:DD" to "Other")
        f.sessions.value = mapOf("AA:BB" to ready("AA:BB"), "CC:DD" to ready("CC:DD"))
        runCurrent()
        f.names.value = mapOf("AA:BB" to "Renamed")
        runCurrent()
        assertEquals(listOf(0, 2), f.publisher.multiUpdates)
        assertEquals(emptyList<String?>(), f.publisher.singleUpdates)
        // Back to a single camera without a name entry: null → generic fallback.
        f.names.value = emptyMap()
        f.sessions.value = mapOf("AA:BB" to ready("AA:BB"))
        runCurrent()
        assertEquals(listOf<String?>(null), f.publisher.singleUpdates)
    }

    @Test
    fun deliverySnapshotsUseConnectedDevicesAndIgnoreUnrelatedTelemetry() = runTest {
        val sessions = MutableStateFlow<Map<String, CameraSession>>(emptyMap())
        val transmitting = MutableStateFlow(false)
        val connected = MutableStateFlow(setOf("A"))
        val names = MutableStateFlow(mapOf("A" to "Alpha"))
        val statuses = MutableStateFlow(mapOf("A" to CameraLiveStatus("A", delivery = LocationDeliveryState.WaitingForFix)))
        val snapshots = mutableListOf<TransmissionNotificationCoordinator.DeliveryStatus>()
        val publisher = object : TransmissionNotificationCoordinator.Publisher {
            override suspend fun show(cameraCount: Int) = Unit
            override fun showIdle() = Unit
            override suspend fun showDeliveryStatus(status: TransmissionNotificationCoordinator.DeliveryStatus) {
                snapshots += status
            }
        }
        TransmissionNotificationCoordinator(backgroundScope, sessions, transmitting, publisher = publisher,
            deviceNames = names, connectedDevices = connected, liveStatuses = statuses).start()
        runCurrent()
        assertEquals(TransmissionNotificationCoordinator.DeliveryStatus(setOf("A"), "Alpha", LocationDeliveryState.WaitingForFix, 0), snapshots.last())
        statuses.value = mapOf("A" to statuses.value.getValue("A").copy(rssiDbm = -60, gps = GpsWriteStats(writtenCount = 4)))
        runCurrent()
        assertEquals(1, snapshots.size)
        statuses.value = mapOf("A" to statuses.value.getValue("A").copy(delivery = LocationDeliveryState.Written))
        connected.value = setOf("A", "B")
        runCurrent()
        assertEquals(1, snapshots.last().confirmedCount)
        assertEquals(2, snapshots.last().connectedDevices.size)
        statuses.value = statuses.value + ("B" to CameraLiveStatus("B", delivery = LocationDeliveryState.WaitingForWrite))
        runCurrent()
        assertEquals(1, snapshots.last().confirmedCount)
        statuses.value = statuses.value + ("A" to statuses.value.getValue("A").copy(delivery = LocationDeliveryState.Expired))
        runCurrent()
        assertEquals(0, snapshots.last().confirmedCount)
        statuses.value = statuses.value + ("A" to statuses.value.getValue("A").copy(delivery = LocationDeliveryState.UnknownAccuracy))
        runCurrent()
        assertEquals(LocationDeliveryState.UnknownAccuracy, snapshots.last().restriction)
        connected.value = setOf("B")
        runCurrent()
        assertEquals(LocationDeliveryState.WaitingForWrite, snapshots.last().singleDelivery)
    }

    private class NamedFixture(scope: CoroutineScope) {
        val sessions = MutableStateFlow<Map<String, CameraSession>>(emptyMap())
        val transmitting = MutableStateFlow(false)
        val names = MutableStateFlow<Map<String, String>>(emptyMap())
        val publisher = NamedPublisher()
        val coordinator = TransmissionNotificationCoordinator(
            scope, sessions, transmitting, publisher = publisher, deviceNames = names,
        ).also { it.start() }
    }

    private class NamedPublisher : TransmissionNotificationCoordinator.Publisher {
        val singleUpdates = mutableListOf<String?>()
        val multiUpdates = mutableListOf<Int>()
        override suspend fun show(cameraCount: Int) {
            multiUpdates += cameraCount
        }

        override suspend fun showSingleCamera(cameraCount: Int, cameraName: String?) {
            singleUpdates += cameraName
        }

        override fun showIdle() {
            multiUpdates += 0
        }
    }

    private class Fixture(scope: CoroutineScope) {
        val sessions = MutableStateFlow<Map<String, CameraSession>>(emptyMap())
        val transmitting = MutableStateFlow(false)
        val enabled = MutableStateFlow(true)
        val authorized = MutableStateFlow(true)
        val names = MutableStateFlow<Map<String, String>>(emptyMap())
        val publisher = FakePublisher()
        val coordinator = TransmissionNotificationCoordinator(
            scope,
            sessions,
            transmitting,
            enabled,
            authorized,
            publisher,
            deviceNames = names,
        )
            .also { it.start() }
    }

    private class FakePublisher : TransmissionNotificationCoordinator.Publisher {
        val updates = mutableListOf<Int>()
        var beforeShow: suspend () -> Unit = {}
        override suspend fun show(cameraCount: Int) {
            beforeShow()
            updates += cameraCount
        }

        override fun showIdle() {
            updates += 0
        }
    }

    private companion object {
        fun ready(id: String) = CameraSession(id, BleSessionPhase.Transmitting)
    }
}
