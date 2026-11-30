package com.saschl.cameragps.ui.device

import com.saschl.cameragps.service.AssociatedDeviceCompat
import com.saschl.cameragps.ui.pairing.PairingAssociation
import timber.log.Timber

/**
 * The associations of this platform, and which of them a pairing request was made for.
 *
 * On API 33+ the system gives an association an id, and a camera that was removed and associated
 * again under the same address gets another one; before that only the address identifies a camera
 * ([idsIdentify] is false). Whatever is done in a request's name (saving the camera, connecting
 * it, observing it) is checked here against the association the system has right then, so a
 * request is never carried over to an association that only shares the address.
 *
 * Only the companion manager is asked here, never Bluetooth: a missing Nearby devices permission
 * has to show up in the pairing dialog ([com.saschl.cameragps.ui.pairing.readBondState]), which
 * reads the bond and nothing else.
 */
internal class AssociationIdentity(
    private val idsIdentify: Boolean,
    /** The association registered for an address right now, as the system has it; null when there is none. */
    private val associationOf: (address: String) -> PairingAssociation?,
) {
    /** How a request keeps the association of a camera: with its id where the platform has one, else -1. */
    fun of(address: String, id: Int): PairingAssociation =
        PairingAssociation(address, if (idsIdentify) id else -1)

    /** Same, for a camera as a list shows it. */
    fun of(camera: AssociatedDeviceCompat): PairingAssociation = of(camera.address, camera.id)

    /** Whether [candidate] (an association as a list shows it) is the one [expected] names. */
    fun matches(expected: PairingAssociation, candidate: PairingAssociation): Boolean =
        candidate.address.equals(expected.address, ignoreCase = true) &&
            (!idsIdentify || candidate.associationId == expected.associationId)

    /**
     * Whether the system still has [expected]: the same address and, on API 33+, the same id.
     *
     * False when it has no association for the address any more, when the one it has is another
     * (removed and associated again under the same address), and when it cannot be read right now
     * (e.g. the Nearby devices permission went away under the read): an association that cannot be
     * confirmed is not saved, connected or observed.
     */
    fun isStill(expected: PairingAssociation): Boolean {
        val current = try {
            associationOf(expected.address)
        } catch (e: RuntimeException) {
            Timber.w(e, "Could not read the association of the camera")
            null
        } ?: return false
        return matches(expected, current)
    }
}
