package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import com.sasch.cameragps.sharednew.remote.wifi.CatalogSnapshot
import com.sasch.cameragps.sharednew.remote.wifi.ExifTestData
import com.sasch.cameragps.sharednew.remote.wifi.PhotoExif
import com.sasch.cameragps.sharednew.remote.wifi.PhotoMetadataState
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraCapture
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraPhoto
import com.sasch.cameragps.sharednew.remote.wifi.WifiDownloadFormatSetting
import com.sasch.cameragps.sharednew.remote.wifi.WifiFormatPolicy
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferState
import com.sasch.cameragps.sharednew.remote.wifi.WifiLoggingTest
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteConnection
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteController
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.remote.wifi.groupCameraPhotos
import com.sasch.cameragps.sharednew.remote.wifi.toBasicMetadata
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.motion.LocalSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.components.motion.SceneTransitionHost
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.GlassTokens
import com.sasch.cameragps.sharednew.ui.theme.WindowClass
import java.util.Collections
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The portrait details drawer in real Compose on the JVM (Robolectric):
 *  - opening / closing it does not recompose the photo, info strip or filmstrip slots of the
 *    layout below (composition counters inside the slots, [ViewerBody] driven directly);
 *  - the full [WifiPhotoViewer] reads the shown photo's EXIF header once after the debounce
 *    without the drawer, and opening / closing the drawer issues no further camera read and does
 *    not recompose the viewer's page scope, its layout, the real pager, its page or the filmstrip
 *    ([LocalViewerCompositionProbe]). Checked by mutation: reading the drawer flag in the page
 *    scope makes this test fail;
 *  - the sheet's transition follows the motion policy: with a system scale of zero, also when it
 *    drops mid-enter or mid-exit, the end state shows within two frames and the modal gate is
 *    released (the drawer samples give the policy a visible window and a mutable scale);
 *  - the accessibility dismiss action is the close button's, and a finished exit returns the
 *    focus to the opener once; a photo that vanishes releases the gate with no exit to wait for;
 *  - at double text size on a narrow phone the exposure grid wraps instead of being cut.
 * The look of the sheet is a device check.
 */
