package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import com.sasch.cameragps.sharednew.remote.wifi.WifiAutomaticConnector
import com.sasch.cameragps.sharednew.remote.wifi.WifiCaptureStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteConnection
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteController
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteFailure
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.remote.wifi.WifiSessionPurpose
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WifiConnectionOverlayComposeTest {
    @get:Rule val compose = createComposeRule()

    private var frame: WifiConnectionFrame by mutableStateOf(WifiConnectionFrame.Progress(WifiConnectStep.JoinCamera))
    private var cancelled = 0
    private var dismissed = 0
    private var appSettingsOpened = 0
    private var wifiSettingsOpened = 0

    private fun show(totalSteps: Int = 3) {
        compose.setContent {
            CameraGpsTheme {
                GlassBackground {
                    WifiConnectionOverlay(
                        frame = frame,
                        networkPermissionMessage = "Nearby devices permission is needed.",
                        onCancel = { cancelled++ },
                        onDismiss = { dismissed++ },
                        onAppSettings = { appSettingsOpened++ },
                        onWifiSettings = { wifiSettingsOpened++ },
                        totalSteps = totalSteps,
                    )
                }
            }
        }
    }

    @Test
    fun permissionCardConsumesBlankTapsAndOnlyBackgroundDismisses() {
        frame = WifiConnectionFrame.Failed(WifiRemoteFailure.NetworkPermissionDenied)
        show()
        compose.onNodeWithText("Grant permission").performClick()
        compose.onRoot().performTouchInput { click(center - Offset(0f, height * 0.12f)) }
        compose.runOnIdle {
            assertEquals(1, appSettingsOpened)
            assertEquals(0, dismissed)
        }
        compose.onNode(SemanticsMatcher("Return action") { node ->
            node.config.getOrNull(SemanticsActions.OnClick)?.label == "Return"
        }).assertExists()
        compose.onRoot().performTouchInput { click(Offset(4f, 4f)) }
        compose.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test
    fun photoFailureWaitsForExplicitDismissal() {
        frame = WifiConnectionFrame.Failed(WifiRemoteFailure.EntryInterrupted)
        show(totalSteps = 4)
        compose.mainClock.advanceTimeBy(20_000)
        compose.onNodeWithText("Connection interrupted. Return to this page and try again.").assertExists()
        compose.runOnIdle { assertEquals(0, dismissed) }
    }

    @Test
    fun vpnFailureWaitsEvenWithoutASettingsActionAndAllowsBackgroundDismissal() {
        frame = WifiConnectionFrame.Failed(WifiRemoteFailure.NetworkBlockedByVpn)
        show()
        compose.mainClock.advanceTimeBy(20_000)
        compose.onNodeWithText("The phone’s VPN blocked access to the camera").assertExists()
        compose.onNodeWithText("Turn the VPN off, or let this app bypass it in the VPN app, then try again.")
            .assertExists()
        compose.onNodeWithText("Open VPN settings").assertDoesNotExist()
        compose.onNodeWithText("Tap outside the card to return.").assertExists()
        compose.runOnIdle { assertEquals(0, dismissed) }
        compose.onRoot().performTouchInput { click(Offset(4f, 4f)) }
        compose.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test
    fun browseVpnFailureShowsSettingsActionAndWaitsForTheUser() {
        val registry = CameraSessionRegistry().apply {
            upsert("CAMERA") {
                it.copy(wifiRemote = WifiRemoteState(
                    phase = WifiRemotePhase.Failed,
                    failure = WifiRemoteFailure.NetworkBlockedByVpn,
                    purpose = WifiSessionPurpose.Browse,
                ))
            }
        }
        val controller = WifiRemoteController(
            CoroutineScope(EmptyCoroutineContext), registry,
            connector = { _, _ -> error("Unexpected connection") },
            claimControls = {}, releaseControls = {},
            automaticConnector = object : WifiAutomaticConnector {
                override val phonePreconditions = null
                override suspend fun open(
                    identifier: String,
                    scope: CoroutineScope,
                    onPhase: (WifiRemotePhase) -> Unit,
                ) = error("Unexpected connection")
            },
        )
        val model = WifiRemoteViewModel("camera", controller)
        var vpnSettingsOpened = 0
        compose.setContent {
            CameraGpsTheme {
                WifiRemoteScreen(
                    model,
                    onConnect = { error("Unexpected start") },
                    onWifiSettings = {},
                    onClose = { dismissed++ },
                    isExperimentalNoticeAcknowledged = { true },
                    onAcknowledgeExperimentalNotice = {},
                    onVpnSettings = { vpnSettingsOpened++ },
                )
            }
        }
        compose.mainClock.advanceTimeBy(20_000)
        compose.onNodeWithText("The phone’s VPN blocked access to the camera").assertExists()
        compose.onNodeWithText("Turn the VPN off, or let this app bypass it in the VPN app, then try again.")
            .assertExists()
        compose.onNodeWithText("Tap outside the card to return.").assertExists()
        compose.onNodeWithText("Use Bluetooth shutter instead").assertDoesNotExist()
        compose.onNodeWithText("Return").assertDoesNotExist()
        compose.onNodeWithText("Open VPN settings").performClick()
        compose.runOnIdle {
            assertEquals(1, vpnSettingsOpened)
            assertEquals(0, dismissed)
        }
    }

    @Test
    fun remoteFailureDoesNotAppearInTheBrowseConnectionOverlay() {
        val registry = CameraSessionRegistry().apply {
            upsert("CAMERA") {
                it.copy(wifiRemote = WifiRemoteState(
                    phase = WifiRemotePhase.Failed,
                    failure = WifiRemoteFailure.NetworkPermissionDenied,
                    purpose = WifiSessionPurpose.RemoteControl,
                ))
            }
        }
        val controller = WifiRemoteController(
            CoroutineScope(EmptyCoroutineContext), registry,
            connector = { _, _ -> error("Unexpected connection") },
            claimControls = {}, releaseControls = {},
            automaticConnector = object : WifiAutomaticConnector {
                override val phonePreconditions = null
                override suspend fun open(
                    identifier: String,
                    scope: CoroutineScope,
                    onPhase: (WifiRemotePhase) -> Unit,
                ) = error("Unexpected connection")
            },
        )
        val model = WifiRemoteViewModel("camera", controller)
        compose.setContent {
            CameraGpsTheme {
                WifiRemoteScreen(
                    model,
                    onConnect = { error("Unexpected start") },
                    onWifiSettings = {},
                    onClose = {},
                    isExperimentalNoticeAcknowledged = { true },
                    onAcknowledgeExperimentalNotice = {},
                    onAppSettings = {},
                )
            }
        }
        compose.onNodeWithText("Grant permission").assertDoesNotExist()
        compose.onNodeWithText("Connect automatically").assertExists()
    }

    @Test
    fun freeingAnotherCamerasWifiLetsBrowseRetryOnlyOnTap() {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), registry,
            connector = { _, _ ->
                object : WifiRemoteConnection {
                    override val cameraName = "Other camera"
                    override val canCapture = false
                    override val hasLiveViewStream = false
                    override val images = emptyFlow<ImageBitmap>()
                    override val lost = flow<Unit> { awaitCancellation() }
                    override suspend fun capture() = WifiCaptureStatus.Rejected
                    override suspend fun close() = Unit
                }
            },
            claimControls = {}, releaseControls = {},
            automaticConnector = object : WifiAutomaticConnector {
                override val phonePreconditions = null
                override suspend fun open(
                    identifier: String,
                    scope: CoroutineScope,
                    onPhase: (WifiRemotePhase) -> Unit,
                ) = error("Unexpected connection")
            },
        )
        compose.runOnUiThread { controller.connect("other", "127.0.0.1") }
        var requests = 0
        val model = WifiRemoteViewModel("camera", controller)
        compose.setContent {
            CameraGpsTheme {
                WifiRemoteScreen(
                    model,
                    onConnect = {},
                    onWifiSettings = {},
                    onClose = {},
                    isExperimentalNoticeAcknowledged = { true },
                    onAcknowledgeExperimentalNotice = {},
                    onConnectAutomatically = { requests++ },
                    autoConnectOnEntry = true,
                )
            }
        }
        val connect = compose.onNodeWithText("Connect automatically")
        connect.assertIsNotEnabled()
        compose.runOnIdle { controller.disconnect("other") }
        connect.assertIsEnabled()
        compose.runOnIdle { assertEquals(0, requests) }
        connect.performClick()
        compose.runOnIdle { assertEquals(1, requests) }
    }

    @Test
    fun wifiDisabledOpensSettingsWithoutDismissing() {
        frame = WifiConnectionFrame.Failed(WifiRemoteFailure.WifiDisabled)
        show()
        compose.onNodeWithText("Open Wi-Fi settings").performClick()
        compose.runOnIdle {
            assertEquals(1, wifiSettingsOpened)
            assertEquals(0, dismissed)
        }
    }

    @Test
    fun progressCanBeCancelledAndReadyRemovesCancelSemantics() {
        show()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle {
            assertEquals(1, cancelled)
            frame = WifiConnectionFrame.Ready
        }
        compose.onNodeWithText("Opening live view…").assertExists()
        compose.onNodeWithText("Cancel").assertDoesNotExist()
        compose.onAllNodes(hasClickAction()).assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "w600dp-h240dp")
    fun shortLandscapeCanScrollToSettingsAction() {
        frame = WifiConnectionFrame.Failed(WifiRemoteFailure.NetworkPermissionDenied)
        show()
        compose.onNodeWithText("Grant permission").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, appSettingsOpened)
            assertEquals(0, dismissed)
        }
    }

    @Test
    fun remoteOverlayUsesCameraConnectionCopyInsteadOfPhotoCopy() {
        frame = WifiConnectionFrame.Progress(WifiConnectStep.ReadCatalog)
        show()
        compose.onNodeWithText("Connecting to the camera").assertExists()
        compose.onNodeWithText("Reading the photo list").assertDoesNotExist()
        compose.runOnIdle { frame = WifiConnectionFrame.Unsupported }
        compose.onNodeWithText("Photo transfer unavailable").assertDoesNotExist()
        compose.onNodeWithText("Wi-Fi live view").assertExists()
    }

    @Test
    fun photoTransferKeepsCatalogAndPhotoDayMessages() {
        frame = WifiConnectionFrame.Progress(WifiConnectStep.ReadCatalog)
        show(totalSteps = 4)
        compose.onNodeWithText("Reading the photo list").assertExists()
        compose.runOnIdle { frame = WifiConnectionFrame.Ready }
        compose.onNodeWithText("Opening the photo days…").assertExists()
    }

    @Test
    fun failedManualAttemptOffersEditAndRetryWithoutLeaving() {
        frame = WifiConnectionFrame.Failed(WifiRemoteFailure.InvalidAddress)
        var retried = 0
        compose.setContent {
            CameraGpsTheme {
                GlassBackground {
                    WifiConnectionOverlay(
                        frame = frame,
                        networkPermissionMessage = "Nearby devices permission is needed.",
                        onCancel = { cancelled++ },
                        onDismiss = { dismissed++ },
                        onAppSettings = { appSettingsOpened++ },
                        dismissLabel = "Return to camera page",
                        retryLabel = "Edit address and retry",
                        onRetry = { retried++ },
                        totalSteps = WifiConnectStep.entries.size,
                    )
                }
            }
        }
        // An action on the page makes the card wait, and the transparent area says where it goes.
        compose.mainClock.advanceTimeBy(20_000)
        compose.onNodeWithText("Edit address and retry").assertIsEnabled()
        compose.onNodeWithText("Tap outside the card to return.").assertExists()
        compose.onNode(SemanticsMatcher("Return action") { node ->
            node.config.getOrNull(SemanticsActions.OnClick)?.label == "Return to camera page"
        }).assertExists()
        compose.onNodeWithText("Return to camera page").assertDoesNotExist()
        compose.onNodeWithText("Edit address and retry").performClick()
        compose.runOnIdle {
            assertEquals(1, retried)
            assertEquals(0, dismissed)
            assertEquals(0, cancelled)
        }
        compose.onRoot().performTouchInput { click(Offset(4f, 4f)) }
        compose.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test
    fun failedCardsWithoutARetryKeepTheirOriginalReturn() {
        frame = WifiConnectionFrame.Failed(WifiRemoteFailure.EntryInterrupted)
        show(totalSteps = 4)
        compose.onNodeWithText("Edit address and retry").assertDoesNotExist()
        compose.onNode(SemanticsMatcher("Return action") { node ->
            node.config.getOrNull(SemanticsActions.OnClick)?.label == "Return"
        }).assertExists()
        compose.runOnIdle { frame = WifiConnectionFrame.Unsupported }
        compose.onNodeWithText("Edit address and retry").assertDoesNotExist()
        compose.onNodeWithText("Return").assertDoesNotExist()
    }
}
