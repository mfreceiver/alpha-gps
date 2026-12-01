package com.sasch.cameragps.sharednew.ui.remote

import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import com.sasch.cameragps.sharednew.remote.wifi.DateGroup
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraPhoto
import com.sasch.cameragps.sharednew.remote.wifi.WifiDownloadFormatSetting
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferState
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiPhotoBrowserState
import com.sasch.cameragps.sharednew.remote.wifi.WifiPhotoDownload
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteController
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.remote.wifi.WifiTransferFailureReason
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.time.AbstractLongTimeSource
import kotlin.time.DurationUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WifiPhotoBrowserComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private val cameraId = "AA:BB:CC:DD:EE:FF"
    private val registry = CameraSessionRegistry()
    private val controller = WifiRemoteController(
        CoroutineScope(Dispatchers.Main), registry, { _, _ -> error("No camera connection expected") }, {}, {},
    )
    private val timeSource = object : AbstractLongTimeSource(DurationUnit.MILLISECONDS) {
        override fun read(): Long = compose.mainClock.currentTime
    }
    private val viewModel = WifiRemoteViewModel(cameraId, controller, timeSource)
    private val raw = WifiCameraPhoto(1, "A.ARW", 25_000_000, "image/x-sony-arw", "", captureId = "a")
    private val liveRegion = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

    private fun showBrowser(
        browser: WifiPhotoBrowserState,
        options: WifiGridOptions = WifiGridOptions(),
        format: WifiDownloadFormatSetting = WifiDownloadFormatSetting.Default,
        dateKey: String? = "2026-11-27",
        showTopBar: Boolean = false,
        onDownload: (List<WifiPhotoDownload>) -> Unit = { error("No camera download expected") },
    ) {
        registry.upsert(cameraId) {
            it.copy(
                wifiRemote = WifiRemoteState(
                    phase = WifiRemotePhase.Ready,
                    photoBrowser = browser.copy(open = true, dateKey = dateKey),
                ),
            )
        }
        var gridOptions by mutableStateOf(options)
        compose.setContent {
            val sessions by controller.sessions.collectAsState()
            CameraGpsTheme {
                GlassBackground(contentIsBackdropSource = false) {
                    Column {
                        val state = sessions.getValue(cameraId).wifiRemote
                        if (showTopBar) {
                            WifiPhotoBrowserTopBar(state, viewModel, gridOptions, { gridOptions = it }, {})
                        }
                        WifiPhotoBrowser(
                            state = state,
                            viewModel = viewModel,
                            onDownload = onDownload,
                            downloadFormat = format,
                            gridOptions = gridOptions,
                            onGridOptionsChange = { gridOptions = it },
                        )
                    }
                }
            }
        }
    }

    private fun dayPhotos() = (1L..120).map { handle ->
        raw.copy(handle = handle, filename = "PHOTO_$handle.ARW", captureId = "capture-$handle")
    }

    private class CountedPhotos(private val photos: List<WifiCameraPhoto>) : AbstractList<WifiCameraPhoto>() {
        var reads = 0
            private set
        override val size get() = photos.size
        override fun get(index: Int): WifiCameraPhoto {
            reads++
            return photos[index]
        }
    }

    // An off-screen handle distinguishes a full-day filter or batch plan from visible tile work.
    private class SavedDownloadProbe(
        private val watched: WifiPhotoDownload,
        private val saved: Set<WifiPhotoDownload> = emptySet(),
    ) : AbstractSet<WifiPhotoDownload>() {
        var lookups = 0
            private set
        override val size get() = saved.size
        override fun iterator() = saved.iterator()
        override fun contains(element: WifiPhotoDownload): Boolean {
            if (element == watched) lookups++
            return element in saved
        }
    }

    @Test
    fun longPressDragReusesTheDayIndexAndTheOnlyUnsavedGrid() {
        val photos = dayPhotos()
        val source = CountedPhotos(photos)
        val saved = SavedDownloadProbe(WifiPhotoDownload(photos.last().handle))
        showBrowser(
            WifiPhotoBrowserState(photos = source, savedDownloads = saved),
            options = WifiGridOptions(onlyUnsaved = true),
        )

        compose.onNodeWithContentDescription("PHOTO_1").assertExists()
        val reads = source.reads
        val lookups = saved.lookups
        assertTrue("the day was indexed", reads >= photos.size)
        assertTrue("the off-screen photo was checked by the filter", lookups > 0)

        // Enter at the selection callbacks used by the grid's long-press handler. Keep the
        // real grid composed and wait after each update so the recompositions cannot coalesce.
        val drag = compose.runOnIdle { checkNotNull(viewModel.beginRangeSelection("capture-1")) }
        compose.onNodeWithContentDescription("PHOTO_1").assertIsSelected()
        compose.runOnIdle { assertTrue(viewModel.updateRangeSelection(drag, 2)) }
        compose.onNodeWithContentDescription("PHOTO_3").assertIsSelected()
        compose.runOnIdle { assertTrue(viewModel.updateRangeSelection(drag, 1)) }
        compose.onNodeWithContentDescription("PHOTO_2").assertIsSelected()
        compose.runOnIdle { viewModel.endRangeSelection(drag) }

        assertEquals(setOf("capture-1", "capture-2"), viewModel.selectedPhotoIds)
        assertEquals("drag must reuse the grouped day index", reads, source.reads)
        assertEquals("drag must reuse the filtered grid", lookups, saved.lookups)
    }

    @Test
    fun attemptsAndFailuresDoNotReplanTheSelectionUntilTheSavedFilesChange() {
        val photos = dayPhotos()
        val attemptedPhoto = photos.first()
        val watched = WifiPhotoDownload(photos.last().handle)
        val initialSaved = SavedDownloadProbe(watched)
        showBrowser(
            WifiPhotoBrowserState(photos = photos, savedDownloads = initialSaved),
            format = WifiDownloadFormatSetting.JpgRaw,
        )
        compose.runOnIdle {
            viewModel.togglePhotoSelection("capture-${attemptedPhoto.handle}")
            viewModel.togglePhotoSelection("capture-${watched.handle}")
        }
        val downloadButton = compose.onNodeWithText("Download 2 files (48 MB)")
        downloadButton.assertExists()
        val initialLookups = initialSaved.lookups
        assertTrue("the selected off-screen file was planned", initialLookups > 0)

        fun publish(transfer: WifiImageTransferState, saved: Set<WifiPhotoDownload> = initialSaved) {
            compose.runOnIdle {
                registry.updateIfPresent(cameraId) {
                    it.copy(wifiRemote = it.wifiRemote.copy(
                        imageTransfer = transfer,
                        photoBrowser = it.wifiRemote.photoBrowser.copy(savedDownloads = saved),
                    ))
                }
            }
        }

        val attempt = WifiImageTransferState(
            WifiImageTransferStatus.Downloading, filename = attemptedPhoto.filename,
            bytesReceived = 1, totalBytes = attemptedPhoto.size, totalFiles = 2,
        )
        publish(attempt)
        downloadButton.assertDoesNotExist()
        publish(attempt.copy(bytesReceived = 2))
        compose.waitForIdle()
        assertEquals("progress must not replan the batch", initialLookups, initialSaved.lookups)

        publish(attempt.copy(
            status = WifiImageTransferStatus.Failed,
            failureReason = WifiTransferFailureReason.Protocol,
        ))
        compose.onNodeWithText("Communication with the camera was interrupted. Reconnect the camera and try again.")
            .assertExists()
        downloadButton.assertExists()
        assertEquals("failed files remain eligible without replanning", initialLookups, initialSaved.lookups)

        val savedAfterRetry = SavedDownloadProbe(watched, setOf(WifiPhotoDownload(attemptedPhoto.handle)))
        publish(attempt.copy(status = WifiImageTransferStatus.Saved, completedFiles = 1, totalFiles = 1), savedAfterRetry)
        compose.onNodeWithText("Download 1 files (24 MB)").assertExists()
        assertTrue("saving a file invalidates the plan", savedAfterRetry.lookups > 0)
    }

    @Test
    fun dateListKeepsScrollAcrossADayRoundTripAndResetsOnCatalogReplacement() {
        val dates = (1..28).map { DateGroup("2026-11-${it.toString().padStart(2, '0')}", 1) }
        val browser = WifiPhotoBrowserState(open = true, dates = dates, browserGeneration = 3)
        showBrowser(browser, dateKey = null)
        val day = dates[14].key
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(14)
        val row = compose.onNodeWithText(day)
        val before = row.fetchSemanticsNode().boundsInRoot

        fun publish(next: WifiPhotoBrowserState) {
            compose.runOnIdle {
                registry.updateIfPresent(cameraId) { it.copy(wifiRemote = it.wifiRemote.copy(photoBrowser = next)) }
            }
        }

        publish(browser.copy(dateKey = day, photos = listOf(raw), pageRevision = 1))
        row.assertDoesNotExist()
        publish(browser.copy(pageRevision = 2))
        assertEquals(before, row.fetchSemanticsNode().boundsInRoot)
        publish(browser.copy(pageRevision = 3, browserGeneration = 4))
        compose.onNodeWithText(dates.first().key).assertExists()
        row.assertDoesNotExist()
    }

    @Test
    fun gridBodyAndBothNamedActionsHaveNoClickOrLongClickWhileBusy() {
        showBrowser(WifiPhotoBrowserState(photos = listOf(raw)))
        val nodes = listOf("A", "Preview A", "Selection for A").map { compose.onNodeWithContentDescription(it) }
        val longClick = SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick)
        for (node in nodes) node.assert(hasClickAction())
        nodes.first().assert(longClick)
        compose.runOnIdle {
            registry.updateIfPresent(cameraId) {
                it.copy(wifiRemote = it.wifiRemote.copy(
                    imageTransfer = WifiImageTransferState(WifiImageTransferStatus.Downloading, filename = raw.filename),
                ))
            }
        }
        for (node in nodes) node.assertIsNotEnabled().assert(!hasClickAction()).assert(!longClick)
    }

    @Test
    fun showAllTurnsOffOnlyUnsavedAndRestoresTheSavedCapture() {
        showBrowser(
            WifiPhotoBrowserState(photos = listOf(raw), savedDownloads = setOf(WifiPhotoDownload(raw.handle))),
            options = WifiGridOptions(onlyUnsaved = true),
        )

        compose.onNodeWithContentDescription(raw.filename.substringBeforeLast('.')).assertDoesNotExist()
        compose.onNodeWithText("Show all photos").performClick()
        compose.onNodeWithContentDescription(raw.filename.substringBeforeLast('.')).assertExists()
        compose.onNodeWithText("Show all photos").assertDoesNotExist()
    }

    @Test
    fun skippedOnlyResultLeavesTheLastRowReachableAndCanBeDismissedImmediately() {
        val photos = (1L..36).map { handle ->
            raw.copy(handle = handle, filename = "PHOTO_$handle.ARW", captureId = "capture-$handle")
        }
        showBrowser(WifiPhotoBrowserState(photos = photos), format = WifiDownloadFormatSetting.Jpg)
        compose.runOnIdle { viewModel.togglePhotoSelection("capture-1") }
        compose.onNodeWithText("1 will be skipped", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Nothing to download").performClick()

        val summary = compose.onNodeWithText("Downloaded 0, skipped 1 (1 without JPG)")
        summary.assert(liveRegion)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(photos.lastIndex)
        val lastTile = compose.onNodeWithContentDescription(photos.last().filename.substringBeforeLast('.'))
        assertTrue(lastTile.fetchSemanticsNode().boundsInRoot.bottom < summary.fetchSemanticsNode().boundsInRoot.top)

        compose.onNodeWithContentDescription("Dismiss").performClick()
        summary.assertDoesNotExist()
        assertTrue(viewModel.selectedPhotoIds.isEmpty())
        compose.onNodeWithText("Nothing to download").assertDoesNotExist()
        compose.onNodeWithContentDescription("Dismiss").assertDoesNotExist()
    }

    private fun completeJpegBatch() {
        val jpeg = raw.copy(filename = "A.JPG", mimeType = "image/jpeg")
        showBrowser(
            WifiPhotoBrowserState(photos = listOf(jpeg)),
            format = WifiDownloadFormatSetting.JpgRaw,
            showTopBar = true,
            onDownload = { downloads ->
                registry.updateIfPresent(cameraId) {
                    it.copy(wifiRemote = it.wifiRemote.copy(
                        imageTransfer = WifiImageTransferState(
                            WifiImageTransferStatus.Saved, completedFiles = 1, totalFiles = 1,
                        ),
                        photoBrowser = it.wifiRemote.photoBrowser.copy(savedDownloads = downloads.toSet()),
                    ))
                }
            },
        )
        compose.runOnIdle { viewModel.togglePhotoSelection("a") }
        compose.onNodeWithText("1 selected").assertExists()
        compose.onNodeWithContentDescription("Cancel selection").assertExists()
        compose.onNodeWithText("Download 1 files", substring = true).performClick()
        compose.onNodeWithText("Downloaded 1").assert(liveRegion)
        compose.onNodeWithText("1 selected").assertDoesNotExist()
        compose.onNodeWithContentDescription("Cancel selection").assertDoesNotExist()
        compose.onNodeWithText("2026-11-27").assertExists()
        compose.onNodeWithText("Download 1 files", substring = true).assertDoesNotExist()
    }

    @Test
    fun savedBatchExitsSelectionModeAndResultDisappearsAfterFiveSeconds() {
        completeJpegBatch()
        compose.mainClock.autoAdvance = false
        val remaining = compose.runOnIdle {
            viewModel.batchResultRemaining(checkNotNull(viewModel.batchResult)).inWholeMilliseconds
        }
        compose.mainClock.advanceTimeBy(remaining - 1, ignoreFrameDuration = true)
        val summary = compose.onNodeWithText("Downloaded 1")
        summary.assertExists()
        compose.mainClock.advanceTimeBy(1, ignoreFrameDuration = true)
        compose.mainClock.advanceTimeByFrame()
        summary.assertDoesNotExist()
        compose.onNodeWithContentDescription("Dismiss").assertDoesNotExist()
        compose.onNodeWithText("2026-11-27").assertExists()
    }

    @Test
    fun accessibilityKeepsTheSavedResultUntilDismissed() {
        val manager = RuntimeEnvironment.getApplication().getSystemService(AccessibilityManager::class.java)
        shadowOf(manager).setEnabled(true)
        completeJpegBatch()
        compose.mainClock.advanceTimeBy(20_000)
        val summary = compose.onNodeWithText("Downloaded 1")
        summary.assertExists()
        compose.onNodeWithContentDescription("Dismiss").performClick()
        summary.assertDoesNotExist()
    }

    @Test
    fun blockedBackShowsAnInPageAnnouncementWithoutMovingTheGrid() {
        showBrowser(WifiPhotoBrowserState(photos = listOf(raw)))
        val tile = compose.onNodeWithContentDescription(raw.filename.substringBeforeLast('.'))
        val before = tile.fetchSemanticsNode().boundsInRoot
        compose.runOnIdle {
            registry.updateIfPresent(cameraId) {
                it.copy(wifiRemote = it.wifiRemote.copy(
                    imageTransfer = WifiImageTransferState(WifiImageTransferStatus.Downloading, filename = raw.filename),
                ))
            }
            viewModel.navigateBack { error("Busy browser closed") }
        }
        compose.onNodeWithText("Wait for the current operation", substring = true).assert(liveRegion)
        assertEquals(before, tile.fetchSemanticsNode().boundsInRoot)
    }
}
