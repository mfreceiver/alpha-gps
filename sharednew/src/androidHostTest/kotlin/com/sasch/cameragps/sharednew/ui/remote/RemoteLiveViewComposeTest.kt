package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import com.sasch.cameragps.sharednew.remote.wifi.CameraPropertiesState
import com.sasch.cameragps.sharednew.remote.wifi.CameraPropertyOption
import com.sasch.cameragps.sharednew.remote.wifi.CameraShootingProperty
import com.sasch.cameragps.sharednew.remote.wifi.CameraShootingPropertyKey
import com.sasch.cameragps.sharednew.remote.wifi.PropertyProbeStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiAutomaticConnector
import com.sasch.cameragps.sharednew.remote.wifi.WifiCaptureStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferState
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiLiveViewFrame
import com.sasch.cameragps.sharednew.remote.wifi.WifiPreviewStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteController
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteFailure
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.remote.wifi.WifiSessionPurpose
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.LocalBackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.DarkAlphaColors
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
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
class RemoteLiveViewComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private val state = mutableStateOf(
        WifiRemoteState(
            phase = WifiRemotePhase.Ready,
            purpose = WifiSessionPurpose.RemoteControl,
            cameraName = "Camera",
            canCaptureStill = true,
            supportsLiveView = true,
        ),
    )
    private val frame = mutableStateOf<WifiLiveViewFrame?>(null)
    private var shots = 0
    private var retries = 0

    private fun show(fontScale: Float = 1f) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            CameraGpsTheme(darkTheme = false) {
                GlassBackground(contentIsBackdropSource = false) {
                    RemoteLiveView(
                        state.value, frame, onBack = {},
                        onProbe = { state.value = state.value.copy(propertyProbe = PropertyProbeStatus.Reading) },
                        onShutter = { shots++ }, onRetryLiveView = { retries++ },
                    )
                }
            }
        }
    }

    @Test
    fun probeTapShowsProgressThenAllowsAnotherRead() {
        show()
        compose.onNodeWithContentDescription("More camera settings").performClick()
        val probe = compose.onNodeWithText("Read camera properties into session summary")
        probe.performTouchInput { click() }
        compose.onNodeWithText("Reading camera properties…").assertExists().assertIsNotEnabled()
        compose.runOnIdle { state.value = state.value.copy(propertyProbe = PropertyProbeStatus.Recorded, probeAttempt = 1) }
        compose.onNodeWithText("Read 1 saved to summary").assertExists().assertIsEnabled()
    }

    @Test
    fun portraitShutterStaysInPlaceAcrossCaptureStates() = checkShutterSlot(fontScale = 1f)

    @Test
    @Config(qualifiers = "w812dp-h380dp")
    fun landscapeShutterStaysInPlaceWithLargeText() = checkShutterSlot(fontScale = 2f)

    private fun checkShutterSlot(fontScale: Float) {
        show(fontScale)
        val shutter = compose.onNodeWithContentDescription("Shutter")
        val initialBounds = shutter.fetchSemanticsNode().boundsInRoot
        shutter.assertIsEnabled().performClick()
        assertEquals(1, shots)

        for ((status, message) in listOf(
            WifiCaptureStatus.Shooting to "Shooting…",
            WifiCaptureStatus.Captured to "The camera confirmed the shot.",
            WifiCaptureStatus.Uncertain to "Shot unconfirmed. Check the camera.",
            WifiCaptureStatus.Rejected to "The camera could not shoot.",
        )) {
            compose.runOnIdle { state.value = state.value.copy(capture = status) }
            compose.onNodeWithText(message).assert(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            )
            if (status == WifiCaptureStatus.Shooting) shutter.assertIsNotEnabled() else shutter.assertIsEnabled()
            assertEquals(status.name, initialBounds, shutter.fetchSemanticsNode().boundsInRoot)
        }
        compose.runOnIdle { state.value = state.value.copy(canCaptureStill = false) }
        shutter.assertIsNotEnabled()
        compose.onNodeWithText("Wi-Fi shutter unavailable.").assertHasNoClickAction()
        assertEquals(initialBounds, shutter.fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun pausedFrameKeepsASeparateRetryActionAndAUsableShutter() {
        show()
        compose.onNodeWithText("Starting live view…").assertHasNoClickAction()
        compose.runOnIdle {
            frame.value = WifiLiveViewFrame(ImageBitmap(32, 32))
            state.value = state.value.copy(liveViewPaused = true, preview = WifiPreviewStatus.Streaming)
        }
        compose.onNodeWithContentDescription("Live view").assertExists()
        compose.onNodeWithText("Live view paused").assertHasNoClickAction()
        compose.onNodeWithText("If the preview shows a saved photo, leave playback on the camera to return to shooting.").assertExists()
        compose.onNodeWithText("Reconnect live view").performClick()
        compose.onNodeWithContentDescription("Shutter").assertIsEnabled().performClick()
        assertEquals(1, retries)
        assertEquals(1, shots)
    }
    @Test
    fun streamingViewKeepsPlaybackInstructionsInMoreSettings() {
        frame.value = WifiLiveViewFrame(ImageBitmap(32, 32))
        state.value = state.value.copy(preview = WifiPreviewStatus.Streaming, hasLiveView = true)
        show()
        val hint = "If the preview shows a saved photo, leave playback on the camera to return to shooting."
        compose.onNodeWithText(hint).assertDoesNotExist()
        compose.onNodeWithContentDescription("More camera settings").performClick()
        compose.onNodeWithText(hint).assertExists()
    }

    @Test
    fun finishingADownloadEnablesExplicitRetryWithoutAutoSwitching() {
        val id = "CAMERA"
        val registry = CameraSessionRegistry().apply {
            upsert(id) {
                it.copy(wifiRemote = WifiRemoteState(
                    phase = WifiRemotePhase.Ready,
                    imageTransfer = WifiImageTransferState(WifiImageTransferStatus.Downloading),
                ))
            }
        }
        val controller = connectionScreenController(registry)
        var requests = 0
        compose.setContent {
            CameraGpsTheme(darkTheme = true) {
                WifiRemoteControlScreen(id, controller, { requests++ }, {}, {})
            }
        }
        val connect = compose.onNodeWithText("Connect automatically")
        compose.onNodeWithText("A download is in progress and cannot be interrupted. Finish or cancel it first.").assertExists()
        connect.assertIsNotEnabled()
        compose.runOnIdle {
            registry.updateWifiRemote(id, WifiRemoteState(phase = WifiRemotePhase.Ready))
        }
        connect.assertIsEnabled()
        compose.runOnIdle { assertEquals(0, requests) }
        connect.performClick()
        compose.onNodeWithText("Switch to remote shooting?").assertExists()
        val switchLabel = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Switch", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(switchLabel) }
        assertEquals(DarkAlphaColors.onDangerFill, switchLabel.single().layoutInput.style.color)
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle {
            assertEquals(0, requests)
            assertEquals(WifiRemotePhase.Ready, registry.get(id)?.wifiRemote?.phase)
        }
    }

    @Test
    fun browseFailureDoesNotAppearInTheRemoteConnectionOverlay() {
        val id = "CAMERA"
        val registry = CameraSessionRegistry().apply {
            upsert(id) {
                it.copy(wifiRemote = WifiRemoteState(
                    phase = WifiRemotePhase.Failed,
                    failure = WifiRemoteFailure.NetworkPermissionDenied,
                    purpose = WifiSessionPurpose.Browse,
                ))
            }
        }
        val controller = connectionScreenController(registry)
        var requests = 0
        compose.setContent {
            CameraGpsTheme {
                WifiRemoteControlScreen(id, controller, { requests++ }, {}, {}, onAppSettings = {})
            }
        }
        compose.onNodeWithText("Grant permission").assertDoesNotExist()
        compose.onNodeWithText("Connect automatically").assertIsEnabled()
        compose.runOnIdle { assertEquals(1, requests) }
    }

    @Test
    fun dismissedFailureStaysClosedWhenTheUserRequestsAnotherConnection() {
        val id = "CAMERA"
        val registry = CameraSessionRegistry().apply {
            upsert(id) {
                it.copy(wifiRemote = WifiRemoteState(
                    phase = WifiRemotePhase.Failed,
                    failure = WifiRemoteFailure.EntryInterrupted,
                    purpose = WifiSessionPurpose.RemoteControl,
                ))
            }
        }
        val controller = connectionScreenController(registry)
        var requests = 0
        compose.setContent {
            CameraGpsTheme {
                WifiRemoteControlScreen(id, controller, { requests++ }, {}, {}, onAppSettings = {})
            }
        }
        val interrupted = "Connection interrupted. Return to this page and try again."
        compose.onNodeWithText(interrupted).assertExists()
        compose.runOnIdle { assertEquals(1, requests) }
        // The overlay owns the screen until the user leaves the failure behind.
        compose.onNodeWithText("Connect automatically").assertDoesNotExist()
        compose.onRoot().performTouchInput { click(Offset(10f, 400f)) }
        compose.onNodeWithText("Connect automatically").assertExists()
        compose.onNodeWithText("Connect automatically").performClick()
        // The tap asks for a fresh attempt; the failure the user already left must not come back
        // over the connection page (only the page's own warning card keeps the reason).
        compose.onNodeWithText("Connect automatically").assertExists()
        compose.onNodeWithText(interrupted).assertExists()
        compose.runOnIdle { assertEquals(2, requests) }
    }

    @Test
    fun aTapDuringWaitOwnsTheEntrySoALaterStartDoesNotRequestAgain() {
        val id = "CAMERA"
        val registry = CameraSessionRegistry().apply {
            upsert(id) {
                it.copy(wifiRemote = WifiRemoteState(
                    phase = WifiRemotePhase.Closing,
                    purpose = WifiSessionPurpose.Browse,
                ))
            }
        }
        val controller = connectionScreenController(registry)
        var requests = 0
        compose.setContent {
            CameraGpsTheme {
                WifiRemoteControlScreen(id, controller, { requests++ }, {}, {}, onAppSettings = {})
            }
        }
        compose.onNodeWithText("Connect automatically").performClick()
        compose.runOnIdle { assertEquals(1, requests) }
        // The old session finishes its cleanup and the camera reports the interruption. The entry
        // action turns into Start, but the explicit tap already owns this entry.
        compose.runOnIdle {
            registry.updateWifiRemote(id, WifiRemoteState(
                phase = WifiRemotePhase.Failed,
                failure = WifiRemoteFailure.EntryInterrupted,
                purpose = WifiSessionPurpose.RemoteControl,
            ))
        }
        compose.onNodeWithText("Connection interrupted. Return to this page and try again.").assertExists()
        compose.runOnIdle { assertEquals(1, requests) }
    }

    private fun connectionScreenController(registry: CameraSessionRegistry) = WifiRemoteController(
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

    @Test
    fun switchConfirmationCoversTheConnectionPageAndCancelsWithoutConnecting() {
        val id = "CAMERA"
        val registry = CameraSessionRegistry().apply {
            upsert(id) { it.copy(wifiRemote = WifiRemoteState(phase = WifiRemotePhase.Ready)) }
        }
        val controller = connectionScreenController(registry)
        val restoration = StateRestorationTester(compose)
        var closed = false
        restoration.setContent {
            CameraGpsTheme(darkTheme = false) {
                WifiRemoteControlScreen(
                    id, controller,
                    onConnect = { _ -> error("Unexpected permission request") },
                    onWifiSettings = {},
                    onClose = { closed = true },
                )
            }
        }

        compose.onNodeWithText("Switch to remote shooting?").assertExists()
        compose.onNodeWithText("Wi-Fi live view", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Wi-Fi live view").assertDoesNotExist()
        compose.runOnIdle {
            registry.updateWifiRemote(id, WifiRemoteState(
                phase = WifiRemotePhase.Ready,
                imageTransfer = WifiImageTransferState(WifiImageTransferStatus.Downloading),
            ))
        }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Switch to remote shooting?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle {
            assertEquals(true, closed)
            assertEquals(WifiSessionPurpose.Browse, registry.get(id)?.wifiRemote?.purpose)
            assertEquals(WifiImageTransferStatus.Downloading, registry.get(id)?.wifiRemote?.imageTransfer?.status)
        }
    }

    @Test
    fun bottomExposureBarOpensInPlaceHorizontalDialAndRecIsLeftOfAf() {
        var written: Pair<CameraShootingPropertyKey, Long>? = null
        var focuses = 0
        var movies = 0
        val richState = WifiRemoteState(
            phase = WifiRemotePhase.Ready,
            purpose = WifiSessionPurpose.RemoteControl,
            cameraName = "ILCE-1",
            canCaptureStill = true,
            canFocus = true,
            canRecordMovie = true,
            supportsLiveView = true,
            cameraProperties = CameraPropertiesState(
                canWrite = true,
                batteryPercent = 82,
                remainingShots = 1240,
                properties = listOf(
                    CameraShootingProperty(
                        key = CameraShootingPropertyKey.ExposureProgram,
                        dataType = 6,
                        rawValue = 131075L,
                        displayValue = "A",
                        writable = false,
                    ),
                    CameraShootingProperty(
                        key = CameraShootingPropertyKey.Aperture,
                        dataType = 4,
                        rawValue = 240L,
                        displayValue = "f/2.4",
                        writable = true,
                        options = listOf(
                            CameraPropertyOption(140L, "f/1.4"),
                            CameraPropertyOption(240L, "f/2.4"),
                            CameraPropertyOption(400L, "f/4"),
                        ),
                    ),
                ),
            ),
        )
        compose.setContent {
            CameraGpsTheme(darkTheme = false) {
                GlassBackground(contentIsBackdropSource = false) {
                    RemoteLiveView(
                        richState, frame, onBack = {},
                        onShutter = { shots++ }, onRetryLiveView = { retries++ },
                        onFocus = { focuses++ },
                        onToggleMovie = { movies++ },
                        onSetProperty = { k, v -> written = k to v },
                    )
                }
            }
        }
        // Top bar Row 1 shows battery & remaining shots telemetry; Row 2 shows shooting mode value.
        compose.onNodeWithContentDescription("82%, 1240 left").assertExists()
        val telemetryBounds = compose.onNodeWithContentDescription("82%, 1240 left").fetchSemanticsNode().boundsInRoot
        val modeBounds = compose.onNodeWithText("A").fetchSemanticsNode().boundsInRoot
        assertEquals(true, telemetryBounds.top < modeBounds.top)

        // REC sits on the left of Shutter; AF sits on the right.
        val recBounds = compose.onNodeWithText("REC").fetchSemanticsNode().boundsInRoot
        val shutterBounds = compose.onNodeWithContentDescription("Shutter").fetchSemanticsNode().boundsInRoot
        val afBounds = compose.onNodeWithText("AF").fetchSemanticsNode().boundsInRoot
        assertEquals(true, recBounds.left < shutterBounds.left)
        assertEquals(true, shutterBounds.right < afBounds.right)

        compose.onNodeWithText("AF").performClick()
        compose.onNodeWithText("REC").performClick()
        assertEquals(1, focuses)
        assertEquals(1, movies)

        // Tapping Aperture replaces the bottom shutter row in-place with the centered ruler dial.
        compose.onNodeWithText("f/2.4").performClick()
        compose.onNodeWithText("Done").assertExists()
        compose.onNodeWithContentDescription("Shutter").assertDoesNotExist()
        // Stops are for the pointer and the eye; the scale above them speaks. One tap, one write.
        compose.onNodeWithTag(RemoteDialStopTagPrefix + 2).performTouchInput { click() }
        assertEquals(CameraShootingPropertyKey.Aperture to 400L, written)
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithContentDescription("Shutter").assertExists()
    }

    @Test
    fun wifiRemoteVpnFailureWaitsForSettingsAndOffersBluetoothFallback() {
        var vpnSettingsOpened = 0
        var fellBackToBle = false
        showWifiRemoteFailure(
            WifiRemoteFailure.NetworkBlockedByVpn,
            onVpnSettings = { vpnSettingsOpened++ },
            onFallbackToBle = { fellBackToBle = true },
        )
        compose.mainClock.advanceTimeBy(20_000)
        compose.onNodeWithText("The phone’s VPN blocked access to the camera").assertExists()
        compose.onNodeWithText("Turn the VPN off, or let this app bypass it in the VPN app, then try again.")
            .assertExists()
        compose.onNodeWithText("Return to connection options").assertIsEnabled()
        compose.onNodeWithText("Tap outside the card to return.").assertDoesNotExist()
        compose.onNodeWithText("Open VPN settings").performClick()
        compose.runOnIdle {
            assertEquals(1, vpnSettingsOpened)
            assertEquals(false, fellBackToBle)
        }
        compose.onNodeWithText("Use Bluetooth shutter instead").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(true, fellBackToBle) }
    }

    @Test
    fun dismissedWifiRemoteVpnFailureShowsHintAndSettingsInConnectionControls() {
        var vpnSettingsOpened = 0
        showWifiRemoteFailure(
            WifiRemoteFailure.NetworkBlockedByVpn,
            onFallbackToBle = {},
            onVpnSettings = { vpnSettingsOpened++ },
        )
        compose.onNodeWithText("Connect automatically").assertDoesNotExist()
        compose.onRoot().performTouchInput { click(Offset(10f, 400f)) }
        compose.onNodeWithText("The phone’s VPN blocked access to the camera").assertDoesNotExist()
        compose.onNodeWithText("Connect automatically").assertExists()
        compose.onNodeWithText("Turn the VPN off, or let this app bypass it in the VPN app, then try again.")
            .assertExists()
        compose.onNodeWithText("Open VPN settings").performClick()
        compose.runOnIdle { assertEquals(1, vpnSettingsOpened) }
    }

    @Test
    fun dismissedWifiRemoteVpnFailureShowsHintWithoutASettingsCallback() {
        showWifiRemoteFailure(WifiRemoteFailure.NetworkBlockedByVpn, onFallbackToBle = {})
        compose.onNodeWithText("Use Bluetooth shutter instead").assertIsEnabled()
        compose.onNodeWithText("Return to connection options").assertIsEnabled()
        compose.onNodeWithText("Open VPN settings").assertDoesNotExist()
        compose.onRoot().performTouchInput { click(Offset(10f, 400f)) }
        compose.onNodeWithText("The phone’s VPN blocked access to the camera").assertDoesNotExist()
        compose.onNodeWithText("Connect automatically").assertExists()
        compose.onNodeWithText("Turn the VPN off, or let this app bypass it in the VPN app, then try again.")
            .assertExists()
        compose.onNodeWithText("Open VPN settings").assertDoesNotExist()
    }

    @Test
    fun wifiRemoteFailureOffersBluetoothShutterFallback() {
        var fellBackToBle = false
        showWifiRemoteFailure(WifiRemoteFailure.NetworkConnectionFailed, onFallbackToBle = { fellBackToBle = true })
        compose.onNodeWithText("Use Bluetooth shutter instead").assertExists().performClick()
        assertEquals(true, fellBackToBle)
    }

    private fun showWifiRemoteFailure(
        failure: WifiRemoteFailure,
        onFallbackToBle: () -> Unit,
        onVpnSettings: (() -> Unit)? = null,
    ) {
        val id = "CAMERA"
        val registry = CameraSessionRegistry().apply {
            upsert(id) {
                it.copy(
                    wifiRemote = WifiRemoteState(
                        phase = WifiRemotePhase.Failed,
                        failure = failure,
                        purpose = WifiSessionPurpose.RemoteControl,
                    ),
                )
            }
        }
        val controller = connectionScreenController(registry)
        compose.setContent {
            CameraGpsTheme(darkTheme = false) {
                WifiRemoteControlScreen(
                    id, controller,
                    onConnect = { _ -> },
                    onWifiSettings = {},
                    onClose = {},
                    onFallbackToBle = onFallbackToBle,
                    onVpnSettings = onVpnSettings,
                )
            }
        }
    }

    // ---- The dial reads the camera's value; only what the user asks for is written --------------

    private fun aperture(rawValue: Long, displayValue: String, options: List<Pair<Long, String>>) =
        CameraShootingProperty(
            key = CameraShootingPropertyKey.Aperture,
            dataType = 4,
            rawValue = rawValue,
            displayValue = displayValue,
            writable = true,
            options = options.map { CameraPropertyOption(it.first, it.second) },
        )

    /** A camera and the page's view of it: every write is recorded and answered with the new value. */
    private class Dial(initial: CameraShootingProperty) {
        var property by mutableStateOf(initial)
        var writingKey by mutableStateOf<CameraShootingPropertyKey?>(null)
        val writes = mutableListOf<Pair<CameraShootingPropertyKey, Long>>()
        var closed = 0

        fun set(key: CameraShootingPropertyKey, value: Long) {
            writes += key to value
            // The camera answers with the value and the name it has for it.
            property = property.copy(
                rawValue = value,
                displayValue = property.options.firstOrNull { it.rawValue == value }?.label ?: property.displayValue,
            )
        }
    }

    private fun showDial(dial: Dial, fontScale: Float = 1f) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            CameraGpsTheme(darkTheme = true) {
                GlassBackground(contentIsBackdropSource = false) {
                    RemoteHorizontalDialDeck(
                        property = dial.property,
                        propertiesState = CameraPropertiesState(
                            properties = listOf(dial.property),
                            batteryPercent = 82,
                            remainingShots = 1240,
                            canWrite = true,
                            writingKey = dial.writingKey,
                        ),
                        onSetProperty = dial::set,
                        onClose = { dial.closed++ },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    )
                }
            }
        }
    }

    @Test
    fun dialShowsRawValueAbsentFromOptionsUntilUserActs() {
        // The camera reports f/2.4 but offers only f/1.4 and f/4. Nothing may "correct" the camera.
        val dial = Dial(aperture(240L, "f/2.4", listOf(140L to "f/1.4", 400L to "f/4")))
        showDial(dial)
        compose.waitForIdle()
        val scale = compose.onNodeWithTag(RemoteDialScaleTag)
        scale.assert(hasStateDescription("f/2.4"))
        scale.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ProgressBarRangeInfo))
        scale.assert(SemanticsMatcher.keyNotDefined(SemanticsActions.SetProgress))
        assertEquals("opening the dial wrote for the camera", emptyList<Pair<CameraShootingPropertyKey, Long>>(), dial.writes)

        // TalkBack hears the real value and gets one explicit way forward, never a made-up position.
        val offered = scale.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Select first available value"), offered.map { it.label })
        offered.single().action()
        assertEquals(listOf(CameraShootingPropertyKey.Aperture to 140L), dial.writes)
        compose.waitForIdle()
        scale.assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ProgressBarRangeInfo,
                ProgressBarRangeInfo(0f, 0f..1f, 0),
            ),
        )
        scale.assert(SemanticsMatcher.keyNotDefined(SemanticsActions.CustomActions))

        // With no stops at all there is nothing to adjust, and nothing is written for it either.
        compose.runOnIdle { dial.property = dial.property.copy(options = emptyList()) }
        scale.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ProgressBarRangeInfo))
        scale.assert(SemanticsMatcher.keyNotDefined(SemanticsActions.SetProgress))
        assertEquals(1, dial.writes.size)
    }

    @Test
    fun dialAdjustsOnceAndExposesRealReadout() {
        val stops = listOf(140L to "f/1.4", 240L to "f/2.4", 400L to "f/4")
        val dial = Dial(aperture(240L, "f/2.4", stops))
        showDial(dial)
        compose.waitForIdle()
        // Opening the dial and following the camera's value is silent.
        assertEquals(emptyList<Pair<CameraShootingPropertyKey, Long>>(), dial.writes)
        val scale = compose.onNodeWithTag(RemoteDialScaleTag)
        scale.assert(hasContentDescription("Aperture"))
        scale.assert(hasStateDescription("f/2.4"))
        // f/2.4 is the middle of f/1.4 · f/2.4 · f/4.
        assertEquals(ProgressBarRangeInfo(1f, 0f..2f, 1), scale.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo])
        // The readout line is the camera's value and is announced politely.
        compose.onNodeWithContentDescription("f/2.4").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
        )

        // An adjustment past the last stop is refused.
        scale.performSemanticsAction(SemanticsActions.SetProgress) { assertEquals(false, it(2.6f)) }
        compose.waitForIdle()
        assertEquals(0, dial.writes.size)

        // One adjustment to another stop is one write...
        scale.performSemanticsAction(SemanticsActions.SetProgress) { assertEquals(true, it(1.6f)) }
        compose.waitForIdle()
        assertEquals(listOf(CameraShootingPropertyKey.Aperture to 400L), dial.writes)
        // ...and the readout follows the camera's answer.
        compose.onNodeWithContentDescription("f/4").assertExists()
        compose.onNodeWithContentDescription("f/2.4").assertDoesNotExist()

        // Landing again on the value the camera has writes nothing more.
        scale.performSemanticsAction(SemanticsActions.SetProgress) { assertEquals(true, it(2f)) }
        compose.waitForIdle()
        assertEquals(1, dial.writes.size)

        // A new order of stops is followed silently...
        compose.runOnIdle { dial.property = dial.property.copy(options = dial.property.options.reversed()) }
        compose.waitForIdle()
        assertEquals(ProgressBarRangeInfo(0f, 0f..2f, 1), scale.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo])
        assertEquals(1, dial.writes.size)

        // ...a tap on a stop the camera is not on writes exactly once...
        compose.onNodeWithTag(RemoteDialStopTagPrefix + 2).performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(
            listOf(CameraShootingPropertyKey.Aperture to 400L, CameraShootingPropertyKey.Aperture to 140L),
            dial.writes,
        )

        // ...an arrow step off the end does nothing, one step back writes once more...
        scale.performKeyInput { pressKey(Key.DirectionRight) }
        compose.waitForIdle()
        assertEquals(2, dial.writes.size)
        scale.performKeyInput { pressKey(Key.DirectionLeft) }
        compose.waitForIdle()
        assertEquals(CameraShootingPropertyKey.Aperture to 240L, dial.writes.last())
        assertEquals(3, dial.writes.size)

        // ...and closing asks for nothing.
        compose.onNodeWithText("Done").performClick()
        assertEquals(1, dial.closed)
        assertEquals(3, dial.writes.size)
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp")
    fun doubleScaleReadoutDoesNotIntersectActions() {
        // A value with no short name of its own: the readout is the camera's words, and they are long.
        val longValue = "Fluorescent daylight white balance preset"
        val dial = Dial(
            CameraShootingProperty(
                key = CameraShootingPropertyKey.WhiteBalance,
                dataType = 0x10,
                rawValue = 0x9999L,
                displayValue = longValue,
                writable = true,
                options = listOf(
                    CameraPropertyOption(0x0002, "Auto"),
                    CameraPropertyOption(0x0004, "Daylight"),
                ),
            ),
        )
        showDial(dial, fontScale = 2f)
        compose.waitForIdle()
        val readout = compose.onNodeWithContentDescription(longValue).fetchSemanticsNode().boundsInRoot
        val done = compose.onNodeWithText("Done").fetchSemanticsNode().boundsInRoot
        val ruler = compose.onNodeWithTag(RemoteDialScaleTag).fetchSemanticsNode().boundsInRoot
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        // Its own line: under the actions, above the ruler and inside the window.
        assertEquals(true, readout.top >= done.bottom)
        assertEquals(true, readout.bottom <= ruler.top)
        assertEquals(true, readout.left >= root.left && readout.right <= root.right)
        // Wrapped, not cut, while what is read out stays the real value.
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(longValue, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(layouts)
        }
        assertEquals(false, layouts.single().hasVisualOverflow)
        assertEquals(true, layouts.single().lineCount >= 2)
        compose.onNodeWithTag(RemoteDialScaleTag).assert(hasStateDescription(longValue))
        // The actions keep their full height at 200%.
        assertEquals(true, done.height >= with(compose.density) { 48.dp.toPx() })
    }

    @Test
    fun propertyCellsSayReadOnlyOrWritingAndOnlyWritableOnesAct() {
        val properties = mutableStateOf(
            CameraPropertiesState(
                canWrite = true,
                properties = listOf(
                    // A primary-bar property the camera does not let this mode change.
                    CameraShootingProperty(
                        key = CameraShootingPropertyKey.ShutterSpeed,
                        dataType = 0x0004,
                        rawValue = 0x0140,
                        displayValue = "1/320",
                        writable = false,
                    ),
                    aperture(240L, "f/2.4", listOf(140L to "f/1.4", 240L to "f/2.4", 400L to "f/4")),
                ),
            ),
        )
        val clicked = mutableListOf<CameraShootingPropertyKey>()
        compose.setContent {
            CameraGpsTheme(darkTheme = true) {
                GlassBackground(contentIsBackdropSource = false) {
                    RemoteExposureBar(
                        propertiesState = properties.value,
                        activeDialKey = null,
                        onSelectKey = { clicked += it },
                    )
                }
            }
        }
        // A read-only cell is property, value and "read-only" in one thing, with nothing to press.
        compose.onNode(hasText("1/320")).assert(hasStateDescription("Read-only")).assertHasNoClickAction()
        // A writable cell says nothing extra and opens the dial.
        val cell = compose.onNode(hasText("f/2.4"))
        cell.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        cell.performClick()
        assertEquals(listOf(CameraShootingPropertyKey.Aperture), clicked)
        // While its value is being written the cell says so next to its name (the value makes way
        // for a spinner); the action stays.
        compose.runOnIdle { properties.value = properties.value.copy(writingKey = CameraShootingPropertyKey.Aperture) }
        compose.onNode(hasText("Aperture")).assert(hasStateDescription("Writing")).performClick()
        assertEquals(2, clicked.size)
    }

    @Test
    fun readOnlyStripNamesEveryValueItShows() {
        var opened = 0
        val properties = CameraPropertiesState(
            properties = listOf(
                CameraShootingProperty(
                    key = CameraShootingPropertyKey.ExposureProgram,
                    dataType = 6,
                    rawValue = 131075L,
                    displayValue = "A",
                    writable = false,
                ),
            ),
        )
        compose.setContent {
            CameraGpsTheme(darkTheme = true) {
                GlassBackground(contentIsBackdropSource = false) {
                    RemoteTopReadOnlyStrip(propertiesState = properties, onOpenMore = { opened++ })
                }
            }
        }
        // The strip is one control that opens the settings; the value it shows is named with its property.
        val strip = compose.onNode(hasContentDescription("Mode, A"))
        strip.assert(hasText("A"))
        strip.performClick()
        assertEquals(1, opened)
    }

    // --- D4: the more panel's own overlay entry owns its backdrop pause until the shell is gone ---

    @Test
    fun theMorePanelOwnsItsPauseUntilItsShellIsGone() {
        val clock = BackdropClock().apply {
            setForeground(true)
            setFocused(true)
        }
        var mounted by mutableStateOf(true)
        frame.value = WifiLiveViewFrame(ImageBitmap(32, 32))
        state.value = state.value.copy(preview = WifiPreviewStatus.Streaming, hasLiveView = true)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalBackdropClock provides clock) {
                ProvideAlphaMotion(visible = true, platformScale = 1f) {
                    CameraGpsTheme(darkTheme = false) {
                        GlassBackground(contentIsBackdropSource = false) {
                            if (mounted) {
                                RemoteLiveView(
                                    state.value, frame, onBack = {},
                                    onProbe = {}, onShutter = {}, onRetryLiveView = {},
                                )
                            }
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertTrue("live_view" in clock.playback.value.pausedBy)

        compose.onNodeWithContentDescription("More camera settings").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertTrue("more_settings" in clock.playback.value.pausedBy)
        assertTrue("live_view" in clock.playback.value.pausedBy)

        compose.onNodeWithContentDescription("Close").performClick()
        // Click → recompose → disposal closes the entry → the exit shell takes over.
        repeat(3) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        // The body is gone at once; the empty shell keeps the panel's pause until it is removed.
        compose.onNodeWithText("Read camera properties into session summary").assertDoesNotExist()
        assertTrue("more_settings" in clock.playback.value.pausedBy)
        assertTrue("live_view" in clock.playback.value.pausedBy)

        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        assertFalse("more_settings" in clock.playback.value.pausedBy)
        assertTrue("live_view" in clock.playback.value.pausedBy)

        compose.runOnIdle {
            mounted = false
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        assertFalse("live_view" in clock.playback.value.pausedBy)
    }
}
