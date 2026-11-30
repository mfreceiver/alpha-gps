package com.saschl.cameragps.ui.device

import com.saschl.cameragps.ui.pairing.PairingAssociation
import com.saschl.cameragps.ui.pairing.PairingHandoffResult
import com.saschl.cameragps.ui.pairing.PendingPairingRequest
import com.saschl.cameragps.ui.pairing.PairingRequestSource
import timber.log.Timber

/**
 * The association a request is about, as the list has it right now, or else the camera the picker
 * returned ([standIn]) while the list does not have it yet.
 *
 * Null when neither is the association the request was made for: the list has another one under
 * the same address (API 33+), or none at all and no stand-in is left.
 */
internal fun <T> pairingCameraOf(
    identity: AssociationIdentity,
    request: PendingPairingRequest,
    listed: List<T>,
    standIn: T?,
    associationOf: (T) -> PairingAssociation,
): T? = listed.firstOrNull { identity.matches(request.association, associationOf(it)) }
    ?: standIn?.takeIf { identity.matches(request.association, associationOf(it)) }

/**
 * The pairing requests of the device screen: which one is pending, where it came from and who may
 * act on its result.
 *
 * There is at most one request. The host keeps it in saved state and hands it back through
 * [current]; this object only decides and publishes the next value. Success, cancel and a request
 * that simply goes away have separate exits, and a request is acted on at most once:
 *
 * - [request] starts a request for an association. A request that was running is replaced; a
 *   result that arrives for it later belongs to nobody.
 * - [bonded] is the success exit, called once the bond store confirmed the bond. The request is
 *   taken before anything suspends, so neither a late caller nor a page recreated meanwhile hands
 *   the same bond over twice. Before anything is done in its name, the system's association is
 *   checked against the one the request was made for: a camera that was removed and associated
 *   again under the same address is another one. A new association is saved and observed by
 *   [AssociatedPairingHandoff.finish]; a Connect request reconnects through the page that asked,
 *   which the caller passes in because only that page knows whether it is still there.
 * - [closed] is the cancel exit: the user left the request, or closed its result. The request is
 *   gone before anything else is done, so whatever follows cannot leave it behind. A new
 *   association then only has its list refreshed; nothing is saved, enabled, observed or
 *   restarted for it.
 * - [pageLeft], [cameraRemoved] and [cameraGone] end a request that lost what it was waiting in or
 *   for. Nothing is reported for it.
 */
internal class DevicePairingRequests(
    private val current: () -> PendingPairingRequest?,
    private val publish: (PendingPairingRequest?) -> Unit,
    private val nextAttempt: () -> Int,
    /** Tells whether the system still has the association a request was made for. */
    private val identity: AssociationIdentity,
    private val newAssociation: AssociatedPairingHandoff,
    /** Brings the association list up to date, e.g. once a camera is paired again. */
    private val refreshAssociations: () -> Unit,
) {
    /** Starts a request for [association]. A request that was running is replaced. */
    fun request(association: PairingAssociation, source: PairingRequestSource) {
        publish(
            PendingPairingRequest(
                address = association.address,
                source = source,
                attempt = nextAttempt(),
                associationId = association.associationId,
            )
        )
    }

    /**
     * The bond of [request] was confirmed; [deviceName] is what the camera is called right now.
     * [reconnect] connects the camera the way its page's Connect button does, or is null when no
     * page owns the request any more.
     */
    suspend fun bonded(
        request: PendingPairingRequest,
        deviceName: String,
        reconnect: (() -> Unit)?,
    ): PairingHandoffResult {
        val open = take(request) ?: return PairingHandoffResult.Completed
        val result = when (open.source) {
            PairingRequestSource.NewAssociation -> {
                // Saved under the association the request was made for, never under whatever is
                // at its address now.
                val outcome = newAssociation.finish(
                    AssociatedPairingTarget(open.address, deviceName, open.associationId)
                )
                Timber.i("Pairing handoff of a new association ended: $outcome")
                outcome.asHandoffResult()
            }

            PairingRequestSource.DeviceConnect -> {
                // Only the page that asked for it reconnects, and only while it is still the page
                // being shown; and only if the camera is still the association the request was
                // made for. A page that is gone, or another association, leaves the camera as it was.
                val associationThere = identity.isStill(open.association)
                // The list shows whether a camera is paired; it was read before this bond existed.
                // The list is brought up to date first, so a list that cannot be read right now
                // neither keeps the camera from connecting nor holds up the request.
                refresh()
                if (associationThere) reconnect?.invoke()
                val ended = when {
                    !associationThere -> "association changed"
                    reconnect != null -> "reconnected"
                    else -> "page gone"
                }
                Timber.i("Pairing handoff of a Connect request ended: $ended")
                if (associationThere) PairingHandoffResult.Completed else PairingHandoffResult.ConnectManually
            }
        }
        // The request may have gone while the save suspended (camera removed, page left): its
        // result is then kept nowhere, which is what the one who removed it wanted.
        current()?.takeIf { it.owner == request.owner }?.let { publish(it.copy(result = result)) }
        return result
    }

    /**
     * The user left [request], or closed its result. The request is gone first; whatever is done
     * for it afterwards cannot leave it behind.
     */
    fun closed(request: PendingPairingRequest) {
        val open = current()?.takeIf { it.owner == request.owner } ?: return
        publish(null)
        // Cancel exit: the association stays as the system made it. Only a pairing that was never
        // handed over still refreshes the list; nothing else happens for it.
        if (!open.consumed && open.source == PairingRequestSource.NewAssociation) newAssociation.cancel()
    }

    /** The page of [address] is gone (Back, another page shown): a request its Connect button asked for ends with it. */
    fun pageLeft(address: String) {
        val open = current() ?: return
        if (open.source == PairingRequestSource.DeviceConnect && open.address.equals(address, ignoreCase = true)) {
            publish(null)
        }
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

    /**
     * The list is brought up to date as well as it can be. A list that cannot be read right now
     * is logged, not thrown: it must not hold up the request that is ending.
     */
    private fun refresh() {
        try {
            refreshAssociations()
        } catch (e: RuntimeException) {
            Timber.w(e, "Could not refresh the associations")
        }
    }
}
