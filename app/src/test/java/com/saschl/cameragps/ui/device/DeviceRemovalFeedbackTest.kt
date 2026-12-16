package com.saschl.cameragps.ui.device

import android.Manifest
import android.companion.AssociatedDevice
import android.companion.AssociationInfo
import android.companion.CompanionDeviceManager
import android.net.MacAddress
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteController
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.saschl.cameragps.AppServices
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "w411dp-h891dp-xxhdpi",
    application = CameraGpsApplication::class,
    shadows = [InteractiveShadowCompanionDeviceManager::class],
)
class DeviceRemovalFeedbackTest {

    private lateinit var rig: HostAppRig
    private var activityController: ActivityController<ComponentActivity>? = null
    private val compose = createComposeRule()

    private val rigRule = object : ExternalResource() {
        override fun before() {
            InteractiveShadowCompanionDeviceManager.reset()
            rig = HostAppRig(withDatabase = true)
        }

        override fun after() {
            AutoCloseable {
                if (::rig.isInitialized) rig.close()
                InteractiveShadowCompanionDeviceManager.reset()
            }.use {
                activityController?.close()
                activityController = null
            }
        }
    }

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(rigRule).around(compose)

    @Before
    fun setUp() {
        rig.grant(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS,
        )
    }

    @After
    fun tearDown() {
        activityController?.close()
        activityController = null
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
    fun replacedOutcomeNotifiesOnceWithDeviceNameAfterExistingCleanupAndRefresh() {
        val device = AssociatedDeviceCompat(id = 42, address = CAMERA, name = CAMERA_NAME, device = null)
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
        val events = mutableListOf<String>()
        var surfaced: RemovalFailure? = null

        applyRemovalOutcome(
            outcome = DeviceRemovalOutcome.AssociationReplaced,
            foundDevice = device,
            targetAssociation = identity.of(device),
            associationIdentity = identity,
            pairingRequests = pairingRequests,
            pickedCamera = device,
            clearPickedCamera = { events += "picked" },
            photoTransferAddress = CAMERA,
            closePhotoTransfer = { events += "photo" },
            selectedDeviceAddress = CAMERA,
            selectedDevice = device,
            clearSelectedDevice = { events += "detail" },
            markAutoOpenDismissed = { error("Must not mark autoOpenDismissed on replacement") },
            refreshAssociations = { events += "refresh" },
            showFailure = { surfaced = it },
            onAssociationReplaced = { events += "notice:$it" },
        )

        assertNull("Replaced association's pending pairing must be cleared", pending)
        assertEquals(listOf("picked", "refresh", "notice:$CAMERA_NAME"), events)
        assertNull("Replacement is not an error dialog", surfaced)
    }

    @Test
    fun removedAndRejectedOutcomesDoNotNotifyAssociationReplaced() {
        val device = AssociatedDeviceCompat(id = 42, address = CAMERA, name = CAMERA_NAME, device = null)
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
        var notices = 0
        val onReplaced: (String) -> Unit = { notices++ }

        applyRemovalOutcome(
            outcome = DeviceRemovalOutcome.Removed,
            foundDevice = device,
            targetAssociation = identity.of(device),
            associationIdentity = identity,
            pairingRequests = pairingRequests,
            pickedCamera = null,
            clearPickedCamera = {},
            photoTransferAddress = null,
            closePhotoTransfer = {},
            selectedDeviceAddress = null,
            selectedDevice = null,
            clearSelectedDevice = {},
            markAutoOpenDismissed = {},
            refreshAssociations = {},
            showFailure = {},
            onAssociationReplaced = onReplaced,
        )
        applyRemovalOutcome(
            outcome = DeviceRemovalOutcome.Rejected(
                stage = DisassociateStage.Disassociate,
                reason = DisassociateFailureReason.PlatformRejected,
                presenceRestored = false,
                message = "still present",
            ),
            foundDevice = device,
            targetAssociation = identity.of(device),
            associationIdentity = identity,
            pairingRequests = pairingRequests,
            pickedCamera = null,
            clearPickedCamera = {},
            photoTransferAddress = null,
            closePhotoTransfer = {},
            selectedDeviceAddress = null,
            selectedDevice = null,
            clearSelectedDevice = {},
            markAutoOpenDismissed = {},
            refreshAssociations = {},
            showFailure = {},
            onAssociationReplaced = onReplaced,
        )

        assertEquals("Only AssociationReplaced may notify", 0, notices)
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
    fun removalFailureDialogComposesInsideGlassBackgroundAndDispatchesPrimaryAndDismissClicks() {
        var openSettingsClicks = 0
        var retryClicks = 0
        var dismissClicks = 0
        var currentReason by mutableStateOf<DisassociateFailureReason?>(DisassociateFailureReason.PermissionMissing)

        compose.setContent {
            CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                GlassBackground {
                    currentReason?.let { reason ->
                        RemovalFailureDialog(
                            deviceName = CAMERA_NAME,
                            reason = reason,
                            onOpenAppSettings = { openSettingsClicks++ },
                            onRetry = { retryClicks++ },
                            onDismiss = { dismissClicks++ },
                        )
                    }
                }
            }
        }

        compose.onNodeWithText("Could not remove camera").assertIsDisplayed()
        compose.onNodeWithText("App settings").assertIsDisplayed().performClick()
        assertEquals(1, openSettingsClicks)
        assertEquals(0, retryClicks)
        assertEquals(0, dismissClicks)

        compose.onNodeWithText("Dismiss").assertIsDisplayed().performClick()
        assertEquals(1, dismissClicks)

        compose.runOnIdle { currentReason = DisassociateFailureReason.PlatformRejected }
        compose.waitForIdle()

        compose.onNodeWithText("Could not remove camera").assertIsDisplayed()
        compose.onNodeWithText("Try again").assertIsDisplayed().performClick()
        assertEquals(1, retryClicks)
        assertEquals(1, openSettingsClicks)
        assertEquals(1, dismissClicks)

        compose.onNodeWithText("Dismiss").assertIsDisplayed().performClick()
        assertEquals(2, dismissClicks)
    }

    @Test
    fun listEntryPlatformRejectionRetriesOriginalAssociationIdAndRemovesCameraOnSecondAttempt() {
        seedTwoCamerasWithFirstRemovalRejectedOnce()

        compose.setContent {
            CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                GlassBackground {
                    CameraDeviceManager()
                }
            }
        }
        compose.waitForIdle()

        // List shows both cameras (two cameras do not trigger single-camera auto-open).
        compose.onNodeWithText("My Cameras").assertIsDisplayed()
        compose.onNodeWithText(CAMERA_NAME).assertIsDisplayed()
        compose.onNodeWithText(OTHER_CAMERA_NAME).assertIsDisplayed()

        // Trigger removal from the list's ⓘ dialog.
        compose.onNodeWithContentDescription("Camera info: $CAMERA_NAME").performClick()
        compose.onNodeWithText("Remove camera").assertIsDisplayed().performClick()
        compose.onNodeWithText("Remove this camera?").assertIsDisplayed()
        compose.onNodeWithText("Remove").assertIsDisplayed().performClick()

        // First attempt is rejected by the platform -> visible failure dialog with Try again.
        awaitTextDisplayed("Could not remove camera")
        compose.onNodeWithText("Try again").assertIsDisplayed()
        assertEquals(listOf(ASSOC_TARGET), InteractiveShadowCompanionDeviceManager.disassociatedIds)
        assertNotNull(
            "DB row must be preserved after platform rejection",
            runBlocking { AppServices.from(rig.app).deviceDao.findDevice(CAMERA) },
        )

        // Click primary Retry action on the visible dialog.
        compose.onNodeWithText("Try again").performClick()

        // Second attempt succeeds -> dialog dismissed, same associationId retried, camera removed from list and DB.
        awaitTextAbsent("Could not remove camera")
        awaitTextAbsent(CAMERA_NAME)
        assertEquals(
            "Retry must target the original association ID",
            listOf(ASSOC_TARGET, ASSOC_TARGET),
            InteractiveShadowCompanionDeviceManager.disassociatedIds,
        )
        compose.onNodeWithText("My Cameras").assertIsDisplayed()
        compose.onNodeWithText(OTHER_CAMERA_NAME).assertIsDisplayed()
        assertNull(
            "DB row must be deleted after retry succeeds",
            runBlocking { AppServices.from(rig.app).deviceDao.findDevice(CAMERA) },
        )
        assertNotNull(
            "Other camera DB row must stay intact",
            runBlocking { AppServices.from(rig.app).deviceDao.findDevice(OTHER_CAMERA) },
        )
    }

