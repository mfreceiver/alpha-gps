package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.remote.wifi.PhotoMetadataState
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraCapture
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraPhoto
import com.sasch.cameragps.sharednew.remote.wifi.WifiFormatPolicy
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferState
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiPhotoDownload
import com.sasch.cameragps.sharednew.ui.theme.AlphaDimens
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.WindowClass
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The portrait dock (v0.15.0): one 48 dp row under the photo. On a wide screen the info strip sits
 * at its left, at most half of the row, with the download control at the right end and the check
 * box beyond it. A control that needs the whole row (progress, "Saved" beside a RAW action) takes
 * the strip's place for that phase only. Narrow screens and large text keep the strip on a row of
 * its own. The row and the photo never move, and a transfer's result floats just above the row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerDockComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private val jpg = WifiCameraPhoto(1, "A.JPG", 5_000_000, "image/jpeg", "", captureId = "a")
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
    private val savedJpgWithRaw = Case("savedJpgWithRaw", WifiFormatPolicy.JpegOnly, saved = setOf(WifiPhotoDownload(1)))
    private val savedAll = Case("saved", WifiFormatPolicy.Original, saved = setOf(WifiPhotoDownload(1), WifiPhotoDownload(2)))
    private val failed = Case("failed", WifiFormatPolicy.Original, WifiImageTransferState(WifiImageTransferStatus.Failed))

    private var current by mutableStateOf(ready)

    private fun parts() = ViewerParts(
        title = "A.JPG", capturedAt = null, position = "1 / 1", selectedCount = 0,
        info = viewerInfoStrip(pair, current.policy),
        capture = pair, image = null,
        metadata = MutableStateFlow<PhotoMetadataState>(PhotoMetadataState.Idle),
        download = viewerDownloadState(pair, current.policy, current.saved, current.transfer, false),
        transfer = current.transfer, selected = false, selectEnabled = true,
        onBack = {}, onToggleSelected = {}, onDownload = {}, onCancel = {}, onOpenDetails = null,
    )

    private fun show(fontScale: Float = 1f) {
        val photo: @Composable (Modifier) -> Unit = { Box(it.fillMaxSize().testTag("photo-bounds")) }
        // The real strip is a 48 dp glass bar; the stand-in keeps that height.
        val strip: @Composable (Modifier) -> Unit = { Box(it.height(AlphaDimens.minTouchTarget).testTag("dock-strip")) }
        val film: @Composable (Modifier) -> Unit = { Box(it) }
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                CameraGpsTheme(darkTheme = true) {
                    GlassBackground {
                        ViewerBody(
                            WindowClass.Portrait, parts(), remember { ViewerDrawerState(false) },
                            remember { FocusRequester() }, photo, strip, film,
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
    private fun px(value: Float): Float = with(compose.density) { value.dp.toPx() }

    private fun assertStacked(label: String) {
        val row = bounds(VIEWER_ACTION_ROW_TAG)
        val strip = bounds("dock-strip")
        assertTrue("$label: the strip is a row of its own above the actions: $strip / $row", strip.bottom <= row.top)
        compose.onNodeWithTag(VIEWER_DOWNLOAD_SLOT_TAG).assertExists()
    }

    @Test
    fun widePortraitKeepsTheStripToTheLeftAndTheActionsAtTheEnd() {
        show()
        val row = bounds(VIEWER_ACTION_ROW_TAG)
        val strip = bounds("dock-strip")
        val slot = bounds(VIEWER_DOWNLOAD_SLOT_TAG)
        val toggle = compose.onNodeWithContentDescription("Select this photo").fetchSemanticsNode().boundsInRoot
        // The row is measured inside its own 12 dp side margins.
        val gap = px(8f)
        val inner = row.width
        val layout = "row=$row strip=$strip slot=$slot toggle=$toggle"
        assertEquals(layout, 0f, strip.left - row.left, 1f)
        assertEquals(layout, px(48f), row.height, 1f)
        assertEquals(layout, row.top, strip.top, 1f)
        assertEquals(layout, row.bottom, strip.bottom, 1f)
        assertTrue("at most half of the row: $strip", strip.width <= inner / 2 + 1f)
        assertTrue("still a useful half: $strip", strip.width >= inner * 0.38f)
        assertTrue("the control follows the strip", slot.left >= strip.right + gap - 1f)
        assertEquals(strip.right + gap, slot.left, 1f)
        assertEquals(slot.right + gap, toggle.left, 1f)
        // The check box's 48 dp touch target may overhang the 24 dp glyph by up to 12 dp.
        assertTrue("the check box ends the row: $toggle / $row", kotlin.math.abs(toggle.center.x - (row.right - px(12f))) <= px(13f))
        assertEquals(row.bottom, toggle.bottom, 1f)
        compose.onNodeWithText("Download").assertIsEnabled()
    }

    @Test
    fun progressAndTheRawFollowUpTakeTheStripsPlaceWithoutMovingTheRowOrThePhoto() {
        current = ready
        show()
        val row = bounds(VIEWER_ACTION_ROW_TAG)
        val photo = bounds("photo-bounds")
        val compactSlot = bounds(VIEWER_DOWNLOAD_SLOT_TAG)
        listOf(downloading, savedJpgWithRaw).forEach { case ->
            current = case
            compose.waitForIdle()
            assertEquals(case.name, row, bounds(VIEWER_ACTION_ROW_TAG))
            assertEquals(case.name, photo, bounds("photo-bounds"))
            compose.onNodeWithTag("dock-strip").assertDoesNotExist()
            val slot = bounds(VIEWER_DOWNLOAD_SLOT_TAG)
            assertEquals("$case.name: the control starts where the strip was", row.left, slot.left, 1f)
            assertTrue("$case.name: the control has the strip's room", slot.width > compactSlot.width)
        }
        current = savedAll
        compose.waitForIdle()
        compose.onNodeWithTag("dock-strip").assertExists()
        compose.onNodeWithText("Saved").assertExists()
        assertEquals(row, bounds(VIEWER_ACTION_ROW_TAG))
    }

    @Test
    @Config(qualifiers = "w320dp-h720dp")
    fun narrowScreensKeepTheStripOnItsOwnRow() {
        show()
        assertStacked("320 dp")
    }

    @Test
    fun largeTextKeepsTheStripOnItsOwnRow() {
        show(fontScale = 2f)
        assertStacked("font x2")
    }

    @Test
    fun aTransferResultFloatsJustAboveTheRow() {
        current = downloading
        show()
        current = failed
        compose.waitForIdle()
        val row = bounds(VIEWER_ACTION_ROW_TAG)
        val message = compose.onNodeWithTag("glass_snackbar").fetchSemanticsNode().boundsInRoot
        assertEquals(px(8f), row.top - message.bottom, 1f)
        compose.onNodeWithText("Download").assertExists()
    }
}
