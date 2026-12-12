package com.saschl.cameragps.ui.device

import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.saschl.cameragps.CameraGpsApplication
import com.saschl.cameragps.service.AssociatedDeviceCompat
import com.saschl.cameragps.service.DisassociateFailureReason
import com.saschl.cameragps.service.DisassociateStage
import com.saschl.cameragps.service.HostAppRig
import com.saschl.cameragps.service.coordinator.DeviceConnectionRequests
import com.saschl.cameragps.service.coordinator.DeviceRemovalOutcome
import com.saschl.cameragps.ui.pairing.PairingAssociation
import com.saschl.cameragps.ui.pairing.PairingBondState
import com.saschl.cameragps.ui.pairing.PairingRequestSource
import com.saschl.cameragps.ui.pairing.PendingPairingRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = CameraGpsApplication::class)
class DeviceRemovalFeedbackTest {

    private lateinit var rig: HostAppRig
    private var activityController: ActivityController<ComponentActivity>? = null

    @Before
    fun setUp() {
        rig = HostAppRig()
    }

    @After
    fun tearDown() {
        AutoCloseable { if (::rig.isInitialized) rig.close() }.use {
            activityController?.close()
            activityController = null
        }
    }

    private fun buildPairingRequests(
        systemAssociation: PairingAssociation?,
        current: () -> PendingPairingRequest?,
        publish: (PendingPairingRequest?) -> Unit,
    ): Pair<AssociationIdentity, DevicePairingRequests> {
        val identity = AssociationIdentity(
            idsIdentify = true,
            associationOf = { address ->
                systemAssociation?.takeIf { it.address.equals(address, ignoreCase = true) }
            },
        )
        val handoff = AssociatedPairingHandoff(
            requests = DeviceConnectionRequests(
                devices = FakeCameraDeviceDao(),
                associations = {
                    systemAssociation?.let { mapOf(it.address.uppercase() to it.associationId) }.orEmpty()
                },
                bondState = { PairingBondState.Bonded },
                appEnabled = { true },
            ),
            startObservation = { _, _ -> },
            refreshAssociations = {},
        )
        val requests = DevicePairingRequests(
            current = current,
            publish = publish,
            nextAttempt = { 2 },
            identity = identity,
            newAssociation = handoff,
            refreshAssociations = {},
        )
        return identity to requests
    }

    @Test
    fun rejectedOutcomePreservesUiStateRefreshesListAndSurfacesActionableFailure() {
        val device = AssociatedDeviceCompat(id = 42, address = CAMERA, name = "ILCE-7M4", device = null)
        var pending: PendingPairingRequest? = PendingPairingRequest(
            address = CAMERA,
            source = PairingRequestSource.DeviceConnect,
            attempt = 1,
            associationId = 42,
        )
        val (identity, pairingRequests) = buildPairingRequests(
            systemAssociation = PairingAssociation(CAMERA, 42),
            current = { pending },
            publish = { pending = it },
        )
        var pickedCleared = false
        var photoClosed = false
        var detailClosed = false
        var autoOpenDismissed = false
        var refreshed = 0
        var surfaced: RemovalFailure? = null

        applyRemovalOutcome(
            outcome = DeviceRemovalOutcome.Rejected(
                stage = DisassociateStage.Disassociate,
                reason = DisassociateFailureReason.PermissionMissing,
                presenceRestored = false,
                message = "missing permission",
            ),
            foundDevice = device,
            targetAssociation = identity.of(device),
            associationIdentity = identity,
            pairingRequests = pairingRequests,
            pickedCamera = device,
            clearPickedCamera = { pickedCleared = true },
            photoTransferAddress = CAMERA,
            closePhotoTransfer = { photoClosed = true },
            selectedDeviceAddress = CAMERA,
            selectedDevice = device,
            clearSelectedDevice = { detailClosed = true },
            markAutoOpenDismissed = { autoOpenDismissed = true },
            refreshAssociations = { refreshed++ },
            showFailure = { surfaced = it },
        )

        assertNotNull("Pending pairing request must remain intact when removal is rejected", pending)
        assertFalse("Picked camera must not be cleared on rejection", pickedCleared)
        assertFalse("Photo transfer route must stay open on rejection", photoClosed)
        assertFalse("Detail screen must not close as if removed", detailClosed)
        assertFalse("Auto-open dismissal must not flip on rejection", autoOpenDismissed)
        assertEquals("List must refresh to sync real platform state", 1, refreshed)
        assertEquals(
            RemovalFailure(device = device, reason = DisassociateFailureReason.PermissionMissing),
            surfaced,
        )
        assertEquals(
            RemovalFailurePrimaryAction.OpenAppSettings,
            primaryActionFor(surfaced!!.reason),
        )
        assertEquals(
            RemovalFailurePrimaryAction.Retry,
            primaryActionFor(DisassociateFailureReason.PlatformRejected),
        )
    }

