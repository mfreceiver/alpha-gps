package com.saschl.cameragps.service.coordinator

import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.database.devices.CameraDeviceDAO
import com.saschl.cameragps.service.AssociationStatus
import com.saschl.cameragps.service.DisassociateFailureReason
import com.saschl.cameragps.service.DisassociateResult
import com.saschl.cameragps.service.DisassociateStage
import kotlinx.coroutines.CancellationException
import timber.log.Timber
import java.util.Locale

internal data class DisassociateTarget(
    val address: String,
    val associationId: Int,
)

internal sealed interface DeviceRemovalOutcome {
    /** System/virtual association removed and local state (waiters, GATT, DB, shutdown) cleaned up. */
    data object Removed : DeviceRemovalOutcome

    /**
     * Another association already replaced (or coexists at) this address, so local state for the
     * replacement association was left untouched.
     */
    data object AssociationReplaced : DeviceRemovalOutcome

    /**
     * CompanionDeviceManager refused stopping presence observation or removing the association,
     * or post-removal verification could not confirm that the association is gone.
     * Local DB, GATT, and waiters were preserved unchanged.
     */
    data class Rejected(
        val stage: DisassociateStage,
        val reason: DisassociateFailureReason,
        val presenceRestored: Boolean,
        val message: String? = null,
    ) : DeviceRemovalOutcome
}

/**
 * Coordinates explicit camera removal so platform refusals and same-address association
 * replacements never delete a live camera's database record, retire/disconnect a replacement
 * association, or unconditionally re-enable presence observation.
 */
