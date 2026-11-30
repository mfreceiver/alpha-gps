package com.saschl.cameragps.ui.device

import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.database.devices.CameraDeviceDAO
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

    /** The association was removed or created anew meanwhile, so it is no longer the one that was paired. */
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
 * 1. Insert the camera if it is new (conflicts are ignored, so an existing row keeps its name and
 *    settings, whatever the user chose before).
 * 2. Read back what was really saved. A row that is switched off, or that vanished meanwhile,
 *    ends the handoff: nothing is started for a camera the user switched off.
 * 3. The association must still be the one that was paired. It is read from the system at this
 *    moment, and where the platform has association ids they must match too, so a camera that was
 *    removed and associated again under the same address is not observed on behalf of the old one.
 * 4. The app's main switch must be on.
 * 5. Only then is the presence observation started, exactly once, and the list refreshed.
 *
 * The reads happen after the suspending database calls, so they see what those calls committed, and
 * nothing suspends between the last check and the observation. A cancellation of the caller is not
 * swallowed.
 */
internal class AssociatedPairingHandoff(
    private val devices: CameraDeviceDAO,
    private val appEnabled: () -> Boolean,
    /** The association id registered for the address right now; null when there is none. */
    private val associationIdOf: (address: String) -> Int?,
    /** Whether association ids identify an association on this platform (API 33+). */
    private val compareAssociationId: Boolean,
    private val startObservation: (address: String, associationId: Int) -> Unit,
    private val refreshAssociations: () -> Unit,
) {
    /**
     * Cancel entrance: the user left the pairing. The association stays as the system made it and
     * nothing is saved, enabled, observed or restarted; only the list is brought up to date.
     */
    fun cancel() {
        refreshAssociations()
    }

    /** Success entrance; see the class description for the order of the checks. */
    suspend fun finish(target: AssociatedPairingTarget): AssociatedPairingResult {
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

        // The association is read from the system as it is now. Without the Bluetooth permission
        // it cannot be confirmed, and an association that cannot be confirmed is not observed.
        val associationId = try {
            associationIdOf(target.address)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            Timber.w(e, "Could not read the association of the paired camera")
            null
        } ?: return AssociatedPairingResult.AssociationChanged
        if (compareAssociationId && associationId != target.associationId) {
            return AssociatedPairingResult.AssociationChanged
        }
        if (!appEnabled()) return AssociatedPairingResult.AppDisabled

        try {
            startObservation(target.address, associationId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            // E.g. a revoked permission or an association that changed under the call. The camera is
            // saved and enabled, so Connect on its page still works.
            Timber.w(e, "Could not start observing the paired camera")
            return AssociatedPairingResult.ObservationFailed
        }
        refreshAssociations()
        return AssociatedPairingResult.Observing
    }
}