@RunWith(RobolectricTestRunner::class)
// A phone in portrait (class A): Robolectric's default 320 × 470 dp window would be class C.
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerDetailsDrawerComposeTest : WifiLoggingTest() {
    /** The system's animation scale of these samples; the sheet's transition follows it. */
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule
    val compose = createComposeRule(ComposeUiTestConfig(effectContext = durationScale))

    private lateinit var inputModes: InputModeManager

    private val paneTitle = "Photo details"
    private fun pane() = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, paneTitle)

    private val photos = listOf(
        WifiCameraPhoto(42, "A.JPG", 5_000_000, "image/jpeg", "20260101T120000", captureId = "a", width = 6000, height = 4000),
        WifiCameraPhoto(43, "A.ARW", 25_000_000, "image/x-sony-arw", "20260101T120000", captureId = "a"),
        WifiCameraPhoto(44, "B.JPG", 4_000_000, "image/jpeg", "20260101T120100", captureId = "b"),
    )

    // ---- recomposition scope -----------------------------------------------------------------------

    @Test
    fun togglingTheDrawerDoesNotRecomposeThePhotoOrTheFilmstrip() {
        var photoCompositions = 0
        var stripCompositions = 0
        var filmCompositions = 0
        val drawer = ViewerDrawerState(initiallyOpen = false)
        val capture = WifiCameraCapture("a", photos.take(2))
        val parts = ViewerParts(
            title = "A.JPG", capturedAt = null, position = "1 / 2", selectedCount = 0,
            info = viewerInfoStrip(capture, WifiFormatPolicy.Original),
            capture = capture, image = null as ImageBitmap?,
            metadata = MutableStateFlow<PhotoMetadataState>(PhotoMetadataState.Idle),
            download = null, transfer = WifiImageTransferState(), selected = false, selectEnabled = true,
            onBack = {}, onToggleSelected = {}, onDownload = {}, onCancel = {},
            onOpenDetails = { drawer.show() },
        )
        val stripFocus = FocusRequester()
        val photo: @Composable (Modifier) -> Unit = { modifier ->
            SideEffect { photoCompositions++ }
            Box(modifier.fillMaxSize())
        }
        val strip: @Composable (Modifier) -> Unit = { modifier ->
            SideEffect { stripCompositions++ }
            Box(modifier)
        }
        val film: @Composable (Modifier) -> Unit = { modifier ->
            SideEffect { filmCompositions++ }
            Box(modifier)
        }
        compose.setContent {
            CameraGpsTheme(darkTheme = true) {
                GlassBackground {
                    ViewerBody(WindowClass.Portrait, parts, drawer, stripFocus, photo, strip, film)
                }
            }
        }
        compose.waitForIdle()
        val before = Triple(photoCompositions, stripCompositions, filmCompositions)
        // The portrait layout has no info strip any more (v0.15.0): its slot is never composed.
        assertTrue("slots composed once at least: $before", before.first > 0 && before.second == 0 && before.third > 0)
        compose.onAllNodes(pane()).assertCountEquals(0)

        compose.runOnIdle { drawer.show() }
        compose.waitForIdle()
        compose.onNode(pane()).assertExists()
        assertEquals("opening", before, Triple(photoCompositions, stripCompositions, filmCompositions))

        compose.runOnIdle { drawer.hide() }
        compose.waitForIdle()
        compose.onAllNodes(pane()).assertCountEquals(0)
        assertEquals("closing", before, Triple(photoCompositions, stripCompositions, filmCompositions))
    }

    // ---- extended read independent of the drawer -----------------------------------------------------

    private inner class Connection : WifiRemoteConnection {
        override val cameraName = "Test camera"
        override val canCapture = false
        override val canTransferImages = true
        override val hasLiveViewStream = false
        val heads: MutableList<Long> = Collections.synchronizedList(mutableListOf())
        private val snapshot by lazy { CatalogSnapshot.of(groupCameraPhotos(photos)) }
        override suspend fun openCatalog() = snapshot.dates
        override suspend fun dayPhotos(dateKey: String) = snapshot.day(dateKey)
        override suspend fun photoPreview(handle: Long): ImageBitmap? = null
        override suspend fun photoMetadataHead(handle: Long, length: Int): ByteArray {
            heads += handle
            return ExifTestData.jpeg(ExifTestData.sampleExif())
        }
        override val images: Flow<ImageBitmap> = emptyFlow()
        override val lost: Flow<Unit> = flow { awaitCancellation() }
        override suspend fun capture() = error("unused")
        override suspend fun close() {}
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = scope.cancel()

    /** Main-thread composition counts of the real viewer's slots ([LocalViewerCompositionProbe]). */
    private val compositions = mutableMapOf<String, Int>()

    @Test
    fun theShownPhotoIsReadOnceWithoutTheDrawerAndTogglingItReadsNothingMore() {
        val connection = Connection()
        val controller = WifiRemoteController(scope, CameraSessionRegistry(), { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        compose.waitUntil(5_000) { controller.sessions.value["CAMERA"]?.wifiRemote?.phase == WifiRemotePhase.Ready }
        controller.browseDates("camera")
        compose.waitUntil(5_000) {
            controller.sessions.value["CAMERA"]?.wifiRemote?.photoBrowser?.dates?.isNotEmpty() == true
        }
        controller.browseDate("camera", "2026-01-01")
        compose.waitUntil(5_000) {
            controller.sessions.value["CAMERA"]?.wifiRemote?.photoBrowser?.photos?.isNotEmpty() == true
        }
        compose.runOnIdle { model.previewPhoto("a") }
        compose.setContent {
            val sessions by controller.sessions.collectAsState()
            val state = sessions["CAMERA"]?.wifiRemote ?: WifiRemoteState()
            CameraGpsTheme {
                GlassBackground(contentIsBackdropSource = false) {
                    CompositionLocalProvider(LocalViewerCompositionProbe provides { slot -> compositions.merge(slot, 1, Int::plus) }) {
                        // JPG + RAW: the strip reads "JPG + RAW · size" (ask each time would list each format).
                        if (model.viewedPhotoIndex != null) {
                            WifiPhotoViewer(state, model, onDownload = {}, downloadFormat = WifiDownloadFormatSetting.JpgRaw)
                        }
                    }
                }
            }
        }
        // Staying on the photo: one header read after the debounce, drawer closed.
        compose.waitUntil(5_000) { connection.heads.isNotEmpty() }
        compose.waitUntil(5_000) {
            (controller.metadata.value as? PhotoMetadataState.Ready)?.metadata?.extendedRead == true
        }
        compose.onAllNodes(pane()).assertCountEquals(0)
        assertEquals(listOf(42L), connection.heads.toList())
        compose.waitForIdle()
        val settled = compose.runOnIdle { compositions.toMap() }
        assertTrue("the real pager, its page and the filmstrip were counted: $settled",
            listOf("viewer", "layout", "pager", "page", "filmstrip").all { (settled[it] ?: 0) > 0 })

        // Open the drawer from the EXIF bar: the details show the cached data, no new read.
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG).performClick()
        compose.waitForIdle()
        compose.onNode(pane()).assertExists()
        assertEquals("opening reads nothing more", listOf(42L), connection.heads.toList())
        assertEquals("opening recomposes neither the page scope, the layout, the pager nor the filmstrip", settled, compose.runOnIdle { compositions.toMap() })

        compose.onNodeWithContentDescription("Close photo details").performClick()
        compose.waitForIdle()
        compose.onAllNodes(pane()).assertCountEquals(0)
        assertEquals("closing reads nothing more", listOf(42L), connection.heads.toList())
        assertEquals("closing recomposes neither the page scope, the layout, the pager nor the filmstrip", settled, compose.runOnIdle { compositions.toMap() })
    }

    /** The handles a keyboard-driven portrait viewer hands back to its test. */
    private data class KeyboardViewer(val drawer: ViewerDrawerState, val stripFocus: FocusRequester)

    /**
     * A portrait viewer of "A.JPG" whose details drawer starts closed, composed under the stopped
     * clock with the EXIF bar focused in keyboard mode; the bar's action opens the drawer.
     */
    private fun keyboardDrivenPortraitViewer(): KeyboardViewer {
        val drawer = ViewerDrawerState(initiallyOpen = false)
        val capture = WifiCameraCapture("a", photos.take(2))
        val parts = ViewerParts(
            title = "A.JPG", capturedAt = null, position = "1 / 2", selectedCount = 0,
            info = viewerInfoStrip(capture, WifiFormatPolicy.Original),
            capture = capture, image = null as ImageBitmap?,
            metadata = MutableStateFlow<PhotoMetadataState>(PhotoMetadataState.Idle),
            download = null, transfer = WifiImageTransferState(), selected = false, selectEnabled = true,
            onBack = {}, onToggleSelected = {}, onDownload = {}, onCancel = {},
            onOpenDetails = { drawer.show() },
        )
        val stripFocus = FocusRequester()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            inputModes = LocalInputModeManager.current
            AnimatedViewer {
                ViewerBody(
                    windowClass = WindowClass.Portrait,
                    parts = parts,
                    drawer = drawer,
                    stripFocus = stripFocus,
                    photo = { modifier -> Box(modifier.fillMaxSize()) },
                    strip = { modifier -> Box(modifier) },
                    film = { modifier -> Box(modifier) },
                )
            }
        }
        compose.mainClock.advanceTimeBy(100)
        // Keyboard mode: a click is a focus target for D-pad and keyboard users (in touch mode
        // the request is refused and nothing is focused, as on any other button).
        compose.runOnIdle { inputModes.requestInputMode(InputMode.Keyboard); stripFocus.requestFocus() }
        return KeyboardViewer(drawer, stripFocus)
    }

    @Test
    fun exitAnimationKeepsModalGateAndDefersStripFocusUntilFinished() {
        val (drawer, stripFocus) = keyboardDrivenPortraitViewer()
        advance(50)
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG, useUnmergedTree = true).assertIsFocused()

        commit { drawer.show() }
        advance(VIEWER_DETAILS_ENTER_MILLIS + 50L)
        compose.onNode(pane()).assertExists()

        // Start closing: mid-exit (< VIEWER_DETAILS_EXIT_MILLIS), the modal gate stays active
        // and the opener (the EXIF bar) does not get its focus back yet.
        commit { drawer.hide() }
        advance(VIEWER_DETAILS_EXIT_MILLIS / 2L)
        compose.onNode(pane()).assertExists()
        // Keyboard mode: a click is a focus target for D-pad and keyboard users (in touch mode
        // the request is refused and nothing is focused, as on any other button).
        compose.runOnIdle { inputModes.requestInputMode(InputMode.Keyboard); stripFocus.requestFocus() }
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG, useUnmergedTree = true).assertIsNotFocused()

        // Finish exit animation: drawer leaves and the EXIF bar regains focus.
        advance(VIEWER_DETAILS_EXIT_MILLIS + 64L)
        compose.waitForIdle()
        compose.onAllNodes(pane()).assertCountEquals(0)
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG, useUnmergedTree = true).assertIsFocused()

        // The focus is the bar's own click, the only focus target on it: Enter opens the drawer again.
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG, useUnmergedTree = true).performKeyInput { pressKey(Key.Enter) }
        advance(VIEWER_DETAILS_ENTER_MILLIS + 50L)
        compose.onNode(pane()).assertExists()
    }

    @Test
    fun reopeningMidExitReRequestsSheetFocus() {
        val (drawer) = keyboardDrivenPortraitViewer()
        compose.runOnIdle { drawer.show() }
        compose.mainClock.advanceTimeBy(VIEWER_DETAILS_ENTER_MILLIS + 50L)
        compose.onNode(pane()).assertExists()
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG, useUnmergedTree = true).assertIsNotFocused()

        // Close and then reopen mid-exit before VIEWER_DETAILS_EXIT_MILLIS elapses.
        compose.runOnIdle { drawer.hide() }
        compose.mainClock.advanceTimeBy(VIEWER_DETAILS_EXIT_MILLIS / 2L)
        compose.runOnIdle { drawer.show() }
        compose.mainClock.advanceTimeBy(VIEWER_DETAILS_ENTER_MILLIS + 50L)
        compose.onNode(pane()).assertExists()
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG, useUnmergedTree = true).assertIsNotFocused()
    }

    @Test
    fun pendingExifExposesOnePoliteAnnouncementAndNoPlaceholderText() {
        val capture = groupCameraPhotos(photos).first()
        val drawer = ViewerDrawerState(initiallyOpen = true)
        val parts = ViewerParts(
            title = capture.name, capturedAt = null, position = null, selectedCount = 0,
            info = null, capture = capture, image = null,
            metadata = MutableStateFlow(PhotoMetadataState.Loading(capture.preview.handle, null)),
            download = null, transfer = WifiImageTransferState(), selected = false, selectEnabled = false,
            onBack = {}, onToggleSelected = {}, onDownload = {}, onCancel = {}, onOpenDetails = null,
        )
        compose.setContent {
            val stripFocus = remember { FocusRequester() }
            CameraGpsTheme {
                GlassBackground {
                    ViewerBody(
                        WindowClass.Portrait, parts, drawer, stripFocus,
                        photo = { Box(it.fillMaxSize()) }, strip = {}, film = {},
                    )
                }
            }
        }
        val live = SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)
        val reading = SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Reading photo info…"))
        compose.onAllNodes(live and hasAnyAncestor(pane())).assertCountEquals(1)
        compose.onNode(reading and SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertExists()
        val hidden = SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility)
        val cleared = SemanticsMatcher("cleared semantics") { it.config.isClearingSemantics }
        val details = hasAnyAncestor(pane())
        compose.onAllNodes(cleared and details and !reading and !hidden, useUnmergedTree = true)
            .assertCountEquals(0)
        compose.onAllNodes(hasText("—") and details and !hasAnyAncestor(cleared), useUnmergedTree = true)
            .assertCountEquals(0)
    }

    // ---- motion policy, dismiss action, large text -------------------------------------------------

    /** Motion on, with the system scale read from [durationScale]; the dark viewer theme. */
    @Composable
    private fun AnimatedViewer(content: @Composable () -> Unit) {
        ProvideAlphaMotion(visible = true, platformScale = 1f) {
            CameraGpsTheme(darkTheme = true) { GlassBackground { content() } }
        }
    }

    private fun detailsParts(
        drawer: ViewerDrawerState,
        capture: WifiCameraCapture,
        metadata: MutableStateFlow<PhotoMetadataState> = MutableStateFlow(PhotoMetadataState.Idle),
    ) = ViewerParts(
        title = "A.JPG", capturedAt = null, position = "1 / 2", selectedCount = 0,
        info = viewerInfoStrip(capture, WifiFormatPolicy.Original),
        capture = capture, image = null as ImageBitmap?,
        metadata = metadata,
        download = null, transfer = WifiImageTransferState(), selected = false, selectEnabled = true,
        onBack = {}, onToggleSelected = {}, onDownload = {}, onCancel = {},
        onOpenDetails = { drawer.show() },
    )

    private val emptyParts = ViewerParts(
        title = "A.JPG", capturedAt = null, position = "1 / 2", selectedCount = 0,
        info = null, capture = null, image = null as ImageBitmap?,
        metadata = MutableStateFlow<PhotoMetadataState>(PhotoMetadataState.Idle),
        download = null, transfer = WifiImageTransferState(), selected = false, selectEnabled = true,
        onBack = {}, onToggleSelected = {}, onDownload = {}, onCancel = {}, onOpenDetails = {},
    )

    /** Top edge of the sheet as placed now, its layer translation included. */
    private fun sheetTop() = compose.onNode(pane()).fetchSemanticsNode().boundsInRoot.top

    /**
     * Applies [change] the way a running app does: the state write reaches the composition before
     * the paused clock moves on. A bare `runOnIdle` leaves the recomposition pending here until an
     * unrelated idle pass, so the following frames ran against the previous tree.
     */
    private fun commit(change: () -> Unit) {
        compose.runOnIdle { change(); Snapshot.sendApplyNotifications() }
        settle()
    }

    /** Moves the paused clock, then gives state written by an effect during those frames a frame. */
    private fun advance(millis: Long) {
        compose.mainClock.advanceTimeBy(millis)
        settle()
    }

    private fun settle() {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    /** Keyboard mode, the EXIF bar (the opener) focused. */
    private fun focusTheOpenerInKeyboardMode(stripFocus: FocusRequester) {
        compose.runOnIdle { inputModes.requestInputMode(InputMode.Keyboard); stripFocus.requestFocus() }
        compose.mainClock.advanceTimeBy(50)
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG, useUnmergedTree = true).assertIsFocused()
    }

    private fun showAnimatedDrawer(
        drawer: ViewerDrawerState,
        stripFocus: FocusRequester,
        parts: ViewerParts = detailsParts(drawer, WifiCameraCapture("a", photos.take(2))),
    ) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            inputModes = LocalInputModeManager.current
            AnimatedViewer {
                ViewerBody(
                    WindowClass.Portrait, parts, drawer, stripFocus,
                    photo = { Box(it.fillMaxSize()) }, strip = {}, film = {},
                )
            }
        }
        compose.mainClock.advanceTimeBy(100)
        focusTheOpenerInKeyboardMode(stripFocus)
    }

    @Test
    fun dropScaleDuringDrawerEnterAndExit() {
        val drawer = ViewerDrawerState(initiallyOpen = false)
        showAnimatedDrawer(drawer, FocusRequester())

        // Fully in: where the sheet rests.
        commit { drawer.show() }
        advance(VIEWER_DETAILS_ENTER_MILLIS + 50L)
        val resting = sheetTop()

        // Half way out the sheet is still in frame, below its resting place, and the gate holds.
        commit { drawer.hide() }
        advance(VIEWER_DETAILS_EXIT_MILLIS / 2L)
        compose.onNode(pane()).assertExists()
        assertTrue("sheet on its way out: ${sheetTop()} vs $resting", sheetTop() > resting + 1f)

        // Animations removed mid-exit (scale 0): two frames on, far short of the exit time that
        // was left, the sheet is gone, the modal gate is released and the opener is focused again.
        commit { durationScale.scaleFactor = 0f }
        advance(32)
        compose.onAllNodes(pane()).assertCountEquals(0)
        assertFalse("modal gate released", drawer.modalActive)
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG, useUnmergedTree = true).assertIsFocused()

        // Motion back while the drawer is closed, then in again: half way it is below its place.
        commit { durationScale.scaleFactor = 1f }
        advance(32)
        commit { drawer.show() }
        advance(VIEWER_DETAILS_ENTER_MILLIS / 2L)
        compose.onNode(pane()).assertExists()
        assertTrue("sheet on its way in: ${sheetTop()} vs $resting", sheetTop() > resting + 1f)

        // Animations removed mid-enter: the sheet lands at once, in place, and stays there.
        commit { durationScale.scaleFactor = 0f }
        advance(32)
        compose.onNode(pane()).assertExists()
        assertEquals(resting, sheetTop(), 0.5f)

        // With no motion left, closing is over within the same two frames.
        commit { drawer.hide() }
        advance(32)
        compose.onAllNodes(pane()).assertCountEquals(0)
        assertFalse("modal gate released without motion", drawer.modalActive)
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG, useUnmergedTree = true).assertIsFocused()
    }

    @Test
    fun dismissActionRestoresOnlyTheStrip() {
        val drawer = ViewerDrawerState(initiallyOpen = false)
        val stripFocus = FocusRequester()
        showAnimatedDrawer(drawer, stripFocus)

        commit { drawer.show() }
        advance(VIEWER_DETAILS_ENTER_MILLIS + 50L)
        compose.onNode(pane()).assertExists()
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG, useUnmergedTree = true).assertIsNotFocused()

        // The accessibility way out is the close button's: the request closes at once (the
        // business side), while the sheet still leaves with its animation.
        compose.onNode(pane()).performSemanticsAction(SemanticsActions.Dismiss)
        assertFalse("closed by the action itself", drawer.open)
        commit { }
        advance(VIEWER_DETAILS_EXIT_MILLIS / 2L)
        compose.onNode(pane()).assertExists()
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG, useUnmergedTree = true).assertIsNotFocused()

        // Really gone: the pending restore is consumed and the opener is focused. (In keyboard mode
        // the framework keeps focus on the viewer's last active control by itself, so a second
        // restore is told apart by the flag and by the reopen below, not by clearing focus.)
        advance(VIEWER_DETAILS_EXIT_MILLIS + 0L)
        compose.onAllNodes(pane()).assertCountEquals(0)
        assertFalse("restore consumed by the finished exit", drawer.restoreFocusOnExit)
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG, useUnmergedTree = true).assertIsFocused()

        // Reopened, the strip does not get its focus back (the sheet has it); the next real
        // close restores it again.
        commit { drawer.show() }
        advance(VIEWER_DETAILS_ENTER_MILLIS + 50L)
        compose.onNode(pane()).assertExists()
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG, useUnmergedTree = true).assertIsNotFocused()
        commit { drawer.hide() }
        advance(VIEWER_DETAILS_EXIT_MILLIS + 64L)
        compose.onAllNodes(pane()).assertCountEquals(0)
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG, useUnmergedTree = true).assertIsFocused()
    }

    @Test
    fun aVanishedPhotoReleasesTheModalGateWithoutAnExitToWaitFor() {
        val drawer = ViewerDrawerState(initiallyOpen = false)
        val photo = WifiCameraCapture("a", photos.take(2))
        var capture by mutableStateOf<WifiCameraCapture?>(photo)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val shown = capture
            val stripFocus = remember { FocusRequester() }
            AnimatedViewer {
                ViewerBody(
                    WindowClass.Portrait, if (shown != null) detailsParts(drawer, shown) else emptyParts, drawer, stripFocus,
                    photo = { Box(it.fillMaxSize().testTag(BEHIND_THE_SHEET)) }, strip = {}, film = {},
                )
            }
        }
        advance(100)
        commit { drawer.show() }
        advance(VIEWER_DETAILS_ENTER_MILLIS + 50L)
        compose.onNode(pane()).assertExists()
        assertTrue(drawer.modalActive)
        // The sheet is modal: the photo behind it is hidden from accessibility services.
        compose.onNodeWithTag(BEHIND_THE_SHEET).assertDoesNotExist()

        // The photo goes away mid-exit (the user leaves the browser): nothing is left on screen
        // to animate out, so the gate does not wait for the rest of the exit duration.
        commit { drawer.hide() }
        advance(VIEWER_DETAILS_EXIT_MILLIS / 2L)
        commit { capture = null }
        advance(32)
        compose.onAllNodes(pane()).assertCountEquals(0)
        assertFalse("gate released with the photo, mid-exit", drawer.modalActive)

        // A photo that vanishes while the sheet is open lets go of the page as well: nothing is
        // drawn, the photo behind is reachable to accessibility again, and a returning photo
        // brings the sheet and its gate back with it.
        commit { capture = photo; drawer.show() }
        advance(VIEWER_DETAILS_ENTER_MILLIS + 50L)
        compose.onNode(pane()).assertExists()
        compose.onNodeWithTag(BEHIND_THE_SHEET).assertDoesNotExist()
        commit { capture = null }
        advance(32)
        compose.onAllNodes(pane()).assertCountEquals(0)
        compose.onNodeWithTag(BEHIND_THE_SHEET).assertExists()
        commit { capture = photo }
        advance(VIEWER_DETAILS_ENTER_MILLIS + 50L)
        compose.onNode(pane()).assertExists()
        assertTrue("the gate closes again with the sheet", drawer.modalActive)
        compose.onNodeWithTag(BEHIND_THE_SHEET).assertDoesNotExist()
        commit { drawer.hide() }
        advance(VIEWER_DETAILS_EXIT_MILLIS + 64L)
        compose.onAllNodes(pane()).assertCountEquals(0)
        assertFalse("gate released after the real close", drawer.modalActive)
        // The page behind the sheet is exposed to accessibility again. (Focus returning to the
        // strip after an ordinary close is what the two tests above hold.)
        compose.onNodeWithTag(BEHIND_THE_SHEET).assertExists()
    }

    /** The photo behind the sheet; its semantics disappear while the sheet is modal. */
    private val BEHIND_THE_SHEET = "behind-the-sheet"

    // A narrow phone (class A) at double text size: the exposure grid's cells are half width.
    @Config(qualifiers = "w320dp-h640dp")
    @Test
    fun largeTextExposureLabelsAndValuesWrapInsteadOfBeingCut() {
        val capture = WifiCameraCapture("a", photos.take(2))
        val ready = PhotoMetadataState.Ready(
            capture.preview.toBasicMetadata().copy(
                exif = PhotoExif(
                    apertureF = 2.8, exposureTimeSeconds = 1.0 / 250, iso = 25600,
                    focalLengthMm = 24.0, focalLength35mm = 36, exposureBiasEv = -2.5,
                ),
                extendedRead = true,
            ),
        )
        val drawer = ViewerDrawerState(initiallyOpen = true)
        compose.setContent {
            val stripFocus = remember { FocusRequester() }
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                CameraGpsTheme(darkTheme = true) {
                    GlassBackground {
                        ViewerBody(
                            WindowClass.Portrait, detailsParts(drawer, capture, MutableStateFlow(ready)), drawer, stripFocus,
                            photo = { Box(it.fillMaxSize()) }, strip = {}, film = {},
                        )
                    }
                }
            }
        }
        // The longest label wraps onto several lines rather than being kept to one and cut.
        assertTrue("the longest label wraps", layoutsOf("Exposure compensation").single().lineCount >= 2)

        // Every label and value of the exposure grid stays inside what it was given: each line
        // within its own width, nothing ellipsized, and the lines within their height.
        val labels = listOf("Aperture", "Shutter speed", "ISO", "Exposure compensation")
        val values = listOf("f/2.8", "1/250s", "ISO 25600", "-2.5 EV")
        (labels + values).forEach { text ->
            val results = layoutsOf(text)
            assertTrue("one '$text' in the sheet: ${results.size}", results.size == 1)
            results.forEach { assertInsideItsBox(text, it) }
        }
    }

    private fun assertInsideItsBox(text: String, layout: TextLayoutResult) {
        repeat(layout.lineCount) { line ->
            val left = layout.multiParagraph.getLineLeft(line)
            val right = layout.multiParagraph.getLineRight(line)
            assertTrue(
                "'$text' line $line runs past its box: $left..$right in ${layout.size.width}",
                left >= -1f && right <= layout.size.width + 1f,
            )
            assertFalse("'$text' line $line ellipsized", layout.isLineEllipsized(line))
        }
        assertTrue(
            "'$text' lines taller than their box: ${layout.multiParagraph.height} in ${layout.size.height}",
            layout.multiParagraph.height <= layout.size.height + 1f,
        )
    }

    /** Layout results of the sheet's own [text] nodes (the sheet merges its texts otherwise). */
    private fun layoutsOf(text: String): List<TextLayoutResult> {
        val results = mutableListOf<TextLayoutResult>()
        val nodes = compose.onAllNodes(hasText(text) and hasAnyAncestor(pane()), useUnmergedTree = true)
        repeat(nodes.fetchSemanticsNodes().size) { index ->
            nodes[index].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        }
        return results
    }

    // ---- S4: drawer scroll vs photo drag at 2x text size and short portrait windows ----------------

    @Config(qualifiers = "w320dp-h480dp")
    @Test
    fun s4_drawerScrollDoesNotFightPhotoDragAtNarrowShortWindowDoubleText() {
        runS4DrawerScrollAndPhotoDrag(fontScale = 2f)
    }

    @Config(qualifiers = "w360dp-h480dp")
    @Test
    fun s4_drawerScrollDoesNotFightPhotoDragAtMediumShortWindowDoubleText() {
        runS4DrawerScrollAndPhotoDrag(fontScale = 2f)
    }

    private fun runS4DrawerScrollAndPhotoDrag(fontScale: Float) {
        val previewBitmap = ImageBitmap(64, 64)
        val connection = object : WifiRemoteConnection {
            override val cameraName = "Test camera"
            override val canCapture = false
            override val canTransferImages = true
            override val hasLiveViewStream = false
            private val snapshot by lazy { CatalogSnapshot.of(groupCameraPhotos(photos)) }
            override suspend fun openCatalog() = snapshot.dates
            override suspend fun dayPhotos(dateKey: String) = snapshot.day(dateKey)
            override suspend fun photoPreview(handle: Long): ImageBitmap = previewBitmap
            override suspend fun photoMetadataHead(handle: Long, length: Int): ByteArray =
                ExifTestData.jpeg(ExifTestData.sampleExif())
            override val images: Flow<ImageBitmap> = emptyFlow()
            override val lost: Flow<Unit> = flow { awaitCancellation() }
            override suspend fun capture() = error("unused")
            override suspend fun close() {}
        }
        val controller = WifiRemoteController(scope, CameraSessionRegistry(), { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        compose.waitUntil(5_000) { controller.sessions.value["CAMERA"]?.wifiRemote?.phase == WifiRemotePhase.Ready }
        controller.browseDates("camera")
        compose.waitUntil(5_000) {
            controller.sessions.value["CAMERA"]?.wifiRemote?.photoBrowser?.dates?.isNotEmpty() == true
        }
        controller.browseDate("camera", "2026-01-01")
        compose.waitUntil(5_000) {
            controller.sessions.value["CAMERA"]?.wifiRemote?.photoBrowser?.photos?.isNotEmpty() == true
        }
        compose.runOnIdle { model.previewPhoto("a") }

        var closeCalls = 0
        var sceneHost: SceneTransitionHost? = null
        compose.setContent {
            val sessions by controller.sessions.collectAsState()
            val state = sessions["CAMERA"]?.wifiRemote ?: WifiRemoteState()
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                CameraGpsTheme(darkTheme = true) {
                    GlassBackground(contentIsBackdropSource = false) {
                        sceneHost = LocalSceneTransitionHost.current
                        if (model.viewedPhotoIndex != null) {
                            WifiPhotoViewer(
                                state = state,
                                viewModel = model,
                                onDownload = {},
                                downloadFormat = WifiDownloadFormatSetting.JpgRaw,
                                onClose = { closeCalls++ },
                            )
                        }
                    }
                }
            }
        }
        compose.waitUntil(5_000) {
            (controller.metadata.value as? PhotoMetadataState.Ready)?.metadata?.extendedRead == true
        }
        compose.waitForIdle()

        // Open the portrait details drawer from the EXIF bar.
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG).performClick()
        compose.waitForIdle()
        compose.onNode(pane()).assertExists()

        // Confirm the drawer's scroll container overflows at 2x text size and short height.
        val drawerScroll = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and hasAnyAncestor(pane())
        val scrollNode = compose.onNode(drawerScroll, useUnmergedTree = true).fetchSemanticsNode()
        val scrollRange = scrollNode.config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue("Expected drawer content to overflow: max=${scrollRange.maxValue()}", scrollRange.maxValue() > 0f)

        // Swipe up inside the drawer to bring the last detail item (histogram) into view.
        val histogram = compose.onNodeWithContentDescription("Histogram", useUnmergedTree = true)
        repeat(4) {
            compose.onNode(drawerScroll, useUnmergedTree = true).performTouchInput { swipeUp() }
            compose.waitForIdle()
        }
        histogram.assertIsDisplayed()
        compose.onNode(pane()).assertExists()
        assertEquals("Viewer must remain open while scrolling drawer", 0, closeCalls)
        assertEquals("No photo flight while scrolling drawer", null, sceneHost?.active?.value)
        assertEquals("No pending photo flight while scrolling drawer", null, sceneHost?.pending?.value)

        // Dragging down on the drawer title row closes the drawer without closing the viewer.
        compose.onNode(pane()).performTouchInput {
            swipeDown(startY = top + 24f, endY = top + 180f)
        }
        compose.waitForIdle()
        compose.onAllNodes(pane()).assertCountEquals(0)
        assertEquals("Viewer must remain open after drawer swipe-down close", 0, closeCalls)

        // Outside the drawer (when closed), vertical swipe-up in the lower photo zone still opens it.
        val photoPager = compose.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and
                SemanticsMatcher.keyIsDefined(SemanticsActions.PageLeft),
        )
        photoPager.performTouchInput {
            val startY = bottom - (height * 0.1f)
            val endY = top + (height * 0.25f)
            swipeUp(startY = startY, endY = endY)
        }
        compose.waitForIdle()
        compose.onNode(pane()).assertExists()
        assertEquals("Opening drawer via photo swipe must not close viewer", 0, closeCalls)
    }

    // ---- landscape EXIF side panel scrollbar and action reachability ---------------------------------

    @Config(qualifiers = "w640dp-h360dp")
    @Test
    fun landscapeDetailsPanelDrawsScrollbarAndKeepsActionsClickable() {
        verifyLandscapeDetailsPanelScrollbarAndActions()
    }

    @Config(qualifiers = "w600dp-h240dp")
    @Test
    fun shortLandscapeDetailsPanelDrawsScrollbarAndKeepsActionsClickable() {
        verifyLandscapeDetailsPanelScrollbarAndActions()
    }

    private fun verifyLandscapeDetailsPanelScrollbarAndActions() {
        val capture = WifiCameraCapture("a", photos.take(2))
        val preview = ImageBitmap(64, 64)
        val ready = PhotoMetadataState.Ready(
            capture.preview.toBasicMetadata().copy(
                exif = PhotoExif(
                    cameraModel = "ILCE-7M4",
                    lensModel = "FE 24-70mm F2.8 GM II",
                    focalLengthMm = 35.0,
                    focalLength35mm = 35,
                    apertureF = 2.8,
                    exposureTimeSeconds = 1.0 / 250,
                    iso = 400,
                    exposureBiasEv = -0.3,
                ),
                extendedRead = true,
            ),
        )
        var downloadClicks = 0
        var selectionToggles = 0
        val parts = ViewerParts(
            title = "A.JPG",
            capturedAt = "12:00",
            position = "1 / 2",
            selectedCount = 0,
            info = viewerInfoStrip(capture, WifiFormatPolicy.Original),
            capture = capture,
            image = preview,
            metadata = MutableStateFlow(ready),
            download = viewerDownloadState(capture, WifiFormatPolicy.Original, emptySet(), WifiImageTransferState(), browserLoading = false),
            transfer = WifiImageTransferState(),
            selected = false,
            selectEnabled = true,
            onBack = {},
            onToggleSelected = { selectionToggles++ },
            onDownload = { downloadClicks++ },
            onCancel = {},
            onOpenDetails = null,
        )
        val drawer = ViewerDrawerState(initiallyOpen = false)
        var expectedThumbColor = Color.Unspecified
        var minThumbPx = 0

        compose.setContent {
            val stripFocus = remember { FocusRequester() }
            CameraGpsTheme(darkTheme = true, glassRenderMode = GlassRenderMode.Solid) {
                val panelBg = GlassTokens.of(GlassLevel.Viewer, dark = true).solidFill
                    .compositeOver(AlphaTheme.colors.backdropBase)
                expectedThumbColor = AlphaTheme.colors.textSecondary.copy(alpha = 0.5f).compositeOver(panelBg)
                minThumbPx = with(LocalDensity.current) { 24.dp.roundToPx() }
                GlassBackground(contentIsBackdropSource = false) {
                    ViewerBody(
                        WindowClass.Landscape,
                        parts,
                        drawer,
                        stripFocus,
                        photo = { Box(it.fillMaxSize()) },
                        strip = {},
                        film = {},
                    )
                }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription("Histogram")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()

        val scrollMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        val scrollNode = compose.onNode(scrollMatcher).fetchSemanticsNode()
        val range = scrollNode.config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue("Expected landscape EXIF panel to overflow: max=${range.maxValue()}", range.maxValue() > 0f)

        val sampleX = with(compose.density) { (scrollNode.size.width - 3.5.dp.toPx()).toInt() }
        fun longestThumbRun(): IntRange? {
            val pixels = compose.onNode(scrollMatcher).captureToImage()
            val map = IntArray(pixels.width * pixels.height)
            pixels.readPixels(map)
            var bestStart = -1
            var bestLen = 0
            var curStart = -1
            var curLen = 0
            for (y in 0 until pixels.height) {
                val c = Color(map[y * pixels.width + sampleX])
                val close = abs(c.red - expectedThumbColor.red) < 0.08f &&
                    abs(c.green - expectedThumbColor.green) < 0.08f &&
                    abs(c.blue - expectedThumbColor.blue) < 0.08f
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
            return if (bestLen >= minThumbPx - 2) bestStart until (bestStart + bestLen) else null
        }

        val initialRun = longestThumbRun()
        assertTrue("Expected scrollbar thumb run >= $minThumbPx px in EXIF panel (x=$sampleX)", initialRun != null)

        swipeToBottom(scrollMatcher)

        val scrollViewport = compose.onNode(scrollMatcher)
        assertFullyInViewport(compose.onNodeWithContentDescription("Histogram"), scrollViewport)

        val scrolledRun = longestThumbRun()
        assertTrue("Expected scrollbar thumb run after scrolling EXIF panel", scrolledRun != null)
        assertTrue(
            "Expected thumb to move downward: before=${initialRun!!.first} after=${scrolledRun!!.first}",
            scrolledRun.first > initialRun.first,
        )

        val rootViewport = compose.onRoot()
        val downloadButton = compose.onNode(hasClickAction() and hasAnyAncestor(hasTestTag(VIEWER_DOWNLOAD_SLOT_TAG)))
        assertFullyInViewport(downloadButton, rootViewport)
        downloadButton.performTouchInput { click() }

        val selectToggle = compose.onNodeWithContentDescription("Select this photo")
        assertFullyInViewport(selectToggle, rootViewport)
        selectToggle.performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, downloadClicks)
            assertEquals(1, selectionToggles)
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
            "Expected EXIF panel scroll container to reach bottom: value=${finalRange.value()} max=${finalRange.maxValue()}",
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
}