    @Test
    fun detailEntryPlatformRejectionRetriesOriginalAssociationIdAndReturnsToListOnSecondAttempt() {
        seedTwoCamerasWithFirstRemovalRejectedOnce()

        compose.setContent {
            CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                GlassBackground {
                    CameraDeviceManager()
                }
            }
        }
        compose.waitForIdle()

        // Open target camera's detail page from the list.
        compose.onNodeWithText(CAMERA_NAME).assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Camera info").assertIsDisplayed()

        // Trigger removal from the detail page's top-bar ⓘ dialog.
        compose.onNodeWithContentDescription("Camera info").performClick()
        compose.onNodeWithText("Remove camera").assertIsDisplayed().performClick()
        compose.onNodeWithText("Remove this camera?").assertIsDisplayed()
        compose.onNodeWithText("Remove").assertIsDisplayed().performClick()

        // First attempt is rejected by the platform -> failure dialog shown while staying on detail page.
        awaitTextDisplayed("Could not remove camera")
        compose.onNodeWithText("Try again").assertIsDisplayed()
        assertEquals(listOf(ASSOC_TARGET), InteractiveShadowCompanionDeviceManager.disassociatedIds)
        assertNotNull(
            "DB row must be preserved after platform rejection from detail entry",
            runBlocking { AppServices.from(rig.app).deviceDao.findDevice(CAMERA) },
        )

        // Click primary Retry action on the visible dialog.
        compose.onNodeWithText("Try again").performClick()

