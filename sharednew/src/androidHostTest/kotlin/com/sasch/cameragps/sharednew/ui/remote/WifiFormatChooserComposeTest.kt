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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.sasch.cameragps.sharednew.remote.wifi.PhotoMetadataState
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraCapture
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraPhoto
import com.sasch.cameragps.sharednew.remote.wifi.WifiFormatPolicy
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferState
import com.sasch.cameragps.sharednew.remote.wifi.WifiPhotoDownload
import com.sasch.cameragps.sharednew.remote.wifi.batchFormatChoices
import com.sasch.cameragps.sharednew.remote.wifi.originalFile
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
 * "Ask each time" on the JVM (Robolectric + Compose): the viewer's Download button opens the in-page
 * format chooser only when the photo has more than one format, the pick downloads exactly that
 * choice's files, and Cancel downloads nothing; the batch chooser rows show what each format fetches
 * and skips and disable a format nobody in the selection has. Look and feel are device checks.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WifiFormatChooserComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private val jpg = WifiCameraPhoto(1, "A.JPG", 5_000_000, "image/jpeg", "", captureId = "a")
    private val raw = WifiCameraPhoto(2, "A.ARW", 25_000_000, "image/x-sony-arw", "", captureId = "a")
    private val pair = WifiCameraCapture("a", listOf(jpg, raw))
    private val jpgOnly = WifiCameraCapture("j", listOf(jpg.copy(handle = 3, captureId = "j")))

    private fun showViewer(capture: WifiCameraCapture, downloads: MutableList<List<WifiPhotoDownload>>, saved: Set<WifiPhotoDownload> = emptySet(), transfer: WifiImageTransferState = WifiImageTransferState()) {
        val parts = ViewerParts(
            title = "A.JPG", capturedAt = null, position = "1 / 1", selectedCount = 0,
            info = viewerInfoStrip(capture, null),
            capture = capture, image = null as ImageBitmap?,
            metadata = MutableStateFlow<PhotoMetadataState>(PhotoMetadataState.Idle),
            download = viewerDownloadState(capture, null, saved, transfer, browserLoading = false),
            transfer = transfer, selected = false, selectEnabled = true,
            onBack = {}, onToggleSelected = {}, onDownload = { downloads += it }, onCancel = {},
            onOpenDetails = null, onRedownload = { downloads += it }, redownloadPolicy = null, savedDownloads = saved,
        )
        // Only the photo fills its area; the strip / filmstrip slots keep their own size so the
        // download row below stays on screen.
        val photo: @Composable (Modifier) -> Unit = { modifier -> Box(modifier.fillMaxSize()) }
        val slot: @Composable (Modifier) -> Unit = { modifier -> Box(modifier) }
        compose.setContent {
            val stripFocus = remember { FocusRequester() }
            CameraGpsTheme(darkTheme = true) {
                GlassBackground {
                    ViewerBody(WindowClass.Portrait, parts, ViewerDrawerState(initiallyOpen = false), stripFocus, photo, slot, slot)
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun aPhotoWithJpgAndRawAsksAndDownloadsThePickedFormatOnly() {
        val downloads = mutableListOf<List<WifiPhotoDownload>>()
        showViewer(pair, downloads)
        compose.onNodeWithText("Download").performClick()
        compose.waitForIdle()
        assertTrue("nothing downloaded before the pick", downloads.isEmpty())
        compose.onNodeWithText("Download format").assertExists()
        // The photo's formats, JPG preselected.
        compose.onNodeWithText("JPG").assertIsSelected()
        compose.onNodeWithText("JPG + RAW").assertExists()
        compose.onNodeWithText("RAW").performClick()
        compose.onNodeWithText("RAW").assertIsSelected()
        compose.onAllNodesWithText("Download").onLast().performClick()
        compose.waitForIdle()
        assertEquals(listOf(listOf(originalFile(2))), downloads)
        compose.onAllNodesWithText("Download format").assertCountEquals0()
    }

    @Test
    fun redownloadOfSavedPairAsksAndSubmitsOnlyTheSelectedFormat() {
        val downloads = mutableListOf<List<WifiPhotoDownload>>()
        showViewer(pair, downloads, setOf(originalFile(1), originalFile(2)))
        compose.onNodeWithContentDescription("Download again").performClick()
        compose.onNodeWithText("Download format").assertExists()
        assertTrue(downloads.isEmpty())
        compose.onNodeWithText("RAW").performClick()
        compose.onAllNodesWithText("Download").onLast().performClick()
        assertEquals(listOf(listOf(originalFile(2))), downloads)
        compose.onNodeWithContentDescription("Download again").performClick()
        compose.onNodeWithText("JPG + RAW").performClick()
        compose.onAllNodesWithText("Download").onLast().performClick()
        assertEquals(listOf(listOf(originalFile(2)), listOf(originalFile(1), originalFile(2))), downloads)
        compose.onNodeWithContentDescription("Download again").performClick()
        compose.onNodeWithText("JPG").performClick()
        compose.onAllNodesWithText("Download").onLast().performClick()
        assertEquals(listOf(originalFile(1)), downloads.last())
    }

    @Test
    fun partiallySavedPairRedownloadsOnlySavedJpgAndNormalDownloadStillGetsRaw() {
        val downloads = mutableListOf<List<WifiPhotoDownload>>()
        showViewer(pair, downloads, setOf(originalFile(1)))
        compose.onNodeWithContentDescription("Download again").performClick()
        assertEquals(listOf(listOf(originalFile(1))), downloads)
        compose.onNodeWithText("Download").performClick()
        assertEquals(listOf(originalFile(2)), downloads.last())
    }

    @Test
    fun savedJpgCanBeDownloadedAgainWhenRawIsTooLarge() {
        val downloads = mutableListOf<List<WifiPhotoDownload>>()
        showViewer(WifiCameraCapture("a", listOf(jpg, raw.copy(downloadable = false))), downloads, setOf(originalFile(1)))
        compose.onNodeWithContentDescription("Download again").performClick()
        assertEquals(listOf(listOf(originalFile(1))), downloads)
    }

    private fun assertPartialRedownloadHint(capture: WifiCameraCapture, action: String, hint: String) {
        val downloads = mutableListOf<List<WifiPhotoDownload>>()
        showViewer(capture, downloads, setOf(originalFile(1)))
        val button = compose.onNodeWithContentDescription(action)
        button.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, hint))
        compose.mainClock.autoAdvance = false
        button.performTouchInput { longClick() }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText(hint).assertExists()
        compose.mainClock.autoAdvance = true
        button.performClick()
        assertEquals(listOf(listOf(originalFile(1))), downloads)
    }

    @Test
    @Config(qualifiers = "en-w320dp-h720dp")
    fun partiallySavedPairExplainsActualRedownloadInEnglish() =
        assertPartialRedownloadHint(pair, "Download again", "Download JPG again")

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h720dp")
    fun partiallySavedPairExplainsActualRedownloadInChinese() =
        assertPartialRedownloadHint(pair, "重新下载", "重新下载 JPG")

    @Test
    @Config(qualifiers = "en-w320dp-h720dp")
    fun oversizedRawExplainsActualRedownloadInEnglish() =
        assertPartialRedownloadHint(WifiCameraCapture("a", listOf(jpg, raw.copy(downloadable = false))), "Download again", "Download JPG again")

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h720dp")
    fun oversizedRawExplainsActualRedownloadInChinese() =
        assertPartialRedownloadHint(WifiCameraCapture("a", listOf(jpg, raw.copy(downloadable = false))), "重新下载", "重新下载 JPG")

    @Test
    fun redownloadIsDisabledWhileTransferIsBusy() {
        val downloads = mutableListOf<List<WifiPhotoDownload>>()
        showViewer(pair, downloads, setOf(originalFile(1)), WifiImageTransferState(WifiImageTransferStatus.Downloading))
        compose.onNodeWithContentDescription("Download again").assertIsNotEnabled()
        assertTrue(downloads.isEmpty())
    }

    @Test
    fun redownloadChooserDoesNotFollowAnotherCapture() {
        val downloads = mutableListOf<List<WifiPhotoDownload>>()
        var current by mutableStateOf(pair)
        val saved = setOf(originalFile(1), originalFile(2), originalFile(3))
        val photo: @Composable (Modifier) -> Unit = { modifier -> Box(modifier.fillMaxSize()) }
        val slot: @Composable (Modifier) -> Unit = { modifier -> Box(modifier) }
        compose.setContent {
            val capture = current
            val parts = ViewerParts(
                title = capture.name, capturedAt = null, position = null, selectedCount = 0,
                info = viewerInfoStrip(capture, null), capture = capture, image = null,
                metadata = remember { MutableStateFlow<PhotoMetadataState>(PhotoMetadataState.Idle) },
                download = viewerDownloadState(capture, null, saved, WifiImageTransferState(), false),
                transfer = WifiImageTransferState(), selected = false, selectEnabled = true,
                onBack = {}, onToggleSelected = {}, onDownload = {}, onCancel = {}, onOpenDetails = null,
                onRedownload = { downloads += it }, redownloadPolicy = null, savedDownloads = saved,
            )
            val focus = remember { FocusRequester() }
            CameraGpsTheme { GlassBackground {
                ViewerBody(WindowClass.Portrait, parts, ViewerDrawerState(false), focus, photo, slot, slot)
            } }
        }
        compose.onNodeWithContentDescription("Download again").performClick()
        compose.onNodeWithText("Download format").assertExists()
        compose.runOnIdle { current = jpgOnly }
        compose.onAllNodesWithText("Download format").assertCountEquals0()
        compose.onNodeWithContentDescription("Download again").performClick()
        assertEquals(listOf(listOf(originalFile(3))), downloads)
    }

    @Test
    fun cancelDownloadsNothing() {
        val downloads = mutableListOf<List<WifiPhotoDownload>>()
        showViewer(pair, downloads)
        compose.onNodeWithText("Download").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertTrue(downloads.isEmpty())
        compose.onAllNodesWithText("Download format").assertCountEquals0()
    }

    @Test
    fun aPhotoWithOneFormatDownloadsWithoutAsking() {
        val downloads = mutableListOf<List<WifiPhotoDownload>>()
        showViewer(jpgOnly, downloads)
        compose.onNodeWithText("Download").performClick()
        compose.waitForIdle()
        assertEquals(listOf(listOf(originalFile(3))), downloads)
        compose.onAllNodesWithText("Download format").assertCountEquals0()
    }

    @Test
    fun batchRowsShowWhatEachFormatFetchesAndDisableAMissingOne() {
        val heifOnly = WifiCameraCapture("h", listOf(WifiCameraPhoto(5, "H.HIF", 1_000_000, "image/heif", "", captureId = "h")))
        var confirmed: WifiFormatPolicy? = null
        var open by mutableStateOf(true)
        compose.setContent {
            CameraGpsTheme {
                GlassBackground {
                    if (open) {
                        WifiFormatChooserDialog(
                            options = batchChooserOptions(batchFormatChoices(listOf(jpgOnly, heifOnly), emptySet())),
                            onConfirm = { confirmed = it; open = false },
                            onDismiss = { open = false },
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("JPG").assertIsSelected().assertIsEnabled()
        compose.onNodeWithText("1 files · 4.8 MB · 1 will be skipped (1 without JPG)").assertExists()
        compose.onNodeWithText("RAW").assertIsNotEnabled()
        compose.onNodeWithText("All originals").performClick()
        compose.onNodeWithText("Download").performClick()
        compose.waitForIdle()
        assertEquals(WifiFormatPolicy.Original, confirmed)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun batchOriginalsLabelIsChineseAndIncludesHeif() {
        val heif = WifiCameraPhoto(5, "H.HIF", 1_000_000, "image/heif", "", captureId = "h")
        var confirmed: WifiFormatPolicy? = null
        compose.setContent {
            CameraGpsTheme {
                GlassBackground {
                    WifiFormatChooserDialog(
                        options = batchChooserOptions(batchFormatChoices(listOf(WifiCameraCapture("h", listOf(heif))), emptySet())),
                        onConfirm = { confirmed = it }, onDismiss = {},
                    )
                }
            }
        }
        compose.onNodeWithText("全部原件").assertIsSelected().assertIsEnabled()
        compose.onNodeWithText("下载").performClick()
        assertEquals(WifiFormatPolicy.Original, confirmed)
    }

    @Test
    fun heifAndRawSinglePhotoShowsActualFormatsAndDownloadsBoth() {
        val heif = WifiCameraPhoto(5, "H.HIF", 1_000_000, "image/heif", "", captureId = "h")
        val heifRaw = raw.copy(handle = 6, captureId = "h")
        val downloads = mutableListOf<List<WifiPhotoDownload>>()
        showViewer(WifiCameraCapture("h", listOf(heif, heifRaw)), downloads)
        compose.onNodeWithText("Download").performClick()
        compose.onNodeWithText("HEIF + RAW").performClick()
        compose.onAllNodesWithText("Download").onLast().performClick()
        assertEquals(listOf(listOf(originalFile(5), originalFile(6))), downloads)
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteractionCollection.assertCountEquals0() {
        assertEquals(0, fetchSemanticsNodes().size)
    }
}