    @Test
    fun replacedOutcomeKeepsNewAssociationPairingDetailAndPhotoTransferIntact() {
        val oldDevice = AssociatedDeviceCompat(id = 42, address = CAMERA, name = "ILCE-7M4", device = null)
        val newDevice = AssociatedDeviceCompat(id = 99, address = CAMERA, name = "ILCE-7M4", device = null)
        var pending: PendingPairingRequest? = PendingPairingRequest(
            address = CAMERA,
            source = PairingRequestSource.NewAssociation,
            attempt = 1,
            associationId = 99,
        )
        val (identity, pairingRequests) = buildPairingRequests(
            systemAssociation = PairingAssociation(CAMERA, 99),
            current = { pending },
            publish = { pending = it },
        )
        var pickedCleared = false
        var photoClosed = false
        var detailClosed = false
        var refreshed = 0
        var surfaced: RemovalFailure? = null

        applyRemovalOutcome(
            outcome = DeviceRemovalOutcome.AssociationReplaced,
            foundDevice = oldDevice,
            targetAssociation = identity.of(oldDevice),
            associationIdentity = identity,
            pairingRequests = pairingRequests,
            pickedCamera = newDevice,
            clearPickedCamera = { pickedCleared = true },
            photoTransferAddress = CAMERA,
            closePhotoTransfer = { photoClosed = true },
            selectedDeviceAddress = CAMERA,
            selectedDevice = newDevice,
            clearSelectedDevice = { detailClosed = true },
            markAutoOpenDismissed = { error("Must not mark autoOpenDismissed on replacement") },
            refreshAssociations = { refreshed++ },
            showFailure = { surfaced = it },
        )

        assertNotNull("New association's pending pairing must not be cancelled", pending)
        assertEquals(99, pending?.associationId)
        assertFalse("New association's pickedCamera must remain intact", pickedCleared)
        assertFalse("Photo transfer for replaced address must not be torn down", photoClosed)
        assertFalse("Detail screen for new association must not be closed", detailClosed)
        assertEquals(1, refreshed)
        assertNull("Replacement is not an error dialog", surfaced)
    }

    @Test
    fun removedOutcomeClearsRemovedAssociationUiStateAndRefreshes() {
        val device = AssociatedDeviceCompat(id = 42, address = CAMERA, name = "ILCE-7M4", device = null)
        var pending: PendingPairingRequest? = PendingPairingRequest(
            address = CAMERA,
            source = PairingRequestSource.DeviceConnect,
            attempt = 1,
            associationId = 42,
        )
        val (identity, pairingRequests) = buildPairingRequests(
            systemAssociation = null,
            current = { pending },
            publish = { pending = it },
        )
        var pickedCleared = false
        var photoClosed = false
        var detailClosed = false
        var autoOpenDismissed = false
        var refreshed = 0
        var surfaced: RemovalFailure? = null

        applyRemovalOutcome(
            outcome = DeviceRemovalOutcome.Removed,
            foundDevice = device,
            targetAssociation = identity.of(device),
            associationIdentity = identity,
            pairingRequests = pairingRequests,
            pickedCamera = device,
            clearPickedCamera = { pickedCleared = true },
            photoTransferAddress = CAMERA,
            closePhotoTransfer = { photoClosed = true },
            selectedDeviceAddress = CAMERA,
            selectedDevice = device,
            clearSelectedDevice = { detailClosed = true },
            markAutoOpenDismissed = { autoOpenDismissed = true },
            refreshAssociations = { refreshed++ },
            showFailure = { surfaced = it },
        )

        assertNull("Removed association's pending pairing must be cleared", pending)
        assertTrue(pickedCleared)
        assertTrue(photoClosed)
        assertTrue(detailClosed)
        assertTrue(autoOpenDismissed)
        assertEquals(1, refreshed)
        assertNull(surfaced)
    }

    @Test
    fun openRemovalAppSettingsLaunchesApplicationDetailsForThisPackage() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activityController = controller
        val activity = controller.get()

        assertTrue(openRemovalAppSettings(activity))
        val started = shadowOf(activity).nextStartedActivity
        assertNotNull(started)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, started.action)
        assertEquals("package:${activity.packageName}", started.dataString)
    }

    @Test
    fun removalFailureDialogComposesInsideGlassBackgroundForBothFailureReasons() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activityController = controller
        val activity = controller.get()

        for (reason in DisassociateFailureReason.entries) {
            activity.setContent {
                CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                    GlassBackground {
                        RemovalFailureDialog(
                            deviceName = "ILCE-7M4",
                            reason = reason,
                            onOpenAppSettings = {},
                            onRetry = {},
                            onDismiss = {},
                        )
                    }
                }
            }
            rig.settle()
        }
    }

    private companion object {
        const val CAMERA = "AA:BB:CC:DD:EE:01"
    }
}
