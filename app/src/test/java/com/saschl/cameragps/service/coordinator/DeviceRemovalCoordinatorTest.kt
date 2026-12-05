package com.saschl.cameragps.service.coordinator

import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.saschl.cameragps.ui.device.FakeCameraDeviceDao
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression: the removal flow used to send the shutdown request before the
 * Room delete was committed; the service then read an enabled-device count one
 * too high and never stopped for an empty device list. The coordinator must
 * guarantee the delete is visible before any shutdown judgement runs.
 */
class DeviceRemovalCoordinatorTest {

    private fun device(mac: String) = CameraDevice(mac = mac, deviceEnabled = true)

    /** The table as the removal starts: these cameras saved, none of them written during the test. */
    private fun tableWith(vararg devices: CameraDevice) = FakeCameraDeviceDao().apply { table += devices }

    @Test
    fun `shutdown judgement sees the committed delete of the last device`() = runBlocking {
        val dao = tableWith(device("AA:01"))
        var stopServiceDecision: Boolean? = null
        val coordinator = DeviceRemovalCoordinator(dao) { _ ->
            dao.events += "shutdown-request"
            // The service's judgement, read at request time — exactly where it
            // used to race ahead of the un-committed delete and see count = 1.
            stopServiceDecision = dao.getEnabledDeviceCount() == 0
        }

        coordinator.remove(device("AA:01"))

        assertEquals(listOf("delete:AA:01", "shutdown-request"), dao.events)
        assertEquals("service must stop once the last device is deleted", true, stopServiceDecision)
    }

    @Test
    fun `removing one of several devices does not stop the service`() = runBlocking {
        val dao = tableWith(device("AA:01"), device("AA:02"))
        var stopServiceDecision: Boolean? = null
        val coordinator = DeviceRemovalCoordinator(dao) { _ ->
            stopServiceDecision = dao.getEnabledDeviceCount() == 0
        }

        coordinator.remove(device("AA:01"))

        assertTrue("remaining device must keep the enabled count above zero", dao.getEnabledDeviceCount() == 1)
        assertEquals("service must not stop while another enabled device remains", false, stopServiceDecision)
    }
}
