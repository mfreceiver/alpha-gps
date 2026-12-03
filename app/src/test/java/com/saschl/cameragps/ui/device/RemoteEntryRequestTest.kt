package com.saschl.cameragps.ui.device

import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionStatus.Connected
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionStatus.Connecting
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionStatus.Disconnected
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteEntryRequestTest {
    @Test
    fun opensExactlyOnceWhenTheLinkComesUp() {
        val request = RemoteEntryRequest()
        request.request(Disconnected)
        assertFalse(request.onStatus(Disconnected))
        assertFalse(request.onStatus(Connecting))
        assertTrue(request.onStatus(Connected))
        assertFalse(request.pending)
        assertFalse(request.onStatus(Connected))
    }

    @Test
    fun theLinklessStatusSeenRightAfterTheTapDoesNotDropTheRequest() {
        val request = RemoteEntryRequest()
        request.request(Disconnected)
        assertFalse(request.onStatus(Disconnected))
        assertFalse(request.onStatus(Disconnected))
        assertTrue(request.pending)
    }

    @Test
    fun aFailedAttemptDropsTheRequest() {
        val request = RemoteEntryRequest()
        request.request(Disconnected)
        request.onStatus(Connecting)
        assertFalse(request.onStatus(Disconnected))
        assertFalse(request.pending)
        // A later, unrelated connection must not open the tool.
        assertFalse(request.onStatus(Connected))
    }

    @Test
    fun aRequestMadeWhileAlreadyConnectingIsDroppedWhenThatAttemptFails() {
        val request = RemoteEntryRequest()
        request.request(Connecting)
        assertFalse(request.onStatus(Disconnected))
        assertFalse(request.pending)
    }

    @Test
    fun cancelDropsTheRequestEvenMidAttempt() {
        val request = RemoteEntryRequest()
        request.request(Disconnected)
        request.onStatus(Connecting)
        request.cancel()
        assertFalse(request.onStatus(Connected))
        assertFalse(request.pending)
    }

    @Test
    fun aRequestWithoutAnyAttemptDoesNothing() {
        val request = RemoteEntryRequest()
        assertFalse(request.onStatus(Connected))
        assertFalse(request.onStatus(Connecting))
    }
}
