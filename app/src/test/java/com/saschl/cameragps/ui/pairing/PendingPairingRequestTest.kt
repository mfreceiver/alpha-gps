package com.saschl.cameragps.ui.pairing

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The request as it goes into saved state and comes back: plain values, nothing of the app's own. */
class PendingPairingRequestTest {

    /** Saving goes through the scope a real registry provides; what it would accept is not asked here. */
    private val scope = object : SaverScope {
        override fun canBeSaved(value: Any): Boolean = true
    }

    private fun save(request: PendingPairingRequest?): Any? =
        with(scope) {
            with(PendingPairingRequestSaver) { save(request) }
        }

    private fun roundTrip(request: PendingPairingRequest): PendingPairingRequest {
        val saved = save(request)
        assertTrue("a request is saved: $request", saved != null)
        return checkNotNull(PendingPairingRequestSaver.restore(saved!!)) { "a saved request restores: $saved" }
    }

    @Test
    fun aWaitingRequestSurvivesSavedState() {
        val waiting = PendingPairingRequest(CAMERA, PairingRequestSource.DeviceConnect, attempt = 3, associationId = 7)
        val saved = save(waiting)

        assertTrue("saved state only holds plain values: $saved", saved is List<*>)
        assertEquals(waiting, roundTrip(waiting))
        assertEquals(waiting.owner, roundTrip(waiting).owner)
    }

    @Test
    fun theRequestKeepsTheAssociationItWasMadeFor() {
        // On API 33+ the id tells two associations under one address apart; before it there is none.
        val first = PendingPairingRequest(CAMERA, PairingRequestSource.NewAssociation, attempt = 1, associationId = 7)
        val anew = PendingPairingRequest(CAMERA, PairingRequestSource.NewAssociation, attempt = 1, associationId = 8)
        val older = PendingPairingRequest(CAMERA, PairingRequestSource.NewAssociation, attempt = 1, associationId = -1)

        assertEquals(PairingAssociation(CAMERA, 7), roundTrip(first).association)
        assertEquals(PairingAssociation(CAMERA, 8), roundTrip(anew).association)
        assertEquals(PairingAssociation(CAMERA, -1), roundTrip(older).association)
        assertTrue("same address, same owner, another association", first.association != anew.association)
    }

    @Test
    fun aTakenRequestKeepsItsResult() {
        for (result in PairingHandoffResult.entries) {
            val taken = PendingPairingRequest(
                CAMERA,
                PairingRequestSource.NewAssociation,
                attempt = 1,
                associationId = 7,
                consumed = true,
                result = result,
            )
            assertEquals(taken, roundTrip(taken))
        }
        // Taken while the host was still working: no result yet.
        val working = PendingPairingRequest(CAMERA, PairingRequestSource.NewAssociation, attempt = 1, associationId = 7, consumed = true)
        assertEquals(working, roundTrip(working))
    }

    @Test
    fun noRequestStaysNoRequest() {
        assertNull(save(null))
    }

    @Test
    fun anythingElseIsNoRequest() {
        assertNull(PendingPairingRequestSaver.restore("AA:BB:CC:DD:EE:01"))
        assertNull(PendingPairingRequestSaver.restore(arrayListOf<Any?>()))
        // Wrong shape (also one saved without the association), unknown names, a result without a
        // taken bond.
        assertNull(
            PendingPairingRequestSaver.restore(
                arrayListOf(CAMERA, PairingRequestSource.NewAssociation.name, 1, false, null)
            )
        )
        assertNull(
            PendingPairingRequestSaver.restore(
                arrayListOf(CAMERA, PairingRequestSource.NewAssociation.name, 1, "7", false, null)
            )
        )
        assertNull(
            PendingPairingRequestSaver.restore(arrayListOf(CAMERA, "SomewhereElse", 1, 7, false, null))
        )
        assertNull(
            PendingPairingRequestSaver.restore(arrayListOf(CAMERA, PairingRequestSource.NewAssociation.name, 1, 7, false, "Done"))
        )
        assertNull(
            PendingPairingRequestSaver.restore(
                arrayListOf(CAMERA, PairingRequestSource.NewAssociation.name, 1, 7, false, PairingHandoffResult.Completed.name),
            ),
        )
    }

    @Test
    fun theOwnerTellsAttemptsOfOneAddressApart() {
        val first = PendingPairingRequest(CAMERA, PairingRequestSource.DeviceConnect, attempt = 1, associationId = 7)
        val again = PendingPairingRequest(CAMERA, PairingRequestSource.DeviceConnect, attempt = 2, associationId = 7)
        assertTrue(first.owner != again.owner)
        assertTrue(
            first.owner != PendingPairingRequest(OTHER_CAMERA, PairingRequestSource.DeviceConnect, attempt = 1, associationId = 7).owner
        )
    }
}
