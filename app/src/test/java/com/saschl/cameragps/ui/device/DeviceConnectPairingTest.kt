package com.saschl.cameragps.ui.device

import com.saschl.cameragps.ui.pairing.FakePairingPlatform
import com.saschl.cameragps.ui.pairing.FakePairingScheduler
import com.saschl.cameragps.ui.pairing.PairingAttempt
import com.saschl.cameragps.ui.pairing.PairingBondState
import com.saschl.cameragps.ui.pairing.PairingHandoffResult
import com.saschl.cameragps.ui.pairing.PairingOutcome
import com.saschl.cameragps.ui.pairing.PendingPairingRequest
import com.saschl.cameragps.ui.pairing.PairingRequestSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Connect button of a camera page whose pairing was lost, with the production gate and the
 * production requests of the device screen. "Enabled" is the camera's persisted flag: only the
 * existing manual connect sets it, and nothing here touches it in any other way.
 */
class DeviceConnectPairingTest {

    private companion object {
        const val CAMERA = "AA:BB:CC:DD:EE:21"
        const val OTHER_CAMERA = "AA:BB:CC:DD:EE:22"
        const val ASSOCIATION = 7
    }

    /** The page of one camera: what its Connect button ends up doing. */
    private class Page(val address: String) {
        var enabled = false
        val connects = mutableListOf<String>()

        fun connect() {
            enabled = true
            connects += address
        }
    }

    /**
     * The device screen with one page shown, wired the way CameraDeviceManager wires it. A
     * recreated screen is made with the request and the attempt counter of the old one.
     */
    private class Screen(
        val page: Page,
        var bond: PairingBondState,
        restored: PendingPairingRequest? = null,
        attemptsSoFar: Int = 0,
    ) {
        var pending: PendingPairingRequest? = restored
        var attempts = attemptsSoFar
        val dao = FakeCameraDeviceDao()
        var refreshes = 0
        private val handoff = AssociatedPairingHandoff(
            devices = dao,
            appEnabled = { true },
            associationIdOf = { ASSOCIATION },
            compareAssociationId = true,
            startObservation = { _, _ -> },
            refreshAssociations = { refreshes += 1 },
        )
        val requests = DevicePairingRequests(
            current = { pending },
            publish = { pending = it },
            nextAttempt = { ++attempts },
            newAssociation = handoff,
            refreshAssociations = { refreshes += 1 },
        )
        val gate = DeviceConnectGate(
            address = page.address,
            readBondState = { bond },
            connect = { page.connect() },
            requestPairing = { requests.request(page.address, PairingRequestSource.DeviceConnect) },
        )

        /** What the screen does once the bond of [request] is confirmed. */
        suspend fun bondConfirmed(request: PendingPairingRequest): PairingHandoffResult = requests.bonded(
            request = request,
            camera = AssociatedPairingTarget(page.address, "Test camera", ASSOCIATION),
            reconnect = { gate.pairingBonded() },
        )
    }

    @Test
    fun bondLostRepairsSameAssociationBeforeConnect() = runBlocking {
        val screen = Screen(Page(CAMERA), bond = PairingBondState.Unbonded)
        screen.gate.connectRequested(CAMERA)

        // Not a connect yet: the camera is paired first, through a request of its own page.
        val request = screen.pending!!
        assertEquals(PairingRequestSource.DeviceConnect, request.source)
        assertEquals(CAMERA, request.address)
        assertTrue(screen.page.connects.isEmpty())
        assertFalse(screen.page.enabled)

        assertEquals(PairingHandoffResult.Completed, screen.bondConfirmed(request))

        // Connected once, without a second tap; that connect alone re-enabled the camera.
        assertEquals(listOf(CAMERA), screen.page.connects)
        assertTrue(screen.page.enabled)
        // The same association: nothing was removed, associated anew, saved or observed behind
        // the page's back. Only the list learns that the camera is paired now.
        assertTrue(screen.dao.events.isEmpty())
        assertEquals(1, screen.refreshes)
        assertEquals(request.copy(consumed = true, result = PairingHandoffResult.Completed), screen.pending)

        // The same bond reported again reconnects nothing.
        assertEquals(PairingHandoffResult.Completed, screen.bondConfirmed(request))
        assertEquals(listOf(CAMERA), screen.page.connects)
    }

    @Test
    fun alreadyBondedConnectsDirectly() {
        val screen = Screen(Page(CAMERA), bond = PairingBondState.Bonded)
        screen.gate.connectRequested(CAMERA)

        assertEquals(listOf(CAMERA), screen.page.connects)
        assertTrue(screen.page.enabled)
        assertNull("a paired camera gets no pairing dialog", screen.pending)
        assertEquals(0, screen.attempts)

        // A pairing the system is running is taken over by a request instead of connecting into
        // a refusal; so are Bluetooth off, a missing permission and an unusable camera, which the
        // request shows and the user retries once they are fixed.
        for (bond in listOf(
            PairingBondState.Bonding,
            PairingBondState.BluetoothOff,
            PairingBondState.PermissionMissing,
            PairingBondState.Unavailable,
        )) {
            val waiting = Screen(Page(CAMERA), bond = bond)
            waiting.gate.connectRequested(CAMERA)
            assertEquals(bond.name, PairingRequestSource.DeviceConnect, waiting.pending?.source)
            assertTrue(bond.name, waiting.page.connects.isEmpty())
            assertFalse(bond.name, waiting.page.enabled)
        }
    }

