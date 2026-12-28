package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import com.sasch.cameragps.sharednew.remote.wifi.CameraWifiCredentials
import com.sasch.cameragps.sharednew.remote.wifi.DateGroup
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraPhoto
import com.sasch.cameragps.sharednew.remote.wifi.WifiFormatPolicy
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferState
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiPhotoBrowserState
import com.sasch.cameragps.sharednew.remote.wifi.WifiPhotoDownload
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteController
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.components.motion.rememberCompositionSettled
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrowserMotionComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(effectContext = durationScale))
    private val registry = CameraSessionRegistry()
    private val controller = WifiRemoteController(
        CoroutineScope(Dispatchers.Main), registry, { _, _ -> error("No camera connection expected") }, {}, {},
    )
    private val model = WifiRemoteViewModel("AA:BB:CC:DD:EE:FF", controller)
    private val dates = (1..28).map { DateGroup("2026-11-${it.toString().padStart(2, '0')}", 1) }
    private val photos = (1L..60).map { handle ->
        WifiCameraPhoto(handle, "PHOTO_$handle.JPG", 200_000, "image/jpeg", "", captureId = "capture-$handle")
    }
    private val dayList = WifiPhotoBrowserState(open = true, dates = dates)
    private val dayGrid = dayList.copy(dateKey = dates[14].key, photos = photos)
    private val preparing = WifiConnectionFrame.Progress(WifiConnectStep.PrepareCamera)
    private val canvas get() = compose.onNodeWithTag("motion_canvas")

    @Test
    fun connectionCardMeasuresAtOnceAndEntersOverTheMediumPace() {
        var frame by mutableStateOf<WifiConnectionFrame?>(null)
        show { ConnectionCard(frame) }
        val point = bounds(canvas).center + Offset(-138f, -100f)
        val background = pixel(point)
        commit { frame = preparing }
        val slot = compose.onNodeWithTag("connection_slot", useUnmergedTree = true)
        val slotBefore = bounds(slot)
        val cancel = compose.onNodeWithText("Cancel").assertHasClickAction()
        val starting = bounds(cancel)
        assertEquals(background, pixel(point))
        assertEquals(bounds(canvas), slotBefore)

        advance(MotionTokens.MediumMs / 2)
        val middle = pixel(point)
        advance(MotionTokens.MediumMs / 2)
        val finished = bounds(cancel)
        val opaque = pixel(point)
        assertEquals(slotBefore, bounds(slot))
        assertEquals(starting.size, finished.size)
        assertEquals(starting.left, finished.left, 0.1f)
        assertEquals(MotionTokens.PanelShift.value, starting.top - finished.top, 0.1f)
        assertTrue(distance(background, middle) > 0.01f)
        assertTrue(distance(background, middle) < distance(background, opaque))

        commit { frame = null }
        commit {
            durationScale.scaleFactor = 0f
            frame = preparing
        }
        assertEquals(finished, bounds(cancel))
        assertEquals(opaque, pixel(point))
    }

    @Test
    fun readyRemovesCancelInputAndSemanticsBeforeItsShortFadeFinishes() {
        var frame by mutableStateOf<WifiConnectionFrame>(preparing)
        var cancels = 0
        show { ConnectionCard(frame) { cancels++ } }
        val cancel = compose.onNodeWithText("Cancel").assertHasClickAction()
        val button = bounds(cancel)
        val point = Offset(button.left + 24f, button.center.y)

        commit { frame = WifiConnectionFrame.Ready }
        cancel.assertDoesNotExist()
        compose.onAllNodes(hasClickAction()).assertCountEquals(0)
        val start = pixel(point)
        advance(MotionTokens.ShortMs / 2)
        val middle = pixel(point)
        advance(MotionTokens.ShortMs / 2)
        val end = pixel(point)
        assertTrue(distance(end, middle) > 0.005f)
        assertTrue(distance(end, middle) < distance(end, start))

        commit { durationScale.scaleFactor = 0f }
        assertEquals(end, pixel(point))
        canvas.performTouchInput { click(button.center - bounds(canvas).topLeft) }
        assertEquals(0, cancels)
    }

    @Test
    fun enteringTheDayShiftsHorizontallyAndReturningPreservesTheDateScroll() {
        var state by mutableStateOf(browserState(dayList))
        showBrowser { state }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(14)
        val date = compose.onNodeWithText(dates[14].key)
        val saved = bounds(date)

        commit { state = browserState(dayGrid) }
        date.assertDoesNotExist()
        val tile = compose.onNodeWithContentDescription("PHOTO_1").assertExists()
        val first = bounds(tile)
        advance(MotionTokens.MediumMs / 2)
        val middle = bounds(tile)
        advance(MotionTokens.MediumMs / 2)
        val last = bounds(tile)
        assertEquals(MotionTokens.AnchorShift.value, first.left - last.left, 0.1f)
        assertTrue(middle.left in last.left..<first.left)
        assertEquals(first.top, last.top, 0.1f)
        assertEquals(first.size, last.size)

        commit { state = browserState(dayList) }
        tile.assertDoesNotExist()
        assertEquals(-MotionTokens.AnchorShift.value, bounds(date).left - saved.left, 0.1f)
        advance(MotionTokens.MediumMs)
        val returned = bounds(date)
        assertEquals(saved.left, returned.left, 0.1f)
        assertEquals(saved.top, returned.top, 0.1f)
    }

    @Test
    fun footerReservesItsFinalHeightInItsFirstLayout() {
        var visible by mutableStateOf(false)
        var footerHeight = 0.dp
        show {
            PhotoBrowserLayout(
                showFooter = visible,
                settled = rememberCompositionSettled(),
                content = { height ->
                    SideEffect { footerHeight = height }
                    Box(Modifier.fillMaxSize())
                },
            ) {
                Box(Modifier.fillMaxWidth().height(80.dp).testTag("footer"))
            }
        }
        assertEquals(0.dp, footerHeight)
        commit { visible = true }
        val footer = compose.onNodeWithTag("footer")
        val starting = bounds(footer)
        assertEquals(80.dp, footerHeight)
        advance(MotionTokens.MediumMs / 2)
        assertEquals(80.dp, footerHeight)
        advance(MotionTokens.MediumMs / 2)
        assertEquals(80.dp, footerHeight)
        assertEquals(starting.height, bounds(footer).height, 0.1f)
        assertEquals(MotionTokens.AnchorShift.value, starting.top - bounds(footer).top, 0.1f)
        commit { visible = false }
        footer.assertDoesNotExist()
        assertEquals(0.dp, footerHeight)
    }

    @Test
    fun showingFooterDoesNotMoveTheGridAnchorAndReplacingItLeavesOnlyCurrentActions() {
        var state by mutableStateOf(browserState(dayGrid))
        showBrowser { state }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(12)
        val tile = compose.onNodeWithContentDescription("PHOTO_13")
        val anchor = bounds(tile)

        fun publish(next: WifiRemoteState) {
            registry.upsert(model.identifier) { it.copy(wifiRemote = next) }
            state = next
        }
        var requested = emptySet<WifiPhotoDownload>()
        commit {
            publish(state)
            model.togglePhotoSelection("capture-1")
            model.requestBatchDownload(WifiFormatPolicy.JpegOnly, state) { downloads ->
                requested = downloads.toSet()
                publish(state.copy(imageTransfer = WifiImageTransferState(
                    WifiImageTransferStatus.Downloading, filename = photos.first().filename,
                )))
            }
        }
        val cancel = compose.onNodeWithContentDescription("Cancel").assertHasClickAction()
        val dismiss = compose.onNodeWithContentDescription("Dismiss")
        dismiss.assertDoesNotExist()
        assertEquals(anchor, bounds(tile))
        advance(MotionTokens.MediumMs / 2)
        assertEquals(anchor, bounds(tile))
        advance(MotionTokens.MediumMs / 2)
        assertEquals(anchor, bounds(tile))

        commit {
            publish(state.copy(
                imageTransfer = WifiImageTransferState(
                    WifiImageTransferStatus.Saved, completedFiles = 1, totalFiles = 1,
                ),
                photoBrowser = state.photoBrowser.copy(savedDownloads = requested),
            ))
        }
        cancel.assertDoesNotExist()
        dismiss.assertHasClickAction()
        compose.onNodeWithText("Downloaded 1").assertExists()
        advance(MotionTokens.ShortMs / 2)
        cancel.assertDoesNotExist()
        dismiss.assertHasClickAction()
        assertEquals(anchor, bounds(tile))
    }

    @Test
    fun hiddenManualJoinImmediatelyDiscardsCredentialFields() {
        val password = "camera-test-password"
        var state by mutableStateOf(WifiRemoteState())
        show {
            GlassBackground {
                WifiConnectFallbackContent(
                    state = state,
                    supportsAutomaticConnection = false,
                    supportsManualSetup = true,
                    supportsAddressDiscovery = false,
                    host = "",
                    onHostChange = {},
                    manual = false,
                    onToggleManual = {},
                    onAutoConnect = {},
                    onManualConnect = {},
                    onWifiSettings = {},
                    onContinueManualJoin = {},
                    onDisconnect = {},
                    networkPermissionMessage = "Network permission required.",
                )
            }
        }

        commit {
            state = WifiRemoteState(
                phase = WifiRemotePhase.AwaitingManualNetwork,
                manualNetwork = CameraWifiCredentials("Test camera", password, null),
            )
        }
        val passwordField = compose.onNodeWithContentDescription("Wi-Fi password").assertExists()
        val credentialText = compose.onNodeWithText(password, useUnmergedTree = true)
        credentialText.assertExists()
        commit { state = WifiRemoteState(phase = WifiRemotePhase.OpeningSession) }
        passwordField.assertDoesNotExist()
        credentialText.assertDoesNotExist()
        compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText),
            useUnmergedTree = true,
        ).assertCountEquals(0)
    }

    @Composable
    private fun ConnectionCard(frame: WifiConnectionFrame?, onCancel: () -> Unit = {}) {
        val settled = rememberCompositionSettled()
        if (frame != null) {
            WifiConnectionOverlay(
                frame, "Network permission required.", onCancel, {}, onAppSettings = null,
                modifier = Modifier.testTag("connection_slot"),
                totalSteps = WifiConnectStep.entries.size,
                enterCard = settled,
            )
        }
    }

    private fun browserState(browser: WifiPhotoBrowserState) =
        WifiRemoteState(phase = WifiRemotePhase.Ready, photoBrowser = browser)

    private fun showBrowser(state: () -> WifiRemoteState) = show {
        GlassBackground(contentIsBackdropSource = false) {
            WifiPhotoBrowser(state(), model, onDownload = { error("No download expected") }, onGridOptionsChange = {})
        }
    }

    private fun show(content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                CameraGpsTheme {
                    Box(Modifier.fillMaxSize().background(Color.Black).testTag("motion_canvas")) { content() }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun commit(change: () -> Unit) {
        compose.runOnIdle {
            change()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun advance(millis: Int) {
        compose.mainClock.advanceTimeBy(millis.toLong())
        // The first dispatched frame sets the animation's time origin.
        compose.mainClock.advanceTimeByFrame()
    }

    private fun bounds(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().boundsInRoot

    private fun pixel(point: Offset): Color {
        val local = point - bounds(canvas).topLeft
        return canvas.captureToImage().toPixelMap()[local.x.roundToInt(), local.y.roundToInt()]
    }

    private fun distance(a: Color, b: Color) =
        abs(a.red - b.red) + abs(a.green - b.green) + abs(a.blue - b.blue)
}
