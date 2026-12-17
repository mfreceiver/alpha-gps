package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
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
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.GlassTokens
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
    @Config(qualifiers = "w640dp-h360dp")
    fun landscapeFailureCardDrawsUnclippedScrollbarAndReachesBottomActions() {
        verifyLandscapeFailureScrollbarAndActions()
    }

    @Test
    @Config(qualifiers = "w600dp-h240dp")
    fun shortLandscapeFailureCardDrawsUnclippedScrollbarAndReachesBottomActions() {
        verifyLandscapeFailureScrollbarAndActions()
    }

    private fun verifyLandscapeFailureScrollbarAndActions() {
        frame = WifiConnectionFrame.Failed(WifiRemoteFailure.InvalidAddress)
        var retried = 0
        var fallbackClicked = 0
        var sampleX = 0
        var verticalInsetPx = 0
        var minThumbPx = 0
        var expectedThumbColor = Color.Unspecified

        compose.setContent {
            CameraGpsTheme(darkTheme = false, glassRenderMode = GlassRenderMode.Solid) {
                val density = LocalDensity.current
                val cardBg = GlassTokens.of(GlassLevel.Modal, dark = false).solidFill
                    .compositeOver(AlphaTheme.colors.backdropBase)
                expectedThumbColor = AlphaTheme.colors.textSecondary.copy(alpha = 0.5f).compositeOver(cardBg)
                verticalInsetPx = with(density) { 20.dp.roundToPx() }
                minThumbPx = with(density) { 24.dp.roundToPx() }
                GlassBackground(contentIsBackdropSource = false) {
                    WifiConnectionOverlay(
                        frame = frame,
                        networkPermissionMessage = "Nearby devices permission is needed.",
                        onCancel = { cancelled++ },
                        onDismiss = { dismissed++ },
                        onAppSettings = { appSettingsOpened++ },
                        fallbackActionLabel = "Use Bluetooth shutter instead",
                        onFallbackAction = { fallbackClicked++ },
                        dismissLabel = "Return to camera page",
                        retryLabel = "Edit address and retry",
                        onRetry = { retried++ },
                        totalSteps = WifiConnectStep.entries.size,
                    )
                }
            }
        }
        compose.waitForIdle()

        val scrollNodeMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        val scrollNode = compose.onNode(scrollNodeMatcher).fetchSemanticsNode()
        val scrollRange = scrollNode.config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue("Expected failure card to overflow: max=${scrollRange.maxValue()}", scrollRange.maxValue() > 0f)

        val density = compose.density
        sampleX = with(density) { (scrollNode.size.width - 3.5.dp.toPx()).toInt() }
        fun thumbYs(): List<Int> {
            val pixels = compose.onNode(scrollNodeMatcher).captureToImage()
            val map = IntArray(pixels.width * pixels.height)
            pixels.readPixels(map)
            val ys = mutableListOf<Int>()
            for (y in 0 until pixels.height) {
                val c = Color(map[y * pixels.width + sampleX])
                val close = abs(c.red - expectedThumbColor.red) < 0.08f &&
                    abs(c.green - expectedThumbColor.green) < 0.08f &&
                    abs(c.blue - expectedThumbColor.blue) < 0.08f
                if (close) ys += y
            }
            return ys
        }

        val initialYs = thumbYs()
        assertTrue("Expected scrollbar thumb pixels on overflowing card (x=$sampleX)", initialYs.isNotEmpty())
        assertTrue(
            "Expected thumb top (${initialYs.first()}) >= verticalInset ($verticalInsetPx) so rounded corner does not clip it",
            initialYs.first() >= verticalInsetPx - 2,
        )
        assertTrue(
            "Expected unclipped thumb height (${initialYs.size}) >= minThumbPx ($minThumbPx)",
            initialYs.size >= minThumbPx - 2,
        )

        // Touch-scroll to the bottom-most actions and verify the thumb moves down without corner clipping.
        swipeToBottom(scrollNodeMatcher)

        val cardHeight = compose.onNode(scrollNodeMatcher).fetchSemanticsNode().size.height
        val scrolledYs = thumbYs()
        assertTrue("Expected scrollbar thumb pixels after scrolling", scrolledYs.isNotEmpty())
        assertTrue(
            "Expected thumb to move downward: before=${initialYs.first()} after=${scrolledYs.first()}",
            scrolledYs.first() > initialYs.first(),
        )
        assertTrue(
            "Expected thumb bottom (${scrolledYs.last()}) <= height-verticalInset (${cardHeight - verticalInsetPx})",
            scrolledYs.last() <= cardHeight - verticalInsetPx + 2,
        )

        val cardViewport = compose.onNode(scrollNodeMatcher)
        val retryButton = compose.onNodeWithText("Edit address and retry")
        val fallbackButton = compose.onNodeWithText("Use Bluetooth shutter instead")
        val dismissButton = compose.onNodeWithText("Return to camera page")

        assertFullyInViewport(retryButton, cardViewport)
        retryButton.performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, retried)
            assertEquals(0, fallbackClicked)
            assertEquals(0, dismissed)
        }

        assertFullyInViewport(fallbackButton, cardViewport)
        fallbackButton.performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, retried)
            assertEquals(1, fallbackClicked)
            assertEquals(0, dismissed)
        }

        // Tapping inside the card's horizontal padding must be consumed by the card viewport, not the backdrop scrim.
        cardViewport.performTouchInput {
            click(androidx.compose.ui.geometry.Offset(4f, centerY))
        }
        compose.runOnIdle {
            assertEquals(1, retried)
            assertEquals(1, fallbackClicked)
            assertEquals(0, dismissed)
        }

        assertFullyInViewport(dismissButton, cardViewport)
        dismissButton.performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, retried)
            assertEquals(1, fallbackClicked)
            assertEquals(1, dismissed)
        }
    }

    private fun swipeToBottom(scrollMatcher: SemanticsMatcher) {
        repeat(10) {
            val range = compose.onNode(scrollMatcher).fetchSemanticsNode()
                .config[SemanticsProperties.VerticalScrollAxisRange]
            if (range.value() >= range.maxValue() - 1f) return@repeat
            compose.onNode(scrollMatcher).performTouchInput {
                swipeUp(startY = bottom - (height * 0.15f), endY = top + (height * 0.15f))
            }
            compose.waitForIdle()
        }
        val finalRange = compose.onNode(scrollMatcher).fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue(
            "Expected scroll container to reach bottom: value=${finalRange.value()} max=${finalRange.maxValue()}",
            finalRange.value() >= finalRange.maxValue() - 1f,
        )
    }

    private fun assertFullyInViewport(target: SemanticsNodeInteraction, viewport: SemanticsNodeInteraction) {
        val container = viewport.fetchSemanticsNode().boundsInWindow
        val node = target.assertIsDisplayed().fetchSemanticsNode()
        val full = with(node.positionInWindow) { Rect(x, y, x + node.size.width, y + node.size.height) }
        assertTrue(
            "Expected $full to fit completely inside viewport $container",
            full.left >= container.left - 1f &&
                full.top >= container.top - 1f &&
                full.right <= container.right + 1f &&
                full.bottom <= container.bottom + 1f &&
                full.width > 0f &&
                full.height > 0f,
        )
        assertTrue(
            "Expected node not to be clipped by scroll viewport: clipped=${node.boundsInWindow} full=$full",
            node.boundsInWindow.height >= node.size.height - 1f,
        )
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

    // ---- Taps outside the card -------------------------------------------------------------------

    /** Six spots of the blank page around the card: the corners and the middle of both side margins. */
    private fun TouchInjectionScope.outsideTheCard(): List<Offset> = listOf(
        Offset(4f, 4f), Offset(width - 4f, 4f), Offset(4f, height - 4f), Offset(width - 4f, height - 4f),
        Offset(8f, height / 2f), Offset(width - 8f, height / 2f),
    )

    private fun returnArea(label: String) = SemanticsMatcher("return area \"$label\"") { node ->
        node.config.getOrNull(SemanticsActions.OnClick)?.label == label
    }

    @Test
    fun connectionCardsConsumeTapsOutsideTheCard() {
        // An attempt that still runs must survive a stray tap next to its card, and a card that
        // ended the attempt is the only one a tap outside may leave, and only that way.
        show(totalSteps = WifiConnectStep.entries.size)
        val running = listOf(
            WifiConnectionFrame.Progress(WifiConnectStep.PrepareCamera) to "Starting camera Wi-Fi",
            WifiConnectionFrame.Ready to "Connected",
            WifiConnectionFrame.Closing to "Disconnecting",
        )
        for ((card, title) in running) {
            compose.runOnIdle { frame = card }
            compose.mainClock.advanceTimeBy(20_000)
            compose.onNodeWithText(title).assertExists()
            // The card's own controls are the only click targets on the page, so there is nothing
            // next to the card a tap could hit.
            val targets = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
            assertEquals("$title: click targets", if (card is WifiConnectionFrame.Progress) 1 else 0, targets.size)
            compose.onNodeWithText("Tap outside the card to return.").assertDoesNotExist()
            compose.onRoot().performTouchInput { outsideTheCard().forEach { click(it) } }
            compose.runOnIdle {
                assertEquals("$title: cancelled", 0, cancelled)
                assertEquals("$title: dismissed", 0, dismissed)
                assertEquals("$title: app settings", 0, appSettingsOpened)
                assertEquals("$title: Wi-Fi settings", 0, wifiSettingsOpened)
            }
            compose.onNodeWithText(title).assertExists()
        }

        // A card without an action of its own says where the transparent area leads; one with a
        // settings action keeps that action and the same way back.
        val ended = listOf(
            Triple(WifiConnectionFrame.Unsupported, "Photo transfer unavailable", null),
            Triple(WifiConnectionFrame.Failed(WifiRemoteFailure.EntryInterrupted),
                "Connection interrupted. Return to this page and try again.", null),
            Triple(WifiConnectionFrame.Failed(WifiRemoteFailure.WifiDisabled), "Turn on phone Wi-Fi, then try again.",
                "Open Wi-Fi settings"),
        )
        for ((card, text, ownAction) in ended) {
            compose.runOnIdle { frame = card }
            compose.mainClock.advanceTimeBy(20_000)
            compose.onNodeWithText(text).assertExists()
            if (ownAction == null) compose.onNodeWithText("Tap outside the card to return.").assertExists()
            else compose.onNodeWithText(ownAction).assertIsEnabled()
            // The page around the card is the one declared way back, and it covers all of it.
            val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
            val area = compose.onNode(returnArea("Return")).fetchSemanticsNode().boundsInRoot
            assertFalse("$text: the return area is narrower than the page", area.left > root.left + 1f ||
                area.top > root.top + 1f || area.right < root.right - 1f || area.bottom < root.bottom - 1f)
            assertEquals("$text: click targets", 1 + if (ownAction == null) 0 else 1,
                compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().size)
            compose.runOnIdle {
                assertEquals(0, cancelled)
                assertEquals(0, appSettingsOpened)
                assertEquals(0, wifiSettingsOpened)
            }
            repeat(6) { index ->
                val before = dismissed
                compose.onRoot().performTouchInput { click(outsideTheCard()[index]) }
                compose.runOnIdle { assertEquals("$text: tap ${index} outside the card", before + 1, dismissed) }
            }
            compose.runOnIdle {
                assertEquals("$text: cancelled", 0, cancelled)
                assertEquals("$text: app settings", 0, appSettingsOpened)
                assertEquals("$text: Wi-Fi settings", 0, wifiSettingsOpened)
            }
        }
    }

    /** A controller that only ever publishes what the test writes into the registry. */
    private fun seeded(registry: CameraSessionRegistry) = WifiRemoteController(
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

    private fun showBrowsePage(
        registry: CameraSessionRegistry,
        onClose: () -> Unit,
        onConnect: () -> Unit = { error("Unexpected connect") },
    ) {
        val model = WifiRemoteViewModel("CAMERA", seeded(registry))
        compose.setContent {
            CameraGpsTheme {
                WifiRemoteScreen(
                    model,
                    onConnect = { onConnect() },
                    onWifiSettings = {},
                    onClose = onClose,
                    isExperimentalNoticeAcknowledged = { true },
                    onAcknowledgeExperimentalNotice = {},
                    onConnectAutomatically = onConnect,
                )
            }
        }
        compose.mainClock.advanceTimeBy(20_000)
    }

    @Test
    fun anInProgressCardLeavesNoPageControlForAnOutsideTapToHit() {
        val registry = CameraSessionRegistry().apply {
            upsert("CAMERA") {
                it.copy(wifiRemote = WifiRemoteState(phase = WifiRemotePhase.JoiningNetwork, purpose = WifiSessionPurpose.Browse))
            }
        }
        var left = 0
        showBrowsePage(registry, onClose = { left++ })
        compose.onNodeWithText("Connecting to the camera").assertExists()
        // The page gives itself to the card: none of its own controls is composed under it.
        compose.onNodeWithText("Connect automatically").assertDoesNotExist()
        compose.onNodeWithText("Disconnect").assertDoesNotExist()
        compose.onNode(hasClickAction()).assert(hasText("Cancel"))
        compose.onRoot().performTouchInput { outsideTheCard().forEach { click(it) } }
        compose.runOnIdle {
            assertEquals(0, left)
            assertEquals(WifiRemotePhase.JoiningNetwork, registry.get("CAMERA")?.wifiRemote?.phase)
        }
        compose.onNodeWithText("Connecting to the camera").assertExists()
    }

    @Test
    fun switchingToAnUnsupportedPurposeShowsExactlyOneActionableCard() {
        fun state(phase: WifiRemotePhase, purpose: WifiSessionPurpose, canTransferImages: Boolean = false,
            failure: WifiRemoteFailure? = null) =
            WifiRemoteState(phase = phase, purpose = purpose, failure = failure, canTransferImages = canTransferImages)
        val registry = CameraSessionRegistry().apply {
            upsert("CAMERA") {
                it.copy(wifiRemote = state(WifiRemotePhase.Failed, WifiSessionPurpose.Browse,
                    failure = WifiRemoteFailure.EntryInterrupted))
            }
        }
        var left = 0
        var connects = 0
        showBrowsePage(registry, onClose = { left++ }, onConnect = { connects++ })
        compose.onNodeWithText("Connection interrupted. Return to this page and try again.").assertExists()

        // The user switches: first the camera's other purpose runs, then a purpose this camera
        // does not have. Whatever was on the page before, the result is one card with one way out.
        compose.runOnIdle {
            registry.upsert("CAMERA") {
                it.copy(wifiRemote = state(WifiRemotePhase.Ready, WifiSessionPurpose.RemoteControl))
            }
        }
        compose.onAllNodes(hasText("Connection interrupted. Return to this page and try again.")).assertCountEquals(0)
        compose.runOnIdle {
            registry.upsert("CAMERA") {
                it.copy(wifiRemote = state(WifiRemotePhase.Ready, WifiSessionPurpose.Browse))
            }
        }
        compose.mainClock.advanceTimeBy(20_000)
        compose.onAllNodesWithText("Photo transfer unavailable").assertCountEquals(1)
        compose.onNodeWithText("This camera does not advertise supported photo browsing.").assertExists()
        compose.onAllNodes(hasText("Connection interrupted. Return to this page and try again.")).assertCountEquals(0)
        compose.onNodeWithText("Cancel").assertDoesNotExist()
        compose.onNodeWithText("Connect automatically").assertDoesNotExist()
        compose.onNodeWithText("Edit address and retry").assertDoesNotExist()
        compose.onNodeWithText("Tap outside the card to return.").assertExists()
        val wayOut = compose.onAllNodes(hasClickAction()).assertCountEquals(1).fetchSemanticsNodes().single()
        assertEquals("Return to camera page", wayOut.config.getOrNull(SemanticsActions.OnClick)?.label)
        compose.runOnIdle {
            assertEquals(0, left)
            assertEquals(0, connects)
        }
        compose.onRoot().performTouchInput { click(Offset(4f, 4f)) }
        compose.runOnIdle {
            assertEquals(1, left)
            assertEquals(0, connects)
        }
    }
}
