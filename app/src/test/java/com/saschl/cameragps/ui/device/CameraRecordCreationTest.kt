package com.saschl.cameragps.ui.device

import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.ui.device.DeviceDetailStateStore
import com.saschl.cameragps.service.coordinator.DeviceConnectionRequests
import com.saschl.cameragps.ui.pairing.PairingBondState
import com.saschl.cameragps.ui.pairing.PairingAssociation
import com.saschl.cameragps.ui.pairing.PairingHandoffResult
import com.saschl.cameragps.ui.pairing.PendingPairingRequest
import com.saschl.cameragps.ui.pairing.PairingRequestSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When a camera gets its record in the app, and whether that record is enabled. The real row
 * access of the camera page and the real pairing handoff, on an in-memory table.
 *
 * Only two entrances make an enabled record: a confirmed first pairing, and the user's Connect on
 * the camera page. Everything else either makes none at all (opening the page, a cancelled
 * pairing) or one that is not enabled (a setting).
 */
class CameraRecordCreationTest {

    private companion object {
        const val CAMERA = "AA:BB:CC:DD:EE:11"
        val association = PairingAssociation(CAMERA, 7)
    }

    /** One associated camera: the table, the page's store on it, and the pairing handoff. */
    private class Camera {
        val dao = FakeCameraDeviceDao()
        val log: List<String> get() = dao.events
        private val connectionRequests = DeviceConnectionRequests(
            devices = dao,
            associations = { mapOf(CAMERA to association.associationId) },
            bondState = { PairingBondState.Bonded },
            appEnabled = { true },
        )
        val store = DeviceDetailStateStore(deviceDetailDataSource(dao, connectionRequests))
        private val identity = AssociationIdentity(idsIdentify = true, associationOf = { association })
        private val handoff = AssociatedPairingHandoff(
            requests = connectionRequests,
            startObservation = { _, _ -> },
            refreshAssociations = { dao.events += "refresh" },
        )
        var pending: PendingPairingRequest? = null
        val requests = DevicePairingRequests(
            current = { pending },
            publish = { pending = it },
            nextAttempt = { 1 },
            identity = identity,
            newAssociation = handoff,
            refreshAssociations = { dao.events += "refresh" },
        )
        val row: CameraDevice? get() = dao.table.singleOrNull()
    }

    @Test
    fun aCancelledFirstPairingLeavesNoRecordEvenAfterThePageWasOpened() = runBlocking {
        val camera = Camera()
        // The picker returned the camera, the user left its pairing: the list is refreshed, the
        // association stays, and nothing is saved.
        camera.requests.request(association, PairingRequestSource.NewAssociation)
        val request = camera.pending!!
        camera.requests.closed(request)
        assertNull(camera.pending)
        assertEquals(listOf("refresh"), camera.log)
        assertTrue(camera.dao.table.isEmpty())

        // The camera is still associated, so its page opens (by itself for a single camera).
        camera.store.load(CAMERA, "ILCE-7M4")
        assertTrue("no record is made by opening the page: ${camera.dao.table}", camera.dao.table.isEmpty())
        // The page is usable: the association's name, nothing on, and Connect still there to tap.
        val state = camera.store.uiState.value
        assertEquals("ILCE-7M4", state.deviceName)
        assertFalse(state.isAlwaysOnEnabled)
        assertFalse(state.isDeviceEnabled)
        assertEquals("the page did not try to make the row", listOf("refresh"), camera.log)
    }

    @Test
    fun settingsOnACameraWithoutARecordDoNotEnableIt() = runBlocking {
        val camera = Camera()

        // Rename (also from the list's ⓘ dialog).
        camera.store.setDeviceName(CAMERA, "  Travel camera  ")
        val renamed = camera.row!!
        assertEquals("Travel camera", renamed.deviceName)
        assertTrue(renamed.deviceNameIsCustom)
        assertFalse("a renamed camera is not enabled by it", renamed.deviceEnabled)

        // Keep active.
        camera.store.setAlwaysOnEnabled(CAMERA, true)
        val kept = camera.row!!
        assertTrue(kept.alwaysOnEnabled)
        assertFalse("keep active alone does not enable the camera", kept.deviceEnabled)
        assertEquals("Travel camera", kept.deviceName)

        // The page reads it back as it is.
        camera.store.load(CAMERA)
        assertTrue(camera.store.uiState.value.isAlwaysOnEnabled)
        assertFalse(camera.store.uiState.value.isDeviceEnabled)

        // A manual disconnect persists "stay disconnected" even for a camera without a record,
        // which makes that record switched off.
        camera.dao.table.clear()
        camera.store.setDeviceEnabled(CAMERA, false)
        assertFalse(camera.row!!.deviceEnabled)
    }

    @Test
    fun anExplicitConnectEnablesTheCamera() = runBlocking {
        val camera = Camera()

        // What the page's Connect button does first (DeviceDetailViewModel.connect).
        camera.store.setDeviceEnabled(CAMERA, true)
        val row = camera.row!!
        assertEquals(CAMERA, row.mac)
        assertTrue(row.deviceEnabled)

        // Read back as enabled, and a second Connect does not make a second row.
        camera.store.load(CAMERA)
        assertTrue(camera.store.uiState.value.isDeviceEnabled)
        camera.store.setDeviceEnabled(CAMERA, true)
        assertEquals(1, camera.dao.table.size)
    }

    @Test
    fun keepActiveBeforeOpeningThePageKeepsTheAssociationName() = runBlocking {
        val camera = Camera()

        // "Keep active" on a camera without a record makes a row with the database's placeholder
        // name. Opening the page afterwards must show the association's name, not that placeholder.
        camera.store.setAlwaysOnEnabled(CAMERA, true)
        camera.store.load(CAMERA, "ILCE-7M4")

        val state = camera.store.uiState.value
        assertEquals("ILCE-7M4", state.deviceName)
        assertTrue(state.isAlwaysOnEnabled)
        assertFalse("keep active alone does not enable the camera", state.isDeviceEnabled)
    }

    @Test
    fun aConfirmedPairingEnablesTheCamera() = runBlocking {
        val camera = Camera()
        camera.requests.request(association, PairingRequestSource.NewAssociation)

        assertEquals(
            PairingHandoffResult.Completed,
            camera.requests.bonded(camera.pending!!, deviceName = "ILCE-7M4", reconnect = null),
        )

        val row = camera.row!!
        assertEquals(CAMERA, row.mac)
        assertEquals("ILCE-7M4", row.deviceName)
        assertTrue(row.deviceEnabled)
    }
}
