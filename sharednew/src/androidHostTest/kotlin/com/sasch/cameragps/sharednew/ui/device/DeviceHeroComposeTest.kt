package com.sasch.cameragps.sharednew.ui.device

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.arrow_back_24px
import cameragps.sharednew.generated.resources.info_24px
import com.sasch.cameragps.sharednew.bluetooth.BleFailure
import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.location.PhoneLocationFix
import com.sasch.cameragps.sharednew.bluetooth.session.CameraAutoCorrectionControls
import com.sasch.cameragps.sharednew.bluetooth.session.CameraAutoCorrectionSetting
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSession
import com.sasch.cameragps.sharednew.bluetooth.status.CameraLiveStatus
import com.sasch.cameragps.sharednew.bluetooth.status.LocationDeliveryState
import com.sasch.cameragps.sharednew.bluetooth.status.GpsWriteStats
import com.sasch.cameragps.sharednew.bluetooth.status.TimeSyncOutcome
import com.sasch.cameragps.sharednew.bluetooth.status.TimeSyncStatus
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.glass.GlassIconButton
import com.sasch.cameragps.sharednew.ui.components.glass.GlassScrollingScaffold
import com.sasch.cameragps.sharednew.ui.components.glass.GlassTopBar
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.LightAlphaColors
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.compose.resources.painterResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w390dp-h844dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceHeroComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private val now = 1_000_000L
    private val session = CameraSession("AA:BB", BleSessionPhase.Transmitting)
    private val live = CameraLiveStatus(
        session.identifier,
        session.phase,
        timeSync = TimeSyncStatus(TimeSyncOutcome.Applied, now - 60_000),
        gps = GpsWriteStats(writtenCount = 12, lastWriteAtMillis = now - 2_000),
        delivery = LocationDeliveryState.Written,
        rssiDbm = -73,
        rssiAtMillis = now,
    )
    private var page by mutableStateOf(presentation())
    private var boxWidth by mutableStateOf(390.dp)
    private var boxHeight by mutableStateOf(290.dp)
    private var dark by mutableStateOf(false)
    private var photoEntry by mutableStateOf(PhotoTransferEntry.Idle)
    private val recoveryClicks = mutableListOf<DeviceRecoveryAction>()
    private var remoteClicks = 0

    private fun presentation(
        camera: CameraSession? = session,
        status: CameraLiveStatus = live,
        bond: DeviceBondSnapshot? = null,
        pending: PendingConnection = PendingConnection.None,
    ) = devicePagePresentation(camera, pending, status, PhoneLocationFix(4.0, now), now, bond)

    private fun render(scale: Float = 1f, glassRenderMode: GlassRenderMode = GlassRenderMode.Blur) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = scale)) {
                CameraGpsTheme(darkTheme = dark, glassRenderMode = glassRenderMode) {
                    GlassBackground(contentIsBackdropSource = false, modifier = Modifier.testTag("device_page")) {
                        val scroll = rememberScrollState()
                        GlassScrollingScaffold(
                            contentIsBackdropSource = false,
                            topBar = {
                                GlassTopBar(
                                    title = "Studio Alpha",
                                    navigationIcon = {
                                        GlassIconButton(painterResource(Res.drawable.arrow_back_24px), "Back", {})
                                    },
                                    actions = {
                                        GlassIconButton(painterResource(Res.drawable.info_24px), "Camera info", {})
                                    },
                                )
                            },
                        ) { padding ->
                            Box(Modifier.fillMaxSize()) {
                                DeviceHeroLayout(
                                    padding, scroll,
                                    status = { DeviceResultCard(page) { recoveryClicks += it } },
                                    camera = { CameraBody(page.state) },
                                    indicators = { DeviceIndicatorStrip(page, now) { recoveryClicks += it } },
                                    entries = {
                                        DeviceTaskEntries(photoEntry, page.connected, false, page.photoRole, {}, { remoteClicks++ })
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    /** Renders the page at an exact window size so split-screen boundaries stay deterministic. */
    private fun renderInBox(
        width: Dp,
        height: Dp,
        topInset: Dp,
        scale: Float = 1f,
        glassRenderMode: GlassRenderMode = GlassRenderMode.Blur,
    ) {
        boxWidth = width
        boxHeight = height
        renderInResizableBox(topInset, scale, glassRenderMode)
    }

    /** The same page in a window whose size can change while it is on screen. */
    private fun renderInResizableBox(
        topInset: Dp = 88.dp,
        scale: Float = 1f,
        glassRenderMode: GlassRenderMode = GlassRenderMode.Blur,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = scale)) {
                CameraGpsTheme(darkTheme = dark, glassRenderMode = glassRenderMode) {
                    GlassBackground(contentIsBackdropSource = false) {
                        Box(Modifier.size(boxWidth, boxHeight).testTag("device_page")) {
                            DeviceHeroLayout(
                                PaddingValues(top = topInset),
                                rememberScrollState(),
                                status = { DeviceResultCard(page) { recoveryClicks += it } },
                                camera = { CameraBody(page.state) },
                                indicators = { DeviceIndicatorStrip(page, now) { recoveryClicks += it } },
                                entries = {
                                    DeviceTaskEntries(photoEntry, page.connected, false, page.photoRole, {}, { remoteClicks++ })
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    private fun assertEntriesPinned() {
        val root = compose.onNodeWithTag("device_page").fetchSemanticsNode().boundsInRoot
        val photo = compose.onNodeWithText("Photo transfer").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val remote = compose.onNodeWithText("Remote shooting").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(photo.bottom < remote.top)
        // The text node centers inside the 52dp capsule. Include its lower padding and any inset.
        assertTrue("Remote shooting should be near the bottom: $remote in $root", root.bottom - remote.bottom < 65f)
    }

    @Test
    fun portraitShowsFullCameraAndKeepsBothTasksAtTheBottom() {
        render()
        // The connected title is only "Bluetooth connected"; the write receipt is a caption under it.
        compose.onNodeWithText("Bluetooth connected").assertIsDisplayed()
        compose.onNodeWithText("GPS written just now").assertIsDisplayed()
        compose.onNodeWithContentDescription("Phone location accuracy: ±4 m").assertIsDisplayed()
        compose.onNodeWithContentDescription("Confirmed writes this link: 12").assertIsDisplayed()
        val camera = compose.onNodeWithTag("camera_body").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val header = compose.onNodeWithText("Bluetooth connected").fetchSemanticsNode().boundsInRoot
        val receipt = compose.onNodeWithText("GPS written just now").fetchSemanticsNode().boundsInRoot
        assertTrue(receipt.top >= header.bottom && receipt.left == header.left)
        val indicators = compose.onNodeWithContentDescription("Phone location accuracy: ±4 m").fetchSemanticsNode().boundsInRoot
        assertTrue(header.bottom < camera.top && camera.bottom < indicators.top)
        assertEntriesPinned()
        compose.onAllNodesWithText("Browse and download photos from the camera").assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "en-w360dp-h720dp-port-mdpi")
    fun largeFontKeepsBothTasksAtTheBottomAndDropsTheCameraForConcurrentProblems() {
        page = presentation(
            camera = session.copy(locationDisabledByCamera = true),
            status = live.copy(
                timeSync = TimeSyncStatus(TimeSyncOutcome.Rejected, now),
                rssiDbm = -90,
                gps = live.gps.copy(failedCount = 1, lastFailureAtMillis = now),
                delivery = LocationDeliveryState.WriteFailed,
            ),
        )
        render(scale = 2f)
        assertEntriesPinned()
        compose.onNodeWithTag("camera_body").assertDoesNotExist()
        compose.onNodeWithText("The camera rejected the time correction").assertExists()
        compose.onNodeWithText("Weak Bluetooth signal. Move closer to the camera.").assertExists()
        export("portrait-large-text")
        compose.onNodeWithText("Fix steps").performScrollTo().assertIsDisplayed()
        assertEntriesPinned()
    }

    @Test
    @Config(qualifiers = "en-w844dp-h390dp-land-mdpi")
    fun landscapeKeepsTheCameraOnTheLeftAndTasksInTheRightColumn() {
        render()
        val camera = compose.onNodeWithTag("camera_body").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val status = compose.onNodeWithText("Bluetooth connected").assertIsDisplayed()
        val photo = compose.onNodeWithText("Photo transfer").assertIsDisplayed()
        assertTrue(camera.right < status.fetchSemanticsNode().boundsInRoot.left)
        assertTrue(camera.right < photo.fetchSemanticsNode().boundsInRoot.left)
        assertEntriesPinned()
        export("landscape")
        if (exportEnabled) {
            compose.runOnIdle { dark = true }
            export("landscape-dark")
        }
    }

    @Test
    @Config(qualifiers = "en-w780dp-h760dp-port-mdpi")
    fun nearSquareCapsTheContentWidth() {
        render()
        val root = compose.onNodeWithTag("device_page").fetchSemanticsNode().boundsInRoot
        val photo = compose.onNodeWithText("Photo transfer").fetchSemanticsNode().boundsInRoot
        assertTrue(photo.width <= 560f && photo.left > root.left)
        compose.onNodeWithTag("camera_body").assertIsDisplayed()
        assertEntriesPinned()
        export("near-square")
        if (exportEnabled) {
            compose.runOnIdle { dark = true }
            export("near-square-dark")
        }
    }

    @Test
    @Config(qualifiers = "en-w390dp-h180dp-land-mdpi")
    fun aVeryShortWindowDropsTheCameraAndScrollsToTheLastTask() {
        page = presentation(camera = null, bond = DeviceBondSnapshot.Unbonded)
        photoEntry = PhotoTransferEntry.NeedsConnect
        render(scale = 2f)
        compose.onNodeWithTag("camera_body").assertDoesNotExist()
        compose.onNodeWithText("Remote shooting").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
    fun chinesePortraitUsesTheLocalizedConfirmedResultAndTaskLabels() {
        render()
        compose.onNodeWithText("蓝牙已连接").assertIsDisplayed()
        compose.onNodeWithText("刚刚写入定位").assertIsDisplayed()
        compose.onNodeWithText("照片传输").assertIsDisplayed()
        compose.onNodeWithText("遥控拍摄").assertIsDisplayed()
        export("portrait-connected-zh")
    }

    @Test
    fun recreatedContentConsumesThePendingPhotoReadyEventOnce() {
        var mounted by mutableStateOf(true)
        var changingConfiguration = true
        var opened = 0
        val terminal = CompletableDeferred<DeviceConnectionOutcome>()
        val actions = PageActions(terminal)
        val model = connectionModel(actions)

        compose.setContent {
            CameraGpsTheme {
                GlassBackground(contentIsBackdropSource = false) {
                    if (mounted) {
                        DeviceDetailContent(
                            model,
                            session.identifier,
                            onWifiRemote = { opened++ },
                            keepPhotoWaitOnDispose = { changingConfiguration },
                        )
                    }
                }
            }
        }
        compose.onNodeWithText("Photo transfer").performClick()
        compose.runOnIdle {
            assertEquals(PhotoTransferEntry.ConnectingBluetooth, model.photoTransfer.value)
            mounted = false
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(PhotoTransferEntry.ConnectingBluetooth, model.photoTransfer.value)
            terminal.complete(DeviceConnectionOutcome.Connected)
        }
        compose.runOnIdle {
            assertEquals(0, opened)
            mounted = true
        }
        compose.runOnIdle {
            assertEquals(1, opened)
            assertEquals(1, actions.requests)
            changingConfiguration = false
            mounted = false
        }
        compose.runOnIdle { mounted = true }
        compose.runOnIdle {
            assertEquals(1, opened)
            assertEquals(PhotoTransferEntry.Idle, model.photoTransfer.value)
        }
    }

    @Test
    fun outOfRangePhotoReceiptStaysOffTheResultCard() {
        val terminal = CompletableDeferred<DeviceConnectionOutcome>()
        val controls = PageControls()
        val model = connectionModel(PageActions(terminal), controls)
        compose.setContent {
            CameraGpsTheme {
                GlassBackground(contentIsBackdropSource = false) {
                    DeviceDetailContent(model, session.identifier, onWifiRemote = { error("Opened on failure") })
                }
            }
        }
        compose.onNodeWithText("Photo transfer").performClick()
        compose.runOnIdle {
            controls.sessions.value = mapOf(session.identifier to session.copy(phase = BleSessionPhase.Connecting))
            controls.sessions.value = mapOf(session.identifier to session.copy(phase = BleSessionPhase.Error))
            terminal.complete(DeviceConnectionOutcome.Failed(BleFailureReason.OutOfRange))
        }
        // The card keeps its own words; the bar above the buttons carries the result.
        compose.onAllNodes(hasText("Bluetooth could not connect") and hasAnyAncestor(hasTestTag("device_status_card"))).assertCountEquals(0)
        compose.onAllNodesWithText("Camera is out of range").assertCountEquals(0)
        compose.onNodeWithText("Bluetooth could not connect").assertIsDisplayed()
        compose.runOnIdle { assertEquals(PhotoTransferEntry.Failed, model.photoTransfer.value) }
    }

    @Test
    fun outOfRangeManualConnectReceiptRendersFailureAndConnectAction() {
        val terminal = CompletableDeferred<DeviceConnectionOutcome>()
        val model = connectionModel(PageActions(terminal))
        compose.setContent {
            CameraGpsTheme {
                GlassBackground(contentIsBackdropSource = false) {
                    DeviceDetailContent(model, session.identifier)
                }
            }
        }
        compose.onNodeWithText("Connect").performClick()
        compose.onNodeWithText("Connecting Bluetooth…").assertIsDisplayed()
        compose.runOnIdle {
            terminal.complete(DeviceConnectionOutcome.Failed(BleFailureReason.OutOfRange))
        }
        compose.onNodeWithText("Camera is out of range").assertIsDisplayed()
        compose.onNodeWithText("Connect").assertIsDisplayed()
    }

    @Test
    fun cancelledManualConnectReceiptReturnsToDisconnected() {
        val terminal = CompletableDeferred<DeviceConnectionOutcome>()
        val model = connectionModel(PageActions(terminal))
        compose.setContent {
            CameraGpsTheme {
                GlassBackground(contentIsBackdropSource = false) {
                    DeviceDetailContent(model, session.identifier)
                }
            }
        }
        compose.onNodeWithText("Connect").performClick()
        compose.onNodeWithText("Connecting Bluetooth…").assertIsDisplayed()
        compose.runOnIdle { terminal.complete(DeviceConnectionOutcome.Cancelled) }
        compose.onNodeWithText("Bluetooth not connected").assertIsDisplayed()
        compose.onNodeWithText("Connect").assertIsDisplayed()
    }

    @Test
    fun cancelledPhotoReceiptShowsBluetoothFailure() {
        val terminal = CompletableDeferred<DeviceConnectionOutcome>()
        val model = connectionModel(PageActions(terminal))
        compose.setContent {
            CameraGpsTheme {
                GlassBackground(contentIsBackdropSource = false) {
                    DeviceDetailContent(model, session.identifier, onWifiRemote = { error("Opened on cancellation") })
                }
            }
        }
        compose.onNodeWithText("Photo transfer").performClick()
        compose.runOnIdle {
            assertEquals(PhotoTransferEntry.ConnectingBluetooth, model.photoTransfer.value)
            terminal.complete(DeviceConnectionOutcome.Cancelled)
        }
        compose.onAllNodes(hasText("Bluetooth could not connect") and hasAnyAncestor(hasTestTag("device_status_card"))).assertCountEquals(0)
        compose.onNodeWithText("Bluetooth not connected").assertIsDisplayed()
        compose.onNodeWithText("Bluetooth could not connect").assertIsDisplayed()
    }

    private fun connectionModel(actions: DeviceDetailServiceActions, controls: PageControls = PageControls()) =
        DeviceDetailViewModel(object : DeviceDetailDataSource {
            override suspend fun ensureDeviceExists(deviceId: String, deviceName: String?) = Unit
            override suspend fun isDeviceEnabled(deviceId: String) = true
            override suspend fun isAlwaysOnEnabled(deviceId: String) = false
            override suspend fun setDeviceEnabled(deviceId: String, enabled: Boolean) = Unit
            override suspend fun setAlwaysOnEnabled(deviceId: String, enabled: Boolean) = Unit
            override suspend fun getStoredDeviceName(deviceId: String): StoredDeviceName? = null
            override suspend fun setDeviceName(deviceId: String, name: String) = Unit
        }, actions, controls)

    private class PageControls : CameraAutoCorrectionControls {
        override val sessions = MutableStateFlow<Map<String, CameraSession>>(emptyMap())
        override fun refreshAutoCorrectionSettings(identifier: String) = Unit
        override fun setAutoCorrectionSetting(identifier: String, setting: CameraAutoCorrectionSetting, enabled: Boolean) = Unit
    }

    private class PageActions(private val terminal: CompletableDeferred<DeviceConnectionOutcome>) : DeviceDetailServiceActions {
        var requests = 0
        override suspend fun requestConnection(
            deviceAddress: String,
            action: DeviceConnectionAction,
            associationId: Int?,
            requestId: String,
        ): DeviceConnectionReceipt {
            requests++
            return DeviceConnectionReceipt.Accepted(requestId, DeviceConnectionAcceptance.NewAttempt, terminal)
        }
        override fun startAlwaysOn(deviceAddress: String) = Unit
        override fun requestShutdown(deviceAddress: String) = Unit
    }

    @Test
    fun aPhotoTapExplainsItselfInAPassingNotice() {
        val terminal = CompletableDeferred<DeviceConnectionOutcome>()
        val model = connectionModel(PageActions(terminal))
        compose.setContent {
            CameraGpsTheme {
                GlassBackground(contentIsBackdropSource = false) {
                    DeviceDetailContent(model, session.identifier, onWifiRemote = { error("Opened without a link") })
                }
            }
        }
        compose.onNodeWithText("Photo transfer").performClick()
        compose.onNodeWithText("Bluetooth connects first, then the transfer starts").assertIsDisplayed()
    }

    /** One open terminal per request, as the coordinator issues one receipt per attempt. */
    private class QueuedActions : DeviceDetailServiceActions {
        val terminals = ArrayDeque<CompletableDeferred<DeviceConnectionOutcome>>()
        override suspend fun requestConnection(
            deviceAddress: String,
            action: DeviceConnectionAction,
            associationId: Int?,
            requestId: String,
        ): DeviceConnectionReceipt {
            val terminal = CompletableDeferred<DeviceConnectionOutcome>()
            terminals.addLast(terminal)
            return DeviceConnectionReceipt.Accepted(requestId, DeviceConnectionAcceptance.NewAttempt, terminal)
        }
        override fun startAlwaysOn(deviceAddress: String) = Unit
        override fun requestShutdown(deviceAddress: String) = Unit
    }

    /** A camera that was switched off answers a tool tap with a refusal on the spot. */
    private class RefusingActions : DeviceDetailServiceActions {
        override suspend fun requestConnection(
            deviceAddress: String,
            action: DeviceConnectionAction,
            associationId: Int?,
            requestId: String,
        ): DeviceConnectionReceipt = DeviceConnectionReceipt.Rejected(requestId, DeviceConnectionRejection.NeedsConnect)

        override fun startAlwaysOn(deviceAddress: String) = Unit
        override fun requestShutdown(deviceAddress: String) = Unit
    }

    private val photoWaiting = "Bluetooth connects first, then the transfer starts"
    private val remoteWaiting = "Bluetooth connects first, then remote shooting opens"
    private val closeAction = hasContentDescription("Close this message") and hasClickAction()

    private fun showToolPage(model: DeviceDetailViewModel, dark: Boolean = false) {
        compose.setContent {
            CameraGpsTheme(darkTheme = dark) {
                GlassBackground(contentIsBackdropSource = false) {
                    DeviceDetailContent(
                        model,
                        session.identifier,
                        onWifiRemote = { error("Opened without a link") },
                        onRemoteControl = { model.requestPhotoTransfer(session.identifier, purpose = ToolPurpose.Remote) },
                    )
                }
            }
        }
    }

    /** Top edge of the notice bar in root pixels; a missing bar fails the test. */
    private fun noticeTop(): Float = compose.onNodeWithTag("glass_snackbar").fetchSemanticsNode().boundsInRoot.top

    /** The bar keeps one clear gap above the tool buttons, whether it waits or reports a result. */
    private fun assertNoticeSitsAGapAboveTheButtons() {
        val bar = compose.onNodeWithTag("glass_snackbar").fetchSemanticsNode().boundsInRoot
        val buttons = compose.onNodeWithTag("device_task_entries").fetchSemanticsNode().boundsInRoot
        val gap = with(compose.density) { (buttons.top - bar.bottom).toDp() }
        assertEquals(24f, gap.value, 1f)
    }

    @Test
    fun aWaitingToolTapKeepsItsNoticeAndItsCloseAboveTheButtons() {
        val actions = QueuedActions()
        val model = connectionModel(actions)
        showToolPage(model)
        compose.onNodeWithText("Photo transfer").performClick()

        compose.onNodeWithText(photoWaiting).assertIsDisplayed()
        compose.onNode(closeAction).assertIsDisplayed()
        // The bar clears the hint; it is not a Cancel for the link.
        compose.onAllNodes(hasText("Cancel") and hasClickAction()).assertCountEquals(0)
        compose.onAllNodesWithTag("device_cancel_waiting").assertCountEquals(0)
        assertNoticeSitsAGapAboveTheButtons()
        exportRoot("tool-notice-waiting")
        // It is a standing status: no timeout takes it down.
        compose.mainClock.advanceTimeBy(60_000)
        compose.onNodeWithText(photoWaiting).assertIsDisplayed()

        // The result takes the waiting words' place: same bar, same place, no ✕.
        compose.runOnIdle { actions.terminals.first().complete(DeviceConnectionOutcome.Failed(BleFailureReason.OutOfRange)) }
        compose.onNodeWithText("Bluetooth could not connect").assertIsDisplayed()
        compose.onAllNodesWithText(photoWaiting).assertCountEquals(0)
        compose.onAllNodes(closeAction).assertCountEquals(0)
        compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(1)
        assertNoticeSitsAGapAboveTheButtons()
        exportRoot("tool-notice-failed")
        compose.mainClock.advanceTimeBy(4_000)
        compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
    fun aChineseDarkPageKeepsTheSameGap() {
        val actions = QueuedActions()
        val model = connectionModel(actions)
        showToolPage(model, dark = true)
        compose.onNodeWithText("照片传输").performClick()

        compose.onNode(hasContentDescription("关闭提示") and hasClickAction()).assertIsDisplayed()
        compose.onAllNodes(hasText("取消") and hasClickAction()).assertCountEquals(0)
        compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(1)
        assertNoticeSitsAGapAboveTheButtons()
        exportRoot("tool-notice-waiting-zh-dark")
    }

    @Test
    fun tappingTheOtherToolWhileWaitingOnlyChangesTheWordsOfTheBar() {
        val actions = QueuedActions()
        val model = connectionModel(actions)
        showToolPage(model)
        compose.onNodeWithText("Photo transfer").performClick()
        compose.onNodeWithText(photoWaiting).assertIsDisplayed()
        val top = noticeTop()

        compose.onNodeWithText("Remote shooting").performClick()
        compose.onNodeWithText(remoteWaiting).assertIsDisplayed()
        compose.onAllNodesWithText(photoWaiting).assertCountEquals(0)
        compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(1)
        compose.onNode(closeAction).assertIsDisplayed()
        assertEquals(top, noticeTop(), 1f)
        assertEquals(2, actions.terminals.size)
    }

    @Test
    fun closingTheWaitingBarLeavesTheRequestRunning() {
        val actions = QueuedActions()
        val model = connectionModel(actions)
        showToolPage(model)
        compose.onNodeWithText("Photo transfer").performClick()
        compose.onNodeWithText(photoWaiting).assertIsDisplayed()

        compose.onNode(closeAction).performClick()
        compose.onAllNodesWithText(photoWaiting).assertCountEquals(0)
        compose.onAllNodes(closeAction).assertCountEquals(0)
        compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(0)
        compose.runOnIdle {
            // The ✕ clears the hint only: the same request is still out, the camera was not
            // switched off, and nothing else was asked of the link.
            assertEquals(PhotoTransferEntry.ConnectingBluetooth, model.photoTransfer.value)
            assertEquals(ToolPurpose.Photo, model.toolWaiting.value)
            assertEquals(1, actions.terminals.size)
        }
        // The bar does not come back for the same wait.
        compose.mainClock.advanceTimeBy(1_000)
        compose.onAllNodesWithText(photoWaiting).assertCountEquals(0)
        // The result of that request is still reported, in the same place.
        compose.runOnIdle { actions.terminals[0].complete(DeviceConnectionOutcome.Failed(BleFailureReason.OutOfRange)) }
        compose.onNodeWithText("Bluetooth could not connect").assertIsDisplayed()
        compose.onAllNodesWithText(photoWaiting).assertCountEquals(0)
        assertNoticeSitsAGapAboveTheButtons()
        compose.mainClock.advanceTimeBy(4_000)
        compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(0)
        compose.onNodeWithText("Photo transfer").assertIsEnabled()
    }

    @Test
    fun aRefusedToolTapNeverShowsTheWaitingWords() {
        val model = connectionModel(RefusingActions())
        showToolPage(model)
        repeat(3) {
            compose.onNodeWithText("Photo transfer").performClick()
            compose.onNodeWithText("Tap Connect first to turn this camera on").assertIsDisplayed()
            compose.onAllNodesWithText(photoWaiting).assertCountEquals(0)
            compose.onAllNodes(closeAction).assertCountEquals(0)
            compose.mainClock.advanceTimeBy(4_000)
            compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(0)
        }
    }

    @Test
    fun aToolFailureNeverLeavesAStandingHint() {
        page = presentation(camera = null)
        photoEntry = PhotoTransferEntry.Failed
        render()
        compose.onAllNodesWithText("Bluetooth could not connect").assertCountEquals(0)
        compose.runOnIdle { page = presentation() }
        compose.onAllNodesWithText("Bluetooth could not connect").assertCountEquals(0)
        assertEntriesPinned()
    }

    @Test
    fun linkFailureInstructionUsesSecondaryTextColor() {
        page = presentation(camera = null, status = live.copy(lastFailure = BleFailure(BleFailureReason.BluetoothOff)))
        render()

        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Turn Bluetooth on in the phone settings.", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(LightAlphaColors.textSecondary, layouts.single().layoutInput.style.color)
    }

    @Test
    fun tenStatesShowTheirResultAndRecovery() {
        render()
        val cases = listOf(
            Triple(presentation(), "Bluetooth connected", null),
            Triple(presentation(camera = session.copy(phase = BleSessionPhase.EnablingGps)), "Connecting Bluetooth…", "Cancel"),
            Triple(presentation(camera = null, status = live.copy(gps = live.gps.copy(lastWriteAtMillis = now - 480_000))),
                "Bluetooth not connected", "Connect"),
            Triple(presentation(camera = null, status = live.copy(lastFailure = BleFailure(BleFailureReason.BluetoothOff))),
                "Phone Bluetooth is off", "Connect"),
            Triple(presentation(camera = session.copy(locationDisabledByCamera = true)),
                "Camera reports location linking is off · Bluetooth connected", "Fix steps"),
            Triple(presentation(status = live.copy(rssiDbm = -90)), "Weak Bluetooth signal. Move closer to the camera.", null),
            Triple(presentation(camera = null, bond = DeviceBondSnapshot.Unbonded), "Bluetooth pairing required", "Connect"),
            Triple(presentation(pending = PendingConnection.Disconnecting), "Disconnecting Bluetooth…", null),
            Triple(
                presentation(status = live.copy(delivery = LocationDeliveryState.WriteFailed, gps = live.gps.copy(failedCount = 1, lastFailureAtMillis = now))),
                "GPS write failed",
                "Fix steps",
            ),
            Triple(presentation(camera = null, bond = DeviceBondSnapshot.Bonding), "Waiting for Bluetooth pairing…", null),
        )
        cases.forEach { (model, result, recovery) ->
            compose.runOnIdle {
                page = model
                photoEntry = if (model.state == DevicePageState.Disconnected) PhotoTransferEntry.NeedsConnect
                else PhotoTransferEntry.Idle
            }
            compose.onNodeWithText(result).assertIsDisplayed()
            recovery?.let { compose.onNodeWithText(it).assertIsDisplayed() }
            compose.onNodeWithTag("camera_body").assertIsDisplayed()
            if (model.state == DevicePageState.Disconnected) {
                compose.onNodeWithContentDescription("Previous confirmed write: 8 min ago").assertIsDisplayed()
            }
            if (exportEnabled) {
                for (darkTheme in listOf(false, true)) {
                    compose.runOnIdle { dark = darkTheme }
                    export("portrait-${model.state.name.lowercase()}-${if (darkTheme) "dark" else "light"}")
                }
                compose.runOnIdle { dark = false }
            }
        }
    }

    @Test
    fun aShortPortraitSplitKeepsASingleColumn() {
        renderInBox(360.dp, 500.dp, topInset = 88.dp)
        val card = compose.onNodeWithTag("device_status_card").fetchSemanticsNode().boundsInRoot
        val entries = compose.onNodeWithTag("device_task_entries").fetchSemanticsNode().boundsInRoot
        // A two-pane layout would squeeze both next to the artwork, around 172 dp.
        assertTrue("Cards should use the window width: $card", card.width > 300f)
        assertTrue("Tasks should use the window width: $entries", entries.width > 300f)
        compose.onAllNodesWithTag("camera_body").fetchSemanticsNodes().forEach { camera ->
            assertTrue("Camera should sit under the status card: ${camera.boundsInRoot} vs $card",
                camera.boundsInRoot.top >= card.bottom)
        }
        assertEntriesPinned()
        export("portrait-split-single-column")
    }

    @Test
    fun anIntermediateShortWindowScrollsTheWholePage() {
        page = presentation(camera = null)
        renderInBox(390.dp, 290.dp, topInset = 88.dp)
        val before = compose.onNodeWithTag("device_status_card").fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithText("Remote shooting").performScrollTo().assertIsDisplayed()
        val after = compose.onNodeWithTag("device_status_card").fetchSemanticsNode().boundsInRoot.top
        // A pinned footer leaves the status card in place; here the whole page scrolls it away.
        assertTrue("The whole page should scroll: $before -> $after", after < before - 20f)
        export("short-window-compact")
    }

    @Test
    fun theIndicatorStripShowsTheLiveCells() {
        page = presentation(status = live.copy(gps = live.gps.copy(lastWriteAtMillis = now - 60_000)))
        render()
        compose.onNodeWithTag("device_indicator_strip").assertIsDisplayed()
        compose.onNodeWithText("Confirmed writes this link", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("12", useUnmergedTree = true).assertExists()
    }

    @Test
    fun aConnectingCameraShowsCancelInTheResultCardAndNoEmptyStrip() {
        page = presentation(
            camera = session.copy(phase = BleSessionPhase.EnablingGps),
            status = live.copy(gps = live.gps.copy(lastWriteAtMillis = null)),
        )
        render()
        val card = layoutBounds(compose.onNodeWithTag("device_status_card").fetchSemanticsNode())
        val heading = layoutBounds(compose.onNodeWithText("Connecting Bluetooth…").assertIsDisplayed().fetchSemanticsNode())
        val cancel = compose.onNodeWithText("Cancel").assertIsDisplayed()
        val cancelBounds = layoutBounds(cancel.fetchSemanticsNode())
        // Before the first confirmed write the strip has no cell to show, so the action sits in the card.
        assertTrue("Cancel should be inside the status card: $cancelBounds vs $card",
            cancelBounds.left > card.left && cancelBounds.right <= card.right &&
                cancelBounds.top >= card.top && cancelBounds.bottom <= card.bottom)
        assertTrue("Cancel should be beside the result line: $cancelBounds vs $heading", cancelBounds.left >= heading.right)
        compose.onNodeWithTag("device_indicator_strip").assertDoesNotExist()
        cancel.performClick()
        assertEquals(listOf(DeviceRecoveryAction.Cancel), recoveryClicks)
        export("portrait-connecting-card-action")
    }

    @Test
    fun aRetainedWriteKeepsItsStripCellAndTheActionStaysInTheCard() {
        page = presentation(camera = session.copy(phase = BleSessionPhase.EnablingGps))
        render()
        // An earlier confirmed write is still worth showing while a new connection is set up.
        compose.onNodeWithContentDescription("Previous confirmed write", substring = true).assertIsDisplayed()
        val strip = layoutBounds(compose.onNodeWithTag("device_indicator_strip").fetchSemanticsNode())
        val cancel = layoutBounds(compose.onNodeWithText("Cancel").assertIsDisplayed().fetchSemanticsNode())
        compose.onAllNodesWithText("Cancel").assertCountEquals(1)
        assertTrue("Cancel belongs to the card above the strip: $cancel vs $strip", cancel.bottom <= strip.top)
    }

    @Test
    fun aDisconnectedCameraKeepsConnectInTheCardAboveThePreviousWriteCell() {
        page = presentation(camera = null, status = live.copy(gps = live.gps.copy(lastWriteAtMillis = now - 480_000)))
        render()
        val card = layoutBounds(compose.onNodeWithTag("device_status_card").fetchSemanticsNode())
        val connect = compose.onNodeWithText("Connect").assertIsDisplayed()
        val connectBounds = layoutBounds(connect.fetchSemanticsNode())
        assertTrue("Connect should be inside the status card: $connectBounds vs $card",
            connectBounds.left > card.left && connectBounds.right <= card.right && connectBounds.bottom <= card.bottom)
        // The earlier write is still reported, now in a strip that only holds the cell.
        compose.onNodeWithContentDescription("Previous confirmed write: 8 min ago").assertIsDisplayed()
        val strip = layoutBounds(compose.onNodeWithTag("device_indicator_strip").fetchSemanticsNode())
        assertTrue("The strip stays under the card: $strip vs $card", strip.top >= card.bottom)
        connect.performClick()
        assertEquals(listOf(DeviceRecoveryAction.Connect), recoveryClicks)
        export("portrait-disconnected-card-action")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
    fun chineseConnectingKeepsCancelInTheCardWithoutAnEmptyStrip() {
        page = presentation(
            camera = session.copy(phase = BleSessionPhase.EnablingGps),
            status = live.copy(gps = live.gps.copy(lastWriteAtMillis = null)),
        )
        render()
        val card = layoutBounds(compose.onNodeWithTag("device_status_card").fetchSemanticsNode())
        val heading = layoutBounds(compose.onNodeWithText("正在连接蓝牙…").assertIsDisplayed().fetchSemanticsNode())
        val cancel = compose.onNodeWithText("取消").assertIsDisplayed()
        val cancelBounds = layoutBounds(cancel.fetchSemanticsNode())
        assertTrue("取消应在结果句右端: $cancelBounds vs $heading", cancelBounds.left >= heading.right)
        assertTrue("取消应在状态卡内: $cancelBounds vs $card",
            cancelBounds.right <= card.right && cancelBounds.bottom <= card.bottom)
        compose.onNodeWithTag("device_indicator_strip").assertDoesNotExist()
        cancel.performClick()
        assertEquals(listOf(DeviceRecoveryAction.Cancel), recoveryClicks)
        export("zh-connecting-card-action")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
    fun chineseDisconnectedKeepsConnectLevelWithTheResultLine() {
        page = presentation(camera = null, status = live.copy(gps = live.gps.copy(lastWriteAtMillis = null)))
        render()
        val card = layoutBounds(compose.onNodeWithTag("device_status_card").fetchSemanticsNode())
        val heading = layoutBounds(compose.onNodeWithText("蓝牙未连接").assertIsDisplayed().fetchSemanticsNode())
        assertTrue("单行结果句应与图标槽齐平: $heading vs $card", abs(heading.center.y - card.center.y) < 3f)
        assertTrue("单行卡片应保持紧凑: $card", card.height <= 70f)
        compose.onNodeWithText("连接").assertIsDisplayed()
        compose.onNodeWithTag("device_indicator_strip").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
    fun chineseLargeTextMovesTheCardActionUnderTheResultLine() {
        page = presentation(camera = session.copy(phase = BleSessionPhase.EnablingGps))
        render(scale = 2f)
        val card = layoutBounds(compose.onNodeWithTag("device_status_card").fetchSemanticsNode())
        val heading = layoutBounds(compose.onNodeWithText("正在连接蓝牙…").fetchSemanticsNode())
        val cancel = layoutBounds(compose.onNodeWithText("取消").fetchSemanticsNode())
        assertTrue("取消应移到结果句下方: $cancel vs $heading", cancel.top >= heading.bottom)
        assertTrue("取消应贴近卡片右缘: $cancel vs $card", card.right - cancel.right < 40f)
    }

    @Test
    fun aSingleResultLineIsLevelWithTheIconSlot() {
        page = presentation(camera = null, status = live.copy(gps = live.gps.copy(lastWriteAtMillis = null)))
        render()
        val card = layoutBounds(compose.onNodeWithTag("device_status_card").fetchSemanticsNode())
        val heading = layoutBounds(compose.onNodeWithText("Bluetooth not connected").assertIsDisplayed().fetchSemanticsNode())
        assertTrue("The result line should be level with the icon slot: $heading vs $card",
            abs(heading.center.y - card.center.y) < 3f)
        // The 48 dp icon slot plus the card padding: a single line adds no height under itself.
        assertTrue("A one-line card should stay compact: $card", card.height <= 70f)
    }

    @Test
    fun largeTextMovesTheCardActionUnderTheResultLine() {
        page = presentation(camera = session.copy(phase = BleSessionPhase.EnablingGps))
        render(scale = 2f)
        val card = layoutBounds(compose.onNodeWithTag("device_status_card").fetchSemanticsNode())
        val heading = layoutBounds(compose.onNodeWithText("Connecting Bluetooth…").fetchSemanticsNode())
        val cancel = layoutBounds(compose.onNodeWithText("Cancel").fetchSemanticsNode())
        assertTrue("Cancel should drop under the result: $cancel vs $heading", cancel.top >= heading.bottom)
        assertTrue("Cancel should hug the trailing edge of the card: $cancel vs $card", card.right - cancel.right < 40f)
    }

    @Test
    fun aConnectedCameraKeepsItsRecoveryInTheIndicatorStrip() {
        page = presentation(camera = session.copy(locationDisabledByCamera = true))
        render()
        compose.onAllNodesWithText("Fix steps").assertCountEquals(1)
        val strip = layoutBounds(compose.onNodeWithTag("device_indicator_strip").fetchSemanticsNode())
        val fix = layoutBounds(compose.onNodeWithText("Fix steps").assertIsDisplayed().fetchSemanticsNode())
        assertTrue("Fix steps belongs to the strip while connected: $fix vs $strip",
            fix.left >= strip.left && fix.right <= strip.right + 0.5f && fix.bottom <= strip.bottom)
        // The strip spans the window, so the action sits at its trailing edge.
        assertTrue("The action should sit at the trailing edge: $fix vs $strip", strip.right - fix.right < 40f)
        compose.onNodeWithText("Fix steps").performClick()
        assertEquals(listOf<DeviceRecoveryAction>(DeviceRecoveryAction.Troubleshoot(GuideTopic.LocationLink)), recoveryClicks)
    }

    @Test
    fun expiredAndRecoveredLocationKeepPreviousReceiptSeparate() {
        page = presentation(status = live.copy(delivery = LocationDeliveryState.Expired))
        render()
        compose.onNodeWithText("Phone location expired").assertIsDisplayed()
        compose.onAllNodesWithText("GPS written just now").assertCountEquals(0)
        compose.onNodeWithText("Previous confirmed write · Just now").assertExists()
        compose.runOnIdle { page = presentation(status = live.copy(delivery = LocationDeliveryState.WaitingForWrite)) }
        compose.onNodeWithText("Waiting for camera to confirm location write").assertExists()
        compose.onAllNodesWithText("GPS written just now").assertCountEquals(0)
        compose.runOnIdle { page = presentation(status = live.copy(delivery = LocationDeliveryState.Written)) }
        compose.onNodeWithText("GPS written just now").assertExists()
    }

    @Test
    fun resultTitleIsOnlyLiveRegionWhenReceiptAgeChanges() {
        val liveRegion = SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)
        val inCard = hasAnyAncestor(hasTestTag("device_status_card"))
        fun announcedLines(): List<String> = compose.onAllNodes(liveRegion and inCard, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .map { node -> node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }.orEmpty() }

        page = presentation()
        render()
        compose.onNodeWithText("GPS written just now").assertIsDisplayed()
        // The title is the one announced line of the result; the receipt under it is not.
        assertEquals(listOf("Bluetooth connected"), announcedLines())

        // The receipt ages on the clock: the caption changes, the title does not, and no second
        // line of the card has become something a reader keeps hearing.
        compose.runOnIdle {
            page = presentation(status = live.copy(gps = live.gps.copy(lastWriteAtMillis = now - 180_000)))
        }
        compose.onNodeWithText("GPS written 3 min ago").assertIsDisplayed()
        compose.onAllNodesWithText("GPS written just now").assertCountEquals(0)
        assertEquals(listOf("Bluetooth connected"), announcedLines())
    }

    @Test
    fun compactWaitingHasProgressWithoutCameraAndFullLayoutHasOnlyOne() {
        page = presentation(camera = session.copy(phase = BleSessionPhase.EnablingGps))
        renderInResizableBox()
        // A waiting progress is in exactly one of two places: the result card's icon slot, or the
        // badge of a camera body that is on screen. Counted by what is on screen, not by the state.
        fun cardHeight() = layoutBounds(compose.onNodeWithTag("device_status_card").fetchSemanticsNode()).height
        fun entriesHeight() = layoutBounds(compose.onNodeWithTag("device_task_entries").fetchSemanticsNode()).height

        // A short window scrolls the whole page and never composes the camera body.
        compose.waitForIdle()
        compose.onAllNodesWithTag("camera_body").assertCountEquals(0)
        assertProgressCount(slot = 1, badge = 0)
        val cardWithSlotProgress = cardHeight()
        val taskEntries = entriesHeight()
        compose.onNodeWithText("Connecting Bluetooth…").assertIsDisplayed()
        export("compact-connecting-progress")

        // A little taller: a single column whose body would stay under the minimum, so still no body.
        compose.runOnIdle { boxHeight = 360.dp }
        compose.waitForIdle()
        compose.onAllNodesWithTag("camera_body").assertCountEquals(0)
        assertProgressCount(slot = 1, badge = 0)
        assertEquals("The slot progress is the icon slot's own size: $cardWithSlotProgress", cardWithSlotProgress, cardHeight(), 0.5f)
        assertEquals(taskEntries, entriesHeight(), 0.5f)

        // Tall enough for the body: its badge carries the progress and the card keeps its signal ring.
        compose.runOnIdle { boxHeight = 700.dp }
        compose.waitForIdle()
        compose.onNodeWithTag("camera_body").assertIsDisplayed()
        assertProgressCount(slot = 0, badge = 1)
        assertEquals(cardWithSlotProgress, cardHeight(), 0.5f)
        assertEquals(taskEntries, entriesHeight(), 0.5f)
        export("portrait-connecting-badge-progress")

        // Connected: no waiting state, so neither place shows a progress; the card's slot is the
        // signal ring again.
        compose.runOnIdle { page = presentation() }
        compose.waitForIdle()
        assertProgressCount(slot = 0, badge = 0)
        compose.onAllNodes(hasContentDescription("Bluetooth signal", substring = true) and hasAnyAncestor(hasTestTag("device_status_card")))
            .assertCountEquals(1)

        // Back to waiting with the body on screen: the badge takes the progress in place, and the
        // card's slot never shows a second one.
        compose.runOnIdle { page = presentation(camera = session.copy(phase = BleSessionPhase.EnablingGps)) }
        compose.waitForIdle()
        assertProgressCount(slot = 0, badge = 1)

        // The window shrinks again: the body goes, and the progress returns to the card.
        compose.runOnIdle { boxHeight = 290.dp }
        compose.waitForIdle()
        compose.onAllNodesWithTag("camera_body").assertCountEquals(0)
        assertProgressCount(slot = 1, badge = 0)
    }

    @Test
    @Config(qualifiers = "en-w844dp-h390dp-land-mdpi")
    fun landscapeWaitingKeepsTheProgressOnTheSideCamera() {
        page = presentation(camera = session.copy(phase = BleSessionPhase.EnablingGps))
        render()
        // The body sits beside the column here; its badge is still the one progress.
        assertProgressCount(slot = 0, badge = 1)
        val badge = layoutBounds(compose.onNodeWithTag("camera_body_badge").fetchSemanticsNode())
        val card = layoutBounds(compose.onNodeWithTag("device_status_card").fetchSemanticsNode())
        assertTrue("The badge belongs to the body on the left: $badge vs $card", badge.left < card.left)
        export("landscape-connecting-badge-progress")
    }

    @Test
    fun settingsActionRunsOnceWithoutRequestingBluetooth() {
        val terminal = CompletableDeferred<DeviceConnectionOutcome>()
        val actions = PageActions(terminal)
        val model = connectionModel(actions)
        var opens = 0
        var succeeds by mutableStateOf(true)
        compose.setContent {
            CameraGpsTheme {
                GlassBackground(contentIsBackdropSource = false) {
                    DeviceDetailContent(
                        model,
                        session.identifier,
                        bond = DeviceBondSnapshot.BluetoothOff,
                        onOpenBluetoothSettings = { opens++; succeeds },
                    )
                }
            }
        }
        compose.onNodeWithText("Phone Bluetooth is off").assertIsDisplayed()
        // The phone's settings are the one action of the card: no Connect that would fail the same way.
        compose.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag("device_status_card")), useUnmergedTree = true)
            .assertCountEquals(1)
        compose.onAllNodesWithText("Connect").assertCountEquals(0)
        compose.onNodeWithText("Open Bluetooth Settings").performClick()
        compose.runOnIdle {
            assertEquals(1, opens)
            assertEquals(0, actions.requests)
        }

        // The phone could not open the settings: the page says so on the spot, and still asks for
        // nothing on the user's behalf.
        compose.runOnIdle { succeeds = false }
        compose.onNodeWithText("Open Bluetooth Settings").performClick()
        // The apostrophe is the typographic one of the resource.
        compose.onNodeWithText("Couldn’t open the phone settings.").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(2, opens)
            assertEquals(0, actions.requests)
        }
    }

    @Test
    @Config(qualifiers = "en-w600dp-h240dp-land-mdpi")
    fun shortLandscapeWholePageScrollDrawsScrollbarAndReachesBottomTaskEntry() {
        render(glassRenderMode = GlassRenderMode.Solid)
        compose.waitForIdle()

        val scrollMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        val scrollNode = compose.onNode(scrollMatcher).fetchSemanticsNode()
        val range = scrollNode.config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue("Expected short landscape whole-page scroll to overflow: max=${range.maxValue()}", range.maxValue() > 0f)

        val initialYs = scrollbarThumbYs(scrollMatcher, scrollNode.size.width)
        assertTrue("Expected scrollbar thumb pixels in short landscape whole-page scroll", initialYs.isNotEmpty())

        swipeToBottom(scrollMatcher)

        val scrolledYs = scrollbarThumbYs(scrollMatcher, scrollNode.size.width)
        assertTrue("Expected scrollbar thumb pixels after scrolling", scrolledYs.isNotEmpty())
        assertTrue(
            "Expected thumb to move downward: before=${initialYs.first()} after=${scrolledYs.first()}",
            scrolledYs.first() > initialYs.first(),
        )

        val remoteButton = compose.onNodeWithText("Remote shooting")
        assertFullyInViewport(remoteButton, compose.onNode(scrollMatcher))
        remoteButton.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, remoteClicks) }
    }

    @Test
    @Config(qualifiers = "en-w640dp-h360dp-land-mdpi")
    fun landscapeBodyScrollDrawsScrollbarAndReachesBottomIndicatorAction() {
        page = presentation(
            camera = session.copy(locationDisabledByCamera = true),
            status = live.copy(
                timeSync = TimeSyncStatus(TimeSyncOutcome.Rejected, now),
                rssiDbm = -90,
                gps = live.gps.copy(failedCount = 1, lastFailureAtMillis = now),
                delivery = LocationDeliveryState.WriteFailed,
            ),
        )
        renderInBox(width = 640.dp, height = 360.dp, topInset = 0.dp, scale = 2f, glassRenderMode = GlassRenderMode.Solid)
        compose.waitForIdle()

        val scrollMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        val scrollNode = compose.onNode(scrollMatcher).fetchSemanticsNode()
        val range = scrollNode.config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue("Expected landscape body scroll to overflow at 2x text: max=${range.maxValue()}", range.maxValue() > 0f)

        val initialYs = scrollbarThumbYs(scrollMatcher, scrollNode.size.width)
        assertTrue("Expected scrollbar thumb pixels in landscape body scroll", initialYs.isNotEmpty())

        swipeToBottom(scrollMatcher)

        val scrolledYs = scrollbarThumbYs(scrollMatcher, scrollNode.size.width)
        assertTrue("Expected scrollbar thumb pixels after scrolling body", scrolledYs.isNotEmpty())
        assertTrue(
            "Expected thumb to move downward: before=${initialYs.first()} after=${scrolledYs.first()}",
            scrolledYs.first() > initialYs.first(),
        )

        val fixStepsButton = compose.onNodeWithText("Fix steps")
        assertFullyInViewport(fixStepsButton, compose.onNode(scrollMatcher))
        fixStepsButton.performTouchInput { click() }

        val remoteButton = compose.onNodeWithText("Remote shooting")
        assertFullyInViewport(remoteButton, compose.onNodeWithTag("device_page"))
        remoteButton.performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(listOf<DeviceRecoveryAction>(DeviceRecoveryAction.Troubleshoot(GuideTopic.LocationLink)), recoveryClicks)
            assertEquals(1, remoteClicks)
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
        val full = layoutBounds(node)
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

    private fun scrollbarThumbYs(scrollMatcher: SemanticsMatcher, widthPx: Int): List<Int> {
        val sampleX = with(compose.density) { (widthPx - 3.5.dp.toPx()).toInt() }
        val expectedThumb = LightAlphaColors.textSecondary.copy(alpha = 0.5f)
            .compositeOver(LightAlphaColors.backdropBase)
        val minThumbPx = with(compose.density) { 24.dp.roundToPx() }
        val pixels = compose.onNode(scrollMatcher).captureToImage()
        val map = IntArray(pixels.width * pixels.height)
        pixels.readPixels(map)
        var bestStart = -1
        var bestLen = 0
        var curStart = -1
        var curLen = 0
        for (y in 0 until pixels.height) {
            val c = Color(map[y * pixels.width + sampleX])
            val close = abs(c.red - expectedThumb.red) < 0.10f &&
                abs(c.green - expectedThumb.green) < 0.10f &&
                abs(c.blue - expectedThumb.blue) < 0.10f
            if (close) {
                if (curLen == 0) curStart = y
                curLen++
                if (curLen > bestLen) {
                    bestStart = curStart
                    bestLen = curLen
                }
            } else {
                curLen = 0
            }
        }
        return if (bestLen >= minThumbPx - 2) (bestStart until bestStart + bestLen).toList() else emptyList()
    }

    /**
     * Asserts where a waiting state shows its progress: only in the result card's icon slot, only on
     * the badge of a camera body, or nowhere. The badge clears its subtree for the merged tree that
     * accessibility reads, but the unmerged tree still lists its ring, so the rings are told apart by
     * ancestry: the one below the badge's tag, and the rest in the slot.
     */
    private fun assertProgressCount(slot: Int, badge: Int) {
        val indeterminate = SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate,
        )
        val onBadge = indeterminate and hasAnyAncestor(hasTestTag("camera_body_badge"))
        compose.onAllNodesWithTag("camera_body_badge").assertCountEquals(badge)
        compose.onAllNodesWithTag("device_status_progress").assertCountEquals(slot)
        compose.onAllNodes(onBadge, useUnmergedTree = true).assertCountEquals(badge)
        compose.onAllNodes(indeterminate and !onBadge, useUnmergedTree = true).assertCountEquals(slot)
    }

    /** Layout position and size, ignoring clipping by scroll containers. */
    private fun layoutBounds(node: androidx.compose.ui.semantics.SemanticsNode): Rect =
        with(node.positionInWindow) { Rect(x, y, x + node.size.width, y + node.size.height) }

    private val exportEnabled = System.getenv("ALPHAGPS_HERO_SCREENSHOTS") == "1"

    private fun export(name: String) {
        if (!exportEnabled) return
        val bitmap = compose.onNodeWithTag("device_page").captureToImage().asAndroidBitmap()
        writePng(bitmap, name)
    }

    /** Whole window, the notice bar included: it is drawn by the overlay layer, beside the page. */
    private fun exportRoot(name: String) {
        if (!exportEnabled) return
        writePng(compose.onRoot().captureToImage().asAndroidBitmap(), name)
    }

    private fun writePng(bitmap: Bitmap, name: String) {
        val target = File("/tmp/opencode/ui-track", "$name.png")
        target.parentFile?.mkdirs()
        target.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}
