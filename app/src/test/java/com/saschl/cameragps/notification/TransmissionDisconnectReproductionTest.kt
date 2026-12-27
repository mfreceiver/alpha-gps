package com.saschl.cameragps.notification

import android.app.Notification
import androidx.test.core.app.ApplicationProvider
import com.saschl.cameragps.R
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSession
import com.sasch.cameragps.sharednew.bluetooth.status.CameraLiveStatus
import com.sasch.cameragps.sharednew.bluetooth.status.LocationDeliveryState
import com.sasch.cameragps.sharednew.notification.TransmissionNotificationCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class TransmissionDisconnectReproductionTest {
    @Test
    fun connectedCameraDeliveryStatesAndActualDisconnectAreIndependent() = runTest {
        val updates = mutableListOf<Notification>()
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val publisher = AndroidTransmissionNotificationPublisher(context, isChannelEnabled = { true }) { _, n -> updates += n }
        val losses = MutableSharedFlow<String>(extraBufferCapacity = 16)
        val connected = MutableStateFlow(setOf("A"))
        val statuses = MutableStateFlow(mapOf("A" to CameraLiveStatus("A", delivery = LocationDeliveryState.WaitingForFix)))
        val sessions = MutableStateFlow<Map<String, CameraSession>>(emptyMap())
        val sending = MutableStateFlow(false)
        TransmissionNotificationCoordinator(backgroundScope, sessions, sending, publisher = publisher,
            connectedDevices = connected, liveStatuses = statuses, linkLosses = losses,
            deviceNames = MutableStateFlow(mapOf("A" to "Alpha"))).start()
        runCurrent()
        assertEquals("Alpha", updates.last().extras.getString(Notification.EXTRA_TITLE))
        val cases = listOf(
            LocationDeliveryState.WaitingForFix to R.string.notification_delivery_waiting_fix,
            LocationDeliveryState.WaitingForWrite to R.string.notification_delivery_waiting_write,
            LocationDeliveryState.Written to R.string.notification_delivery_written,
            LocationDeliveryState.Expired to R.string.notification_delivery_expired,
            LocationDeliveryState.WriteFailed to R.string.notification_delivery_failed,
            LocationDeliveryState.DisabledByCamera to R.string.notification_delivery_disabled_camera,
            LocationDeliveryState.Written to R.string.notification_delivery_written,
        )
        for ((state, text) in cases) {
            statuses.value = mapOf("A" to CameraLiveStatus("A", delivery = state))
            runCurrent()
            assertEquals(context.getString(text), updates.last().extras.getString(Notification.EXTRA_TEXT))
            assertNotEquals(NotificationsHelper.DISCONNECT_NOTIFICATION_CHANNEL, updates.last().channelId)
        }
        connected.value = setOf("A", "B")
        statuses.value = statuses.value + ("B" to CameraLiveStatus("B", delivery = LocationDeliveryState.WaitingForWrite))
        runCurrent()
        assertEquals(context.getString(R.string.notification_confirmed_count, 1, 2), updates.last().extras.getString(Notification.EXTRA_TEXT))
        connected.value = setOf("B")
        losses.tryEmit("A")
        runCurrent()
        assertEquals(1, updates.count { it.channelId == NotificationsHelper.DISCONNECT_NOTIFICATION_CHANNEL })
        assertEquals(context.getString(R.string.notification_delivery_waiting_write), updates.last { it.channelId != NotificationsHelper.DISCONNECT_NOTIFICATION_CHANNEL }.extras.getString(Notification.EXTRA_TEXT))
    }

    @Test
    fun multiCameraFailureAndLinkingOffRefreshWithoutChangingConfirmedCount() = runTest {
        val updates = mutableListOf<Notification>()
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val publisher = AndroidTransmissionNotificationPublisher(context, isChannelEnabled = { true }) { _, n -> updates += n }
        val statuses = MutableStateFlow(mapOf(
            "A" to CameraLiveStatus("A", delivery = LocationDeliveryState.Written),
            "B" to CameraLiveStatus("B", delivery = LocationDeliveryState.WaitingForWrite),
        ))
        TransmissionNotificationCoordinator(backgroundScope, MutableStateFlow(emptyMap()), MutableStateFlow(false),
            publisher = publisher, connectedDevices = MutableStateFlow(setOf("A", "B")), liveStatuses = statuses).start()
        runCurrent()
        val initialCount = updates.size
        statuses.value = statuses.value + ("B" to statuses.value.getValue("B").copy(delivery = LocationDeliveryState.WriteFailed))
        runCurrent()
        assertEquals(initialCount + 1, updates.size)
        org.junit.Assert.assertTrue(updates.last().extras.getString(Notification.EXTRA_TEXT)!!.contains("failed", ignoreCase = true))
        statuses.value = statuses.value + ("B" to statuses.value.getValue("B").copy(delivery = LocationDeliveryState.DisabledByCamera))
        runCurrent()
        assertEquals(initialCount + 2, updates.size)
        val text = updates.last().extras.getString(Notification.EXTRA_TEXT)!!
        org.junit.Assert.assertTrue(text.contains("off", ignoreCase = true))
        org.junit.Assert.assertTrue(text.contains("enable", ignoreCase = true))
    }

    @Test
    fun multiCameraShowsCountsAndGuidanceInBothLanguages() = runTest {
        val base = ApplicationProvider.getApplicationContext<android.content.Context>()
        for (locale in listOf(java.util.Locale.ENGLISH, java.util.Locale.SIMPLIFIED_CHINESE)) {
            val configuration = android.content.res.Configuration(base.resources.configuration).apply { setLocale(locale) }
            val context = base.createConfigurationContext(configuration)
            val updates = mutableListOf<Notification>()
            val publisher = AndroidTransmissionNotificationPublisher(context, isChannelEnabled = { true }) { _, n -> updates += n }
            val statuses = mapOf(
                "A" to CameraLiveStatus("A", delivery = LocationDeliveryState.Written),
                "B" to CameraLiveStatus("B", delivery = LocationDeliveryState.WriteFailed),
                "C" to CameraLiveStatus("C", delivery = LocationDeliveryState.DisabledByCamera),
            )
            TransmissionNotificationCoordinator(backgroundScope, MutableStateFlow(emptyMap()), MutableStateFlow(false),
                publisher = publisher, connectedDevices = MutableStateFlow(statuses.keys), liveStatuses = MutableStateFlow(statuses)).start()
            runCurrent()
            val notification = updates.last()
            assertEquals(context.getString(R.string.notification_connected_count, 3), notification.extras.getString(Notification.EXTRA_TITLE))
            val text = notification.extras.getString(Notification.EXTRA_TEXT)!!
            org.junit.Assert.assertTrue(text.contains(context.getString(R.string.notification_confirmed_count, 1, 3)))
            org.junit.Assert.assertTrue(text.contains(context.getString(R.string.notification_failed_count, 1)))
            org.junit.Assert.assertTrue(text.contains(context.getString(R.string.notification_camera_disabled_count, 1)))
        }
    }

    @Test
    fun disconnectAndReconnectBeforeCollectorRunsStillAlerts() = runTest {
        val updates = mutableListOf<Notification>()
        val publisher = AndroidTransmissionNotificationPublisher(
            ApplicationProvider.getApplicationContext(), isChannelEnabled = { true },
        ) { _, notification -> updates += notification }
        val losses = MutableSharedFlow<String>(extraBufferCapacity = 16)
        val connected = MutableStateFlow(setOf("A"))
        TransmissionNotificationCoordinator(backgroundScope, MutableStateFlow(emptyMap()), MutableStateFlow(false),
            publisher = publisher, connectedDevices = connected,
            liveStatuses = MutableStateFlow(emptyMap()), linkLosses = losses).start()
        runCurrent()
        connected.value = emptySet()
        losses.tryEmit("A")
        connected.value = setOf("A")
        runCurrent()
        assertEquals(1, updates.count { it.channelId == NotificationsHelper.DISCONNECT_NOTIFICATION_CHANNEL })
    }

    @Test
    fun locationLossRecoveryAndTwoRealDisconnectsUseTheRightChannel() = runTest {
        val updates = mutableListOf<Notification>()
        val publisher = AndroidTransmissionNotificationPublisher(
            ApplicationProvider.getApplicationContext(),
            isChannelEnabled = { true },
        ) { _, notification -> updates += notification }
        val sessions = MutableStateFlow<Map<String, CameraSession>>(emptyMap())
        val sending = MutableStateFlow(false)
        val losses = MutableSharedFlow<String>(extraBufferCapacity = 16)
        val connected = MutableStateFlow<Set<String>>(emptySet())
        TransmissionNotificationCoordinator(backgroundScope, sessions, sending, publisher = publisher,
            connectedDevices = connected, linkLosses = losses).start()
        runCurrent()
        connected.value = setOf("A", "B")
        sessions.value = listOf("A", "B").associateWith { CameraSession(it, BleSessionPhase.Transmitting) }
        sending.value = true
        runCurrent()
        sending.value = false
        runCurrent()
        assertNotEquals(NotificationsHelper.DISCONNECT_NOTIFICATION_CHANNEL, updates.last().channelId)
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        assertEquals(context.getString(R.string.notification_transfer_inactive), updates.last().extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        sending.value = true
        runCurrent()
        assertNotEquals(NotificationsHelper.DISCONNECT_NOTIFICATION_CHANNEL, updates.last().channelId)
        connected.value = setOf("B")
        losses.tryEmit("A")
        sessions.value = mapOf("B" to CameraSession("B", BleSessionPhase.Transmitting))
        runCurrent()
        assertEquals(1, updates.count { it.channelId == NotificationsHelper.DISCONNECT_NOTIFICATION_CHANNEL })
        // Losing the phone fix while B is still connected is not another disconnect.
        sending.value = false
        runCurrent()
        assertNotEquals(NotificationsHelper.DISCONNECT_NOTIFICATION_CHANNEL, updates.last().channelId)
        connected.value = emptySet()
        losses.tryEmit("B")
        sessions.value = emptyMap()
        runCurrent()
        assertEquals(2, updates.count { it.channelId == NotificationsHelper.DISCONNECT_NOTIFICATION_CHANNEL })
    }
}
