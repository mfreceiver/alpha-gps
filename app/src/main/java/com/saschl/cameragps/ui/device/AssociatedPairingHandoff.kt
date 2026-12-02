package com.saschl.cameragps.ui.device

import com.saschl.cameragps.service.coordinator.DeviceConnectionRequests
import com.saschl.cameragps.service.coordinator.DeviceConnectionSource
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
     * before the change can only be withdrawn while the old handoff still owns its intent.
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

/** Completes a confirmed pairing and refreshes the UI's association list. */
internal class AssociatedPairingHandoff(
    private val requests: DeviceConnectionRequests,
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
     * Success entrance. Every ending,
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
        val request = requests.request(target.address, DeviceConnectionSource.Pairing, target.associationId)
            ?: return AssociatedPairingResult.AssociationChanged
        return requests.finishPairing(request, target.name) { observe(target) }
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
