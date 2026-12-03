package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.sasch.cameragps.sharednew.remote.wifi.PhotoExif
import com.sasch.cameragps.sharednew.remote.wifi.toBasicMetadata
import com.sasch.cameragps.sharednew.remote.wifi.PhotoMetadataState
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraCapture
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraPhoto
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferState
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.WindowClass
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The portrait EXIF bar (v0.15.0): shutter · aperture · ISO · focal length in one viewer-glass
 * capsule under the top bar, the pixel size until the EXIF arrives, never in the wide layouts, and
 * the photo and the chrome keep their places when the values land.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerExifHudComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private val photo = WifiCameraPhoto(
        42, "A.JPG", 9_300_000, "image/jpeg", "20260101T120000", captureId = "a", width = 7008, height = 4672,
    )
    private val capture = WifiCameraCapture("a", listOf(photo))
    private val metadata = MutableStateFlow<PhotoMetadataState>(PhotoMetadataState.Idle)
    private var opens = 0

    private fun parts() = ViewerParts(
        title = "A.JPG", capturedAt = null, position = "1 / 1", selectedCount = 0,
        info = viewerInfoStrip(capture, null), capture = capture, image = ImageBitmap(700, 467),
        metadata = metadata, download = null, transfer = WifiImageTransferState(), selected = false,
        selectEnabled = true, onBack = {}, onToggleSelected = {}, onDownload = {}, onCancel = {},
        onOpenDetails = { opens++ },
    )

    private fun show(windowClass: WindowClass) {
        val photoArea: @Composable (Modifier) -> Unit = { Box(it.fillMaxSize().testTag("photo-bounds")) }
        compose.setContent {
            CameraGpsTheme(darkTheme = true) {
                GlassBackground {
                    ViewerBody(
                        windowClass, parts(), remember { ViewerDrawerState(initiallyOpen = false) },
                        remember { FocusRequester() }, photo = photoArea,
                        strip = { ViewerInfoStripBar(viewerInfoStrip(capture, null), { opens++ }, it) },
                        film = {},
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun hud() = compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG, useUnmergedTree = true)
    private fun text(value: String) = compose.onNodeWithText(value, useUnmergedTree = true)

    private fun readyExif() {
        val basic = capture.preview.toBasicMetadata()
        metadata.value = PhotoMetadataState.Ready(
            basic.copy(exif = PhotoExif(apertureF = 2.8, exposureTimeSeconds = 1.0 / 250, iso = 400, focalLengthMm = 35.0), extendedRead = true),
        )
    }

    @Test
    fun theBarIsASlimLineRightUnderTheTopBar() {
        show(WindowClass.Portrait)
        val bar = hud().fetchSemanticsNode().boundsInRoot
        val height = with(compose.density) { bar.height.toDp() }.value
        assertTrue("a 48 dp tile has spare height; the live view's read-only strip is about 32 dp: $height", height in 28f..36f)
        val photo = compose.onNodeWithTag("photo-bounds").fetchSemanticsNode().boundsInRoot
        assertTrue("the photo starts below the bar: $photo / $bar", photo.top >= bar.bottom)
        assertEquals(with(compose.density) { 12.dp.toPx() }, bar.left - photo.left, 1f)
    }

    @Test
    fun theBarShowsThePixelSizeUntilTheExifArrivesAndKeepsItsPlace() {
        show(WindowClass.Portrait)
        val before = hud().fetchSemanticsNode().boundsInRoot
        text("7008×4672").assertIsDisplayed()
        compose.runOnIdle { readyExif() }
        compose.waitForIdle()
        listOf("1/250s", "f/2.8", "ISO 400", "35mm").forEach { text(it).assertIsDisplayed() }
        text("7008×4672").assertDoesNotExist()
        assertEquals(before, hud().fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun theBarSitsBetweenTheTopBarAndThePhotoAndOpensTheDetails() {
        show(WindowClass.Portrait)
        val bar = hud().fetchSemanticsNode().boundsInRoot
        val photoArea = compose.onNodeWithTag("photo-bounds").fetchSemanticsNode().boundsInRoot
        val row = compose.onNodeWithTag(VIEWER_ACTION_ROW_TAG).fetchSemanticsNode().boundsInRoot
        assertTrue("bar $bar above the photo $photoArea", bar.bottom <= photoArea.top)
        assertTrue("photo above the action row $row", photoArea.bottom <= row.top)
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG).performClick()
        compose.runOnIdle { assertEquals(1, opens) }
    }

    @Test
    fun nearSquareLayoutCarriesNoBar() = wideLayoutCarriesNoBar(WindowClass.NearSquare)

    @Test
    fun landscapeLayoutCarriesNoBar() = wideLayoutCarriesNoBar(WindowClass.Landscape)

    // The wide layouts keep their side panel, which already lists the shooting data.
    private fun wideLayoutCarriesNoBar(windowClass: WindowClass) {
        metadata.value = PhotoMetadataState.Idle
        show(windowClass)
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun cellsFollowTheExifInExposureOrderOrFallBackToThePixelSize() {
        val basic = capture.preview.toBasicMetadata()
        assertEquals(
            listOf(ViewerHudCell.Resolution to "7008×4672"),
            viewerHudCells(viewerDetails(capture, PhotoMetadataState.Idle)),
        )
        val ready = PhotoMetadataState.Ready(basic.copy(exif = PhotoExif(iso = 640, focalLengthMm = 24.0), extendedRead = true))
        assertEquals(
            listOf(ViewerHudCell.Iso to "ISO 640", ViewerHudCell.FocalLength to "24mm"),
            viewerHudCells(viewerDetails(capture, ready)),
        )
    }
}
