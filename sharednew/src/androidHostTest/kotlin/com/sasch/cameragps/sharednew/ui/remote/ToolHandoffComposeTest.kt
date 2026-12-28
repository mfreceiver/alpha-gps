package com.sasch.cameragps.sharednew.ui.remote

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.bluetooth.session.CameraAutoCorrectionControls
import com.sasch.cameragps.sharednew.bluetooth.session.CameraAutoCorrectionSetting
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSession
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import com.sasch.cameragps.sharednew.remote.wifi.WifiAutomaticConnector
import com.sasch.cameragps.sharednew.remote.wifi.WifiPhotoBrowserState
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteConnection
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteController
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteFailure
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteVisit
import com.sasch.cameragps.sharednew.remote.wifi.WifiSessionPurpose
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleDialog
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.motion.FallbackMotion
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKey
import com.sasch.cameragps.sharednew.ui.components.motion.ToolKind
import com.sasch.cameragps.sharednew.ui.components.motion.capture
import com.sasch.cameragps.sharednew.ui.device.toolTransition
import org.robolectric.shadows.ShadowLog
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.LocalBackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.LocalSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.components.motion.SceneActive
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKind
import com.sasch.cameragps.sharednew.ui.components.motion.SceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.rememberHostedPageSettled
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionAcceptance
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionAction
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionOutcome
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionReceipt
import com.sasch.cameragps.sharednew.ui.device.DeviceDetailContent
import com.sasch.cameragps.sharednew.ui.device.DeviceDetailDataSource
import com.sasch.cameragps.sharednew.ui.device.DeviceDetailServiceActions
import com.sasch.cameragps.sharednew.ui.device.DeviceDetailViewModel
import com.sasch.cameragps.sharednew.ui.device.StoredDeviceName
import com.sasch.cameragps.sharednew.ui.device.ToolPurpose
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.GlassTokens
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
class ToolHandoffComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>(ComposeUiTestConfig(effectContext = durationScale))
    private val backdrop = BackdropClock()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val registry = CameraSessionRegistry()
    private val controller = WifiRemoteController(
        scope, registry,
        connector = { _, _ -> error("Unexpected manual connection") },
        claimControls = {}, releaseControls = {},
        automaticConnector = object : WifiAutomaticConnector {
            override val phonePreconditions = null
            override suspend fun open(
                identifier: String,
                scope: CoroutineScope,
                onPhase: (WifiRemotePhase) -> Unit,
            ): WifiRemoteConnection = awaitCancellation()
        },
        onUserCancelRequested = { userCancels++ },
    )
    private val browse = WifiRemoteViewModel(Camera, controller)
    private val bluetooth = CompletableDeferred<DeviceConnectionOutcome>()
    private val device = deviceModel()
    private lateinit var host: SceneTransitionHost
    private var page by mutableStateOf(Page.Device)
    private var modal by mutableStateOf(false)
    private var mounted by mutableStateOf(true)
    private var deviceOffset by mutableStateOf(0.dp)
    private var deviceWidth = 328.dp
    private var noticeAcknowledged = true
    private var wifiPermission = true
    private var showFallbackProbe = false
    private var remoteBluetoothReady = true
    private var photoOpens = 0
    private var closes = 0
    private var userCancels = 0
    private val canvas get() = compose.onNodeWithTag("tool_canvas")
    private val cancel get() = compose.onNodeWithText("Cancel")

    @After
    fun release() {
        scope.cancel()
    }

    @Test
    fun remoteHasOneMovingShellAndAStationaryClickableCard() {
        show()
        compose.onNodeWithText("Remote shooting").performClick()
        frame()
        val scene = active()
        assertEquals(SceneKind.Shell, scene.kind)
        assertEquals(RemoteKey, scene.key)
        assertEquals(0f, progress())
        compose.onNodeWithText("Remote shooting").assertDoesNotExist()
        compose.onNodeWithText("Starting camera Wi-Fi").assertExists()
        val cancelBounds = cancel.assertIsEnabled().fetchSemanticsNode().boundsInRoot
        val cardSample = Offset(scene.to.center.x - 100f, scene.to.top + 16f)
        val before = pixel(cardSample)
        val fill = GlassTokens.of(GlassLevel.Modal, dark = false).solidFill
        assertTrue(distance(pixel(scene.from.center), fill) < 0.02f)
        assertTrue(distance(before, fill) > 0.02f)

        advance(96)
        val middle = progress()
        assertTrue(middle in 0.01f..0.99f)
        val center = lerp(scene.from.center, scene.to.center, middle)
        assertTrue(distance(pixel(center + Offset(-100f, 0f)), fill) < 0.02f)
        assertEquals(cancelBounds, cancel.fetchSemanticsNode().boundsInRoot)

        advance(112)
        assertTrue(progress() < 1f)
        advance(88)
        assertIdle()
        assertEquals(cancelBounds, cancel.fetchSemanticsNode().boundsInRoot)
        assertTrue(distance(pixel(cardSample), fill) < distance(before, fill))
    }

    @Test
    fun remoteTakesOverOnlyWhenItsBluetoothReceiptIsConsumed() {
        remoteBluetoothReady = false
        show()
        tapRemote()
        assertIdle()
        compose.onNodeWithText("Starting camera Wi-Fi").assertDoesNotExist()

        ready()
        assertEquals(RemoteKey, active().key)
        cancel.assertIsEnabled()
    }

    @Test
    fun offscreenRemoteEntryOpensWithoutAFlyingShellAfterBluetoothWait() {
        remoteBluetoothReady = false
        show()
        tapRemote()
        commit { deviceOffset = 160.dp }

        ready()
        assertIdle()
        compose.onNodeWithText("Starting camera Wi-Fi").assertExists()
    }

    @Test
    fun photoTakesOverOnlyWhenItsBluetoothReceiptIsConsumed() {
        show()
        tapPhoto()
        assertIdle()
        compose.onNodeWithText("Photo transfer").assertExists()
        compose.onNodeWithText("Starting camera Wi-Fi").assertDoesNotExist()

        ready()
        assertEquals(PhotoKey, active().key)
        cancel.assertIsEnabled().performClick()
        frame()
        assertIdle()
        compose.onNodeWithText("Photo transfer").assertExists()
        compose.runOnIdle {
            assertEquals(1, photoOpens)
            assertEquals(1, userCancels)
            assertEquals(1, closes)
        }
    }

    @Test
    fun offscreenPhotoEntryDoesNotHandOffAfterBluetoothWait() {
        show()
        tapPhoto()
        commit { deviceOffset = 160.dp }
        ready()
        advance(32)
        assertIdle()
        compose.onNodeWithText("Starting camera Wi-Fi").assertExists()
        compose.runOnIdle { assertEquals(1, photoOpens) }
    }

    @Test
    fun modalOverThePhotoEntryPreemptsTheReadyHandoff() {
        show()
        tapPhoto()
        commit { modal = true }
        ready()
        advance(32)
        assertIdle()
        compose.onNodeWithText("Covering dialog").assertExists()
    }

    @Test
    fun aPageAnOverlayRefusedLandsAtOnceWithoutAnEntrance() {
        showFallbackProbe = true
        show()
        tapPhoto()
        commit { modal = true }
        ready()
        // First frame of the committed page: nothing waits or flies, and the probe is already
        // drawn under the scrim (its red stands out from the page behind the same scrim).
        fun probeStandsOut(): Boolean = pixel(Offset(155f, 1f)).let { it.red - it.green > 0.2f }
        compose.runOnIdle {
            assertNull(host.pending.value)
            assertNull(host.active.value)
            assertFalse(backdrop.playback.value.locked)
        }
        assertTrue(probeStandsOut())
        advance(64)
        assertTrue(probeStandsOut())
        advance(256)
        assertTrue(probeStandsOut())
        compose.onNodeWithText("Covering dialog").assertExists()
    }

    @Test
    fun firstNoticeNeverSuppliesAProgressShell() {
        noticeAcknowledged = false
        show()
        tapPhoto()
        ready()
        frame()
        assertIdle()
        compose.onNodeWithText("Experimental Wi-Fi photo transfer").assertExists()
        back()
        assertIdle()
        compose.runOnIdle { assertEquals(1, closes) }
    }

    @Test
    fun permissionFailureNeverSuppliesAProgressShell() {
        wifiPermission = false
        ShadowLog.clear()
        publish(WifiRemoteState(WifiRemotePhase.Failed, WifiRemoteFailure.NetworkPermissionDenied))
        show()
        tapPhoto()
        ready()
        assertIdle()
        compose.onNodeWithText("Grant permission").assertExists()
        assertTrue(ShadowLog.getLogsForTag("AlphaScene").none {
            "phase=capture" in it.msg || "explicit cancellation" in it.msg
        })
        back()
        assertIdle()
    }

    @Test
    fun mediaPageNeverOpensOrReturnsWithTheToolShell() {
        show()
        tapPhoto()
        ready()
        assertEquals(PhotoKey, active().key)
        commit { publish(dates()) }
        advance(32)
        assertIdle()
        cancel.assertDoesNotExist()
        back()
        assertIdle()
        compose.runOnIdle { assertEquals(1, closes) }
    }

    @Test
    fun aMissingConnectionCardFallsBackFromBelowAfterTheWaitingWindow() {
        showFallbackProbe = true
        publish(dates())
        show()
        tapPhoto()
        ready()
        assertEquals(PhotoKey, compose.runOnIdle { host.pending.value?.key })
        cancel.assertDoesNotExist()
        val top = Offset(155f, 1f)
        assertTrue(pixel(top) != Color.Magenta)

        advance(208)
        assertEquals(FallbackMotion.ShiftFromBottom, compose.runOnIdle { host.fallback.value?.motion })
        assertTrue(ShadowLog.getLogsForTag("AlphaScene").any {
            "phase=fallback" in it.msg && "motion=ShiftFromBottom" in it.msg
        })
        advance(48)
        assertTrue(pixel(top) != Color.Magenta)
        advance(240)
        frame()
        assertEquals(Color.Magenta, pixel(top))
        assertIdle()
        assertEquals(null, compose.runOnIdle { host.fallback.value })
    }

    @Test
    fun incompatibleWidthLandsWithoutAProxy() {
        deviceWidth = 186.dp
        show()
        compose.onNodeWithText("Remote shooting").performClick()
        frame()
        assertIdle()
        cancel.assertIsEnabled()
    }

    @Test
    fun backDuringFlightClosesOnceAndReleasesTheLock() {
        show()
        val entry = compose.onNodeWithText("Remote shooting")
        val sample = entry.fetchSemanticsNode().boundsInRoot.center + Offset(-100f, 0f)
        val entryPaint = pixel(sample)
        entry.performClick()
        frame()
        advance(96)
        compose.runOnIdle { assertTrue(backdrop.playback.value.locked) }
        back()
        assertIdle()
        entry.assertExists()
        assertEquals(entryPaint, pixel(sample))
        compose.runOnIdle {
            assertEquals(1, closes)
            assertEquals(1, userCancels)
        }
    }

    @Test
    fun aMatchingConnectionCardReturnsToTheSameButton() {
        show()
        compose.onNodeWithText("Remote shooting").performClick()
        frame()
        val opening = active()
        advance(304)
        assertIdle()

        back()
        frame()
        val returning = active()
        assertTrue(returning.returning)
        assertEquals(opening.from, returning.to)
        assertEquals(opening.to, returning.from)
        cancel.assertDoesNotExist()
        advance(112)
        assertTrue(progress() > 0f)
        advance(112)
        assertIdle()
        compose.runOnIdle { assertEquals(1, closes) }
    }

    @Test
    fun zeroCapAllowsShellFlightAndReducedMotionLandsImmediately() {
        backdrop.setCap(0)
        show()
        compose.onNodeWithText("Remote shooting").performClick()
        frame()
        assertEquals(SceneKind.Shell, active().kind)
        back()
        commit { durationScale.scaleFactor = 0f; backdrop.setCap(20) }
        compose.onNodeWithText("Remote shooting").performClick()
        frame()
        assertIdle()
        cancel.assertIsEnabled()
    }

    @Test
    fun removingMotionMidFlightRevealsTheSameCardAndReleasesTheLock() {
        show()
        compose.onNodeWithText("Remote shooting").performClick()
        frame()
        val bounds = cancel.fetchSemanticsNode().boundsInRoot
        advance(96)
        commit { durationScale.scaleFactor = 0f }
        assertIdle()
        assertEquals(bounds, cancel.assertIsEnabled().fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun openingAModalDuringFlightRetiresTheShell() {
        show()
        compose.onNodeWithText("Remote shooting").performClick()
        frame()
        active()
        commit { modal = true }
        assertIdle()
    }

    @Test
    fun disposingTheHostDuringFlightReleasesTheLock() {
        show()
        compose.onNodeWithText("Remote shooting").performClick()
        frame()
        active()
        commit { mounted = false }
        assertIdle()
    }

    private fun show() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalBackdropClock provides backdrop) {
                CameraGpsTheme(darkTheme = false, glassRenderMode = GlassRenderMode.Solid) {
                    ProvideAlphaMotion(visible = true, platformScale = 1f) {
                        if (mounted) Box(Modifier.size(360.dp, 650.dp).testTag("tool_canvas")) {
                            GlassBackground(contentIsBackdropSource = false) {
                                val sceneHost = checkNotNull(LocalSceneTransitionHost.current)
                                SideEffect { host = sceneHost }
                                val settled = rememberHostedPageSettled()
                                var interruptedOpening by remember { mutableStateOf(false) }
                                val close: () -> Unit = {
                                    interruptedOpening = when (page) {
                                        Page.Photo -> sceneHost.interruptToolOpening(PhotoKey)
                                        Page.Remote -> sceneHost.interruptToolOpening(RemoteKey)
                                        Page.Device -> false
                                    }
                                    closes++
                                    page = Page.Device
                                }
                                when (page) {
                                    Page.Device -> ToolHandoffPage(settled && !interruptedOpening, returnKeys = setOf(PhotoKey, RemoteKey)) {
                                        Box {
                                            Box(Modifier.align(Alignment.TopCenter).offset(y = deviceOffset)
                                                .width(deviceWidth).fillMaxHeight()) {
                                                DeviceDetailContent(
                                                    device, Camera,
                                                    photoHandoffKey = PhotoKey,
                                                    canCapturePhotoHandoff = { noticeAcknowledged && wifiPermission },
                                                    remoteHandoffKey = RemoteKey,
                                                    onWifiRemote = { photoOpens++; page = Page.Photo },
                                                    onRemoteControl = {
                                                        if (remoteBluetoothReady) {
                                                            if (wifiPermission) sceneHost.capture(toolTransition(RemoteKey))
                                                            device.abandonPhotoTransfer()
                                                            page = Page.Remote
                                                        } else {
                                                            device.requestPhotoTransfer(Camera, purpose = ToolPurpose.Remote)
                                                        }
                                                    },
                                                )
                                            }
                                        }
                                    }
                                    Page.Photo -> ToolHandoffPage(settled, openingKey = PhotoKey) {
                                        WifiRemoteScreen(
                                            browse, onConnect = { error("Unexpected manual connection") },
                                            onWifiSettings = {}, onClose = close,
                                            isExperimentalNoticeAcknowledged = { noticeAcknowledged },
                                            onAcknowledgeExperimentalNotice = {},
                                            onConnectAutomatically = { start(browse.visit) },
                                            autoConnectOnEntry = true,
                                            onAppSettings = {},
                                        )
                                        if (showFallbackProbe) {
                                            Box(Modifier.offset(x = 150.dp).size(28.dp).background(Color.Magenta))
                                        }
                                    }
                                    Page.Remote -> ToolHandoffPage(settled, openingKey = RemoteKey) {
                                        val remote = remember { WifiRemoteVisit(Camera, WifiSessionPurpose.RemoteControl) }
                                        WifiRemoteControlScreen(
                                            Camera, controller,
                                            onConnect = { start(remote) }, onWifiSettings = {}, onClose = close,
                                            visit = remote,
                                        )
                                    }
                                }
                                if (modal) CapsuleDialog(
                                    onDismissRequest = {}, title = "Covering dialog",
                                    message = null, confirm = null, dismiss = null,
                                )
                            }
                        }
                    }
                }
            }
        }
        frame()
    }

    private fun start(visit: WifiRemoteVisit) {
        scope.launch { controller.switchPurpose(visit) }
    }

    private fun deviceModel() = DeviceDetailViewModel(
        object : DeviceDetailDataSource {
            override suspend fun ensureDeviceExists(deviceId: String, deviceName: String?) = Unit
            override suspend fun isDeviceEnabled(deviceId: String) = true
            override suspend fun isAlwaysOnEnabled(deviceId: String) = false
            override suspend fun setDeviceEnabled(deviceId: String, enabled: Boolean) = Unit
            override suspend fun setAlwaysOnEnabled(deviceId: String, enabled: Boolean) = Unit
            override suspend fun getStoredDeviceName(deviceId: String): StoredDeviceName? = null
            override suspend fun setDeviceName(deviceId: String, name: String) = Unit
        },
        object : DeviceDetailServiceActions {
            override suspend fun requestConnection(
                deviceAddress: String,
                action: DeviceConnectionAction,
                associationId: Int?,
                requestId: String,
            ) = DeviceConnectionReceipt.Accepted(requestId, DeviceConnectionAcceptance.NewAttempt, bluetooth)

            override fun startAlwaysOn(deviceAddress: String) = Unit
            override fun requestShutdown(deviceAddress: String) = Unit
        },
        object : CameraAutoCorrectionControls {
            override val sessions = MutableStateFlow<Map<String, CameraSession>>(emptyMap())
            override fun refreshAutoCorrectionSettings(identifier: String) = Unit
            override fun setAutoCorrectionSetting(identifier: String, setting: CameraAutoCorrectionSetting, enabled: Boolean) = Unit
        },
    )

    private fun publish(state: WifiRemoteState) {
        registry.upsert(Camera) { it.copy(wifiRemote = state) }
    }

    private fun dates() = WifiRemoteState(
        WifiRemotePhase.Ready, purpose = WifiSessionPurpose.Browse,
        canTransferImages = true, photoBrowser = WifiPhotoBrowserState(open = true),
    )

    private fun tapPhoto() {
        compose.onNodeWithText("Photo transfer").performClick()
        frame()
    }

    private fun tapRemote() {
        compose.onNodeWithText("Remote shooting").performClick()
        frame()
    }

    private fun ready() = commit {
        remoteBluetoothReady = true
        bluetooth.complete(DeviceConnectionOutcome.Connected)
    }

    private fun back() = commit { compose.activity.onBackPressedDispatcher.onBackPressed() }

    private fun commit(action: () -> Unit) {
        compose.runOnIdle {
            action()
            Snapshot.sendApplyNotifications()
        }
        frame()
    }

    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun advance(ms: Long) {
        compose.mainClock.advanceTimeBy(ms)
        compose.waitForIdle()
    }

    private fun active(): SceneActive = compose.runOnIdle { checkNotNull(host.active.value) }
    private fun progress(): Float = compose.runOnIdle { checkNotNull(host.active.value).progress.value }

    private fun assertIdle() = compose.runOnIdle {
        assertNull(host.active.value)
        assertNull(host.pending.value)
        assertFalse(backdrop.playback.value.locked)
    }

    private fun pixel(point: Offset): Color {
        val local = point - canvas.fetchSemanticsNode().boundsInRoot.topLeft
        return canvas.captureToImage().toPixelMap()[local.x.roundToInt(), local.y.roundToInt()]
    }

    private fun distance(a: Color, b: Color): Float =
        maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))

    private enum class Page { Device, Photo, Remote }

    private companion object {
        const val Camera = "CAMERA"
        val PhotoKey = SceneKey.ToolShell(Camera, ToolKind.Photo)
        val RemoteKey = SceneKey.ToolShell(Camera, ToolKind.Remote)
    }
}
