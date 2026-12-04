package com.saschl.cameragps.ui.device

import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionOutcome
import com.saschl.cameragps.service.coordinator.DeviceConnectionRequests
import com.saschl.cameragps.service.coordinator.DeviceConnectionSource
import com.saschl.cameragps.ui.pairing.PairingBondState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DeviceDetailServiceActionsTest {
    @Test
    fun resumeRequiresLocationPermissionAndRegistersItsDelivery() = runTest {
        val address = "02:00:00:00:17:29"
        val dao = FakeCameraDeviceDao()
        dao.insertDevice(CameraDevice(address))
        val requests = DeviceConnectionRequests(
            dao, { mapOf(address to 1729) }, { PairingBondState.Bonded }, { true },
        )
        var granted = false
        var starts = 0
        val actions = AndroidDeviceDetailServiceActions(
            requests, bluetoothReady = { false }, observePresence = { _, _ -> error("Unexpected presence change") },
            scope = this, hasLocationPermission = { granted },
            startForegroundService = { starts++; true },
            startDisconnectService = { error("Unexpected disconnect") },
            shutdownService = { error("Unexpected shutdown") },
        )
        actions.beginDeviceVisit(address, 1729, "visit")
        val photo = checkNotNull(requests.request(address, DeviceConnectionSource.Photo))

        assertFalse(actions.resumeConnection(address, 1729))
        runCurrent()
        assertEquals(0, starts)
        assertNull(requests.joinConnection(photo))

        granted = true
        assertTrue(actions.resumeConnection(address, 1729))
        granted = false // Revoked before the authorized delivery reaches the platform.
        runCurrent()
        assertEquals(0, starts)
        assertNull(requests.joinConnection(photo))

        granted = true
        assertTrue(actions.resumeConnection(address, 1729))
        runCurrent()
        assertEquals(1, starts)
        val joined = checkNotNull(requests.joinConnection(photo))
        assertTrue(actions.resumeConnection(address, 1729))
        runCurrent()
        assertEquals(1, starts)
        assertTrue(actions.cancelAttempt(address, 1729, "visit"))
        assertEquals(DeviceConnectionOutcome.Cancelled, joined.awaitTerminal().outcome)
    }
}
