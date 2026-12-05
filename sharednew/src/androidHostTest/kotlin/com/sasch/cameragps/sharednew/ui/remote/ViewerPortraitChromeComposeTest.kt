package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.remote.wifi.PhotoMetadataState
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraCapture
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraPhoto
import com.sasch.cameragps.sharednew.remote.wifi.WifiFormatPolicy
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferState
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiPhotoDownload
import com.sasch.cameragps.sharednew.remote.wifi.originalFile
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.WindowClass
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The portrait viewer's chrome (v0.15.0): the format tag after the title in the top bar, the
 * details glyph at the right end of the EXIF bar, and under the photo one row with the download control centred and the
 * check box at its end — no info strip under the photo. The row and the photo keep their places
 * through every download phase, and a transfer's result floats just above the row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerPortraitChromeComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private val jpg = WifiCameraPhoto(1, "A.JPG", 5_000_000, "image/jpeg", "", captureId = "a", width = 7008, height = 4672)
    private val raw = WifiCameraPhoto(2, "A.ARW", 25_000_000, "image/x-sony-arw", "", captureId = "a")
    private val pair = WifiCameraCapture("a", listOf(jpg, raw))

    private class Case(
        val name: String,
        val policy: WifiFormatPolicy,
        val transfer: WifiImageTransferState = WifiImageTransferState(),
        val saved: Set<WifiPhotoDownload> = emptySet(),
    )

    private val ready = Case("ready", WifiFormatPolicy.JpegOnly)
    private val downloading = Case(
        "downloading", WifiFormatPolicy.Original,
        WifiImageTransferState(
            WifiImageTransferStatus.Downloading, filename = "A.ARW",
            bytesReceived = 12_345_678, totalBytes = 25_000_000, completedFiles = 1, totalFiles = 2,
        ),
    )
    private val savedJpgWithRaw = Case("savedJpgWithRaw", WifiFormatPolicy.JpegOnly, saved = setOf(originalFile(1)))
    private val failed = Case("failed", WifiFormatPolicy.Original, WifiImageTransferState(WifiImageTransferStatus.Failed))

    private var current by mutableStateOf(ready)
    private var opens = 0

    private fun parts(capture: WifiCameraCapture, details: Boolean) = ViewerParts(
        title = "A.JPG", capturedAt = null, position = "1 / 1", selectedCount = 0,
        info = viewerInfoStrip(pair, current.policy), capture = capture, image = null,
        metadata = MutableStateFlow<PhotoMetadataState>(PhotoMetadataState.Idle),
        download = viewerDownloadState(pair, current.policy, current.saved, current.transfer, false),
        transfer = current.transfer, selected = false, selectEnabled = true,
        onBack = {}, onToggleSelected = {}, onDownload = {}, onCancel = {},
        onOpenDetails = if (details) ({ opens++ }) else null,
    )

    private fun show(capture: WifiCameraCapture = pair, details: Boolean = true) {
        val photo: @Composable (Modifier) -> Unit = { Box(it.fillMaxSize().testTag("photo-bounds")) }
        val strip: @Composable (Modifier) -> Unit = { Box(it.testTag("under-photo-strip")) }
        val film: @Composable (Modifier) -> Unit = { Box(it) }
        compose.setContent {
            // Built in composition so the page follows [current] when a case changes.
            val parts = parts(capture, details)
            CameraGpsTheme(darkTheme = true) {
                GlassBackground {
                    ViewerBody(
                        WindowClass.Portrait, parts, remember { ViewerDrawerState(initiallyOpen = false) },
                        remember { FocusRequester() }, photo, strip, film,
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    private fun px(value: Float): Float = with(compose.density) { value.dp.toPx() }
    private fun dp(px: Float): Float = with(compose.density) { px.toDp() }.value

    private val onlyJpg = WifiCameraCapture("a", listOf(jpg))
    private val unknown = WifiCameraCapture(
        "a", listOf(WifiCameraPhoto(3, "A.TXT", 10, "text/plain", "", captureId = "a")),
    )

    @Test
    fun theFormatTagFollowsTheTitleInTheTopBar() {
        show()
        val title = compose.onNodeWithText("A.JPG").fetchSemanticsNode().boundsInRoot
        val tag = bounds(VIEWER_FORMAT_TAG)
        val hud = bounds(VIEWER_EXIF_HUD_TAG)
        val layout = "title=$title tag=$tag hud=$hud"
        assertTrue("after the title: $layout", tag.left >= title.right)
        assertTrue("on the title's line: $layout", abs(tag.center.y - title.center.y) <= px(2f))
        assertTrue("above the EXIF bar: $layout", tag.bottom <= hud.top)
        val label = compose.onNodeWithText("J&R").fetchSemanticsNode().boundsInRoot
        assertTrue("the grid's badge text inside the tag: tag=$tag label=$label",
            label.left >= tag.left && label.right <= tag.right && label.top >= tag.top && label.bottom <= tag.bottom)
        // The top bar carries the format only: no file size anywhere in the portrait chrome.
        compose.onAllNodesWithText("MB", substring = true).assertCountEquals(0)
        // The wide layouts' strip is not composed under the photo any more.
        compose.onNodeWithTag("under-photo-strip").assertDoesNotExist()
    }

    @Test
    fun aSingleJpegShowsTheJpgTag() {
        show(capture = onlyJpg)
        compose.onNodeWithText("JPG").assertExists()
    }

    @Test
    fun anUnknownFormatShowsNoTag() {
        show(capture = unknown)
        compose.onNodeWithTag(VIEWER_FORMAT_TAG).assertDoesNotExist()
    }

    @Test
    fun theDetailsGlyphEndsTheExifBarAndTheBarOpensTheDetails() {
        show()
        val hud = bounds(VIEWER_EXIF_HUD_TAG)
        val glyph = bounds(VIEWER_DETAILS_INDICATOR_TAG)
        val layout = "hud=$hud glyph=$glyph"
        assertTrue("inside the bar: $layout", glyph.right <= hud.right && glyph.left >= hud.left)
        val inset = dp(hud.right - glyph.right)
        assertTrue("at the right end, a paddings width in: $layout", inset in 8f..16f)
        assertEquals("centred on the line: $layout", hud.center.y, glyph.center.y, px(1f))
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG).performClick()
        compose.runOnIdle { assertEquals(1, opens) }
    }

    @Test
    fun aBarWithNothingToShowKeepsTheDetailsGlyph() {
        val blind = WifiCameraCapture("b", listOf(WifiCameraPhoto(9, "B.JPG", 1_000_000, "image/jpeg", "", captureId = "b")))
        show(capture = blind)
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG, useUnmergedTree = true).assertExists()
        compose.onNodeWithTag(VIEWER_DETAILS_INDICATOR_TAG, useUnmergedTree = true).assertExists()
        val hud = bounds(VIEWER_EXIF_HUD_TAG)
        val glyph = bounds(VIEWER_DETAILS_INDICATOR_TAG)
        val layout = "hud=$hud glyph=$glyph"
        assertEquals("as tall as a bar with cells: $layout", px(32f), hud.height, px(1f))
        assertEquals("the glyph centred, a paddings width on either side: $layout",
            glyph.left - hud.left, hud.right - glyph.right, px(1f))
    }

    @Test
    fun noBarWithoutShootingDataAndNoDetails() {
        val blind = WifiCameraCapture("b", listOf(WifiCameraPhoto(9, "B.JPG", 1_000_000, "image/jpeg", "", captureId = "b")))
        show(capture = blind, details = false)
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun theDownloadControlIsCentredWithTheCheckBoxAtTheEndOfTheRow() {
        show()
        val row = bounds(VIEWER_ACTION_ROW_TAG)
        val slot = bounds(VIEWER_DOWNLOAD_SLOT_TAG)
        val toggle = compose.onNodeWithContentDescription("Select this photo").fetchSemanticsNode().boundsInRoot
        val layout = "row=$row slot=$slot toggle=$toggle"
        assertEquals("a 48 dp row: $layout", px(48f), row.height, 1f)
        assertEquals("centred in the row: $layout", row.center.x, slot.center.x, 1f)
        assertEquals("the check box ends the row: $layout", row.right, toggle.right, 1f)
        compose.onNodeWithText("Download").assertIsEnabled()
    }

    @Test
    fun everyDownloadPhaseKeepsTheRowAndThePhotoStill() {
        show()
        val row = bounds(VIEWER_ACTION_ROW_TAG)
        val photo = bounds("photo-bounds")
        compose.onNodeWithText("Download").assertExists()
        // The control really changes in each phase, so equal bounds below are not a stale frame.
        val markers = listOf(
            downloading to ("Downloading" to true),
            savedJpgWithRaw to ("Saved" to false),
            failed to ("Download" to false),
        )
        markers.forEach { (case, marker) ->
            compose.runOnIdle { current = case }
            compose.waitForIdle()
            compose.onNodeWithText(marker.first, substring = marker.second).assertExists()
            assertEquals(case.name, row, bounds(VIEWER_ACTION_ROW_TAG))
            assertEquals(case.name, photo, bounds("photo-bounds"))
        }
    }

    @Test
    fun aTransferResultFloatsJustAboveTheRow() {
        current = downloading
        show()
        compose.runOnIdle { current = failed }
        compose.waitForIdle()
        val row = bounds(VIEWER_ACTION_ROW_TAG)
        val message = compose.onNodeWithTag("glass_snackbar").fetchSemanticsNode().boundsInRoot
        assertEquals(px(8f), row.top - message.bottom, 1f)
        compose.onNodeWithText("Download").assertExists()
    }
}
