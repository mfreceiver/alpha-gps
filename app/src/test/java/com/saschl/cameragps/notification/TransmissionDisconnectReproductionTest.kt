package com.saschl.cameragps.notification

import android.app.Notification
import androidx.test.core.app.ApplicationProvider
import com.saschl.cameragps.R
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSession
import com.sasch.cameragps.sharednew.notification.TransmissionNotificationCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
    fun locationLossRecoveryAndTwoRealDisconnectsUseTheRightChannel() = runTest {
        val updates = mutableListOf<Notification>()
        val publisher = AndroidTransmissionNotificationPublisher(
            ApplicationProvider.getApplicationContext(),
            isChannelEnabled = { true },
        ) { _, notification -> updates += notification }
        val sessions = MutableStateFlow<Map<String, CameraSession>>(emptyMap())
        val sending = MutableStateFlow(false)
        val connected = MutableStateFlow<Set<String>>(emptySet())
        TransmissionNotificationCoordinator(backgroundScope, sessions, sending, publisher = publisher,
            connectedDevices = connected).start()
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
        sessions.value = mapOf("B" to CameraSession("B", BleSessionPhase.Transmitting))
        runCurrent()
        assertEquals(NotificationsHelper.DISCONNECT_NOTIFICATION_CHANNEL, updates.last().channelId)
        // Losing the phone fix while B is still connected is not another disconnect.
        sending.value = false
        runCurrent()
        assertNotEquals(NotificationsHelper.DISCONNECT_NOTIFICATION_CHANNEL, updates.last().channelId)
        connected.value = emptySet()
        sessions.value = emptyMap()
        runCurrent()
        assertEquals(NotificationsHelper.DISCONNECT_NOTIFICATION_CHANNEL, updates.last().channelId)
    }
}
