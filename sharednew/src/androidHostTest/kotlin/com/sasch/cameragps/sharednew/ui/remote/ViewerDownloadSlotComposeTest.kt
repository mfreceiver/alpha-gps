package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.remote.wifi.PhotoMetadataState
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraCapture
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraPhoto
import com.sasch.cameragps.sharednew.remote.wifi.WifiFormatPolicy
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferState
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiPhotoDownload
import com.sasch.cameragps.sharednew.remote.wifi.WifiTransferFailureReason
import com.sasch.cameragps.sharednew.remote.wifi.originalFile
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.WindowClass
import kotlinx.coroutines.flow.MutableStateFlow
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
 * The viewer's bottom action row (download slot + check box) keeps the same bounds in every
 * download phase and transfer result, in portrait and in the wide side panel, at normal and large
 * font scale — so starting, finishing, failing or cancelling a download never moves the photo or the
 * filmstrip. A finished transfer's result is an overlay snackbar, not a row of its own. Saved and
 * over-the-limit are read-only states: nothing to press, and the limit is said in words.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerDownloadSlotComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private val jpg = WifiCameraPhoto(1, "A.JPG", 5_000_000, "image/jpeg", "", captureId = "a")
    private val raw = WifiCameraPhoto(2, "A.ARW", 25_000_000, "image/x-sony-arw", "", captureId = "a")
    private val pair = WifiCameraCapture("a", listOf(jpg, raw))
    private val rawOnly = WifiCameraCapture("a", listOf(raw))
    private val jpgOnly = WifiCameraCapture("a", listOf(jpg))
    private val huge = WifiCameraCapture("a", listOf(jpg.copy(size = 600L * 1024 * 1024)))

    private class Case(
        val name: String,
        val capture: WifiCameraCapture,
        val policy: WifiFormatPolicy?,
        val transfer: WifiImageTransferState = WifiImageTransferState(),
        val saved: Set<WifiPhotoDownload> = emptySet(),
        val browserLoading: Boolean = false,
    )

    /** A file the camera marks as not downloadable: over the transfer limit. */
    private val oversize = Case(
        "oversize",
        WifiCameraCapture("a", listOf(jpg.copy(size = 600L * 1024 * 1024, downloadable = false))),
        WifiFormatPolicy.Original,
    )

    private val downloading = WifiImageTransferState(
        WifiImageTransferStatus.Downloading, filename = "A.ARW",
        bytesReceived = 12_345_678, totalBytes = 25_000_000, completedFiles = 1, totalFiles = 2,
    )

    private val cases = listOf(
        Case("ready", pair, WifiFormatPolicy.JpegOnly),
        Case("ask", pair, null),
        Case("downloading", pair, WifiFormatPolicy.Original, downloading),
        Case("converting", pair, WifiFormatPolicy.JpegOnly,
            WifiImageTransferState(WifiImageTransferStatus.Converting, filename = "A.ARW")),
        Case("saved", pair, WifiFormatPolicy.Original, saved = setOf(originalFile(1), originalFile(2))),
        Case("savedJpgWithRaw", pair, WifiFormatPolicy.JpegOnly, saved = setOf(originalFile(1))),
        Case("noJpeg", rawOnly, WifiFormatPolicy.JpegOnly),
        Case("noRaw", jpgOnly, WifiFormatPolicy.RawOnly),
        Case("otherTransfer", pair, WifiFormatPolicy.JpegOnly, downloading.copy(filename = "Z.JPG")),
        Case("tooLarge", huge, WifiFormatPolicy.Original),
        Case("waiting", pair, WifiFormatPolicy.JpegOnly, browserLoading = true),
        Case("failed", pair, WifiFormatPolicy.JpegOnly,
            WifiImageTransferState(WifiImageTransferStatus.Failed, failureReason = WifiTransferFailureReason.Timeout)),
        Case("failedGeneric", pair, WifiFormatPolicy.JpegOnly, WifiImageTransferState(WifiImageTransferStatus.Failed)),
        Case("conversionFailed", pair, WifiFormatPolicy.JpegOnly,
            WifiImageTransferState(WifiImageTransferStatus.ConversionFailed)),
        Case("cancelled", pair, WifiFormatPolicy.JpegOnly, WifiImageTransferState(WifiImageTransferStatus.Cancelled)),
        Case("permissionDenied", pair, WifiFormatPolicy.JpegOnly,
            WifiImageTransferState(WifiImageTransferStatus.PermissionDenied)),
    )

    private var selectedCount by mutableStateOf(0)
    private var cancellations = 0
    private var redownloads = 0
    private var lastDownloads: List<WifiPhotoDownload>? = null
    private fun parts(case: Case, image: ImageBitmap?) = ViewerParts(
        title = "A.JPG", capturedAt = null, position = "1 / 1", selectedCount = selectedCount,
        info = viewerInfoStrip(case.capture, case.policy),
        capture = case.capture, image = shownImage,
        metadata = MutableStateFlow<PhotoMetadataState>(PhotoMetadataState.Idle),
        download = viewerDownloadState(case.capture, case.policy, case.saved, case.transfer, case.browserLoading),
        transfer = case.transfer, selected = false, selectEnabled = true,
        onBack = {}, onToggleSelected = {}, onDownload = { lastDownloads = it }, onCancel = { cancellations++ },
        onOpenDetails = null, onRedownload = { redownloads++ }, savedDownloads = case.saved,
    )

    private var current by mutableStateOf(cases.first())
    private var shownImage by mutableStateOf<ImageBitmap?>(null)
    private var shownFontScale by mutableStateOf(1f)

    private fun show(windowClass: WindowClass, fontScale: Float, image: ImageBitmap? = null) {
        val photo: @Composable (Modifier) -> Unit = { modifier -> Box(modifier.fillMaxSize().testTag("photo-bounds")) }
        val slot: @Composable (Modifier) -> Unit = { modifier -> Box(modifier) }
        shownImage = image
        shownFontScale = fontScale
        compose.setContent {
            val density = LocalDensity.current
            val stripFocus = remember { FocusRequester() }
            CompositionLocalProvider(LocalDensity provides Density(density.density, shownFontScale)) {
                CameraGpsTheme(darkTheme = true) {
                    GlassBackground {
                        ViewerBody(windowClass, parts(current, image), ViewerDrawerState(initiallyOpen = false), stripFocus, photo, slot, slot)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun rowBounds(): Rect = compose.onNodeWithTag(VIEWER_ACTION_ROW_TAG).fetchSemanticsNode().boundsInRoot

    private fun assertRowNeverMoves(windowClass: WindowClass, fontScale: Float) {
        current = cases.first()
        show(windowClass, fontScale)
        val expected = rowBounds()
        cases.forEach { case ->
            current = case
            compose.waitForIdle()
            assertEquals("${case.name} ($windowClass, font ×$fontScale)", expected, rowBounds())
        }
    }

    @Test
    fun portraitRowKeepsItsBoundsInEveryPhase() = assertRowNeverMoves(WindowClass.Portrait, 1f)

    @Test
    fun portraitRowKeepsItsBoundsAtLargeFontScale() = assertRowNeverMoves(WindowClass.Portrait, 2f)

    @Test
    fun widePanelRowKeepsItsBoundsInEveryPhase() = assertRowNeverMoves(WindowClass.NearSquare, 1f)

    @Test
    fun widePanelRowKeepsItsBoundsAtLargeFontScale() = assertRowNeverMoves(WindowClass.Landscape, 1.5f)

    private fun selectionDoesNotMovePhoto(windowClass: WindowClass, fontScale: Float) {
        show(windowClass, fontScale)
        val before = compose.onNodeWithTag("photo-bounds").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { selectedCount = 9 }
        compose.waitForIdle()
        assertEquals(before, compose.onNodeWithTag("photo-bounds").fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle { selectedCount = 1000 }
        compose.waitForIdle()
        assertEquals(before, compose.onNodeWithTag("photo-bounds").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithText("1 / 1").assertExists()
    }

    @Test fun selectionDoesNotMovePortraitPhoto() = selectionDoesNotMovePhoto(WindowClass.Portrait, 1f)
    @Test fun selectionDoesNotMoveNearSquarePhoto() = selectionDoesNotMovePhoto(WindowClass.NearSquare, 1f)
    @Test fun selectionDoesNotMoveLandscapePhoto() = selectionDoesNotMovePhoto(WindowClass.Landscape, 2f)

    @Test
    fun rowIsTheTouchTargetHeight() {
        show(WindowClass.Portrait, 1f)
        val height = with(compose.density) { rowBounds().height.toDp() }
        assertEquals(48f, height.value, 0.5f)
    }

    @Test
    fun aFailureAfterADownloadIsAnOverlayMessage() {
        current = cases.first { it.name == "downloading" }
        show(WindowClass.Portrait, 1f)
        val before = rowBounds()
        compose.onNodeWithText("Downloading 49%", substring = true).assertExists()
        current = cases.first { it.name == "failedGeneric" }
        compose.waitForIdle()
        compose.onNodeWithText("Download failed. Any incomplete file was removed. You can retry the download.").assertExists()
        assertEquals(before, rowBounds())
    }

    @Test
    fun savedPhotoHasExplicitRedownloadActionInTopBar() {
        current = cases.first { it.name == "saved" }
        redownloads = 0
        show(WindowClass.Portrait, 1f)
        compose.onNodeWithContentDescription("Download again").performClick()
        compose.runOnIdle { assertEquals(1, redownloads) }
    }

    @Test
    fun savedJpgWithRawOffersAlsoDownloadRawAndTriggersRawDownload() {
        lastDownloads = null
        current = cases.first { it.name == "savedJpgWithRaw" }
        show(WindowClass.Portrait, 1f)
        val before = rowBounds()
        compose.onNodeWithText("Saved").assertExists()
        compose.onNodeWithText("Also download RAW").assertExists().performClick()
        compose.waitForIdle()
        assertEquals(listOf(originalFile(2)), lastDownloads)
        assertEquals(before, rowBounds())
    }
    @Test
    @Config(qualifiers = "w320dp-h720dp")
    fun savedAndRawActionStackWithLargeFontsAndFitWithinTheDownloadSlot() {
        current = cases.first { it.name == "ready" }
        show(WindowClass.Portrait, 2f)
        val before = rowBounds()
        compose.runOnIdle { current = cases.first { it.name == "savedJpgWithRaw" } }
        val saved = compose.onNodeWithText("Saved").fetchSemanticsNode().boundsInRoot
        val rawAction = compose.onNodeWithText("Also download RAW")
        val rawBounds = rawAction.fetchSemanticsNode().boundsInRoot
        assertTrue(saved.bottom < rawBounds.top)
        assertTrue(rawBounds.bottom <= before.bottom)

        val layouts = mutableListOf<TextLayoutResult>()
        rawAction.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertFalse(layouts.single().hasVisualOverflow)
        rawAction.performClick()
        assertEquals(listOf(originalFile(2)), lastDownloads)
        assertEquals(before, rowBounds())
    }


    @Test
    fun neighboringFilmstripCellsHaveSeparate48DpTouchTargets() {
        var chosen: Int? = null
        val captures = (1..3).map { index ->
            WifiCameraCapture("$index", listOf(jpg.copy(handle = index.toLong(), captureId = "$index")))
        }
        compose.setContent {
            CameraGpsTheme {
                ViewerFilmstrip(captures, emptyMap(), 0, true, rememberLazyListState(),
                    onSelect = { chosen = it }, modifier = Modifier)
            }
        }
        val nodes = (1..3).map { compose.onNodeWithContentDescription("Photo $it of 3") }
        val bounds = nodes.map { it.fetchSemanticsNode().boundsInRoot }
        val minTarget = with(compose.density) { 48.dp.roundToPx() }.toFloat()
        bounds.forEach { rect ->
            assertTrue("48 dp wide: $rect", rect.width >= minTarget)
            assertTrue("48 dp tall: $rect", rect.height >= minTarget)
        }
        bounds.zipWithNext().forEach { (left, right) -> assertTrue(left.right <= right.left) }
        nodes[2].performTouchInput { click() }
        compose.runOnIdle { assertEquals(2, chosen) }
    }

    @Test
    fun portraitChromeSitsBelowThePhotoAndStaysPutWhenTheImageArrives() {
        current = cases.first()
        show(WindowClass.Portrait, 1f)
        val photo = compose.onNodeWithTag("photo-bounds").fetchSemanticsNode().boundsInRoot
        val row = rowBounds()
        assertTrue("Action row is below the photo area: $row vs $photo", row.top >= photo.bottom)
        // A wide image letterboxes, a tall one fills: the chrome keeps its place either way (v0.15.0).
        listOf(ImageBitmap(600, 300), ImageBitmap(300, 600)).forEach { image ->
            compose.runOnIdle { shownImage = image }
            compose.waitForIdle()
            assertEquals(photo, compose.onNodeWithTag("photo-bounds").fetchSemanticsNode().boundsInRoot)
            assertEquals(row, rowBounds())
        }
    }

    @Test
    fun progressWithUnknownTotalShowsNoPercentage() {
        current = Case("unknown", pair, WifiFormatPolicy.Original, downloading.copy(totalBytes = 0))
        show(WindowClass.Portrait, 1f)
        compose.onNodeWithText("Downloading…").assertExists()
        compose.onNode(hasText("0%", substring = true)).assertDoesNotExist()
        compose.onNodeWithContentDescription("Cancel").performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, cancellations) }
    }

    private val inDownloadSlot = hasAnyAncestor(hasTestTag(VIEWER_DOWNLOAD_SLOT_TAG))

    /** The over-the-limit line: shown in the download slot, with nothing to press. */
    private fun assertOversizeLineIsReadOnlyAndFits(before: Rect) {
        val line = compose.onNode(hasText("512 MB", substring = true))
        line.assertHasNoClickAction()
        val layouts = mutableListOf<TextLayoutResult>()
        line.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        // The paragraph reports the width it was given, not the glyphs it drew, so a line narrower
        // than its box is judged by its lines: each has to end inside the text's own bounds.
        for (index in 0 until layout.lineCount) {
            val text = layout.layoutInput.text
            assertTrue(
                "limit line cut: $text",
                layout.getLineRight(index) - layout.getLineLeft(index) <= layout.size.width + 1f,
            )
            assertFalse("limit line ends in an ellipsis: $text", layout.isLineEllipsized(index))
        }
        assertTrue(
            "limit line taller than its box: ${layout.layoutInput.text}",
            layout.multiParagraph.height <= layout.size.height + 1f,
        )
        // The full sentence stays as the accessibility state of the slot, in the page's language.
        val sentence = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription) and inDownloadSlot)
            .fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        assertTrue("the limit sentence is the slot's state: $sentence", sentence.contains("512 MB"))
        compose.onAllNodes(hasClickAction() and inDownloadSlot).assertCountEquals(0)
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled) and inDownloadSlot)
            .assertCountEquals(0)
        assertEquals("the limit does not change the row", before, rowBounds())
    }

    @Test
    @Config(qualifiers = "w320dp-h720dp")
    fun savedAndOversizeAreReadOnlyAndExplainTheLimit() {
        current = cases.first { it.name == "ready" }
        show(WindowClass.Portrait, 1f)
        val before = rowBounds()

        // Saved without a RAW to add is a state, not a disabled button: the word is there, with
        // nothing to press and nothing marked disabled.
        current = cases.first { it.name == "saved" }
        compose.waitForIdle()
        compose.onNodeWithText("Saved").assertHasNoClickAction()
        compose.onAllNodes(hasClickAction() and inDownloadSlot).assertCountEquals(0)
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled) and inDownloadSlot)
            .assertCountEquals(0)
        assertEquals(before, rowBounds())

        // Over the size limit: the limit is said as a plain line, no action anywhere in the slot.
        current = oversize
        compose.waitForIdle()
        assertOversizeLineIsReadOnlyAndFits(before)

        // The same at double text size on a narrow phone: the line still fits, and the row is as
        // tall as it is for any other state at that size.
        compose.runOnIdle { shownFontScale = 2f; current = cases.first { it.name == "saved" } }
        compose.waitForIdle()
        val tallBefore = rowBounds()
        compose.runOnIdle { current = oversize }
        compose.waitForIdle()
        assertOversizeLineIsReadOnlyAndFits(tallBefore)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h720dp")
    fun oversizeLimitIsSaidInChineseToo() {
        current = oversize
        show(WindowClass.Portrait, 2f)
        assertOversizeLineIsReadOnlyAndFits(rowBounds())
    }
}
