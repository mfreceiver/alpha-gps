package com.saschl.cameragps.ui.device

import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.database.devices.CameraDeviceDAO
import com.saschl.cameragps.ui.pairing.PairingAssociation
import com.saschl.cameragps.ui.pairing.PairingHandoffResult
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/** The camera a confirmed pairing hands over to the app. */
internal data class AssociatedPairingTarget(
    val address: String,
    val name: String,
    /** The companion association id where the platform has one (API 33+); -1 before that. */
    val associationId: Int,
)

/** How the host's part after a confirmed bond ended. */
internal enum class AssociatedPairingResult {
    /** The camera is saved, enabled and observed: the system connects it when it appears. */
    Observing,

    /** The saved camera is switched off (the user's own disconnect) or its record is gone. */
    Skipped,

    /**
     * The association is no longer the one that was paired (removed, created anew under the same
     * address, or not confirmable right now). Nothing is observed for it, and nothing is saved
     * either unless it changed while the record was being saved.
     */
    AssociationChanged,

    /** The app is switched off in its settings; nothing is started for it. */
    AppDisabled,

    /** Starting the observation failed; the camera can still be connected by hand. */
    ObservationFailed,
}

/** How the pairing dialog shows a result: nothing left to do, or Connect on the camera page. */
internal fun AssociatedPairingResult.asHandoffResult(): PairingHandoffResult = when (this) {
    AssociatedPairingResult.Observing, AssociatedPairingResult.AppDisabled -> PairingHandoffResult.Completed
    AssociatedPairingResult.Skipped,
    AssociatedPairingResult.AssociationChanged,
    AssociatedPairingResult.ObservationFailed,
    -> PairingHandoffResult.ConnectManually
}

/**
 * What happens to a camera after the user paired it through the app (a NewAssociation pairing
 * request): saving, enabling and observing it. It has two entrances that share nothing but the
 * refresh of the association list.
 *
 * The success entrance [finish] runs once per request, after the bond store confirmed the bond:
 *
 * 1. The association must still be the one that was paired ([AssociationIdentity.isStill]): it is
 *    read from the system at this moment, and where the platform has association ids they must
 *    match too, so a camera that was removed and associated again under the same address is not
 *    saved, enabled or observed on behalf of the old one. This comes first: a camera that is no
 *    longer associated gets no record, which would otherwise bring it back as an enabled camera.
 * 2. Insert the camera if it is new (conflicts are ignored, so an existing row keeps its name and
 *    settings, whatever the user chose before). This is one of the two entrances that create an
 *    enabled record; the other is the camera page's Connect button.
 * 3. Read back what was really saved. A row that is switched off, or that vanished meanwhile,
 *    ends the handoff: nothing is started for a camera the user switched off.
 * 4. The association is read again, because the two calls above suspended.
 * 5. The app's main switch must be on.
 * 6. Only then is the presence observation started, exactly once.
 *
 * Every handoff that ended, the failed ones included, brings the association list up to date:
 * a result that points the user at the camera page needs the camera to be in the list.
 *
 * Nothing suspends between the last checks and the observation. A cancellation of the caller is
 * not swallowed, and a cancelled handoff refreshes nothing.
 */
internal class AssociatedPairingHandoff(
    private val devices: CameraDeviceDAO,
    private val appEnabled: () -> Boolean,
    /** Tells whether the system still has the association a request was made for. */
    private val identity: AssociationIdentity,
    private val startObservation: (address: String, associationId: Int) -> Unit,
    private val refreshAssociations: () -> Unit,
) {
    /**
     * Cancel entrance: the user left the pairing. The association stays as the system made it and
     * nothing is saved, enabled, observed or restarted; only the list is brought up to date.
     */
    fun cancel() {
        refresh()
    }

    /** Success entrance; see the class description for the order of the checks. */
    suspend fun finish(target: AssociatedPairingTarget): AssociatedPairingResult {
        val result = handOver(target)
        refresh()
        return result
    }

    private suspend fun handOver(target: AssociatedPairingTarget): AssociatedPairingResult {
        val association = PairingAssociation(target.address, target.associationId)
        // Read from the system as it is now. An association that cannot be confirmed is not the
        // one that was paired, and gets nothing.
        if (!identity.isStill(association)) return AssociatedPairingResult.AssociationChanged

        devices.insertDevice(
            CameraDevice(
                deviceName = target.name,
                mac = target.address.uppercase(),
                alwaysOnEnabled = false,
                deviceEnabled = true,
            )
        )
        // Null (the row is gone) and false (switched off) both end here: nothing is started for them.
        if (devices.findDeviceEnabled(target.address) != true) return AssociatedPairingResult.Skipped

        // The two calls above suspended, so the association is read once more here; nothing
        // suspends between this read and the observation.
        if (!identity.isStill(association)) return AssociatedPairingResult.AssociationChanged
        if (!appEnabled()) return AssociatedPairingResult.AppDisabled

        try {
            startObservation(target.address, target.associationId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            // E.g. a revoked permission or an association that changed under the call. The camera is
            // saved and enabled, so Connect on its page still works.
            Timber.w(e, "Could not start observing the paired camera")
            return AssociatedPairingResult.ObservationFailed
        }
        return AssociatedPairingResult.Observing
    }

    /**
     * The list is brought up to date as well as it can be. A list that cannot be read right now
     * is logged, not thrown: it must not hold up the request that ended, or the user who left it.
     */
    private fun refresh() {
        try {
            refreshAssociations()
        } catch (e: RuntimeException) {
            Timber.w(e, "Could not refresh the associations")
        }
    }
}
