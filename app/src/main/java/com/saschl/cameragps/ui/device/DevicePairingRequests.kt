package com.saschl.cameragps.ui.device

import com.saschl.cameragps.ui.pairing.PairingHandoffResult
import com.saschl.cameragps.ui.pairing.PendingPairingRequest
import com.saschl.cameragps.ui.pairing.PairingRequestSource
import timber.log.Timber

/**
 * The pairing requests of the device screen: which one is pending, and who may act on its result.
 *
 * There is at most one request. The host keeps it in saved state and hands it back through
 * [current]; this object only decides and publishes the next value. Success, cancel and a request
 * that simply goes away have separate exits, and a request is acted on at most once:
 *
 * - [request] starts a request for [address]. A request that was running is replaced; a result
 *   that arrives for it later belongs to nobody.
 * - [bonded] is the success exit, called once the bond store confirmed the bond. The request is
 *   taken before anything suspends, so neither a late caller nor a screen recreated meanwhile hands
 *   the same bond over twice. It saves and observes the camera ([AssociatedPairingHandoff.finish]).
 * - [closed] is the cancel exit: the user left the request, or closed its result. A pairing that
 *   was never handed over only has its list refreshed ([AssociatedPairingHandoff.cancel]); nothing
 *   is saved, enabled, observed or restarted for it.
 * - [cameraRemoved] and [cameraGone] end a request that lost the camera it waited for. Nothing is
 *   reported for it.
 */
internal class DevicePairingRequests(
    private val current: () -> PendingPairingRequest?,
    private val publish: (PendingPairingRequest?) -> Unit,
    private val nextAttempt: () -> Int,
    private val newAssociation: AssociatedPairingHandoff,
) {
    /** Starts a request for [address]. A request that was running is replaced. */
    fun request(address: String) {
        publish(
            PendingPairingRequest(
                address = address,
                source = PairingRequestSource.NewAssociation,
                attempt = nextAttempt(),
            )
        )
    }

    /** The bond of [request] was confirmed; [camera] is the association as it is shown right now. */
    suspend fun bonded(request: PendingPairingRequest, camera: AssociatedPairingTarget): PairingHandoffResult {
        val open = take(request) ?: return PairingHandoffResult.Completed
        val outcome = newAssociation.finish(camera)
        Timber.i("Pairing handoff of a new association ended: $outcome")
        val result = outcome.asHandoffResult()
        // The request may have gone while the save suspended (camera removed): its result is then
        // kept nowhere, which is what the one who removed it wanted.
        current()?.takeIf { it.owner == request.owner }?.let { publish(it.copy(result = result)) }
        return result
    }

    /** The user left [request], or closed its result. */
    fun closed(request: PendingPairingRequest) {
        val open = current()?.takeIf { it.owner == request.owner } ?: return
        // Cancel exit: the association stays as the system made it. Only a pairing that was never
        // handed over still refreshes the list; nothing else happens for it.
        if (!open.consumed) newAssociation.cancel()
        publish(null)
    }

    /** The camera [address] was removed; whatever was waited for on it is over. */
    fun cameraRemoved(address: String) {
        val open = current() ?: return
        if (open.address.equals(address, ignoreCase = true)) publish(null)
    }

    /** [request] has no camera left to pair: its association is no longer there. */
    fun cameraGone(request: PendingPairingRequest) {
        if (current()?.owner == request.owner) publish(null)
    }

    /**
     * Takes the request for its result and marks it taken. Null when the request was replaced,
     * cleared or taken already: a result that arrives then belongs to nobody.
     */
    private fun take(request: PendingPairingRequest): PendingPairingRequest? {
        val open = current()?.takeIf { it.owner == request.owner } ?: return null
        if (open.consumed) return null
        publish(open.copy(consumed = true))
        return open
    }
}
