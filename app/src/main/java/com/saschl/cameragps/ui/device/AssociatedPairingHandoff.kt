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
    /**
     * The camera is saved and enabled, and the system will connect it when it appears. The
     * observation is started here, unless an explicit Connect the user made meanwhile took the
     * camera over and already started it.
     */
    Observing,

    /** The saved camera is switched off (the user's own disconnect) or its record is gone. */
    Skipped,

    /**
     * The association is no longer the one that was paired (removed, created anew under the same
     * address, or not confirmable right now). Nothing is observed for it, and a record written
     * before the change stays switched off: either it was never enabled, or the enable was taken
     * back once the system turned out to have another association.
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
 * 2. An existing row keeps its name and settings (conflicts are ignored). A row that is switched
 *    off, or that vanished meanwhile, ends the handoff: nothing is started for a camera the user
 *    switched off. This is one of the two entrances that create an enabled record; the other is
 *    the camera page's Connect button.
 * 3. A new row is first written switched off, so that it cannot make the camera eligible for an
 *    automatic connection while the handoff is still running. Only after the association was read
 *    again does a conditional update enable it, and only while the row is still that placeholder
 *    ([CameraDeviceDAO.enablePlaceholder]): an explicit Connect, a rename/keep-active, a manual
 *    disconnect or a removal the user made meanwhile wins, and nothing is overruled.
 * 4. The enable itself can commit for an association that was replaced while it was written. The
 *    association is therefore read once more right after it, and an enable the system no longer
 *    backs is taken back ([CameraDeviceDAO.setDeviceEnabled]) before anything is observed: a row
 *    keyed by address would otherwise be the old association's ticket back into the automatic
 *    entrances (the foreground resume connects enabled rows by address).
 * 5. A row the conditional update did not enable because it is already enabled was taken over by
 *    that explicit Connect; its presence observation is left to that path.
 * 6. The app's main switch must be on.
 * 7. Only then is the presence observation started, exactly once.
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

    /**
     * Success entrance; see the class description for the order of the checks. Every ending,
     * including one that throws, brings the list up to date; a caller's cancellation is passed on
     * and refreshes nothing.
     */
    suspend fun finish(target: AssociatedPairingTarget): AssociatedPairingResult {
        val result = try {
            handOver(target)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            // E.g. the row access failed: the request still ends, and its list is made current so
            // the camera can be reached again.
            refresh()
            throw e
        }
        refresh()
        return result
    }

    private suspend fun handOver(target: AssociatedPairingTarget): AssociatedPairingResult {
        val association = PairingAssociation(target.address, target.associationId)
        // Read from the system as it is now. An association that cannot be confirmed is not the
        // one that was paired, and gets nothing.
        if (!identity.isStill(association)) return AssociatedPairingResult.AssociationChanged

        val existing = devices.findDeviceEnabled(target.address)
        if (existing != null) {
            // Null (the row is gone) and false (switched off) both end here: nothing is started for
            // them. An existing row is never enabled or changed by this handoff.
            if (!existing) return AssociatedPairingResult.Skipped
            // The read above suspended, so the association is read once more here; nothing suspends
            // between this read and the observation.
            if (!identity.isStill(association)) return AssociatedPairingResult.AssociationChanged
            if (!appEnabled()) return AssociatedPairingResult.AppDisabled
            return observe(target)
        }

        // A new record stays switched off until the association was checked once more: until then
        // it must not make the camera eligible for an automatic connection.
        devices.insertDevice(
            CameraDevice(
                deviceName = target.name,
                mac = target.address.uppercase(),
                alwaysOnEnabled = false,
                deviceEnabled = false,
            )
        )

        // The save suspended, so the association is read again before anything is enabled; a
        // placeholder whose association changed stays switched off.
        if (!identity.isStill(association)) return AssociatedPairingResult.AssociationChanged

        // Conditional: an explicit Connect enables it first; a manual disconnect, a rename/keep
        // active or a removal leaves the row as the user made it.
        val enabled = devices.enablePlaceholder(target.address, target.name)
        if (enabled == 0) {
            return if (devices.findDeviceEnabled(target.address) == true) {
                // An explicit Connect the user made while the save ran already enabled the camera
                // and started everything for it; this handoff must not start a second observation.
                AssociatedPairingResult.Observing
            } else {
                AssociatedPairingResult.Skipped
            }
        }
        // The enable may have committed for an association that was replaced while it was written.
        // Take it back: the row is keyed by address, so an enabled one would be the old
        // association's ticket into the automatic entrances. Nothing is observed then either.
        if (!identity.isStill(association)) {
            devices.setDeviceEnabled(target.address, false)
            return AssociatedPairingResult.AssociationChanged
        }
        if (!appEnabled()) return AssociatedPairingResult.AppDisabled
        return observe(target)
    }

    private fun observe(target: AssociatedPairingTarget): AssociatedPairingResult {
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
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            Timber.w(e, "Could not refresh the associations")
        }
    }
}