    @Test
    fun cancelOrLeaveKeepsDisabled() = runBlocking {
        // The user cancels in the pairing dialog.
        val cancelled = Screen(Page(CAMERA), bond = PairingBondState.Unbonded)
        cancelled.gate.connectRequested(CAMERA)
        val request = cancelled.pending!!
        cancelled.requests.closed(request)
        assertNull(cancelled.pending)
        // A success that is late for a cancelled request reconnects nothing.
        cancelled.bondConfirmed(request)
        assertTrue(cancelled.page.connects.isEmpty())
        assertFalse(cancelled.page.enabled)

        // Back from the page while its request is still waiting.
        val left = Screen(Page(CAMERA), bond = PairingBondState.Unbonded)
        left.gate.connectRequested(CAMERA)
        val leftRequest = left.pending!!
        left.requests.pageLeft(CAMERA)
        left.gate.retire()
        assertNull(left.pending)
        left.bondConfirmed(leftRequest)
        // Even a request that outlived the page could not reconnect through its retired gate.
        left.gate.pairingBonded()
        left.gate.connectRequested(CAMERA)
        assertTrue(left.page.connects.isEmpty())
        assertFalse(left.page.enabled)

        // The camera is removed while its request is open.
        val removed = Screen(Page(CAMERA), bond = PairingBondState.Unbonded)
        removed.gate.connectRequested(CAMERA)
        val removedRequest = removed.pending!!
        removed.requests.cameraRemoved(CAMERA)
        assertNull(removed.pending)
        removed.bondConfirmed(removedRequest)
        assertTrue(removed.page.connects.isEmpty())
        assertFalse(removed.page.enabled)
    }

    @Test
    fun autoEntryDoesNotPrompt() {
        // The page of a camera whose pairing is lost is shown, straight away for a single camera
        // or from the list. Nothing happens by itself.
        val screen = Screen(Page(CAMERA), bond = PairingBondState.Unbonded)
        assertTrue(screen.gate.owns(CAMERA))
        assertFalse(screen.gate.owns(OTHER_CAMERA))

        // The comings and goings of the screen never open a request and never connect: not for
        // another page, not for another camera, not for a request that is not this screen's.
        screen.requests.pageLeft(OTHER_CAMERA)
        screen.requests.cameraRemoved(OTHER_CAMERA)
        val foreign = PendingPairingRequest(OTHER_CAMERA, PairingRequestSource.DeviceConnect, attempt = 1)
        screen.requests.closed(foreign)
        screen.requests.cameraGone(foreign)
        assertNull(screen.pending)
        assertEquals(0, screen.attempts)
        assertTrue(screen.page.connects.isEmpty())

        // Nor does a Connect tap that belongs to another camera's page.
        screen.gate.connectRequested(OTHER_CAMERA)
        assertNull(screen.pending)
        assertTrue(screen.page.connects.isEmpty())

        // Only the page's own Connect button opens a request, and it does not connect by itself.
        screen.gate.connectRequested(CAMERA)
        assertEquals(
            PendingPairingRequest(CAMERA, PairingRequestSource.DeviceConnect, attempt = 1),
            screen.pending,
        )
        assertTrue(screen.page.connects.isEmpty())
    }

    @Test
    fun aRecreatedPageConnectsTheRequestItStillOwns() = runBlocking {
        // The page is recreated (a rotation, a process death) while its request is waited for.
        val page = Page(CAMERA)
        val first = Screen(page, bond = PairingBondState.Unbonded)
        first.gate.connectRequested(CAMERA)
        val request = first.pending!!

        // The request is saved with the screen and the new page owns it; the old page is retired.
        val recreated = Screen(
            page,
            bond = PairingBondState.Unbonded,
            restored = request,
            attemptsSoFar = first.attempts,
        )
        first.gate.retire()
        assertEquals(PairingHandoffResult.Completed, recreated.bondConfirmed(request))
        assertEquals("the user's Connect still counts, no second tap", listOf(CAMERA), page.connects)
        assertTrue(page.enabled)

        // A request the page asks for afterwards gets its own number.
        recreated.requests.pageLeft(CAMERA)
        recreated.gate.connectRequested(CAMERA)
        assertEquals(request.copy(attempt = 2), recreated.pending)
    }

    @Test
    fun aBondThatCompletesAfterThePageIsLeftReportsNothing() {
        val page = Page(CAMERA)
        val screen = Screen(page, bond = PairingBondState.Unbonded)
        screen.gate.connectRequested(CAMERA)
        val request = screen.pending!!

        // The request's own attempt, as the dialog owns it, waits for the system pairing.
        val platform = FakePairingPlatform(PairingBondState.Unbonded)
        val scheduler = FakePairingScheduler()
        val reported = mutableListOf<PairingOutcome>()
        val attempt = PairingAttempt(
            owner = request.owner,
            platform = platform,
            scheduler = scheduler,
            onFinished = { reported += it },
        )
        attempt.start()
        attempt.confirm()

        // Back from the page: its request ends, and the dialog that owns the attempt goes with it.
        screen.requests.pageLeft(CAMERA)
        screen.gate.retire()
        attempt.retire()

        // Late: the system finishes the pairing, announces it, and the old deadline fires too.
        platform.becomes(PairingBondState.Bonded)
        scheduler.fireLate(0)
        assertTrue("the retired attempt reports nothing: $reported", reported.isEmpty())
        assertNull(screen.pending)
        assertTrue(page.connects.isEmpty())
        assertFalse(page.enabled)
    }
}