internal class DeviceDisassociationCoordinator(
    private val deviceDao: CameraDeviceDAO,
    private val inspectAssociation: (address: String, associationId: Int) -> AssociationStatus,
    private val hasBluetoothConnectPermission: () -> Boolean,
    private val canObserve: (address: String, associationId: Int) -> Boolean,
    private val closeWifi: suspend (address: String) -> Unit,
    private val disassociate: (target: DisassociateTarget, stopPresence: Boolean) -> DisassociateResult,
    private val startPresenceObservation: (address: String, associationId: Int) -> Unit,
    private val retireAssociation: (address: String, associationId: Int) -> Unit,
    private val disconnectDevice: (address: String) -> Unit,
    private val requestShutdown: suspend (address: String) -> Unit,
) {
    private val removalCoordinator = DeviceRemovalCoordinator(deviceDao, requestShutdown)

    suspend fun remove(target: DisassociateTarget): DeviceRemovalOutcome {
        val address = target.address.uppercase(Locale.ROOT)
        val normalizedTarget = target.copy(address = address)

        val initialStatus = inspectAssociation(address, normalizedTarget.associationId)
        if (initialStatus == AssociationStatus.Replaced) {
            Timber.i(
                "Aborting removal of %s (id=%d): address already replaced by another association",
                address,
                normalizedTarget.associationId,
            )
            return DeviceRemovalOutcome.AssociationReplaced
        }
        if (initialStatus == AssociationStatus.Missing) {
            return finishAlreadyMissing(normalizedTarget)
        }

        val statusBeforeDisassociate = if (initialStatus == AssociationStatus.CurrentWithOther) {
            // Another association already shares this address: skip Wi-Fi teardown and MAC-based
            // stopPresence so the other association is not disrupted.
            initialStatus
        } else {
            closeWifi(address)
            val afterWifi = inspectAssociation(address, normalizedTarget.associationId)
            if (afterWifi == AssociationStatus.Replaced) {
                Timber.i(
                    "Aborting removal of %s (id=%d) after Wi-Fi close: association replaced",
                    address,
                    normalizedTarget.associationId,
                )
                return DeviceRemovalOutcome.AssociationReplaced
            }
            if (afterWifi == AssociationStatus.Missing) {
                return finishAlreadyMissing(normalizedTarget)
            }
            afterWifi
        }

        // Only allow MAC-based stopPresence when the target is verified to hold this address exclusively.
        val stopPresence = statusBeforeDisassociate == AssociationStatus.Current
        return when (val result = disassociate(normalizedTarget, stopPresence)) {
            DisassociateResult.Success -> finishAfterTargetRemoved(
                target = normalizedTarget,
                stopPresenceRequested = stopPresence,
            )

            is DisassociateResult.Rejected -> {
                val statusAfterReject = inspectAssociation(address, normalizedTarget.associationId)
                if (statusAfterReject == AssociationStatus.Replaced) {
                    Timber.i(
                        "Disassociate for %s (id=%d) was rejected after replacement; leaving replacement untouched",
                        address,
                        normalizedTarget.associationId,
                    )
                    DeviceRemovalOutcome.AssociationReplaced
                } else {
                    val presenceRestored =
                        if (result.stage == DisassociateStage.Disassociate && result.presenceStopped) {
                            maybeRestorePresence(address, normalizedTarget.associationId)
                        } else {
                            false
                        }
                    DeviceRemovalOutcome.Rejected(
                        stage = result.stage,
                        reason = result.reason,
                        presenceRestored = presenceRestored,
                        message = result.message,
                    )
                }
            }
        }
    }

    private suspend fun finishAlreadyMissing(target: DisassociateTarget): DeviceRemovalOutcome =
        finishAfterTargetRemoved(target, stopPresenceRequested = false)

    private suspend fun finishAfterTargetRemoved(
        target: DisassociateTarget,
        stopPresenceRequested: Boolean,
    ): DeviceRemovalOutcome {
        return when (val statusAfter = inspectAssociation(target.address, target.associationId)) {
            AssociationStatus.Missing -> {
                retireAssociation(target.address, target.associationId)
                disconnectDevice(target.address)
                removalCoordinator.remove(CameraDevice(target.address))
                DeviceRemovalOutcome.Removed
            }

            AssociationStatus.Replaced -> {
                retireAssociation(target.address, target.associationId)
                Timber.i(
                    "Removed stale association %s (id=%d) while a replacement exists; preserving DB and GATT",
                    target.address,
                    target.associationId,
                )
                DeviceRemovalOutcome.AssociationReplaced
            }

            AssociationStatus.Unreadable -> {
                val reason = if (hasBluetoothConnectPermission()) {
                    DisassociateFailureReason.PlatformRejected
                } else {
                    DisassociateFailureReason.PermissionMissing
                }
                Timber.w(
                    "Cannot verify associations for %s (id=%d) after removal (%s); preserving DB and GATT",
                    target.address,
                    target.associationId,
                    reason,
                )
                DeviceRemovalOutcome.Rejected(
                    stage = DisassociateStage.Disassociate,
                    reason = reason,
                    presenceRestored = false,
                    message = "Cannot verify association status after removal",
                )
            }

            AssociationStatus.Current -> {
                val presenceRestored = if (stopPresenceRequested) {
                    maybeRestorePresence(target.address, target.associationId)
                } else {
                    false
                }
                Timber.w(
                    "Association %s (id=%d) still reported as %s after removal; preserving DB and GATT",
                    target.address,
                    target.associationId,
                    statusAfter,
                )
                DeviceRemovalOutcome.Rejected(
                    stage = DisassociateStage.Disassociate,
                    reason = DisassociateFailureReason.PlatformRejected,
                    presenceRestored = presenceRestored,
                    message = "Association still present after removal ($statusAfter)",
                )
            }

            AssociationStatus.CurrentWithOther -> {
                Timber.w(
                    "Association %s (id=%d) still reported as %s after removal; preserving DB and GATT",
                    target.address,
                    target.associationId,
                    statusAfter,
                )
                DeviceRemovalOutcome.Rejected(
                    stage = DisassociateStage.Disassociate,
                    reason = DisassociateFailureReason.PlatformRejected,
                    presenceRestored = false,
                    message = "Association still present after removal ($statusAfter)",
                )
            }
        }
    }

    private suspend fun maybeRestorePresence(address: String, associationId: Int): Boolean {
        if (!hasBluetoothConnectPermission()) return false
        if (inspectAssociation(address, associationId) != AssociationStatus.Current) return false

        val row = try {
            deviceDao.findDevice(address)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            Timber.w(e, "Could not read camera record before restoring presence for %s", address)
            return false
        }
        if (row == null || !row.deviceEnabled) return false

        val ownerAssociationId = row.pairingIntentOwner?.substringBefore('/')?.toIntOrNull()
        if (ownerAssociationId != null && ownerAssociationId != associationId) return false

        // Re-check permission, unchanged association identity, and observation eligibility
        // after suspending on Room so a concurrent change can never reopen presence blindly.
        if (!hasBluetoothConnectPermission()) return false
        if (inspectAssociation(address, associationId) != AssociationStatus.Current) return false
        if (!canObserve(address, associationId)) return false

        return try {
            startPresenceObservation(address, associationId)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            Timber.w(e, "Could not restore device presence observation for %s", address)
            false
        }
    }
}
