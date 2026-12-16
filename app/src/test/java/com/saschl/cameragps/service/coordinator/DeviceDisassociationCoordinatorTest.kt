package com.saschl.cameragps.service.coordinator

import android.bluetooth.BluetoothManager
import android.companion.CompanionDeviceManager
import android.content.Context
import android.os.Build
import androidx.compose.runtime.Composable
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionOrchestrator
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.saschl.cameragps.CameraGpsApplication
import com.saschl.cameragps.DebugOverrides
import com.saschl.cameragps.VirtualAssociation
import com.saschl.cameragps.service.AssociatedDeviceCompat
import com.saschl.cameragps.service.AssociationStatus
import com.saschl.cameragps.service.CompanionAssociation
import com.saschl.cameragps.service.DisassociateFailureReason
import com.saschl.cameragps.service.DisassociateResult
import com.saschl.cameragps.service.DisassociateStage
import com.saschl.cameragps.service.HostAppRig
import com.saschl.cameragps.service.inspectAssociation
import com.saschl.cameragps.service.transport.CameraBleTransport
import com.saschl.cameragps.ui.device.FakeCameraDeviceDao
import com.saschl.cameragps.ui.pairing.PairingBondState
import com.saschl.cameragps.utils.DeviceAssociationUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/**
 * Guards around [DeviceAssociationUtils.disassociate] and [DeviceDisassociationCoordinator].
 *
 * Covers the 5 required categories:
 * 1. Stopping presence observation rejected (`SecurityException` & platform runtime refusal).
 * 2. `CompanionDeviceManager.disassociate` rejected (API 33+ & API < 33) + full presence
 *    restoration guard matrix (permission, unchanged association, enabled & observable intent,
 *    and exception-safe restoration).
 * 3. Same-address association replaced before/during/after removal.
 * 4. Virtual camera disassociate path preserved.
 * 5. Normal removal success & retry-after-rejection success.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = CameraGpsApplication::class,
    shadows = [ControllableShadowCompanionDeviceManager::class],
)
class DeviceDisassociationCoordinatorTest {

    private companion object {
        const val CAMERA = "AA:BB:CC:DD:EE:42"
        const val ASSOC_OLD = 41
        const val ASSOC_NEW = 99
    }

    private lateinit var rig: HostAppRig
    private lateinit var manager: CompanionDeviceManager

    @Before
    fun setUp() {
        ControllableShadowCompanionDeviceManager.reset()
        rig = HostAppRig()
        manager = rig.app.getSystemService(CompanionDeviceManager::class.java)
    }

    @After
    fun tearDown() {
        ControllableShadowCompanionDeviceManager.reset()
        if (::rig.isInitialized) rig.close()
    }

    // -------------------------------------------------------------------------
    // DeviceAssociationUtils.disassociate: platform refusal & virtual paths
    // -------------------------------------------------------------------------

    @Test
    fun disassociateCatchesStopPresenceSecurityExceptionWithoutCallingDisassociate() {
        ControllableShadowCompanionDeviceManager.stopPresenceError =
            SecurityException("missing BLUETOOTH_CONNECT")

        val result = DeviceAssociationUtils.disassociate(
            manager = manager,
            device = device(ASSOC_OLD),
            stopPresence = true,
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            virtualOverrides = null,
        )

        assertEquals(
            DisassociateResult.Rejected(
                stage = DisassociateStage.StopPresence,
                reason = DisassociateFailureReason.PermissionMissing,
                presenceStopped = false,
                message = "missing BLUETOOTH_CONNECT",
            ),
            result,
        )
        assertEquals(listOf(CAMERA), ControllableShadowCompanionDeviceManager.stoppedAddresses)
        assertTrue(ControllableShadowCompanionDeviceManager.disassociatedIds.isEmpty())
        assertTrue(ControllableShadowCompanionDeviceManager.disassociatedAddresses.isEmpty())
    }

    @Test
    fun disassociateCatchesStopPresenceIllegalStateExceptionAsPlatformRejected() {
        ControllableShadowCompanionDeviceManager.stopPresenceError =
            IllegalStateException("presence not observed")

        val result = DeviceAssociationUtils.disassociate(
            manager = manager,
            device = device(ASSOC_OLD),
            stopPresence = true,
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            virtualOverrides = null,
        )

        assertEquals(
            DisassociateResult.Rejected(
                stage = DisassociateStage.StopPresence,
                reason = DisassociateFailureReason.PlatformRejected,
                presenceStopped = false,
                message = "presence not observed",
            ),
            result,
        )
        assertTrue(ControllableShadowCompanionDeviceManager.disassociatedIds.isEmpty())
    }

    @Test
    fun disassociateApi33PlusCatchesSecurityAndIllegalArgumentExceptionsAndRecordsPresenceStopped() {
        ControllableShadowCompanionDeviceManager.disassociateByIdError =
            SecurityException("caller not allowed")

        val secResult = DeviceAssociationUtils.disassociate(
            manager = manager,
            device = device(ASSOC_OLD),
            stopPresence = true,
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            virtualOverrides = null,
        )
        assertEquals(
            DisassociateResult.Rejected(
                stage = DisassociateStage.Disassociate,
                reason = DisassociateFailureReason.PermissionMissing,
                presenceStopped = true,
                message = "caller not allowed",
            ),
            secResult,
        )

        ControllableShadowCompanionDeviceManager.reset()
        ControllableShadowCompanionDeviceManager.disassociateByIdError =
            IllegalArgumentException("association id does not exist")

        val argResult = DeviceAssociationUtils.disassociate(
            manager = manager,
            device = device(ASSOC_OLD),
            stopPresence = true,
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            virtualOverrides = null,
        )
        assertEquals(
            DisassociateResult.Rejected(
                stage = DisassociateStage.Disassociate,
                reason = DisassociateFailureReason.PlatformRejected,
                presenceStopped = true,
                message = "association id does not exist",
            ),
            argResult,
        )
        assertEquals(listOf(ASSOC_OLD), ControllableShadowCompanionDeviceManager.disassociatedIds)
    }

    @Test
    fun disassociateApiBelow33SkipsStopPresenceAndCatchesAddressDisassociateRefusal() {
        ControllableShadowCompanionDeviceManager.disassociateByAddressError =
            IllegalArgumentException("no association for mac")

        val result = DeviceAssociationUtils.disassociate(
            manager = manager,
            device = device(-1),
            stopPresence = true,
            sdkInt = Build.VERSION_CODES.S_V2,
            virtualOverrides = null,
        )

        assertEquals(
            DisassociateResult.Rejected(
                stage = DisassociateStage.Disassociate,
                reason = DisassociateFailureReason.PlatformRejected,
                presenceStopped = false,
                message = "no association for mac",
            ),
            result,
        )
        assertTrue(
            "API < 33 must not call stopObservingDevicePresence",
            ControllableShadowCompanionDeviceManager.stoppedAddresses.isEmpty(),
        )
        assertEquals(listOf(CAMERA), ControllableShadowCompanionDeviceManager.disassociatedAddresses)
    }

    @Test
    fun disassociateVirtualCameraUsesDebugOverrideAndSkipsPlatformManager() {
        val fakeOverrides = FakeDebugOverrides(
            associations = mutableListOf(
                VirtualAssociation(id = ASSOC_OLD, address = CAMERA, displayName = "Virtual A7"),
            ),
        )

        val result = DeviceAssociationUtils.disassociate(
            manager = manager,
            device = device(ASSOC_OLD),
            stopPresence = true,
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            virtualOverrides = fakeOverrides,
        )

        assertEquals(DisassociateResult.Success, result)
        assertEquals(listOf(CAMERA), fakeOverrides.disassociated)
        assertTrue(ControllableShadowCompanionDeviceManager.stoppedAddresses.isEmpty())
        assertTrue(ControllableShadowCompanionDeviceManager.disassociatedIds.isEmpty())
    }

    // -------------------------------------------------------------------------
    // Category 1: stopPresence rejected in coordinator
    // -------------------------------------------------------------------------

    @Test
    fun stopPresenceRejectedPreservesDatabaseGattAndWaitersWithoutRestoringPresence() = runBlocking {
        for (reason in listOf(
            DisassociateFailureReason.PermissionMissing,
            DisassociateFailureReason.PlatformRejected,
        )) {
            val env = CoordinatorHarness(
                disassociateImpl = { _, _ ->
                    DisassociateResult.Rejected(
                        stage = DisassociateStage.StopPresence,
                        reason = reason,
                        presenceStopped = false,
                        message = "stop refused",
                    )
                },
            )

            val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

            assertEquals(
                DeviceRemovalOutcome.Rejected(
                    stage = DisassociateStage.StopPresence,
                    reason = reason,
                    presenceRestored = false,
                    message = "stop refused",
                ),
                outcome,
            )
            assertNotNull("DB row must not be deleted on stopPresence refusal", env.dao.findDevice(CAMERA))
            assertTrue("retireAssociation must not run", env.retired.isEmpty())
            assertTrue("disconnectDevice must not run", env.disconnected.isEmpty())
            assertTrue("shutdown must not run", env.shutdowns.isEmpty())
            assertTrue("presence was not stopped so it must not be restarted", env.presenceRestarts.isEmpty())
        }
    }

    // -------------------------------------------------------------------------
    // Category 2: disassociate rejected + presence restoration guard matrix
    // -------------------------------------------------------------------------

    @Test
    fun disassociateRejectedRestoresPresenceOnlyWhenPermissionIdentityAndIntentAllHold() = runBlocking {
        val env = CoordinatorHarness(
            hasPermission = true,
            canObserve = true,
            deviceRow = CameraDevice(mac = CAMERA, deviceEnabled = true, pairingIntentOwner = "$ASSOC_OLD/1"),
            disassociateImpl = { _, stopPresence ->
                assertTrue(stopPresence)
                DisassociateResult.Rejected(
                    stage = DisassociateStage.Disassociate,
                    reason = DisassociateFailureReason.PlatformRejected,
                    presenceStopped = true,
                    message = "transient refusal",
                )
            },
        )

        val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

        assertEquals(
            DeviceRemovalOutcome.Rejected(
                stage = DisassociateStage.Disassociate,
                reason = DisassociateFailureReason.PlatformRejected,
                presenceRestored = true,
                message = "transient refusal",
            ),
            outcome,
        )
        assertEquals(listOf(CAMERA to ASSOC_OLD), env.presenceRestarts)
        assertNotNull("DB row must remain intact", env.dao.findDevice(CAMERA))
        assertTrue(env.retired.isEmpty())
        assertTrue(env.disconnected.isEmpty())
        assertTrue(env.shutdowns.isEmpty())
    }

    @Test
    fun disassociateRejectedDoesNotRestorePresenceWhenPermissionMissing() = runBlocking {
        val env = CoordinatorHarness(
            hasPermission = false,
            canObserve = true,
            deviceRow = CameraDevice(mac = CAMERA, deviceEnabled = true),
            disassociateImpl = { _, _ ->
                DisassociateResult.Rejected(
                    stage = DisassociateStage.Disassociate,
                    reason = DisassociateFailureReason.PermissionMissing,
                    presenceStopped = true,
                )
            },
        )

        val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

        assertEquals(
            DeviceRemovalOutcome.Rejected(
                stage = DisassociateStage.Disassociate,
                reason = DisassociateFailureReason.PermissionMissing,
                presenceRestored = false,
            ),
            outcome,
        )
        assertTrue(env.presenceRestarts.isEmpty())
        assertNotNull(env.dao.findDevice(CAMERA))
    }

    @Test
    fun disassociateRejectedDoesNotRestorePresenceWhenDeviceDisabledOrRowMissingOrNotObservable() = runBlocking {
        val cases = listOf(
            // Device manually disabled by user
            Triple(CameraDevice(mac = CAMERA, deviceEnabled = false), true, "device disabled"),
            // No camera row in DB
            Triple(null, true, "missing DB row"),
            // Pairing intent owned by another association
            Triple(CameraDevice(mac = CAMERA, deviceEnabled = true, pairingIntentOwner = "$ASSOC_NEW/1"), true, "other owner"),
            // App disabled or unbonded (canObserve = false)
            Triple(CameraDevice(mac = CAMERA, deviceEnabled = true), false, "canObserve false"),
        )

        for ((row, canObserve, label) in cases) {
            val env = CoordinatorHarness(
                hasPermission = true,
                canObserve = canObserve,
                deviceRow = row,
                disassociateImpl = { _, _ ->
                    DisassociateResult.Rejected(
                        stage = DisassociateStage.Disassociate,
                        reason = DisassociateFailureReason.PlatformRejected,
                        presenceStopped = true,
                    )
                },
            )

            val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))
            val rejected = outcome as DeviceRemovalOutcome.Rejected
            assertFalse("must not restore presence for case: $label", rejected.presenceRestored)
            assertTrue("presenceRestarts must be empty for case: $label", env.presenceRestarts.isEmpty())
            assertTrue(env.retired.isEmpty())
            assertTrue(env.disconnected.isEmpty())
            assertTrue(env.shutdowns.isEmpty())
        }
    }

    @Test
    fun disassociateRejectedDoesNotRestorePresenceWhenAssociationChangesBeforeRestore() = runBlocking {
        var calls = 0
        val env = CoordinatorHarness(
            hasPermission = true,
            canObserve = true,
            deviceRow = CameraDevice(mac = CAMERA, deviceEnabled = true),
            inspectImpl = { _, _ ->
                calls++
                // 1=initial, 2=afterWifi, 3=afterReject -> Current; 4=inside maybeRestorePresence -> Missing
                if (calls <= 3) AssociationStatus.Current else AssociationStatus.Missing
            },
            disassociateImpl = { _, _ ->
                DisassociateResult.Rejected(
                    stage = DisassociateStage.Disassociate,
                    reason = DisassociateFailureReason.PlatformRejected,
                    presenceStopped = true,
                )
            },
        )

        val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))
        val rejected = outcome as DeviceRemovalOutcome.Rejected
        assertFalse(rejected.presenceRestored)
        assertTrue(env.presenceRestarts.isEmpty())
    }

    @Test
    fun disassociateRejectedCatchesExceptionFromPresenceRestoreWithoutCrashing() = runBlocking {
        val env = CoordinatorHarness(
            hasPermission = true,
            canObserve = true,
            deviceRow = CameraDevice(mac = CAMERA, deviceEnabled = true),
            disassociateImpl = { _, _ ->
                DisassociateResult.Rejected(
                    stage = DisassociateStage.Disassociate,
                    reason = DisassociateFailureReason.PlatformRejected,
                    presenceStopped = true,
                )
            },
            startPresenceImpl = { _, _ ->
                throw SecurityException("revoked mid-restore")
            },
        )

        val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))
        assertEquals(
            DeviceRemovalOutcome.Rejected(
                stage = DisassociateStage.Disassociate,
                reason = DisassociateFailureReason.PlatformRejected,
                presenceRestored = false,
            ),
            outcome,
        )
        assertNotNull(env.dao.findDevice(CAMERA))
        assertTrue(env.retired.isEmpty())
    }

    @Test
    fun retryAfterDisassociateRejectionCompletesRemovalCleanly() = runBlocking {
        var attempt = 0
        var status = AssociationStatus.Current
        val env = CoordinatorHarness(
            hasPermission = true,
            canObserve = true,
            deviceRow = CameraDevice(mac = CAMERA, deviceEnabled = true),
            inspectImpl = { _, _ -> status },
            disassociateImpl = { _, _ ->
                attempt++
                if (attempt == 1) {
                    DisassociateResult.Rejected(
                        stage = DisassociateStage.Disassociate,
                        reason = DisassociateFailureReason.PlatformRejected,
                        presenceStopped = true,
                    )
                } else {
                    status = AssociationStatus.Missing
                    DisassociateResult.Success
                }
            },
        )

        val first = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))
        assertTrue(first is DeviceRemovalOutcome.Rejected)
        assertNotNull(env.dao.findDevice(CAMERA))

        val second = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))
        assertEquals(DeviceRemovalOutcome.Removed, second)
        assertNull(env.dao.findDevice(CAMERA))
        assertEquals(listOf(CAMERA to ASSOC_OLD), env.retired)
        assertEquals(listOf(CAMERA), env.disconnected)
        assertEquals(listOf(CAMERA), env.shutdowns)
    }

    // -------------------------------------------------------------------------
    // Category 3: Same-address association replaced at every stage
    // -------------------------------------------------------------------------

    @Test
    fun replacedAssociationBeforeWifiCloseAbortsImmediatelyWithoutSideEffects() = runBlocking {
        val env = CoordinatorHarness(
            inspectImpl = { _, _ -> AssociationStatus.Replaced },
        )

        val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

        assertEquals(DeviceRemovalOutcome.AssociationReplaced, outcome)
        assertTrue(env.wifiClosed.isEmpty())
        assertEquals(0, env.disassociateCalls)
        assertTrue(env.retired.isEmpty())
        assertTrue(env.disconnected.isEmpty())
        assertTrue(env.shutdowns.isEmpty())
        assertNotNull(env.dao.findDevice(CAMERA))
    }

    @Test
    fun replacedAssociationAfterWifiCloseAbortsBeforeDisassociateAndPreservesNewAssociation() = runBlocking {
        var status = AssociationStatus.Current
        val env = CoordinatorHarness(
            inspectImpl = { _, _ -> status },
            closeWifiImpl = {
                // Replacement association lands while Wi-Fi is closing.
                status = AssociationStatus.Replaced
            },
        )

        val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

        assertEquals(DeviceRemovalOutcome.AssociationReplaced, outcome)
        assertEquals(listOf(CAMERA), env.wifiClosed)
        assertEquals(0, env.disassociateCalls)
        assertTrue(env.retired.isEmpty())
        assertTrue(env.disconnected.isEmpty())
        assertTrue(env.shutdowns.isEmpty())
        assertNotNull(env.dao.findDevice(CAMERA))
    }

    @Test
    fun replacedAssociationDuringDisassociateRetiresOnlyOldIdAndPreservesNewDbAndGatt() = runBlocking {
        var status = AssociationStatus.Current
        val env = CoordinatorHarness(
            inspectImpl = { _, _ -> status },
            disassociateImpl = { _, _ ->
                // Replacement association arrives concurrently with disassociate succeeding.
                status = AssociationStatus.Replaced
                DisassociateResult.Success
            },
        )

        val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

        assertEquals(DeviceRemovalOutcome.AssociationReplaced, outcome)
        assertEquals(listOf(CAMERA to ASSOC_OLD), env.retired)
        assertTrue("must not disconnect replacement GATT", env.disconnected.isEmpty())
        assertTrue("must not request service shutdown", env.shutdowns.isEmpty())
        assertNotNull("must not delete DB row owned by replacement", env.dao.findDevice(CAMERA))
    }

    @Test
    fun replacedAssociationWhenDisassociateRejectedDoesNotRestorePresenceOrTouchNewAssociation() = runBlocking {
        var status = AssociationStatus.Current
        val env = CoordinatorHarness(
            inspectImpl = { _, _ -> status },
            disassociateImpl = { _, _ ->
                status = AssociationStatus.Replaced
                DisassociateResult.Rejected(
                    stage = DisassociateStage.Disassociate,
                    reason = DisassociateFailureReason.PlatformRejected,
                    presenceStopped = true,
                )
            },
        )

        val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

        assertEquals(DeviceRemovalOutcome.AssociationReplaced, outcome)
        assertTrue(env.presenceRestarts.isEmpty())
        assertTrue(env.retired.isEmpty())
        assertTrue(env.disconnected.isEmpty())
        assertNotNull(env.dao.findDevice(CAMERA))
    }

    @Test
    fun coexistingReplacementAssociationSkipsWifiAndStopPresenceAndPreservesNewState() = runBlocking {
        var currentIds = listOf(ASSOC_OLD, ASSOC_NEW)
        var capturedStopPresence: Boolean? = null
        val env = CoordinatorHarness(
            inspectImpl = { address, expectedId ->
                inspectAssociation(
                    address = address,
                    expectedAssociationId = expectedId,
                    idsIdentify = true,
                    virtualAssociations = emptyList(),
                    isVirtual = { false },
                    hasBluetoothConnectPermission = true,
                    readSystemAssociations = {
                        currentIds.map { CompanionAssociation(id = it, address = address, displayName = "ILCE-7M4") }
                    },
                )
            },
            disassociateImpl = { target, stopPresence ->
                capturedStopPresence = stopPresence
                currentIds = currentIds.filterNot { it == target.associationId }
                DisassociateResult.Success
            },
        )

        val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

        assertEquals(DeviceRemovalOutcome.AssociationReplaced, outcome)
        assertEquals(false, capturedStopPresence)
        assertTrue("must not tear down Wi-Fi shared with coexisting association", env.wifiClosed.isEmpty())
        assertEquals(listOf(CAMERA to ASSOC_OLD), env.retired)
        assertTrue(env.disconnected.isEmpty())
        assertTrue(env.shutdowns.isEmpty())
        assertNotNull(env.dao.findDevice(CAMERA))
    }

    // -------------------------------------------------------------------------
    // Category 4: Unreadable / unverified association status guards (A-01)
    // -------------------------------------------------------------------------

    @Test
    fun reviewUnreadableAfterPlatformSuccessCannotProveNoReplacement() = runBlocking {
        for ((hasPermission, expectedReason) in listOf(
            true to DisassociateFailureReason.PlatformRejected,
            false to DisassociateFailureReason.PermissionMissing,
        )) {
            var status = AssociationStatus.Current
            val env = CoordinatorHarness(
                hasPermission = hasPermission,
                inspectImpl = { _, _ -> status },
                disassociateImpl = { _, _ ->
                    status = AssociationStatus.Unreadable
                    DisassociateResult.Success
                },
            )

            val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

            val rejected = outcome as? DeviceRemovalOutcome.Rejected
            assertNotNull(
                "Unreadable status after platform success must return Rejected (hasPermission=$hasPermission), got $outcome",
                rejected,
            )
            assertEquals(DisassociateStage.Disassociate, rejected!!.stage)
            assertEquals(expectedReason, rejected.reason)
            assertFalse(rejected.presenceRestored)
            assertNotNull("DB row must be preserved when post-removal status is Unreadable", env.dao.findDevice(CAMERA))
            assertTrue("Must not disconnect GATT when post-removal status is Unreadable", env.disconnected.isEmpty())
            assertTrue("Must not request service shutdown when post-removal status is Unreadable", env.shutdowns.isEmpty())
            assertTrue("Must not retire waiters when outcome is Rejected", env.retired.isEmpty())
            assertTrue("Must not restart presence when outcome is Unreadable", env.presenceRestarts.isEmpty())

            // Once association read becomes readable as Missing, retrying completes cleanup cleanly.
            if (hasPermission) {
                status = AssociationStatus.Missing
                val retryOutcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))
                assertEquals(DeviceRemovalOutcome.Removed, retryOutcome)
                assertNull(env.dao.findDevice(CAMERA))
                assertEquals(listOf(CAMERA to ASSOC_OLD), env.retired)
                assertEquals(listOf(CAMERA), env.disconnected)
                assertEquals(listOf(CAMERA), env.shutdowns)
            }
        }
    }

    @Test
    fun finishAlreadyMissingReinspectionUnreadablePreservesLocalStateAndIsRetryable() = runBlocking {
        for ((hasPermission, expectedReason) in listOf(
            true to DisassociateFailureReason.PlatformRejected,
            false to DisassociateFailureReason.PermissionMissing,
        )) {
            var reinspectStatus = AssociationStatus.Unreadable
            var calls = 0
            val env = CoordinatorHarness(
                hasPermission = hasPermission,
                inspectImpl = { _, _ ->
                    calls++
                    if (calls == 1) AssociationStatus.Missing else reinspectStatus
                },
            )

            val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

            val rejected = outcome as? DeviceRemovalOutcome.Rejected
            assertNotNull(
                "Unreadable reinspection in finishAlreadyMissing must return Rejected (hasPermission=$hasPermission), got $outcome",
                rejected,
            )
            assertEquals(DisassociateStage.Disassociate, rejected!!.stage)
            assertEquals(expectedReason, rejected.reason)
            assertFalse(rejected.presenceRestored)
            assertEquals(0, env.disassociateCalls)
            assertNotNull("DB row must be preserved when finishAlreadyMissing reinspection is Unreadable", env.dao.findDevice(CAMERA))
            assertTrue(env.disconnected.isEmpty())
            assertTrue(env.shutdowns.isEmpty())
            assertTrue(env.retired.isEmpty())
            assertTrue(env.presenceRestarts.isEmpty())

            if (hasPermission) {
                reinspectStatus = AssociationStatus.Missing
                val retryOutcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))
                assertEquals(DeviceRemovalOutcome.Removed, retryOutcome)
                assertEquals(0, env.disassociateCalls)
                assertNull(env.dao.findDevice(CAMERA))
                assertEquals(listOf(CAMERA to ASSOC_OLD), env.retired)
                assertEquals(listOf(CAMERA), env.disconnected)
                assertEquals(listOf(CAMERA), env.shutdowns)
            }
        }
    }

    @Test
    fun unreadableStatusBeforeDisassociateSkipsMacBasedStopPresence() = runBlocking {
        // Case 1: initial inspect is Unreadable -> MAC-based stopPresence must be false.
        var capturedStopInitial: Boolean? = null
        var statusInitial = AssociationStatus.Unreadable
        val envInitial = CoordinatorHarness(
            inspectImpl = { _, _ -> statusInitial },
            disassociateImpl = { _, stopPresence ->
                capturedStopInitial = stopPresence
                statusInitial = AssociationStatus.Missing
                DisassociateResult.Success
            },
        )
        val outcomeInitial = envInitial.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))
        assertEquals(DeviceRemovalOutcome.Removed, outcomeInitial)
        assertEquals(false, capturedStopInitial)
        assertEquals(listOf(CAMERA), envInitial.wifiClosed)

        // Case 2: initial inspect is Current, after closeWifi becomes Unreadable -> MAC-based stopPresence must be false.
        var capturedStopAfterWifi: Boolean? = null
        var statusAfterWifi = AssociationStatus.Current
        val envAfterWifi = CoordinatorHarness(
            inspectImpl = { _, _ -> statusAfterWifi },
            closeWifiImpl = { statusAfterWifi = AssociationStatus.Unreadable },
            disassociateImpl = { _, stopPresence ->
                capturedStopAfterWifi = stopPresence
                statusAfterWifi = AssociationStatus.Missing
                DisassociateResult.Success
            },
        )
        val outcomeAfterWifi = envAfterWifi.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))
        assertEquals(DeviceRemovalOutcome.Removed, outcomeAfterWifi)
        assertEquals(listOf(CAMERA), envAfterWifi.wifiClosed)
        assertEquals(false, capturedStopAfterWifi)
    }

    @Test
    fun addressStillOccupiedAfterPlatformSuccessNeverDeletesLocalState() = runBlocking {
        for (postStatus in listOf(
            AssociationStatus.Current,
            AssociationStatus.CurrentWithOther,
        )) {
            var status = AssociationStatus.Current
            val env = CoordinatorHarness(
                inspectImpl = { _, _ -> status },
                disassociateImpl = { _, _ ->
                    status = postStatus
                    DisassociateResult.Success
                },
            )

            val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

            val rejected = outcome as? DeviceRemovalOutcome.Rejected
            assertNotNull(
                "Post-disassociate status $postStatus must not delete local state, got $outcome",
                rejected,
            )
            assertEquals(DisassociateStage.Disassociate, rejected!!.stage)
            assertEquals(DisassociateFailureReason.PlatformRejected, rejected.reason)
            assertNotNull("DB row must be preserved when statusAfter=$postStatus", env.dao.findDevice(CAMERA))
            assertTrue("Must not disconnect GATT when statusAfter=$postStatus", env.disconnected.isEmpty())
            assertTrue("Must not shutdown service when statusAfter=$postStatus", env.shutdowns.isEmpty())
            assertTrue("Must not retire waiters when statusAfter=$postStatus", env.retired.isEmpty())
        }
    }

    // -------------------------------------------------------------------------
    // Category 5: Normal removal success ordering & canObserveAssociation
    // -------------------------------------------------------------------------

    @Test
    fun normalRemovalRunsFullSequenceInOrder() = runBlocking {
        val events = mutableListOf<String>()
        val dao = FakeCameraDeviceDao()
        dao.insertDevice(CameraDevice(mac = CAMERA, deviceEnabled = true))
        var status = AssociationStatus.Current

        val coordinator = DeviceDisassociationCoordinator(
            deviceDao = dao,
            inspectAssociation = { _, _ -> status },
            hasBluetoothConnectPermission = { true },
            canObserve = { _, _ -> true },
            closeWifi = { events += "closeWifi:$it" },
            disassociate = { target, stopPresence ->
                events += "disassociate:${target.address}/${target.associationId}/stop=$stopPresence"
                status = AssociationStatus.Missing
                DisassociateResult.Success
            },
            startPresenceObservation = { _, _ -> events += "restorePresence" },
            retireAssociation = { address, id -> events += "retire:$address/$id" },
            disconnectDevice = { address -> events += "disconnect:$address" },
            requestShutdown = { address ->
                assertNull("DB row must be deleted before shutdown is requested", dao.findDevice(address))
                events += "shutdown:$address"
            },
        )

        val outcome = coordinator.remove(DisassociateTarget(CAMERA.lowercase(), ASSOC_OLD))

        assertEquals(DeviceRemovalOutcome.Removed, outcome)
        assertEquals(
            listOf(
                "closeWifi:$CAMERA",
                "disassociate:$CAMERA/$ASSOC_OLD/stop=true",
                "retire:$CAMERA/$ASSOC_OLD",
                "disconnect:$CAMERA",
                "shutdown:$CAMERA",
            ),
            events,
        )
        assertNull(dao.findDevice(CAMERA))
    }

    @Test
    fun postDisassociateStatusControlsCleanupSequenceForUnreadableAndOccupiedAddress() = runBlocking {
        suspend fun runWithPostStatus(postStatus: AssociationStatus): Triple<DeviceRemovalOutcome, List<String>, CameraDevice?> {
            val events = mutableListOf<String>()
            val dao = FakeCameraDeviceDao()
            dao.insertDevice(CameraDevice(mac = CAMERA, deviceEnabled = true))
            var status = AssociationStatus.Current

            val coordinator = DeviceDisassociationCoordinator(
                deviceDao = dao,
                inspectAssociation = { _, _ -> status },
                hasBluetoothConnectPermission = { true },
                canObserve = { _, _ -> true },
                closeWifi = { events += "closeWifi:$it" },
                disassociate = { target, stopPresence ->
                    events += "disassociate:${target.address}/${target.associationId}/stop=$stopPresence"
                    status = postStatus
                    DisassociateResult.Success
                },
                startPresenceObservation = { _, _ -> events += "restorePresence" },
                retireAssociation = { address, id -> events += "retire:$address/$id" },
                disconnectDevice = { address -> events += "disconnect:$address" },
                requestShutdown = { address -> events += "shutdown:$address" },
            )

            val outcome = coordinator.remove(DisassociateTarget(CAMERA.lowercase(), ASSOC_OLD))
            return Triple(outcome, events, dao.findDevice(CAMERA))
        }

        // Unreadable after platform success: stops after disassociate; local DB/GATT/service untouched.
        val (unreadableOutcome, unreadableEvents, unreadableRow) = runWithPostStatus(AssociationStatus.Unreadable)
        val unreadableRejected = unreadableOutcome as? DeviceRemovalOutcome.Rejected
        assertNotNull("Expected Rejected for Unreadable, got $unreadableOutcome", unreadableRejected)
        assertEquals(DisassociateFailureReason.PlatformRejected, unreadableRejected!!.reason)
        assertEquals(
            listOf(
                "closeWifi:$CAMERA",
                "disassociate:$CAMERA/$ASSOC_OLD/stop=true",
            ),
            unreadableEvents,
        )
        assertNotNull(unreadableRow)

        // Address occupied by a replacement association: retires only the removed old association, preserves DB/GATT/service.
        val (replacedOutcome, replacedEvents, replacedRow) = runWithPostStatus(AssociationStatus.Replaced)
        assertEquals(DeviceRemovalOutcome.AssociationReplaced, replacedOutcome)
        assertEquals(
            listOf(
                "closeWifi:$CAMERA",
                "disassociate:$CAMERA/$ASSOC_OLD/stop=true",
                "retire:$CAMERA/$ASSOC_OLD",
            ),
            replacedEvents,
        )
        assertNotNull(replacedRow)

        // Address still occupied by target + another association: stops after disassociate, preserves DB/GATT/service.
        val (coexistingOutcome, coexistingEvents, coexistingRow) = runWithPostStatus(AssociationStatus.CurrentWithOther)
        val coexistingRejected = coexistingOutcome as? DeviceRemovalOutcome.Rejected
        assertNotNull("Expected Rejected for CurrentWithOther, got $coexistingOutcome", coexistingRejected)
        assertEquals(DisassociateFailureReason.PlatformRejected, coexistingRejected!!.reason)
        assertEquals(
            listOf(
                "closeWifi:$CAMERA",
                "disassociate:$CAMERA/$ASSOC_OLD/stop=true",
            ),
            coexistingEvents,
        )
        assertNotNull(coexistingRow)
    }

    @Test
    fun canObserveAssociationRequiresAppEnabledMatchingIdAndBondedState() {
        var appEnabled = true
        var associations = mapOf(CAMERA to ASSOC_OLD)
        var bondState = PairingBondState.Bonded
        val requests = DeviceConnectionRequests(
            devices = FakeCameraDeviceDao(),
            associations = { associations },
            bondState = { bondState },
            appEnabled = { appEnabled },
        )

        assertTrue(requests.canObserveAssociation(CAMERA.lowercase(), ASSOC_OLD))

        appEnabled = false
        assertFalse(requests.canObserveAssociation(CAMERA, ASSOC_OLD))
        appEnabled = true

        bondState = PairingBondState.Unbonded
        assertFalse(requests.canObserveAssociation(CAMERA, ASSOC_OLD))
        bondState = PairingBondState.Bonded

        associations = mapOf(CAMERA to ASSOC_NEW)
        assertFalse(requests.canObserveAssociation(CAMERA, ASSOC_OLD))
        assertTrue(requests.canObserveAssociation(CAMERA, ASSOC_NEW))
    }

    // -------------------------------------------------------------------------
    // Category 6: platform success but association still Current (#119)
    // -------------------------------------------------------------------------

    @Test
    fun postSuccessCurrentRestoresStoppedPresenceAndPreservesLocalState() = runBlocking {
        var capturedStopPresence: Boolean? = null
        val env = CoordinatorHarness(
            hasPermission = true,
            canObserve = true,
            deviceRow = CameraDevice(mac = CAMERA, deviceEnabled = true, pairingIntentOwner = "$ASSOC_OLD/1"),
            inspectImpl = { _, _ -> AssociationStatus.Current },
            disassociateImpl = { _, stopPresence ->
                capturedStopPresence = stopPresence
                DisassociateResult.Success
            },
        )

        val outcome = env.coordinator.remove(DisassociateTarget(CAMERA.lowercase(), ASSOC_OLD))

        assertEquals(true, capturedStopPresence)
        assertEquals(1, env.disassociateCalls)
        assertEquals(listOf(CAMERA), env.wifiClosed)
        assertEquals(
            DeviceRemovalOutcome.Rejected(
                stage = DisassociateStage.Disassociate,
                reason = DisassociateFailureReason.PlatformRejected,
                presenceRestored = true,
                message = "Association still present after removal (Current)",
            ),
            outcome,
        )
        assertEquals(listOf(CAMERA to ASSOC_OLD), env.presenceRestarts)
        assertNotNull("DB row must remain intact", env.dao.findDevice(CAMERA))
        assertTrue("waiters must not be retired", env.retired.isEmpty())
        assertTrue("GATT must not be disconnected", env.disconnected.isEmpty())
        assertTrue("service must not be shut down", env.shutdowns.isEmpty())
    }

    @Test
    fun postSuccessCurrentDoesNotRestorePresenceWhenPermissionMissing() = runBlocking {
        val env = CoordinatorHarness(
            hasPermission = false,
            canObserve = true,
            deviceRow = CameraDevice(mac = CAMERA, deviceEnabled = true),
            inspectImpl = { _, _ -> AssociationStatus.Current },
            disassociateImpl = { _, _ -> DisassociateResult.Success },
        )

        val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

        assertEquals(
            DeviceRemovalOutcome.Rejected(
                stage = DisassociateStage.Disassociate,
                reason = DisassociateFailureReason.PlatformRejected,
                presenceRestored = false,
                message = "Association still present after removal (Current)",
            ),
            outcome,
        )
        assertTrue(env.presenceRestarts.isEmpty())
        assertNotNull(env.dao.findDevice(CAMERA))
        assertTrue(env.retired.isEmpty())
        assertTrue(env.disconnected.isEmpty())
        assertTrue(env.shutdowns.isEmpty())
    }

    @Test
    fun postSuccessCurrentDoesNotRestorePresenceWhenDeviceRowMissingOrDisabled() = runBlocking {
        val cases = listOf<Pair<CameraDevice?, String>>(
            null to "missing DB row",
            CameraDevice(mac = CAMERA, deviceEnabled = false) to "device disabled",
        )
        for ((row, label) in cases) {
            val env = CoordinatorHarness(
                hasPermission = true,
                canObserve = true,
                deviceRow = row,
                inspectImpl = { _, _ -> AssociationStatus.Current },
                disassociateImpl = { _, _ -> DisassociateResult.Success },
            )

            val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

            assertEquals(
                "must not restore presence for case: $label",
                DeviceRemovalOutcome.Rejected(
                    stage = DisassociateStage.Disassociate,
                    reason = DisassociateFailureReason.PlatformRejected,
                    presenceRestored = false,
                    message = "Association still present after removal (Current)",
                ),
                outcome,
            )
            assertTrue("presenceRestarts must be empty for case: $label", env.presenceRestarts.isEmpty())
            if (row == null) {
                assertNull(env.dao.findDevice(CAMERA))
            } else {
                assertNotNull(env.dao.findDevice(CAMERA))
            }
            assertTrue(env.retired.isEmpty())
            assertTrue(env.disconnected.isEmpty())
            assertTrue(env.shutdowns.isEmpty())
        }
    }

    @Test
    fun postSuccessCurrentDoesNotRestorePresenceWhenPairingIntentOwnedByOtherAssociation() = runBlocking {
        val env = CoordinatorHarness(
            hasPermission = true,
            canObserve = true,
            deviceRow = CameraDevice(mac = CAMERA, deviceEnabled = true, pairingIntentOwner = "$ASSOC_NEW/1"),
            inspectImpl = { _, _ -> AssociationStatus.Current },
            disassociateImpl = { _, _ -> DisassociateResult.Success },
        )

        val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

        assertEquals(
            DeviceRemovalOutcome.Rejected(
                stage = DisassociateStage.Disassociate,
                reason = DisassociateFailureReason.PlatformRejected,
                presenceRestored = false,
                message = "Association still present after removal (Current)",
            ),
            outcome,
        )
        assertTrue(env.presenceRestarts.isEmpty())
        assertNotNull(env.dao.findDevice(CAMERA))
        assertTrue(env.retired.isEmpty())
        assertTrue(env.disconnected.isEmpty())
        assertTrue(env.shutdowns.isEmpty())
    }

    @Test
    fun postSuccessCurrentDoesNotRestorePresenceWhenCanObserveIsFalse() = runBlocking {
        val env = CoordinatorHarness(
            hasPermission = true,
            canObserve = false,
            deviceRow = CameraDevice(mac = CAMERA, deviceEnabled = true),
            inspectImpl = { _, _ -> AssociationStatus.Current },
            disassociateImpl = { _, _ -> DisassociateResult.Success },
        )

        val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

        assertEquals(
            DeviceRemovalOutcome.Rejected(
                stage = DisassociateStage.Disassociate,
                reason = DisassociateFailureReason.PlatformRejected,
                presenceRestored = false,
                message = "Association still present after removal (Current)",
            ),
            outcome,
        )
        assertTrue(env.presenceRestarts.isEmpty())
        assertNotNull(env.dao.findDevice(CAMERA))
        assertTrue(env.retired.isEmpty())
        assertTrue(env.disconnected.isEmpty())
        assertTrue(env.shutdowns.isEmpty())
    }

    @Test
    fun postSuccessCurrentDoesNotRestorePresenceWhenAssociationChangesDuringRestore() = runBlocking {
        for (changeAfter in listOf(3, 4)) {
            var inspectCalls = 0
            val env = CoordinatorHarness(
                hasPermission = true,
                canObserve = true,
                deviceRow = CameraDevice(mac = CAMERA, deviceEnabled = true),
                inspectImpl = { _, _ ->
                    inspectCalls++
                    if (inspectCalls <= changeAfter) AssociationStatus.Current else AssociationStatus.Missing
                },
                disassociateImpl = { _, _ -> DisassociateResult.Success },
            )

            val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

            assertEquals(
                "association change after inspect #$changeAfter must keep presenceRestored=false",
                DeviceRemovalOutcome.Rejected(
                    stage = DisassociateStage.Disassociate,
                    reason = DisassociateFailureReason.PlatformRejected,
                    presenceRestored = false,
                    message = "Association still present after removal (Current)",
                ),
                outcome,
            )
            assertTrue(env.presenceRestarts.isEmpty())
            assertNotNull(env.dao.findDevice(CAMERA))
            assertTrue(env.retired.isEmpty())
            assertTrue(env.disconnected.isEmpty())
            assertTrue(env.shutdowns.isEmpty())
        }
    }

    @Test
    fun postSuccessCurrentCatchesExceptionFromPresenceRestoreWithoutRestoring() = runBlocking {
        var startAttempts = 0
        val env = CoordinatorHarness(
            hasPermission = true,
            canObserve = true,
            deviceRow = CameraDevice(mac = CAMERA, deviceEnabled = true),
            inspectImpl = { _, _ -> AssociationStatus.Current },
            disassociateImpl = { _, _ -> DisassociateResult.Success },
            startPresenceImpl = { _, _ ->
                startAttempts++
                throw SecurityException("revoked mid-restore")
            },
        )

        val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

        assertEquals(
            DeviceRemovalOutcome.Rejected(
                stage = DisassociateStage.Disassociate,
                reason = DisassociateFailureReason.PlatformRejected,
                presenceRestored = false,
                message = "Association still present after removal (Current)",
            ),
            outcome,
        )
        assertEquals(1, startAttempts)
        assertTrue(env.presenceRestarts.isEmpty())
        assertNotNull(env.dao.findDevice(CAMERA))
        assertTrue(env.retired.isEmpty())
        assertTrue(env.disconnected.isEmpty())
        assertTrue(env.shutdowns.isEmpty())
    }

    @Test
    fun postSuccessMissingKeepsNormalRemovalWithoutRestore() = runBlocking {
        var status = AssociationStatus.Current
        var capturedStopPresence: Boolean? = null
        val env = CoordinatorHarness(
            inspectImpl = { _, _ -> status },
            disassociateImpl = { _, stopPresence ->
                capturedStopPresence = stopPresence
                status = AssociationStatus.Missing
                DisassociateResult.Success
            },
        )

        val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

        assertEquals(DeviceRemovalOutcome.Removed, outcome)
        assertEquals(true, capturedStopPresence)
        assertTrue(env.presenceRestarts.isEmpty())
        assertNull(env.dao.findDevice(CAMERA))
        assertEquals(listOf(CAMERA to ASSOC_OLD), env.retired)
        assertEquals(listOf(CAMERA), env.disconnected)
        assertEquals(listOf(CAMERA), env.shutdowns)
    }

    @Test
    fun postSuccessCurrentWithOtherDoesNotRestorePresenceEvenWhenStopRequested() = runBlocking {
        var status = AssociationStatus.Current
        var inspectCalls = 0
        var capturedStopPresence: Boolean? = null
        val env = CoordinatorHarness(
            inspectImpl = { _, _ ->
                inspectCalls++
                status
            },
            disassociateImpl = { _, stopPresence ->
                capturedStopPresence = stopPresence
                status = AssociationStatus.CurrentWithOther
                DisassociateResult.Success
            },
        )

        val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

        assertEquals(true, capturedStopPresence)
        assertEquals(
            DeviceRemovalOutcome.Rejected(
                stage = DisassociateStage.Disassociate,
                reason = DisassociateFailureReason.PlatformRejected,
                presenceRestored = false,
                message = "Association still present after removal (CurrentWithOther)",
            ),
            outcome,
        )
        assertEquals("CurrentWithOther must not attempt presence restoration", 3, inspectCalls)
        assertTrue(env.presenceRestarts.isEmpty())
        assertNotNull(env.dao.findDevice(CAMERA))
        assertTrue(env.retired.isEmpty())
        assertTrue(env.disconnected.isEmpty())
        assertTrue(env.shutdowns.isEmpty())
    }

    @Test
    fun postSuccessUnreadableDoesNotRestorePresence() = runBlocking {
        var status = AssociationStatus.Current
        var inspectCalls = 0
        var capturedStopPresence: Boolean? = null
        val env = CoordinatorHarness(
            inspectImpl = { _, _ ->
                inspectCalls++
                status
            },
            disassociateImpl = { _, stopPresence ->
                capturedStopPresence = stopPresence
                status = AssociationStatus.Unreadable
                DisassociateResult.Success
            },
        )

        val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

        assertEquals(true, capturedStopPresence)
        assertEquals(
            DeviceRemovalOutcome.Rejected(
                stage = DisassociateStage.Disassociate,
                reason = DisassociateFailureReason.PlatformRejected,
                presenceRestored = false,
                message = "Cannot verify association status after removal",
            ),
            outcome,
        )
        assertEquals("Unreadable must not attempt presence restoration", 3, inspectCalls)
        assertTrue(env.presenceRestarts.isEmpty())
        assertNotNull(env.dao.findDevice(CAMERA))
        assertTrue(env.retired.isEmpty())
        assertTrue(env.disconnected.isEmpty())
        assertTrue(env.shutdowns.isEmpty())
    }

    @Test
    fun postSuccessReplacedRetiresOnlyOldAssociationWithoutRestore() = runBlocking {
        var status = AssociationStatus.Current
        var inspectCalls = 0
        var capturedStopPresence: Boolean? = null
        val env = CoordinatorHarness(
            inspectImpl = { _, _ ->
                inspectCalls++
                status
            },
            disassociateImpl = { _, stopPresence ->
                capturedStopPresence = stopPresence
                status = AssociationStatus.Replaced
                DisassociateResult.Success
            },
        )

        val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

        assertEquals(true, capturedStopPresence)
        assertEquals(DeviceRemovalOutcome.AssociationReplaced, outcome)
        assertEquals("Replaced must not attempt presence restoration", 3, inspectCalls)
        assertTrue(env.presenceRestarts.isEmpty())
        assertNotNull(env.dao.findDevice(CAMERA))
        assertEquals(listOf(CAMERA to ASSOC_OLD), env.retired)
        assertTrue(env.disconnected.isEmpty())
        assertTrue(env.shutdowns.isEmpty())
    }

    @Test
    fun initialMissingThenReinspectionCurrentDoesNotRestorePresence() = runBlocking {
        var inspectCalls = 0
        val env = CoordinatorHarness(
            hasPermission = true,
            canObserve = true,
            deviceRow = CameraDevice(mac = CAMERA, deviceEnabled = true),
            inspectImpl = { _, _ ->
                inspectCalls++
                if (inspectCalls == 1) AssociationStatus.Missing else AssociationStatus.Current
            },
        )

        val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

        assertEquals(
            DeviceRemovalOutcome.Rejected(
                stage = DisassociateStage.Disassociate,
                reason = DisassociateFailureReason.PlatformRejected,
                presenceRestored = false,
                message = "Association still present after removal (Current)",
            ),
            outcome,
        )
        assertEquals(0, env.disassociateCalls)
        assertEquals("initial Missing must not attempt presence restoration", 2, inspectCalls)
        assertTrue(env.wifiClosed.isEmpty())
        assertTrue(env.presenceRestarts.isEmpty())
        assertNotNull(env.dao.findDevice(CAMERA))
        assertTrue(env.retired.isEmpty())
        assertTrue(env.disconnected.isEmpty())
        assertTrue(env.shutdowns.isEmpty())
    }

    @Test
    fun initialCurrentWithOtherThenReinspectionCurrentDoesNotRestorePresence() = runBlocking {
        var status = AssociationStatus.CurrentWithOther
        var inspectCalls = 0
        var capturedStopPresence: Boolean? = null
        val env = CoordinatorHarness(
            hasPermission = true,
            canObserve = true,
            deviceRow = CameraDevice(mac = CAMERA, deviceEnabled = true),
            inspectImpl = { _, _ ->
                inspectCalls++
                status
            },
            disassociateImpl = { _, stopPresence ->
                capturedStopPresence = stopPresence
                status = AssociationStatus.Current
                DisassociateResult.Success
            },
        )

        val outcome = env.coordinator.remove(DisassociateTarget(CAMERA, ASSOC_OLD))

        assertEquals(false, capturedStopPresence)
        assertEquals(
            DeviceRemovalOutcome.Rejected(
                stage = DisassociateStage.Disassociate,
                reason = DisassociateFailureReason.PlatformRejected,
                presenceRestored = false,
                message = "Association still present after removal (Current)",
            ),
            outcome,
        )
        assertEquals("stopPresence=false must not attempt presence restoration", 2, inspectCalls)
        assertTrue(env.wifiClosed.isEmpty())
        assertTrue(env.presenceRestarts.isEmpty())
        assertNotNull(env.dao.findDevice(CAMERA))
        assertTrue(env.retired.isEmpty())
        assertTrue(env.disconnected.isEmpty())
        assertTrue(env.shutdowns.isEmpty())
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun device(id: Int) = AssociatedDeviceCompat(
        id = id,
        address = CAMERA,
        name = "ILCE-7M4",
        device = null,
    )

    private class CoordinatorHarness(
        var hasPermission: Boolean = true,
        var canObserve: Boolean = true,
        deviceRow: CameraDevice? = CameraDevice(mac = CAMERA, deviceEnabled = true),
        private val inspectImpl: (String, Int) -> AssociationStatus = { _, _ -> AssociationStatus.Current },
        private val closeWifiImpl: suspend (String) -> Unit = {},
        private val disassociateImpl: (DisassociateTarget, Boolean) -> DisassociateResult =
            { _, _ -> DisassociateResult.Success },
        private val startPresenceImpl: (String, Int) -> Unit = { _, _ -> },
    ) {
        val dao = FakeCameraDeviceDao()
        val wifiClosed = mutableListOf<String>()
        val retired = mutableListOf<Pair<String, Int>>()
        val disconnected = mutableListOf<String>()
        val shutdowns = mutableListOf<String>()
        val presenceRestarts = mutableListOf<Pair<String, Int>>()
        var disassociateCalls = 0

        init {
            if (deviceRow != null) {
                runBlocking { dao.insertDevice(deviceRow) }
            }
        }

        val coordinator = DeviceDisassociationCoordinator(
            deviceDao = dao,
            inspectAssociation = inspectImpl,
            hasBluetoothConnectPermission = { hasPermission },
            canObserve = { _, _ -> canObserve },
            closeWifi = { address ->
                wifiClosed += address
                closeWifiImpl(address)
            },
            disassociate = { target, stopPresence ->
                disassociateCalls++
                disassociateImpl(target, stopPresence)
            },
            startPresenceObservation = { address, associationId ->
                startPresenceImpl(address, associationId)
                presenceRestarts += address to associationId
            },
            retireAssociation = { address, associationId ->
                retired += address to associationId
            },
            disconnectDevice = { address ->
                disconnected += address
            },
            requestShutdown = { address ->
                shutdowns += address
            },
        )
    }

    private class FakeDebugOverrides(
        private val associations: MutableList<VirtualAssociation>,
    ) : DebugOverrides {
        val disassociated = mutableListOf<String>()
        override val settingsGroup: (@Composable () -> Unit)? = null
        override fun createTransport(
            context: Context,
            bluetoothManager: BluetoothManager,
            real: () -> CameraBleTransport,
        ): CameraBleTransport = real()
        override fun initialize(context: Context, scope: CoroutineScope) = Unit
        override fun bindSession(orchestrator: CameraSessionOrchestrator) = Unit
        override fun virtualAssociations(): List<VirtualAssociation> = associations.toList()
        override fun isVirtual(mac: String): Boolean =
            associations.any { it.address.equals(mac, ignoreCase = true) }
        override fun isBonded(mac: String): Boolean = isVirtual(mac)
        override fun disassociateVirtual(mac: String): Boolean {
            disassociated += mac
            return associations.removeAll { it.address.equals(mac, ignoreCase = true) }
        }
    }
}

@Implements(CompanionDeviceManager::class)
class ControllableShadowCompanionDeviceManager {
    companion object {
        var stopPresenceError: RuntimeException? = null
        var disassociateByIdError: RuntimeException? = null
        var disassociateByAddressError: RuntimeException? = null
        val stoppedAddresses = mutableListOf<String>()
        val disassociatedIds = mutableListOf<Int>()
        val disassociatedAddresses = mutableListOf<String>()

        fun reset() {
            stopPresenceError = null
            disassociateByIdError = null
            disassociateByAddressError = null
            stoppedAddresses.clear()
            disassociatedIds.clear()
            disassociatedAddresses.clear()
        }
    }

    @Suppress("UNUSED_PARAMETER")
    @Implementation(minSdk = Build.VERSION_CODES.TIRAMISU)
    fun stopObservingDevicePresence(deviceAddress: String) {
        stoppedAddresses += deviceAddress
        stopPresenceError?.let { throw it }
    }

    @Implementation(minSdk = Build.VERSION_CODES.TIRAMISU)
    fun disassociate(associationId: Int) {
        disassociatedIds += associationId
        disassociateByIdError?.let { throw it }
    }

    @Implementation
    fun disassociate(deviceMacAddress: String) {
        disassociatedAddresses += deviceMacAddress
        disassociateByAddressError?.let { throw it }
    }
}