        // Second attempt succeeds -> dialog dismissed, detail page closes back to list, target gone from list and DB.
        awaitTextAbsent("Could not remove camera")
        awaitTextDisplayed("My Cameras")
        awaitTextAbsent(CAMERA_NAME)
        assertEquals(
            "Retry from detail entry must target the original association ID",
            listOf(ASSOC_TARGET, ASSOC_TARGET),
            InteractiveShadowCompanionDeviceManager.disassociatedIds,
        )
        compose.onNodeWithText(OTHER_CAMERA_NAME).assertIsDisplayed()
        assertNull(
            "DB row must be deleted after retry from detail entry succeeds",
            runBlocking { AppServices.from(rig.app).deviceDao.findDevice(CAMERA) },
        )
        assertNotNull(
            "Other camera DB row must stay intact",
            runBlocking { AppServices.from(rig.app).deviceDao.findDevice(OTHER_CAMERA) },
        )
    }

    @Test
    fun detailEntryReplacementShowsVisibleNoticeAndReturnsToList() {
        seedTwoCamerasWithReplacementOnRemoval()

        compose.setContent {
            CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                GlassBackground {
                    CameraDeviceManager()
                }
            }
        }
        compose.waitForIdle()

        // Open target camera's detail page from the list.
        compose.onNodeWithText(CAMERA_NAME).assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Camera info").assertIsDisplayed()

        // Trigger removal from the detail page's top-bar ⓘ dialog.
        compose.onNodeWithContentDescription("Camera info").performClick()
        compose.onNodeWithText("Remove camera").assertIsDisplayed().performClick()
        compose.onNodeWithText("Remove this camera?").assertIsDisplayed()
        compose.onNodeWithText("Remove").assertIsDisplayed().performClick()

        // Replacement keeps the camera open on the detail page and shows the notice there.
        awaitTextDisplayed(replacementNoticeEnglish(CAMERA_NAME))
        compose.onNodeWithContentDescription("Camera info").assertIsDisplayed()
        compose.onAllNodesWithText("My Cameras").assertCountEquals(0)

        // Navigate back to the list and confirm both cameras remain listed and DB row is kept.
        compose.onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
        awaitTextDisplayed("My Cameras")
        compose.onNodeWithContentDescription("Camera info").assertDoesNotExist()
        compose.onNodeWithText(CAMERA_NAME).assertIsDisplayed()
        compose.onNodeWithText(OTHER_CAMERA_NAME).assertIsDisplayed()
        assertEquals(listOf(ASSOC_TARGET), InteractiveShadowCompanionDeviceManager.disassociatedIds)
        assertNotNull(
            "Replacement must preserve the camera record",
            runBlocking { AppServices.from(rig.app).deviceDao.findDevice(CAMERA) },
        )
    }

    @Test
    fun listEntryReplacementShowsVisibleNoticeAndKeepsReplacementListed() {
        seedTwoCamerasWithReplacementOnRemoval()

        compose.setContent {
            CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                GlassBackground {
                    CameraDeviceManager()
                }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("My Cameras").assertIsDisplayed()
        compose.onNodeWithContentDescription("Camera info: $CAMERA_NAME").performClick()
        compose.onNodeWithText("Remove camera").assertIsDisplayed().performClick()
        compose.onNodeWithText("Remove this camera?").assertIsDisplayed()
        compose.onNodeWithText("Remove").assertIsDisplayed().performClick()

        awaitTextDisplayed(replacementNoticeEnglish(CAMERA_NAME))
        compose.onNodeWithText("My Cameras").assertIsDisplayed()
        compose.onNodeWithText(CAMERA_NAME).assertIsDisplayed()
        compose.onNodeWithText(OTHER_CAMERA_NAME).assertIsDisplayed()
        assertEquals(listOf(ASSOC_TARGET), InteractiveShadowCompanionDeviceManager.disassociatedIds)
        assertNotNull(
            "Replacement must preserve the camera record",
            runBlocking { AppServices.from(rig.app).deviceDao.findDevice(CAMERA) },
        )
    }

    @Test
    @Config(shadows = [InteractiveShadowCompanionDeviceManager::class, SuspendableCloseWifiShadow::class])
    fun concurrentDifferentNameReplacementsBeforeRecompositionShowBothNotices() {
        SuspendableCloseWifiShadow.reset()
        try {
            seedTwoCamerasWithReplacementOnRemoval()
            InteractiveShadowCompanionDeviceManager.replacementsOnDisassociate[ASSOC_OTHER] =
                associationInfo(id = 100, address = OTHER_CAMERA, displayName = OTHER_CAMERA_NAME)

            val services = AppServices.from(rig.app)
            // Touch wifiRemote so AppServices.closeWifiIfStarted routes through WifiRemoteController.closeAndJoin.
            services.wifiRemote
            val closeFirstGate = CompletableDeferred<Unit>()
            SuspendableCloseWifiShadow.gatesByAddress[CAMERA] = closeFirstGate

            compose.setContent {
                CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                    GlassBackground {
                        CameraDeviceManager()
                    }
                }
            }
            compose.waitForIdle()

            // Start removing CAMERA; it suspends inside closeWifi(CAMERA).
            compose.onNodeWithContentDescription("Camera info: $CAMERA_NAME").performClick()
            compose.onNodeWithText("Remove camera").assertIsDisplayed().performClick()
            compose.onNodeWithText("Remove this camera?").assertIsDisplayed()
            compose.onNodeWithText("Remove").assertIsDisplayed().performClick()

            assertTrue(rig.await { CAMERA in SuspendableCloseWifiShadow.reachedAddresses })
            assertTrue(InteractiveShadowCompanionDeviceManager.disassociatedIds.isEmpty())

            // While CAMERA is suspended in closeWifi, open OTHER_CAMERA's confirmation dialog and grab its Remove node.
            compose.onNodeWithContentDescription("Camera info: $OTHER_CAMERA_NAME").performClick()
            compose.onNodeWithText("Remove camera").assertIsDisplayed().performClick()
            compose.onNodeWithText("Remove this camera?").assertIsDisplayed()
            val removeOtherNode = compose.onNodeWithText("Remove").assertIsDisplayed().fetchSemanticsNode()

            // On the main thread, without a frame, a recomposition or a scheduler drain in between, queue both
            // removals. The order of the two queue entries is what this test relies on:
            // 1. Resume CAMERA's closeWifi continuation. Its remainder is queued on the dispatcher that carried the
            //    suspended continuation, which under the Compose test rule is the test interceptor, not
            //    AndroidUiDispatcher.Main.
            // 2. Invoke OTHER_CAMERA's Remove OnClick action. Its removal coroutine is queued behind CAMERA's on
            //    the same dispatcher.
            compose.runOnUiThread {
                closeFirstGate.complete(Unit)
                removeOtherNode.config[SemanticsActions.OnClick].action?.invoke()
            }

            // waitForIdle drains the test scheduler and then idles the Recomposer. It does not promise exactly one
            // frame. What holds under the current scheduling: both queued removals run, in queue order, and each
            // writes its notice before the effect keyed on the notice list reads it, so one read sees both names.
            // Should scheduling ever recompose after each write instead, a single-slot state would also show both
            // notices and this test would pass without proving the fix.
            compose.waitForIdle()
            assertEquals(
                listOf(ASSOC_TARGET, ASSOC_OTHER),
                InteractiveShadowCompanionDeviceManager.disassociatedIds,
            )

            // Both notices must be shown in return order; on baseline, CAMERA_NAME was overwritten by OTHER_CAMERA_NAME.
            awaitTextDisplayed(replacementNoticeEnglish(CAMERA_NAME))
            compose.mainClock.advanceTimeBy(3_500L)
            compose.waitForIdle()
            awaitTextDisplayed(replacementNoticeEnglish(OTHER_CAMERA_NAME))
            compose.mainClock.advanceTimeBy(3_500L)
            compose.waitForIdle()
            compose.onAllNodesWithText(replacementNoticeEnglish(CAMERA_NAME)).assertCountEquals(0)
            compose.onAllNodesWithText(replacementNoticeEnglish(OTHER_CAMERA_NAME)).assertCountEquals(0)

            // An ordinary recomposition (opening and closing info dialog) must not replay either notice.
            compose.onNodeWithContentDescription("Camera info: $CAMERA_NAME").performClick()
            compose.onNodeWithContentDescription("Close").assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onAllNodesWithText(replacementNoticeEnglish(CAMERA_NAME)).assertCountEquals(0)
            compose.onAllNodesWithText(replacementNoticeEnglish(OTHER_CAMERA_NAME)).assertCountEquals(0)

            // A replacement after the earlier batch of notices was shown and dismissed must show only the new notice.
            // Without the consumed-count cleanup in CameraDeviceManager, the first batch would be shown again.
            InteractiveShadowCompanionDeviceManager.replacementsOnDisassociate[100] =
                associationInfo(id = 101, address = OTHER_CAMERA, displayName = OTHER_CAMERA_NAME)
            compose.onNodeWithContentDescription("Camera info: $OTHER_CAMERA_NAME").assertIsDisplayed().performClick()
            compose.onNodeWithText("Remove camera").assertIsDisplayed().performClick()
            compose.onNodeWithText("Remove this camera?").assertIsDisplayed()
            compose.onNodeWithText("Remove").assertIsDisplayed().performClick()
            compose.waitForIdle()
            assertEquals(
                "Cross-batch replacement must disassociate the earlier replacement association 100",
                listOf(ASSOC_TARGET, ASSOC_OTHER, 100),
                InteractiveShadowCompanionDeviceManager.disassociatedIds,
            )
            assertEquals(
                "Previous batch notice for $CAMERA_NAME must not replay on a subsequent replacement",
                0,
                compose.onAllNodesWithText(replacementNoticeEnglish(CAMERA_NAME)).fetchSemanticsNodes().size,
            )
            awaitTextDisplayed(replacementNoticeEnglish(OTHER_CAMERA_NAME))
        } finally {
            SuspendableCloseWifiShadow.reset()
        }
    }

    @Test
    @Config(shadows = [InteractiveShadowCompanionDeviceManager::class, SuspendableCloseWifiShadow::class])
    fun removalResumedByAFrameKeepsTheNoticeAppendedAfterIt() {
        SuspendableCloseWifiShadow.reset()
        var releaseOther by mutableStateOf(false)
        try {
            seedTwoCamerasWithReplacementOnRemoval()
            InteractiveShadowCompanionDeviceManager.replacementsOnDisassociate[ASSOC_OTHER] =
                associationInfo(id = 100, address = OTHER_CAMERA, displayName = OTHER_CAMERA_NAME)

            val services = AppServices.from(rig.app)
            // Touch wifiRemote so AppServices.closeWifiIfStarted routes through WifiRemoteController.closeAndJoin.
            services.wifiRemote
            val closeFirstGate = CompletableDeferred<Unit>()
            SuspendableCloseWifiShadow.gatesByAddress[OTHER_CAMERA] = closeFirstGate

            compose.setContent {
                CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                    GlassBackground {
                        // The gate opens from an effect, i.e. after a recomposition, not from the test thread: the
                        // notice list has been read by that recomposition when the gated removal resumes and appends.
                        if (releaseOther) {
                            DisposableEffect(Unit) {
                                closeFirstGate.complete(Unit)
                                onDispose { }
                            }
                        }
                        CameraDeviceManager()
                    }
                }
            }
            compose.waitForIdle()

            // Start removing OTHER_CAMERA; it suspends inside closeWifi(OTHER_CAMERA).
            compose.onNodeWithContentDescription("Camera info: $OTHER_CAMERA_NAME").performClick()
            compose.onNodeWithText("Remove camera").assertIsDisplayed().performClick()
            compose.onNodeWithText("Remove this camera?").assertIsDisplayed()
            compose.onNodeWithText("Remove").assertIsDisplayed().performClick()
            assertTrue(rig.await { OTHER_CAMERA in SuspendableCloseWifiShadow.reachedAddresses })
            assertTrue(InteractiveShadowCompanionDeviceManager.disassociatedIds.isEmpty())

            // Open CAMERA's confirmation dialog and grab its Remove node without removing yet.
            compose.onNodeWithContentDescription("Camera info: $CAMERA_NAME").performClick()
            compose.onNodeWithText("Remove camera").assertIsDisplayed().performClick()
            compose.onNodeWithText("Remove this camera?").assertIsDisplayed()
            val removeCameraNode = compose.onNodeWithText("Remove").assertIsDisplayed().fetchSemanticsNode()

            // On the main thread, without a frame in between: arm the gate release, then queue CAMERA's removal,
            // which is not gated and appends its notice at once. The recomposition caused by releaseOther is the
            // first one after that append: CameraDeviceManager composes with the one-entry notice list and only
            // then opens the gate, so the resumed removal appends its notice before the effect body runs. Under the
            // current scheduling the effect therefore holds a one-entry list while the state list has two entries.
            // Should scheduling ever run the effect body before the resumed removal, the second notice would land in
            // an emptied list and this test would pass without proving the prefix cleanup.
            compose.runOnUiThread {
                releaseOther = true
                removeCameraNode.config[SemanticsActions.OnClick].action?.invoke()
            }
            compose.waitForIdle()
            assertEquals(
                "Both removals must return, CAMERA before OTHER_CAMERA",
                listOf(ASSOC_TARGET, ASSOC_OTHER),
                InteractiveShadowCompanionDeviceManager.disassociatedIds,
            )

            // Both notices must be shown, in return order. With a whole-list clear() in CameraDeviceManager the
            // notice appended by the resumed removal is dropped together with the one the effect consumed.
            awaitTextDisplayed(replacementNoticeEnglish(CAMERA_NAME))
            compose.mainClock.advanceTimeBy(3_500L)
            compose.waitForIdle()
            awaitTextDisplayed(replacementNoticeEnglish(OTHER_CAMERA_NAME))
            compose.mainClock.advanceTimeBy(3_500L)
            compose.waitForIdle()
            compose.onAllNodesWithText(replacementNoticeEnglish(CAMERA_NAME)).assertCountEquals(0)
            compose.onAllNodesWithText(replacementNoticeEnglish(OTHER_CAMERA_NAME)).assertCountEquals(0)
        } finally {
            SuspendableCloseWifiShadow.reset()
        }
    }

    @Test
    @Config(shadows = [InteractiveShadowCompanionDeviceManager::class, SuspendableCloseWifiShadow::class])
    fun concurrentSameNameReplacementsDeduplicateToSingleNotice() {
        SuspendableCloseWifiShadow.reset()
        try {
            InteractiveShadowCompanionDeviceManager.associations.addAll(
                listOf(
                    associationInfo(id = ASSOC_TARGET, address = CAMERA, displayName = CAMERA_NAME),
                    associationInfo(id = ASSOC_OTHER, address = OTHER_CAMERA, displayName = CAMERA_NAME),
                ),
            )
            InteractiveShadowCompanionDeviceManager.replacementsOnDisassociate[ASSOC_TARGET] =
                associationInfo(id = ASSOC_REPLACEMENT, address = CAMERA, displayName = CAMERA_NAME)
            InteractiveShadowCompanionDeviceManager.replacementsOnDisassociate[ASSOC_OTHER] =
                associationInfo(id = 100, address = OTHER_CAMERA, displayName = CAMERA_NAME)
            runBlocking {
                val dao = AppServices.from(rig.app).deviceDao
                dao.insertDevice(CameraDevice(mac = CAMERA, deviceEnabled = true))
                dao.insertDevice(CameraDevice(mac = OTHER_CAMERA, deviceEnabled = true))
            }

            val services = AppServices.from(rig.app)
            services.wifiRemote
            val closeFirstGate = CompletableDeferred<Unit>()
            SuspendableCloseWifiShadow.gatesByAddress[CAMERA] = closeFirstGate

            compose.setContent {
                CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                    GlassBackground {
                        CameraDeviceManager()
                    }
                }
            }
            compose.waitForIdle()

            // Both rows share CAMERA_NAME; trigger removal on the first row via its unique content description.
            compose.onAllNodesWithContentDescription("Camera info: $CAMERA_NAME")[0].performClick()
            compose.onNodeWithText("Remove camera").assertIsDisplayed().performClick()
            compose.onNodeWithText("Remove this camera?").assertIsDisplayed()
            compose.onNodeWithText("Remove").assertIsDisplayed().performClick()

            assertTrue(rig.await { CAMERA in SuspendableCloseWifiShadow.reachedAddresses })
            assertTrue(InteractiveShadowCompanionDeviceManager.disassociatedIds.isEmpty())

            compose.onAllNodesWithContentDescription("Camera info: $CAMERA_NAME")[1].performClick()
            compose.onNodeWithText("Remove camera").assertIsDisplayed().performClick()
            compose.onNodeWithText("Remove this camera?").assertIsDisplayed()
            val removeSecondNode = compose.onNodeWithText("Remove").assertIsDisplayed().fetchSemanticsNode()

            compose.runOnUiThread {
                closeFirstGate.complete(Unit)
                removeSecondNode.config[SemanticsActions.OnClick].action?.invoke()
            }
            compose.waitForIdle()
            assertEquals(
                listOf(ASSOC_TARGET, ASSOC_OTHER),
                InteractiveShadowCompanionDeviceManager.disassociatedIds,
            )

            // Same-name notices must be deduplicated by SnackbarQueue.enqueue and shown only once.
            awaitTextDisplayed(replacementNoticeEnglish(CAMERA_NAME))
            compose.mainClock.advanceTimeBy(3_500L)
            compose.waitForIdle()
            compose.onAllNodesWithText(replacementNoticeEnglish(CAMERA_NAME)).assertCountEquals(0)
        } finally {
            SuspendableCloseWifiShadow.reset()
        }
    }

    @Test
    @Config(shadows = [InteractiveShadowCompanionDeviceManager::class, SuspendableCloseWifiShadow::class])
    fun sameNameReplacementBeforeConsumptionIsComposedDoesNotReplayLater() {
        SuspendableCloseWifiShadow.reset()
        var releaseCamera by mutableStateOf(false)
        try {
            InteractiveShadowCompanionDeviceManager.associations.addAll(
                listOf(
                    associationInfo(id = ASSOC_TARGET, address = CAMERA, displayName = CAMERA_NAME),
                    associationInfo(id = ASSOC_OTHER, address = OTHER_CAMERA, displayName = CAMERA_NAME),
                ),
            )
            InteractiveShadowCompanionDeviceManager.replacementsOnDisassociate[ASSOC_TARGET] =
                associationInfo(id = ASSOC_REPLACEMENT, address = CAMERA, displayName = CAMERA_NAME)
            InteractiveShadowCompanionDeviceManager.replacementsOnDisassociate[ASSOC_OTHER] =
                associationInfo(id = 100, address = OTHER_CAMERA, displayName = OTHER_CAMERA_NAME)
            runBlocking {
                val dao = AppServices.from(rig.app).deviceDao
                dao.insertDevice(CameraDevice(mac = CAMERA, deviceEnabled = true))
                dao.insertDevice(CameraDevice(mac = OTHER_CAMERA, deviceEnabled = true))
            }

            val services = AppServices.from(rig.app)
            // Touch wifiRemote so AppServices.closeWifiIfStarted routes through WifiRemoteController.closeAndJoin.
            services.wifiRemote
            val closeFirstGate = CompletableDeferred<Unit>()
            SuspendableCloseWifiShadow.gatesByAddress[CAMERA] = closeFirstGate

            compose.setContent {
                CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                    GlassBackground {
                        CameraDeviceManager()
                        // The gate opens from a side effect: in the frame that composed the first notice, so the
                        // resumed removal appends the second one before the consumed, empty list is composed.
                        if (releaseCamera) {
                            SideEffect { closeFirstGate.complete(Unit) }
                        }
                    }
                }
            }
            compose.waitForIdle()

            // Start removing the first row; it suspends inside closeWifi(CAMERA).
            compose.onAllNodesWithContentDescription("Camera info: $CAMERA_NAME")[0].performClick()
            compose.onNodeWithText("Remove camera").assertIsDisplayed().performClick()
            compose.onNodeWithText("Remove this camera?").assertIsDisplayed()
            compose.onNodeWithText("Remove").assertIsDisplayed().performClick()
            assertTrue(rig.await { CAMERA in SuspendableCloseWifiShadow.reachedAddresses })
            assertTrue(InteractiveShadowCompanionDeviceManager.disassociatedIds.isEmpty())

            compose.onAllNodesWithContentDescription("Camera info: $CAMERA_NAME")[1].performClick()
            compose.onNodeWithText("Remove camera").assertIsDisplayed().performClick()
            compose.onNodeWithText("Remove this camera?").assertIsDisplayed()
            val removeSecondNode = compose.onNodeWithText("Remove").assertIsDisplayed().fetchSemanticsNode()

            // On the main thread, without a frame in between: arm the gate release, then remove the second row,
            // which is not gated and appends a notice with the same text as the first row's.
            compose.runOnUiThread {
                releaseCamera = true
                removeSecondNode.config[SemanticsActions.OnClick].action?.invoke()
            }
            compose.waitForIdle()
            assertEquals(
                "Both removals must return, the second row before the first",
                listOf(ASSOC_OTHER, ASSOC_TARGET),
                InteractiveShadowCompanionDeviceManager.disassociatedIds,
            )

            // One notice is shown: the second same-name one is enqueued while the first is up and is dropped by
            // SnackbarQueue.enqueue.
            awaitTextDisplayed(replacementNoticeEnglish(CAMERA_NAME))
            compose.mainClock.advanceTimeBy(3_500L)
            compose.waitForIdle()
            compose.onAllNodesWithText(replacementNoticeEnglish(CAMERA_NAME)).assertCountEquals(0)

            // A replacement with another name afterwards must show only its own notice. Without the batch counter
            // among the effect keys in CameraDeviceManager, the recomposition after the second append sees the same
            // notice list as the one the effect has just consumed, the effect does not run again, and that earlier
            // notice stays in the list until the next batch shows it again.
            InteractiveShadowCompanionDeviceManager.replacementsOnDisassociate[100] =
                associationInfo(id = 101, address = OTHER_CAMERA, displayName = OTHER_CAMERA_NAME)
            compose.onNodeWithContentDescription("Camera info: $OTHER_CAMERA_NAME").assertIsDisplayed().performClick()
            compose.onNodeWithText("Remove camera").assertIsDisplayed().performClick()
            compose.onNodeWithText("Remove this camera?").assertIsDisplayed()
            compose.onNodeWithText("Remove").assertIsDisplayed().performClick()
            compose.waitForIdle()
            assertEquals(
                "Cross-batch replacement must disassociate the earlier replacement association 100",
                listOf(ASSOC_OTHER, ASSOC_TARGET, 100),
                InteractiveShadowCompanionDeviceManager.disassociatedIds,
            )
            assertEquals(
                "Notice of an earlier batch must not replay on a subsequent replacement",
                0,
                compose.onAllNodesWithText(replacementNoticeEnglish(CAMERA_NAME)).fetchSemanticsNodes().size,
            )
            awaitTextDisplayed(replacementNoticeEnglish(OTHER_CAMERA_NAME))
        } finally {
            SuspendableCloseWifiShadow.reset()
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp-xxhdpi")
    fun listEntryReplacementShowsVisibleNoticeInSimplifiedChinese() {
        seedTwoCamerasWithReplacementOnRemoval()

        compose.setContent {
            CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                GlassBackground {
                    CameraDeviceManager()
                }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithContentDescription("相机信息：$CAMERA_NAME").performClick()
        compose.onNodeWithText("移除相机").assertIsDisplayed().performClick()
        compose.onNodeWithText("移除此相机？").assertIsDisplayed()
        compose.onNodeWithText("移除").assertIsDisplayed().performClick()

        awaitTextDisplayed(replacementNoticeChinese(CAMERA_NAME))
        assertEquals(listOf(ASSOC_TARGET), InteractiveShadowCompanionDeviceManager.disassociatedIds)
    }

    @Test
    fun removedOutcomeDoesNotShowReplacementNotice() {
        seedTwoCameras()

        compose.setContent {
            CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                GlassBackground {
                    CameraDeviceManager()
                }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Camera info: $CAMERA_NAME").performClick()
        compose.onNodeWithText("Remove camera").assertIsDisplayed().performClick()
        compose.onNodeWithText("Remove this camera?").assertIsDisplayed()
        compose.onNodeWithText("Remove").assertIsDisplayed().performClick()

        awaitTextAbsent(CAMERA_NAME)
        compose.waitForIdle()
        compose.onAllNodesWithText(replacementNoticeEnglish(CAMERA_NAME)).assertCountEquals(0)
        assertEquals(listOf(ASSOC_TARGET), InteractiveShadowCompanionDeviceManager.disassociatedIds)
    }

    @Test
    fun rejectedOutcomeShowsFailureDialogWithoutReplacementNotice() {
        seedTwoCameras()
        InteractiveShadowCompanionDeviceManager.failuresRemainingById[ASSOC_TARGET] = 1

        compose.setContent {
            CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                GlassBackground {
                    CameraDeviceManager()
                }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Camera info: $CAMERA_NAME").performClick()
        compose.onNodeWithText("Remove camera").assertIsDisplayed().performClick()
        compose.onNodeWithText("Remove this camera?").assertIsDisplayed()
        compose.onNodeWithText("Remove").assertIsDisplayed().performClick()

        awaitTextDisplayed("Could not remove camera")
        compose.onNodeWithText("Try again").assertIsDisplayed()
        compose.onAllNodesWithText(replacementNoticeEnglish(CAMERA_NAME)).assertCountEquals(0)
        assertEquals(listOf(ASSOC_TARGET), InteractiveShadowCompanionDeviceManager.disassociatedIds)
    }

    private fun seedTwoCameras() {
        InteractiveShadowCompanionDeviceManager.associations.addAll(
            listOf(
                associationInfo(id = ASSOC_TARGET, address = CAMERA, displayName = CAMERA_NAME),
                associationInfo(id = ASSOC_OTHER, address = OTHER_CAMERA, displayName = OTHER_CAMERA_NAME),
            ),
        )
        runBlocking {
            val dao = AppServices.from(rig.app).deviceDao
            dao.insertDevice(CameraDevice(mac = CAMERA, deviceEnabled = true))
            dao.insertDevice(CameraDevice(mac = OTHER_CAMERA, deviceEnabled = true))
        }
    }

    private fun seedTwoCamerasWithReplacementOnRemoval() {
        seedTwoCameras()
        InteractiveShadowCompanionDeviceManager.replacementsOnDisassociate[ASSOC_TARGET] =
            associationInfo(id = ASSOC_REPLACEMENT, address = CAMERA, displayName = CAMERA_NAME)
    }

    private fun seedTwoCamerasWithFirstRemovalRejectedOnce() {
        InteractiveShadowCompanionDeviceManager.associations.addAll(
            listOf(
                associationInfo(id = ASSOC_TARGET, address = CAMERA, displayName = CAMERA_NAME),
                associationInfo(id = ASSOC_OTHER, address = OTHER_CAMERA, displayName = OTHER_CAMERA_NAME),
            ),
        )
        InteractiveShadowCompanionDeviceManager.failuresRemainingById[ASSOC_TARGET] = 1
        runBlocking {
            val dao = AppServices.from(rig.app).deviceDao
            dao.insertDevice(CameraDevice(mac = CAMERA, deviceEnabled = true))
            dao.insertDevice(CameraDevice(mac = OTHER_CAMERA, deviceEnabled = true))
        }
    }

    private fun replacementNoticeEnglish(deviceName: String): String =
        "The association for “$deviceName” was replaced while removing it. The new association was kept."

    private fun replacementNoticeChinese(deviceName: String): String =
        "移除“$deviceName”时关联已被替换，新的关联已保留。"

    private fun awaitTextDisplayed(text: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            rig.settle()
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(text).assertIsDisplayed()
    }

    private fun awaitTextAbsent(text: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            rig.settle()
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText(text).assertDoesNotExist()
    }

    private fun associationInfo(id: Int, address: String, displayName: String): AssociationInfo {
        val constructor = AssociationInfo::class.java.getConstructor(
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            String::class.java,
            String::class.java,
            MacAddress::class.java,
            CharSequence::class.java,
            String::class.java,
            AssociatedDevice::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Long::class.javaPrimitiveType,
            Long::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        )
        return constructor.newInstance(
            id,
            0,
            rig.app.packageName,
            null,
            MacAddress.fromString(address),
            displayName,
            null,
            null,
            false,
            false,
            false,
            false,
            0L,
            -1L,
            0,
        )
    }

    private companion object {
        const val CAMERA = "AA:BB:CC:DD:EE:01"
        const val CAMERA_NAME = "ILCE-7M4"
        const val ASSOC_TARGET = 42

        const val OTHER_CAMERA = "AA:BB:CC:DD:EE:02"
        const val OTHER_CAMERA_NAME = "ILCE-7CR"
        const val ASSOC_OTHER = 77
        const val ASSOC_REPLACEMENT = 99
    }
}

@Implements(CompanionDeviceManager::class)
class InteractiveShadowCompanionDeviceManager {
    companion object {
        val associations = mutableListOf<AssociationInfo>()
        val failuresRemainingById = mutableMapOf<Int, Int>()
        val replacementsOnDisassociate = mutableMapOf<Int, AssociationInfo>()
        val disassociatedIds = mutableListOf<Int>()
        val stoppedAddresses = mutableListOf<String>()
        val startedAddresses = mutableListOf<String>()

        fun reset() {
            associations.clear()
            failuresRemainingById.clear()
            replacementsOnDisassociate.clear()
            disassociatedIds.clear()
            stoppedAddresses.clear()
            startedAddresses.clear()
        }
    }

    @Implementation(minSdk = Build.VERSION_CODES.TIRAMISU)
    fun getMyAssociations(): List<AssociationInfo> = associations.toList()

    @Implementation(minSdk = Build.VERSION_CODES.TIRAMISU)
    fun stopObservingDevicePresence(deviceAddress: String) {
        stoppedAddresses += deviceAddress
    }

    @Implementation(minSdk = Build.VERSION_CODES.TIRAMISU)
    fun startObservingDevicePresence(deviceAddress: String) {
        startedAddresses += deviceAddress
    }

    @Implementation(minSdk = Build.VERSION_CODES.TIRAMISU)
    fun disassociate(associationId: Int) {
        disassociatedIds += associationId
        val remaining = failuresRemainingById[associationId] ?: 0
        if (remaining > 0) {
            failuresRemainingById[associationId] = remaining - 1
            throw IllegalArgumentException("Simulated platform disassociate refusal for id=$associationId")
        }
        associations.removeAll { it.id == associationId }
        replacementsOnDisassociate[associationId]?.let { associations.add(it) }
    }
}

@Implements(WifiRemoteController::class)
class SuspendableCloseWifiShadow {
    companion object {
        val gatesByAddress = mutableMapOf<String, CompletableDeferred<Unit>>()
        val reachedAddresses = mutableSetOf<String>()

        fun reset() {
            gatesByAddress.clear()
            reachedAddresses.clear()
        }
    }

    @Implementation
    suspend fun closeAndJoin(identifier: String?) {
        val key = identifier?.uppercase()
        if (key != null) {
            val gate = gatesByAddress[key]
            if (gate != null) {
                reachedAddresses += key
                gate.await()
            }
        }
    }
}
