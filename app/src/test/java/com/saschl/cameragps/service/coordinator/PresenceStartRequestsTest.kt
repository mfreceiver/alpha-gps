package com.saschl.cameragps.service.coordinator

import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.saschl.cameragps.ui.device.FakeCameraDeviceDao
import com.saschl.cameragps.ui.pairing.PairingBondState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class PresenceStartRequestsTest {
    private val address = "AA:BB"
    private val otherAddress = "CC:DD"

    private fun requests(dao: FakeCameraDeviceDao) = DeviceConnectionRequests(
        dao, { mapOf(address to 1, otherAddress to 2) }, { PairingBondState.Bonded }, { true },
    )

    @Test
    fun `a slow enabled snapshot is rechecked after a manual disconnect`() = runBlocking {
        val captured = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val dao = FakeCameraDeviceDao()
        dao.insertDevice(CameraDevice(address))
        var reads = 0
        dao.afterRead = {
            if (reads++ == 0) {
                captured.complete(Unit)
                resume.await()
            }
        }
        val requests = requests(dao)
        val presence = PresenceStartRequests(this)
        val appearance = checkNotNull(requests.request(address, DeviceConnectionSource.Presence))
        val disconnect = checkNotNull(requests.request(address, DeviceConnectionSource.Disconnect))
        var starts = 0
        val pending = presence.appeared(1) { requests.submit(appearance) { starts++; true } }
        captured.await()
        requests.commitUserIntent(disconnect, enabled = false)
        resume.complete(Unit)
        pending.join()

        assertEquals(3, reads)
        assertEquals(0, starts)
    }

    @Test
    fun `disappearance and repeated appearance retire slow results for the same association`() = runBlocking {
        val resume = CompletableDeferred<Unit>()
        var reads = 0
        val started = mutableListOf<String>()
        val dao = FakeCameraDeviceDao()
        dao.afterRead = {
            if (reads++ == 0) {
                // Model a DAO call that returns even after its caller is cancelled.
                withContext(NonCancellable) { resume.await() }
            }
        }
        val requests = requests(dao)
        val presence = PresenceStartRequests(this)
        fun appear(key: Int, address: String, label: String) = presence.appeared(key) {
            val request = checkNotNull(requests.request(address, DeviceConnectionSource.Presence))
            requests.submit(request) { started += label; true }
        }

        val stale = appear(1, address, "old")
        yield()
        presence.disappeared(1)
        val current = appear(1, address, "current")
        val other = appear(2, otherAddress, "other")
        val repeated = appear(1, address, "repeat")
        resume.complete(Unit)

        listOf(stale, current, other, repeated).forEach { it.join() }
        assertEquals(listOf("other", "repeat"), started)
    }
}
