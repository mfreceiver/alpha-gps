package com.saschl.cameragps.ui.device

import com.saschl.cameragps.ui.pairing.PairingAssociation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Presence observation changes of a camera page, with the system's associations standing in for
 * the companion manager. Each change must use the association the system has right now: the page's
 * ViewModel is per address and outlives a replacement under the same address.
 */
class PresenceObservationTargetTest {

    private companion object {
        const val CAMERA = "AA:BB:CC:DD:EE:31"
    }

    @Test
    fun everyChangeUsesTheAssociationTheSystemHasAtThatMoment() {
        var current: PairingAssociation? = PairingAssociation(CAMERA, 1)
        val started = mutableListOf<PairingAssociation>()
        val stopped = mutableListOf<PairingAssociation>()
        val target = PresenceObservationTarget(
            associationOf = { current },
            start = { started += it },
            stop = { stopped += it },
        )

        target.set(CAMERA, true)
        assertEquals(listOf(PairingAssociation(CAMERA, 1)), started)

        // Removed and associated again under the same address while the page stayed: the next
        // change must carry the new id, not the one the page was created with.
        current = PairingAssociation(CAMERA, 2)
        target.set(CAMERA.lowercase(), false)
        assertEquals(listOf(PairingAssociation(CAMERA, 2)), stopped)
        assertEquals("the old identity is never used again", 1, started.size)

        // No association (removed, or the permission is gone): nothing is touched.
        current = null
        target.set(CAMERA, true)
        target.set(CAMERA, false)
        assertEquals(1, started.size)
        assertEquals(1, stopped.size)
    }

    @Test
    fun theLastChangeOfAReplacedAssociationReachesTheNewOne() {
        var current: PairingAssociation? = PairingAssociation(CAMERA, 1)
        val started = mutableListOf<PairingAssociation>()
        val target = PresenceObservationTarget(
            associationOf = { current },
            start = { started += it },
            stop = { },
        )

        target.set(CAMERA, true)
        current = PairingAssociation(CAMERA, 7)
        target.set(CAMERA, true)

        assertEquals(listOf(1, 7), started.map { it.associationId })
        assertTrue(started.all { it.address == CAMERA })
    }
}
