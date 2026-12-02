package com.saschl.cameragps.ui.device

import com.saschl.cameragps.service.coordinator.DeviceConnectionRequests
import com.saschl.cameragps.ui.pairing.FakePairingPlatform
import com.saschl.cameragps.ui.pairing.FakePairingScheduler
import com.saschl.cameragps.ui.pairing.PairingAssociation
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

        /** The association the page's camera was when its Connect button was tapped. */
        val association = PairingAssociation(CAMERA, ASSOCIATION)
    }

    /** The page of one camera: what its Connect button and its Photo transfer entry end up doing. */
    private class Page(val address: String) {
        var enabled = false
        val connects = mutableListOf<String>()

        fun connect() {
            enabled = true
            connects += address
        }

        /**
         * "Photo transfer" on a camera whose Bluetooth is not ready. It is not routed through the
         * page's Connect gate; like the shared view model, it only connects a camera that is
         * already switched on and never enables one by itself.
         */
        fun photoTransfer() {
            if (enabled) connect()
        }
    }

    /**
     * The device screen with one page shown, wired the way CameraDeviceManager wires it. A
     * recreated screen is made with the request and the attempt counter of the old one.
     */
    private class Screen(
        val page: Page,
        var bond: PairingBondState,
        idsIdentify: Boolean = true,
        restored: PendingPairingRequest? = null,
        attemptsSoFar: Int = 0,
    ) {
        var pending: PendingPairingRequest? = restored
        var attempts = attemptsSoFar
        val dao = FakeCameraDeviceDao()
        var refreshes = 0

        /** When set, bringing the association list up to date fails the way a missing permission makes it. */
        var refreshFailure: RuntimeException? = null

        /** The association the system has for the page's camera right now; null: none. */
        var systemHas: PairingAssociation? = association

        /** The list read is blocked by the missing permission: the association is unknown. */
        var associationBlocked = false

        val identity = AssociationIdentity(
            idsIdentify = idsIdentify,
            associationOf = { address -> systemHas?.takeIf { it.address.equals(address, ignoreCase = true) } },
        )
        private val handoff = AssociatedPairingHandoff(
            requests = DeviceConnectionRequests(
                devices = dao,
                associations = {
                    systemHas?.let { mapOf(it.address.uppercase() to it.associationId) }.orEmpty()
                },
                bondState = { PairingBondState.Bonded },
                appEnabled = { true },
            ),
            startObservation = { _, _ -> },
            refreshAssociations = ::refresh,
        )
        val requests = DevicePairingRequests(
            current = { pending },
            publish = { pending = it },
            nextAttempt = { ++attempts },
            identity = identity,
            newAssociation = handoff,
            refreshAssociations = ::refresh,
        )
        val gate = DeviceConnectGate(
            address = page.address,
            readBondState = { bond },
            connect = { page.connect() },
            requestPairing = {
                requests.request(identity.of(page.address, ASSOCIATION), PairingRequestSource.DeviceConnect)
            },
            // The page's camera as the system has it right now, like the host's gate.
            associationState = {
                when {
                    associationBlocked -> AssociationState.Blocked
                    identity.isStill(association) -> AssociationState.Current
                    else -> AssociationState.Changed
                }
            },
        )

        fun refresh() {
            refreshes += 1
            refreshFailure?.let { throw it }
        }

        /** What the screen does once the bond of [request] is confirmed. */
        suspend fun bondConfirmed(request: PendingPairingRequest): PairingHandoffResult = requests.bonded(
            request = request,
            deviceName = "Test camera",
            reconnect = { gate.pairingBonded() },
        )
    }

    @Test
    fun doubleConnectTapKeepsTheSamePairingRequest() = runBlocking {
        val screen = Screen(Page(CAMERA), bond = PairingBondState.Unbonded)
        screen.gate.connectRequested(CAMERA)
        val first = requireNotNull(screen.pending)
        screen.gate.connectRequested(CAMERA)
        assertEquals(first.owner, screen.pending?.owner)
        assertTrue(screen.page.connects.isEmpty())
    }

    @Test
    fun bondLostRepairsSameAssociationBeforeConnect() = runBlocking {
        val screen = Screen(Page(CAMERA), bond = PairingBondState.Unbonded)
        screen.gate.connectRequested(CAMERA)

        // Not a connect yet: the camera is paired first, through a request of its own page.
        val request = screen.pending!!
        assertEquals(PairingRequestSource.DeviceConnect, request.source)
        assertEquals(CAMERA, request.address)
        assertEquals(ASSOCIATION, request.associationId)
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
    fun aReplacedAssociationIsNeitherHandedOverNorConnected() = runBlocking {
        // The page asked on association 7; the system has another one under the same address now
        // (removed and associated again while the request was waited for).
        val screen = Screen(Page(CAMERA), bond = PairingBondState.Unbonded)
        screen.gate.connectRequested(CAMERA)
        val request = screen.pending!!
        screen.systemHas = PairingAssociation(CAMERA, ASSOCIATION + 1)

        assertEquals(PairingHandoffResult.ConnectManually, screen.bondConfirmed(request))
        // Not connected, so not enabled either; the user is told to tap Connect, which then goes
        // through as a paired camera.
        assertTrue(screen.page.connects.isEmpty())
        assertFalse(screen.page.enabled)
        assertTrue(screen.dao.events.isEmpty())
        // The list still learns that the camera is paired now.
        assertEquals(1, screen.refreshes)
        assertEquals(request.copy(consumed = true, result = PairingHandoffResult.ConnectManually), screen.pending)

        // Removed altogether: the same, and the request ends the same way.
        val removed = Screen(Page(CAMERA), bond = PairingBondState.Unbonded)
        removed.gate.connectRequested(CAMERA)
        val removedRequest = removed.pending!!
        removed.systemHas = null
        assertEquals(PairingHandoffResult.ConnectManually, removed.bondConfirmed(removedRequest))
        assertTrue(removed.page.connects.isEmpty())

        // Before API 33 the address alone identifies the association: the same camera.
        val older = Screen(Page(CAMERA), bond = PairingBondState.Unbonded, idsIdentify = false)
        older.gate.connectRequested(CAMERA)
        assertEquals(-1, older.pending!!.associationId)
        older.systemHas = PairingAssociation(CAMERA, 12345)
        assertEquals(PairingHandoffResult.Completed, older.bondConfirmed(older.pending!!))
        assertEquals(listOf(CAMERA), older.page.connects)
    }

    @Test
    fun aBlockedListOrATerminalResultDoesNotEndTheRequest() {
        val request = PendingPairingRequest(CAMERA, PairingRequestSource.DeviceConnect, attempt = 1, associationId = ASSOCIATION)

        // The list could not be read (permission): the camera being "not in it" says nothing.
        assertNull(
            lostRequestOf(request, cameraThere = false, ownerShown = false, associationsReadable = false),
        )
        // A taken request is waiting for the host's result; it must not be dropped mid-handoff.
        assertNull(lostRequestOf(request.copy(consumed = true), cameraThere = false, ownerShown = false))
        // A published result is shown even when its camera or owner is gone.
        assertNull(
            lostRequestOf(
                request.copy(consumed = true, result = PairingHandoffResult.ConnectManually),
                cameraThere = false,
                ownerShown = false,
            ),
        )
        // Without those, the previous rules still end a request that lost its camera or owner.
        assertEquals(
            LostRequest.Camera,
            lostRequestOf(request, cameraThere = false, ownerShown = true),
        )
        assertEquals(
            LostRequest.Owner,
            lostRequestOf(request, cameraThere = true, ownerShown = false),
        )
    }

    @Test
    fun aRequestForAReplacedAssociationLosesItsCamera() {
        val identity = AssociationIdentity(idsIdentify = true, associationOf = { null })
        val made = PendingPairingRequest(CAMERA, PairingRequestSource.NewAssociation, attempt = 1, associationId = ASSOCIATION)
        val other = PairingAssociation(CAMERA, ASSOCIATION + 1)
        fun cameraOf(identity: AssociationIdentity, listed: List<PairingAssociation>, standIn: PairingAssociation?): PairingAssociation? =
            pairingCameraOf<PairingAssociation>(identity, made, listed, standIn) { it }

        // The list has the association the request was made for.
        assertEquals(association, cameraOf(identity, listOf(association), standIn = null))
        // Under the same address the list has another association: that is not this request's
        // camera, and nothing is left to pair.
        assertNull(cameraOf(identity, listOf(other), standIn = null))
        assertNull(cameraOf(identity, emptyList(), standIn = null))

        // Until the list has the camera, the one the picker returned stands in; it too must be the
        // association the request was made for.
        assertEquals(association, cameraOf(identity, emptyList(), standIn = association))
        assertNull(cameraOf(identity, listOf(other), standIn = other))

        // The stand-in only covers the time until the list first speaks about the address. A
        // readable list that has the request's association (Listed) or another one under the same
        // address (Replaced) drops it; only an empty list leaves it standing (Unlisted). The host
        // drops it for both the first two, so a replacement ends the request instead of the old
        // camera object hiding it.
        assertEquals(
            PickedCameraState.Listed,
            pickedCameraStateOf(identity, made, listOf(association)) { it },
        )
        assertEquals(
            PickedCameraState.Replaced,
            pickedCameraStateOf(identity, made, listOf(other)) { it },
        )
        assertEquals(
            PickedCameraState.Unlisted,
            pickedCameraStateOf(identity, made, emptyList<PairingAssociation>()) { it },
        )
        // Dropped: the request has no camera left and is ended as such (nothing is shown for it).
        assertNull(cameraOf(identity, listOf(other), standIn = null))
        assertEquals(LostRequest.Camera, lostRequestOf(made, cameraThere = false, ownerShown = true))

        // Before API 33 the address alone identifies it.
        val older = AssociationIdentity(idsIdentify = false, associationOf = { null })
        assertEquals(-1, older.of(association.address, ASSOCIATION).associationId)
        assertEquals(
            association.address,
            cameraOf(older, listOf(PairingAssociation(CAMERA, 12345)), standIn = null)?.address,
        )
    }

    @Test
    fun aReplacedAssociationIsNeitherConnectedNorPairedByTheStalePage() {
        // The system now has another association under the page's address (removed and associated
        // again). The old page must not connect it directly, and must not open a pairing request
        // for the old association either: the refreshed list/page takes over.
        for (bond in listOf(PairingBondState.Bonded, PairingBondState.Unbonded)) {
            val page = Page(CAMERA)
            val screen = Screen(page, bond = bond)
            screen.systemHas = PairingAssociation(CAMERA, ASSOCIATION + 1)

            screen.gate.connectRequested(CAMERA)

            assertTrue(bond.name, page.connects.isEmpty())
            assertFalse(bond.name, page.enabled)
            assertNull(bond.name, screen.pending)
            assertEquals(bond.name, 0, screen.attempts)
        }

        // Removed altogether: the same.
        val removed = Screen(Page(CAMERA), bond = PairingBondState.Bonded)
        removed.systemHas = null
        removed.gate.connectRequested(CAMERA)
        assertTrue(removed.page.connects.isEmpty())
        assertFalse(removed.page.enabled)
        assertNull(removed.pending)
    }

    @Test
    fun anUnreadableAssociationOnlyLetsTheBondReadShowThePermissionPrompt() {
        // The list read is blocked by the missing permission: the association is unknown, not
        // replaced. The tap must reach the prompt that offers the permission.
        val page = Page(CAMERA)
        val screen = Screen(page, bond = PairingBondState.PermissionMissing)
        screen.associationBlocked = true
        screen.gate.connectRequested(CAMERA)

        assertEquals(PairingRequestSource.DeviceConnect, screen.pending?.source)
        assertTrue(page.connects.isEmpty())
    }

    @Test
    fun aBlockedAssociationIsNeverConnectedEvenWhenTheBondReadsAsPaired() {
        // While the association cannot be read, the bond is no permission to connect: nothing
        // confirmed that the camera at this address is still this page's association. The tap only
        // opens the prompt, whose own bond read shows the permission and the way to grant it.
        val page = Page(CAMERA)
        val screen = Screen(page, bond = PairingBondState.Bonded)
        screen.associationBlocked = true

        screen.gate.connectRequested(CAMERA)

        assertTrue(page.connects.isEmpty())
        assertFalse(page.enabled)
        assertEquals(PairingRequestSource.DeviceConnect, screen.pending?.source)
        assertEquals(1, screen.attempts)

        // Once it can be read again, the same request confirms the association and connects.
        screen.associationBlocked = false
        assertEquals(PairingHandoffResult.Completed, runBlocking { screen.bondConfirmed(screen.pending!!) })
        assertEquals(listOf(CAMERA), page.connects)
        assertTrue(page.enabled)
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
    fun aListThatCannotBeRefreshedEndsTheRequestAllTheSame() = runBlocking {
        // The user cancels a first pairing while the association list cannot be read (the Nearby
        // devices permission went away). The request is gone before the list is tried.
        val cancelled = Screen(Page(CAMERA), bond = PairingBondState.Unbonded)
        cancelled.refreshFailure = SecurityException("Nearby devices permission revoked")
        cancelled.requests.request(association, PairingRequestSource.NewAssociation)
        val request = cancelled.pending!!
        cancelled.requests.closed(request)
        assertNull("the request the user left is gone, whatever its refresh did", cancelled.pending)
        assertEquals(1, cancelled.refreshes)
        assertTrue(cancelled.dao.table.isEmpty())

        // A Connect request whose list cannot be read still connects, still refreshes first, and
        // still ends.
        val connect = Screen(Page(CAMERA), bond = PairingBondState.Unbonded)
        connect.refreshFailure = SecurityException("Nearby devices permission revoked")
        connect.gate.connectRequested(CAMERA)
        val connectRequest = connect.pending!!
        assertEquals(PairingHandoffResult.Completed, connect.bondConfirmed(connectRequest))
        assertEquals(listOf(CAMERA), connect.page.connects)
        assertTrue(connect.page.enabled)
        assertEquals(1, connect.refreshes)
        assertEquals(connectRequest.copy(consumed = true, result = PairingHandoffResult.Completed), connect.pending)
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
        val foreign = PendingPairingRequest(OTHER_CAMERA, PairingRequestSource.DeviceConnect, attempt = 1, associationId = 9)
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
            PendingPairingRequest(CAMERA, PairingRequestSource.DeviceConnect, attempt = 1, associationId = ASSOCIATION),
            screen.pending,
        )
        assertTrue(screen.page.connects.isEmpty())
    }

    @Test
    fun autoEntryAndThePhotoEntryNeverOpenAPairingRequest() {
        // A single camera whose pairing is lost: its page opens by itself, and from the list.
        // Neither way in asks anything of the gate.
        val page = Page(CAMERA)
        val screen = Screen(page, bond = PairingBondState.Unbonded)
        assertTrue(screen.gate.owns(CAMERA))
        assertNull(screen.pending)
        assertEquals(0, screen.attempts)

        // "Photo transfer" never opens a pairing request. It does not switch on a camera the user
        // has not enabled (see DevicePageTest for the real view model), and for an already enabled
        // camera it connects directly, without going through this page's Connect gate.
        page.photoTransfer()
        assertTrue("a switched-off camera is not connected from the photo entry", page.connects.isEmpty())
        assertFalse(page.enabled)
        page.enabled = true
        page.photoTransfer()
        assertEquals(listOf(CAMERA), page.connects)
        assertNull("the photo entry opens no pairing request", screen.pending)
        assertEquals(0, screen.attempts)
        assertTrue(screen.dao.events.isEmpty())

        // Nothing else on the page does either: not a bond reported for a request nobody made,
        // not a tap that belongs to another camera.
        screen.gate.pairingBonded()
        screen.gate.connectRequested(OTHER_CAMERA)
        assertNull(screen.pending)
        assertEquals(0, screen.attempts)
    }

    @Test
    fun theListInfoDialogConnectsThroughAGateOfItsOwn() = runBlocking {
        // The ⓘ dialog of a camera whose pairing was lost. Its Connect control goes through a
        // gate for the dialog's camera (the host makes it the way it makes the page's), on the
        // dialog's own view model: the camera is paired first, then connected once, without a
        // second tap.
        val page = Page(CAMERA)
        val screen = Screen(page, bond = PairingBondState.Unbonded)
        val dialogGate = DeviceConnectGate(
            address = CAMERA,
            readBondState = { screen.bond },
            connect = { page.connect() },
            requestPairing = {
                screen.requests.request(screen.identity.of(CAMERA, ASSOCIATION), PairingRequestSource.DeviceConnect)
            },
        )
        dialogGate.connectRequested(CAMERA)
        val request = screen.pending!!
        assertEquals(PairingRequestSource.DeviceConnect, request.source)
        assertTrue(page.connects.isEmpty())

        assertEquals(
            PairingHandoffResult.Completed,
            screen.requests.bonded(request, deviceName = "Test camera", reconnect = { dialogGate.pairingBonded() }),
        )
        assertEquals(listOf(CAMERA), page.connects)
        assertTrue(page.enabled)
        assertEquals(1, screen.refreshes)

        // The dialog is closed while its request is still waiting: its gate is retired with it,
        // so a bond that completes later reconnects nothing.
        val waiting = Page(CAMERA)
        val open = Screen(waiting, bond = PairingBondState.Unbonded)
        val gate = DeviceConnectGate(
            address = CAMERA,
            readBondState = { open.bond },
            connect = { waiting.connect() },
            requestPairing = {
                open.requests.request(open.identity.of(CAMERA, ASSOCIATION), PairingRequestSource.DeviceConnect)
            },
        )
        gate.connectRequested(CAMERA)
        val openRequest = open.pending!!
        open.requests.pageLeft(CAMERA)
        gate.retire()
        assertNull(open.pending)
        open.requests.bonded(openRequest, deviceName = "Test camera", reconnect = { gate.pairingBonded() })
        assertTrue(waiting.connects.isEmpty())

        // A paired camera connects straight from the dialog, as from the page.
        val paired = Page(CAMERA)
        val bonded = Screen(paired, bond = PairingBondState.Bonded)
        DeviceConnectGate(
            address = CAMERA,
            readBondState = { bonded.bond },
            connect = { paired.connect() },
            requestPairing = { error("a paired camera needs no pairing request") },
        ).connectRequested(CAMERA)
        assertEquals(listOf(CAMERA), paired.connects)
        assertNull(bonded.pending)
    }

    @Test
    fun aConnectRequestIsKeptByThePageOrTheInfoDialogThatAskedForIt() {
        val connect = PendingPairingRequest(CAMERA, PairingRequestSource.DeviceConnect, attempt = 1, associationId = ASSOCIATION)
        val first = PendingPairingRequest(CAMERA, PairingRequestSource.NewAssociation, attempt = 1, associationId = ASSOCIATION)

        // The camera page asked and is still shown; or the list's ⓘ dialog asked and is still open.
        assertNull(lostRequestOf(connect, cameraThere = true, ownerShown = true))
        // Neither is shown any more (dialog closed, Back, another page): the request ends with its owner.
        assertEquals(LostRequest.Owner, lostRequestOf(connect, cameraThere = true, ownerShown = false))
        // A first pairing belongs to the screen, not to a page or a dialog.
        assertNull(lostRequestOf(first, cameraThere = true, ownerShown = false))
        // Without its camera any request is over.
        assertEquals(LostRequest.Camera, lostRequestOf(connect, cameraThere = false, ownerShown = true))
        assertEquals(LostRequest.Camera, lostRequestOf(first, cameraThere = false, ownerShown = false))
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
