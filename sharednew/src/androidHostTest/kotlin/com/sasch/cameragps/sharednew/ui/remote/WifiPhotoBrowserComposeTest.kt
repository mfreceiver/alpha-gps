package com.sasch.cameragps.sharednew.ui.remote

import android.view.accessibility.AccessibilityManager
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import com.sasch.cameragps.sharednew.remote.wifi.CameraPhotoPage
import com.sasch.cameragps.sharednew.remote.wifi.DateGroup
import com.sasch.cameragps.sharednew.remote.wifi.WifiAutomaticConnector
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraPhoto
import com.sasch.cameragps.sharednew.remote.wifi.WifiCaptureStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiDownloadFormatSetting
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferState
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiPhotoBrowserState
import com.sasch.cameragps.sharednew.remote.wifi.WifiPhotoDownload
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteConnection
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteController
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteFailure
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.remote.wifi.WifiSessionPurpose
import com.sasch.cameragps.sharednew.remote.wifi.WifiTransferFailureReason
import com.sasch.cameragps.sharednew.remote.wifi.originalFile
import com.sasch.cameragps.sharednew.ui.components.feedback.AlphaHaptics
import com.sasch.cameragps.sharednew.ui.components.feedback.HapticCue
import com.sasch.cameragps.sharednew.ui.components.feedback.LocalAlphaHaptics
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHostState
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.Contrast
import com.sasch.cameragps.sharednew.ui.theme.DarkAlphaColors
import com.sasch.cameragps.sharednew.ui.theme.LightAlphaColors
import com.sasch.cameragps.sharednew.ui.theme.WindowClass
import com.sasch.cameragps.sharednew.ui.theme.windowClassOf
import kotlin.time.AbstractLongTimeSource
import kotlin.time.DurationUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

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

    /** The touch-feedback switch and pulses emitted by the test provider. */
    private var feedbackEnabled by mutableStateOf(true)
    private var pulses = 0
    private val haptics = AlphaHaptics { cue ->
        assertEquals(HapticCue.RemoteAction, cue)
        if (feedbackEnabled) pulses++
    }

    private fun showBrowser(
        browser: WifiPhotoBrowserState,
        options: WifiGridOptions = WifiGridOptions(),
        format: WifiDownloadFormatSetting = WifiDownloadFormatSetting.Default,
        dateKey: String? = "2026-11-27",
        showTopBar: Boolean = false,
        darkTheme: Boolean = false,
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
            CompositionLocalProvider(LocalAlphaHaptics provides haptics) {
                CameraGpsTheme(darkTheme = darkTheme) {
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
        val saved = SavedDownloadProbe(originalFile(photos.last().handle))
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
    fun dismissingPartialFailurePrunesSavedSelectionWhenFiltered() {
        val photos = dayPhotos().take(2)
        showBrowser(WifiPhotoBrowserState(photos = photos), options = WifiGridOptions(onlyUnsaved = true))
        compose.runOnIdle {
            viewModel.togglePhotoSelection("capture-1")
            viewModel.togglePhotoSelection("capture-2")
            val state = registry.get(cameraId)!!.wifiRemote
            viewModel.requestBatchDownload(com.sasch.cameragps.sharednew.remote.wifi.WifiFormatPolicy.Original, state) { }
            registry.updateIfPresent(cameraId) {
                it.copy(wifiRemote = it.wifiRemote.copy(
                    imageTransfer = WifiImageTransferState(WifiImageTransferStatus.Failed),
                    photoBrowser = it.wifiRemote.photoBrowser.copy(savedDownloads = setOf(originalFile(1))),
                ))
            }
        }
        compose.waitForIdle()
        assertEquals(setOf("capture-1", "capture-2"), viewModel.selectedPhotoIds)
        compose.runOnIdle { viewModel.dismissTransferResult() }
        compose.waitForIdle()
        assertEquals(setOf("capture-2"), viewModel.selectedPhotoIds)
    }

    @Test
    fun rejectedFileOffersExplicitSkipAndOnlyContinuesRemainingFile() {
        val photos = dayPhotos().take(3)
        val calls = mutableListOf<List<WifiPhotoDownload>>()
        showBrowser(WifiPhotoBrowserState(photos = photos), onDownload = { calls += it })
        compose.runOnIdle {
            photos.forEach { viewModel.togglePhotoSelection(it.captureId!!) }
            viewModel.requestBatchDownload(com.sasch.cameragps.sharednew.remote.wifi.WifiFormatPolicy.Original,
                registry.get(cameraId)!!.wifiRemote) { calls += it }
            registry.updateIfPresent(cameraId) { it.copy(wifiRemote = it.wifiRemote.copy(
                imageTransfer = WifiImageTransferState(WifiImageTransferStatus.Failed, skippableFileFailure = true),
                photoBrowser = it.wifiRemote.photoBrowser.copy(savedDownloads = setOf(originalFile(1))),
            )) }
        }
        compose.onNodeWithText("The camera rejected this file’s format.").assertExists()
        compose.onNodeWithText("Skip this item and continue").assertExists().performClick()
        compose.runOnIdle { assertEquals(listOf(originalFile(3)), calls.last()) }
        compose.onNodeWithText("Skip this item and continue").assertDoesNotExist()
    }

    @Test
    fun retryResultShowsAttemptAndOriginalBatchTotal() {
        val photos = dayPhotos().take(2)
        showBrowser(WifiPhotoBrowserState(photos = photos))
        compose.runOnIdle {
            viewModel.togglePhotoSelection("capture-1")
            viewModel.togglePhotoSelection("capture-2")
            viewModel.requestBatchDownload(com.sasch.cameragps.sharednew.remote.wifi.WifiFormatPolicy.Original,
                registry.get(cameraId)!!.wifiRemote) { }
            registry.updateIfPresent(cameraId) { it.copy(wifiRemote = it.wifiRemote.copy(
                imageTransfer = WifiImageTransferState(WifiImageTransferStatus.Failed),
                photoBrowser = it.wifiRemote.photoBrowser.copy(savedDownloads = setOf(originalFile(1))),
            )) }
        }
        compose.waitForIdle()
        compose.runOnIdle {
            viewModel.retryFailedBatchDownloads(registry.get(cameraId)!!.wifiRemote) { }
            registry.updateIfPresent(cameraId) { it.copy(wifiRemote = it.wifiRemote.copy(
                imageTransfer = WifiImageTransferState(WifiImageTransferStatus.Saved, completedFiles = 1, totalFiles = 1),
                photoBrowser = it.wifiRemote.photoBrowser.copy(savedDownloads = setOf(originalFile(1), originalFile(2))),
            )) }
        }
        compose.onNodeWithText("This attempt: downloaded 1. Batch total: downloaded 2, skipped 0.").assertExists()
    }

    @Test
    fun attemptsAndFailuresDoNotReplanTheSelectionUntilTheSavedFilesChange() {
        val photos = dayPhotos()
        val attemptedPhoto = photos.first()
        val watched = originalFile(photos.last().handle)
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

        val savedAfterRetry = SavedDownloadProbe(watched, setOf(originalFile(attemptedPhoto.handle)))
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
            WifiPhotoBrowserState(photos = listOf(raw), savedDownloads = setOf(originalFile(raw.handle))),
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

    private fun grid() = compose.onNode(hasScrollToIndexAction())

    /**
     * A point clear of the tile's check and magnifier corners, in the grid's own coordinate space
     * where the gesture is read.
     */
    private fun pointInGrid(node: SemanticsNode): Offset {
        val viewport = grid().fetchSemanticsNode().boundsInRoot
        val bounds = node.boundsInRoot
        return Offset(
            x = bounds.left + bounds.width * 0.7f - viewport.left,
            y = bounds.top + bounds.height * 0.3f - viewport.top,
        )
    }

    private fun longPress(position: Offset) {
        grid().performTouchInput { down(position) }
        // Well past the long-press timeout: the test clock drives the gesture's own timer.
        compose.mainClock.advanceTimeBy(800)
        grid().performTouchInput { up() }
    }

    /**
     * A download in progress: the page is busy without the page spinner, which never lets a test
     * settle, so the steps below can run on the advancing clock.
     */
    private fun publishDownloading(downloading: Boolean) {
        compose.runOnIdle {
            registry.updateIfPresent(cameraId) {
                it.copy(wifiRemote = it.wifiRemote.copy(
                    imageTransfer = if (downloading) {
                        WifiImageTransferState(WifiImageTransferStatus.Downloading, filename = dayPhotos().first().filename)
                    } else {
                        WifiImageTransferState()
                    },
                ))
            }
        }
    }

    /** The grid's scroll offset, which a failed refresh must leave where the user put it. */
    private fun scrollPosition() =
        grid().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

    private fun publish(transform: (WifiPhotoBrowserState) -> WifiPhotoBrowserState) {
        compose.runOnIdle {
            registry.updateIfPresent(cameraId) {
                it.copy(wifiRemote = it.wifiRemote.copy(photoBrowser = transform(it.wifiRemote.photoBrowser)))
            }
        }
    }

    @Test
    fun longPressHonorsPreferenceWithoutDisablingSelection() {
        showBrowser(WifiPhotoBrowserState(photos = dayPhotos()))
        fun tile(name: String) = compose.onNodeWithContentDescription(name).fetchSemanticsNode()
        // A live range drag keeps the page busy (it scrolls at the edges), which never lets the
        // rule wait for idle: this test moves the clock itself and asks for idle between steps only.
        compose.mainClock.autoAdvance = false
        fun switch(enabled: Boolean) = compose.runOnIdle {
            feedbackEnabled = enabled
            Snapshot.sendApplyNotifications()
        }
        fun pulsesSoFar() = compose.runOnIdle { pulses }

        switch(false)
        longPress(pointInGrid(tile("PHOTO_1")))
        compose.onNodeWithContentDescription("PHOTO_1").assertIsSelected()
        assertEquals("no pulse while the switch is off", 0, pulsesSoFar())
        compose.runOnIdle { viewModel.clearPhotoSelection() }

        switch(true)
        longPress(pointInGrid(tile("PHOTO_2")))
        compose.onNodeWithContentDescription("PHOTO_2").assertIsSelected()
        assertEquals("one pulse per granted range", 1, pulsesSoFar())
        compose.runOnIdle { viewModel.clearPhotoSelection() }

        // The switch is read as it is now: turned off in the middle of a drag it ends the pulses,
        // not the drag.
        val fifth = pointInGrid(tile("PHOTO_5"))
        grid().performTouchInput { down(fifth) }
        compose.mainClock.advanceTimeBy(800)
        assertEquals(2, pulsesSoFar())
        switch(false)
        val eighth = pointInGrid(tile("PHOTO_8"))
        grid().performTouchInput { moveTo(eighth, delayMillis = 32) }
        compose.mainClock.advanceTimeBy(400)
        compose.onNodeWithContentDescription("PHOTO_8").assertIsSelected()
        grid().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(64)
        compose.runOnIdle {
            assertEquals("no pulse after the switch went off", 2, pulses)
            assertTrue("capture-8" in viewModel.selectedPhotoIds)
            viewModel.clearPhotoSelection()
        }

        // The tile's own check control is an ordinary button: holding it neither pulses nor drags.
        longPress(pointInGrid(tile("Selection for PHOTO_3")))
        compose.runOnIdle {
            assertEquals(2, pulses)
            assertEquals(setOf("capture-3"), viewModel.selectedPhotoIds)
            viewModel.clearPhotoSelection()
        }

        // A busy page (a download in progress) offers no long press and grants no range, and the
        // pulse only follows a range that was granted. Injecting a touch under a running transfer
        // never lets Robolectric settle, so the refusal is read from the page and the view model.
        publishDownloading(true)
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.runOnIdle {
            val body = compose.onNodeWithContentDescription("PHOTO_1").fetchSemanticsNode()
            assertFalse("no long press while busy", body.config.contains(SemanticsActions.OnLongClick))
            assertEquals(null, viewModel.beginRangeSelection("capture-1"))
            assertEquals(2, pulses)
            assertTrue(viewModel.selectedPhotoIds.isEmpty())
        }
        publishDownloading(false)
    }

    @Test
    fun retainedDateAndGridSurviveFailure() {
        val dates = (1..28).map { DateGroup("2026-11-${it.toString().padStart(2, '0')}", 1) }
        showBrowser(
            WifiPhotoBrowserState(dates = dates, browserGeneration = 7, pageRevision = 3),
            dateKey = null,
            showTopBar = true,
        )
        grid().performScrollToIndex(14)
        val day = dates[14].key
        compose.onNodeWithText(day).assertExists()
        val scrolled = scrollPosition()
        val fullPageError = "Could not read camera photos"

        // Days that are already listed stay where they are when a later read fails.
        publish { it.copy(failed = true) }
        compose.onNodeWithText(day).assertExists()
        compose.runOnIdle { assertEquals(scrolled, scrollPosition()) }
        compose.onNodeWithText("Couldn’t refresh these photos.").assertExists()
        compose.onAllNodesWithText("Read again").assertCountEquals(1)
        compose.onNodeWithText(fullPageError, substring = true).assertDoesNotExist()

        // The day grid keeps its scroll and takes a selection on a failed snapshot.
        publish { it.copy(failed = false, dateKey = day, photos = dayPhotos(), pageRevision = 4) }
        grid().performScrollToIndex(14)
        compose.onNodeWithContentDescription("PHOTO_15").assertExists()
        compose.runOnIdle { assertTrue(viewModel.tryTogglePhotoSelection("capture-1")) }
        compose.onNodeWithText("1 selected").assertExists()
        val scrolledDay = scrollPosition()
        publish { it.copy(failed = true) }
        compose.onNodeWithContentDescription("PHOTO_15").assertExists()
        compose.runOnIdle { assertEquals(scrolledDay, scrollPosition()) }
        compose.onNodeWithText("1 selected").assertExists()
        compose.runOnIdle { assertEquals(setOf("capture-1"), viewModel.selectedPhotoIds) }
        compose.onNodeWithText("Couldn’t refresh these photos.").assertExists()
        compose.onAllNodesWithText("Read again").assertCountEquals(1)
        compose.onNodeWithText(fullPageError, substring = true).assertDoesNotExist()

        // Selecting keeps working on the same page; only a fresh read changes it.
        val tile = compose.onNodeWithContentDescription("PHOTO_15")
        tile.performClick()
        compose.onNodeWithText("2 selected").assertExists()
        tile.performClick()
        compose.onNodeWithText("1 selected").assertExists()
        compose.onNodeWithText("Couldn’t refresh these photos.").assertExists()
    }

    @Test
    fun failedFilteredDayStillOffersShowAll() {
        showBrowser(
            WifiPhotoBrowserState(
                photos = listOf(raw),
                savedDownloads = setOf(originalFile(raw.handle)),
                failed = true,
            ),
            options = WifiGridOptions(onlyUnsaved = true),
        )
        compose.onNodeWithText("All photos from this day have already been saved.").assertExists()
        compose.onNodeWithText("Couldn’t refresh these photos.").assertExists()
        compose.onAllNodesWithText("Read again").assertCountEquals(1)

        compose.onNodeWithText("Show all photos").performClick()
        compose.onNodeWithContentDescription(raw.filename.substringBeforeLast('.')).assertExists()
        compose.onNodeWithText("Couldn’t refresh these photos.").assertExists()
        compose.onAllNodesWithText("Read again").assertCountEquals(1)
    }

    @Test
    fun emptyFailedDayShowsOnlyRetry() {
        showBrowser(WifiPhotoBrowserState(failed = true))
        compose.onNodeWithText("Could not read camera photos", substring = true).assertExists()
        compose.onAllNodesWithText("Read again").assertCountEquals(1)
        compose.onNodeWithText("Couldn’t refresh these photos.").assertDoesNotExist()
        compose.onNodeWithText("No supported photos on this date.").assertDoesNotExist()
    }

    @Test
    fun emptyFailedCatalogShowsOnlyRetry() {
        showBrowser(WifiPhotoBrowserState(dates = emptyList(), failed = true), dateKey = null)
        compose.onNodeWithText("Could not read camera photos", substring = true).assertExists()
        compose.onAllNodesWithText("Read again").assertCountEquals(1)
        compose.onNodeWithText("Couldn’t refresh these photos.").assertDoesNotExist()
        compose.onNodeWithText("No supported photos on the camera.").assertDoesNotExist()
    }

    @Test
    fun reloadingRetiresOnlyTheOldRevision() {
        val day = "2026-11-27"
        val photos = dayPhotos()
        val camera = object : WifiRemoteConnection {
            var catalogOpens = 0
            var dayReads = 0
            override val cameraName = "Test camera"
            override val canCapture = false
            override val canTransferImages = true
            override val images: Flow<ImageBitmap> = emptyFlow()
            override val lost: Flow<Unit> = flow { awaitCancellation() }
            override suspend fun capture() = WifiCaptureStatus.Idle
            override suspend fun openCatalog(): List<DateGroup> {
                catalogOpens++
                return listOf(DateGroup(day, photos.size, photos.first().handle))
            }
            override suspend fun dayPhotos(dateKey: String): CameraPhotoPage {
                dayReads++
                return CameraPhotoPage(photos, 0, photos.size)
            }
            override suspend fun close() = Unit
        }
        val live = WifiRemoteController(
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), registry,
            connector = { _, _ -> camera }, claimControls = {}, releaseControls = {},
        )
        val model = WifiRemoteViewModel(cameraId, live, timeSource)
        var closed = 0
        fun browser() = live.sessions.value.getValue(cameraId).wifiRemote.photoBrowser
        compose.setContent {
            CameraGpsTheme {
                WifiRemoteScreen(
                    model,
                    onConnect = { error("No manual connection expected") },
                    onWifiSettings = {},
                    onClose = { closed++ },
                    isExperimentalNoticeAcknowledged = { true },
                    onAcknowledgeExperimentalNotice = {},
                )
            }
        }
        compose.runOnUiThread { live.connect(cameraId, "127.0.0.1", visit = model.visit) }
        compose.waitUntil(5_000) { camera.catalogOpens == 1 }
        compose.onNodeWithText(day).performClick()
        compose.waitUntil(5_000) { camera.dayReads == 1 && !browser().loading }
        compose.onNodeWithContentDescription("PHOTO_1").assertExists()
        val loaded = browser()
        // The catalog read and the day read each moved the revision once.
        assertEquals(2, loaded.pageRevision)

        // A failed snapshot: one line, one button, and a busy page cannot be re-read.
        publish { it.copy(failed = true) }
        compose.onNodeWithContentDescription("PHOTO_1").assertExists()
        compose.onNodeWithText("Couldn’t refresh these photos.").assertExists()
        compose.onAllNodesWithText("Read again").assertCountEquals(1)
        publishDownloading(true)
        compose.onNodeWithText("Read again").assertIsNotEnabled()
        compose.onNodeWithText("Read again").performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, camera.dayReads) }
        publishDownloading(false)

        // "Read again" re-reads the day on screen: same catalog, a new revision, nothing closed.
        compose.onNodeWithText("Read again").performClick()
        compose.waitUntil(5_000) { camera.dayReads == 2 && !browser().loading }
        val reread = browser()
        assertEquals(loaded.browserGeneration, reread.browserGeneration)
        assertEquals(loaded.pageRevision + 1, reread.pageRevision)
        assertFalse(reread.failed)
        assertEquals(1, camera.catalogOpens)
        assertEquals(0, closed)

        // Back on the day list the same button re-reads the catalog, which is a new generation.
        compose.runOnIdle { live.showDates(cameraId) }
        compose.onNodeWithText(day).assertExists()
        publish { it.copy(failed = true) }
        compose.onNodeWithText("Read again").performClick()
        compose.waitUntil(5_000) { camera.catalogOpens == 2 && !browser().loading }
        assertEquals(2, camera.dayReads)
        assertEquals(loaded.browserGeneration + 1, browser().browserGeneration)
        assertEquals(0, closed)
    }

    @Test
    fun manualBrowseFailureReopensEditableAddressInSameVisit() {
        registry.upsert(cameraId) {
            it.copy(wifiRemote = WifiRemoteState(purpose = WifiSessionPurpose.Browse))
        }
        val otherId = "11:22:33:44:55:66"
        val otherHost = "10.0.0.2"
        val otherCameraLink = object : WifiRemoteConnection {
            override val cameraName = "Other camera"
            override val canCapture = false
            override val hasLiveViewStream = false
            override val images: Flow<ImageBitmap> = emptyFlow()
            override val lost: Flow<Unit> = flow { awaitCancellation() }
            override suspend fun capture() = WifiCaptureStatus.Rejected
            override suspend fun close() = Unit
        }
        val guided = WifiRemoteController(
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), registry,
            // The connector is asked for a host, not a camera: only the other camera's address
            // gets a link.
            connector = { host, _ ->
                if (host == otherHost) otherCameraLink else error("Unexpected connection")
            },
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
        val model = WifiRemoteViewModel(cameraId, guided, timeSource)
        val starts = mutableListOf<String>()
        var automaticStarts = 0
        var closed = 0
        fun fail(failure: WifiRemoteFailure) {
            registry.updateIfPresent(cameraId) {
                it.copy(wifiRemote = it.wifiRemote.copy(phase = WifiRemotePhase.Failed, failure = failure))
            }
        }
        compose.setContent {
            CameraGpsTheme {
                WifiRemoteScreen(
                    model,
                    onConnect = { starts += it; fail(WifiRemoteFailure.InvalidAddress) },
                    onWifiSettings = {},
                    onClose = { closed++ },
                    isExperimentalNoticeAcknowledged = { true },
                    onAcknowledgeExperimentalNotice = {},
                    onConnectAutomatically = { automaticStarts++; fail(WifiRemoteFailure.NetworkLost) },
                )
            }
        }
        val visit = model.visit

        compose.onNodeWithText("Manual connection").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Camera IP address").performScrollTo().performTextInput("192.168.1.5")
        compose.onNodeWithText("Connect").performScrollTo().performClick()
        compose.onNodeWithText("Edit address and retry").assertExists()
        assertEquals(listOf("192.168.1.5"), starts)

        // Editing only folds the card away: same visit, same address, nothing sent, nothing closed.
        compose.onNodeWithText("Edit address and retry").performClick()
        compose.onNodeWithText("Edit address and retry").assertDoesNotExist()
        val address = compose.onNodeWithContentDescription("Camera IP address")
        address.performScrollTo()
        address.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("192.168.1.5")))
        assertEquals(1, starts.size)
        assertEquals(0, closed)
        assertTrue(model.visit === visit)
        assertEquals("192.168.1.5", model.host)

        // The user submits again: exactly one new request, and its own failure brings the card back.
        address.performTextReplacement("192.168.1.6")
        compose.onNodeWithText("Connect").performScrollTo().performClick()
        compose.onNodeWithText("Edit address and retry").assertExists()
        assertEquals(listOf("192.168.1.5", "192.168.1.6"), starts)
        assertEquals(0, closed)

        // An automatic connection has no typed address to edit: the plain failure card stays.
        compose.runOnIdle {
            registry.updateIfPresent(cameraId) {
                it.copy(wifiRemote = it.wifiRemote.copy(phase = WifiRemotePhase.Idle, failure = null))
            }
        }
        compose.onNodeWithText("Connect automatically").performScrollTo().performClick()
        compose.onNodeWithText("Edit address and retry").assertDoesNotExist()
        assertEquals(1, automaticStarts)

        compose.runOnIdle {
            registry.updateIfPresent(cameraId) {
                it.copy(
                    wifiRemote = it.wifiRemote.copy(
                        phase = WifiRemotePhase.Ready,
                        failure = null,
                        canTransferImages = false,
                    ),
                )
            }
        }
        compose.onNodeWithText("Edit address and retry").assertDoesNotExist()
        assertEquals(0, closed)

        // Another camera takes the Wi-Fi while a manual failure card is up: the address is not
        // what failed any more, so the offer to edit it goes with it.
        compose.runOnIdle {
            registry.updateIfPresent(cameraId) {
                it.copy(wifiRemote = WifiRemoteState(purpose = WifiSessionPurpose.Browse))
            }
        }
        compose.onNodeWithText("Connect").performScrollTo().performClick()
        compose.onNodeWithText("Edit address and retry").assertExists()
        compose.runOnUiThread { guided.connect(otherId, otherHost) }
        compose.waitUntil(5_000) { guided.owner.value.equals(otherId, ignoreCase = true) }
        compose.onNodeWithText("Edit address and retry").assertDoesNotExist()
        assertEquals(3, starts.size)
        assertEquals(0, closed)
    }

    @Test
    @Config(qualifiers = "w700dp-h700dp")
    fun nearSquareDateListStaysOneCentredColumn() {
        val dates = (1..4).map { DateGroup("2026-11-${it.toString().padStart(2, '0')}", 1) }
        showBrowser(WifiPhotoBrowserState(dates = dates), dateKey = null)
        assertEquals(WindowClass.NearSquare, windowClassOf(700f, 700f))
        val list = grid().fetchSemanticsNode().boundsInRoot
        assertEquals(with(compose.density) { 640.dp.toPx() }, list.width, 1f)
        val first = compose.onNodeWithText(dates[0].key).fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithText(dates[1].key).fetchSemanticsNode().boundsInRoot
        assertEquals("one below the other", first.left, second.left, 1f)
        assertTrue(second.top > first.top)
        assertTrue("centred in the window: $list", list.left >= 0f && list.right <= 700f)
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp")
    fun landscapeDateListUsesTwoColumnsAcrossTheWidth() {
        val dates = (1..2).map { DateGroup("2026-11-${it.toString().padStart(2, '0')}", 1) }
        showBrowser(WifiPhotoBrowserState(dates = dates), dateKey = null)
        assertEquals(WindowClass.Landscape, windowClassOf(800f, 400f))
        val list = grid().fetchSemanticsNode().boundsInRoot
        assertEquals(with(compose.density) { 800.dp.toPx() }, list.width, 1f)
        val first = compose.onNodeWithText(dates[0].key).fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithText(dates[1].key).fetchSemanticsNode().boundsInRoot
        assertEquals("side by side", first.top, second.top, 1f)
        assertTrue(second.left > first.left)
    }

    @Test
    fun closingTheViewOptionsPopoverReturnsFocusToItsButton() {
        registry.upsert(cameraId) {
            it.copy(
                wifiRemote = WifiRemoteState(
                    phase = WifiRemotePhase.Ready,
                    photoBrowser = WifiPhotoBrowserState(photos = dayPhotos())
                        .copy(open = true, dateKey = "2026-11-27"),
                ),
            )
        }
        var options by mutableStateOf(WifiGridOptions())
        lateinit var inputModes: InputModeManager
        lateinit var back: OnBackPressedDispatcherOwner
        compose.setContent {
            CameraGpsTheme {
                GlassBackground(contentIsBackdropSource = false) {
                    val sessions by controller.sessions.collectAsState()
                    val state = sessions.getValue(cameraId).wifiRemote
                    Column {
                        WifiPhotoBrowserTopBar(state, viewModel, options, { options = it }, {})
                        WifiPhotoBrowser(
                            state, viewModel, { error("No download expected") },
                            gridOptions = options, onGridOptionsChange = { options = it },
                        )
                    }
                    inputModes = LocalInputModeManager.current
                    back = LocalOnBackPressedDispatcherOwner.current!!
                }
            }
        }
        compose.runOnIdle { inputModes.requestInputMode(InputMode.Keyboard) }
        val pane = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "View options")
        compose.onNodeWithContentDescription("View options").performClick()
        compose.onNode(pane).assertExists()

        compose.runOnUiThread { back.onBackPressedDispatcher.onBackPressed() }
        compose.onNode(pane).assertDoesNotExist()
        compose.onNodeWithContentDescription("View options").assertIsFocused()
    }

    @Test
    fun aQueuedPageMessageWaitsForTheOpenDialog() {
        val day = "2026-11-27"
        val photos = dayPhotos()
        val camera = object : WifiRemoteConnection {
            var catalogOpens = 0
            var dayReads = 0
            override val cameraName = "Test camera"
            override val canCapture = false
            override val canTransferImages = true
            override val images: Flow<ImageBitmap> = emptyFlow()
            override val lost: Flow<Unit> = flow { awaitCancellation() }
            override suspend fun capture() = WifiCaptureStatus.Idle
            override suspend fun openCatalog(): List<DateGroup> {
                catalogOpens++
                return listOf(DateGroup(day, photos.size, photos.first().handle))
            }
            override suspend fun dayPhotos(dateKey: String): CameraPhotoPage {
                dayReads++
                return CameraPhotoPage(photos, 0, photos.size)
            }
            override suspend fun close() = Unit
        }
        val live = WifiRemoteController(
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), registry,
            connector = { _, _ -> camera }, claimControls = {}, releaseControls = {},
        )
        val model = WifiRemoteViewModel(cameraId, live, timeSource)
        val messages = GlassSnackbarHostState()
        var closed = 0
        compose.setContent {
            CameraGpsTheme {
                WifiRemoteScreen(
                    model,
                    onConnect = { error("No connection expected") },
                    onWifiSettings = {},
                    onClose = { closed++ },
                    isExperimentalNoticeAcknowledged = { true },
                    onAcknowledgeExperimentalNotice = {},
                    messages = messages,
                )
            }
        }
        compose.runOnUiThread { live.connect(cameraId, "127.0.0.1", visit = model.visit) }
        compose.waitUntil(5_000) { camera.catalogOpens == 1 }
        compose.onNodeWithText(day).performClick()
        compose.waitUntil(5_000) { camera.dayReads == 1 }
        compose.runOnIdle {
            assertTrue(model.tryTogglePhotoSelection("capture-1"))
            model.navigateBack(onClose = {})
        }
        compose.onNodeWithText("Clear selection?").assertExists()

        // A message queued behind the dialog stays queued until the dialog is gone.
        compose.runOnIdle {
            messages.show("Queued behind the dialog")
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeBy(200)
        compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(0)
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Clear selection?").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
        compose.onNodeWithText("Queued behind the dialog").assertExists()
        assertEquals(0, closed)
    }

    private fun sampleMedianPixel(image: ImageBitmap, x: Int, y: Int): Color {
        val map = image.toPixelMap()
        val rs = mutableListOf<Float>()
        val gs = mutableListOf<Float>()
        val bs = mutableListOf<Float>()
        for (dy in -1..1) {
            for (dx in -1..1) {
                val px = (x + dx).coerceIn(0, map.width - 1)
                val py = (y + dy).coerceIn(0, map.height - 1)
                val c = map[px, py]
                rs += c.red
                gs += c.green
                bs += c.blue
            }
        }
        rs.sort()
        gs.sort()
        bs.sort()
        return Color(rs[4], gs[4], bs[4], 1f)
    }

    private fun assertTransferAndSummaryBarsMatch(darkTheme: Boolean) {
        val colors = if (darkTheme) DarkAlphaColors else LightAlphaColors
        val jpeg = raw.copy(filename = "A.JPG", mimeType = "image/jpeg")
        compose.mainClock.autoAdvance = false
        showBrowser(
            WifiPhotoBrowserState(photos = listOf(jpeg)),
            format = WifiDownloadFormatSetting.JpgRaw,
            darkTheme = darkTheme,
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
        compose.mainClock.advanceTimeBy(400)
        compose.runOnIdle {
            viewModel.togglePhotoSelection("a")
            registry.updateIfPresent(cameraId) {
                it.copy(wifiRemote = it.wifiRemote.copy(
                    imageTransfer = WifiImageTransferState(
                        WifiImageTransferStatus.Downloading,
                        filename = jpeg.filename,
                        bytesReceived = 1024,
                        totalBytes = 4096,
                        totalFiles = 1,
                    ),
                ))
            }
        }
        compose.mainClock.advanceTimeBy(400)
        val downloadingText = compose.onNodeWithText("Saving A.JPG…").fetchSemanticsNode().boundsInRoot
        val downloadingImage = compose.onRoot().captureToImage()
        // Sample inside the bar's 20 dp leading padding, clear of text glyphs.
        val sampleX = (downloadingText.left - with(compose.density) { 10.dp.toPx() }).toInt()
        val downloadingBg = sampleMedianPixel(downloadingImage, sampleX, downloadingText.center.y.toInt())

        // Reset transfer and finish a real batch so the completion summary bar replaces the progress bar.
        compose.runOnIdle {
            registry.updateIfPresent(cameraId) {
                it.copy(wifiRemote = it.wifiRemote.copy(imageTransfer = WifiImageTransferState()))
            }
            viewModel.requestBatchDownload(
                com.sasch.cameragps.sharednew.remote.wifi.WifiFormatPolicy.Original,
                controller.sessions.value.getValue(cameraId).wifiRemote,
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
        }
        compose.mainClock.advanceTimeBy(400)
        val summaryNode = compose.onNodeWithText("Downloaded 1")
        summaryNode.assert(liveRegion)
        val summaryText = summaryNode.fetchSemanticsNode().boundsInRoot
        val summaryImage = compose.onRoot().captureToImage()
        val summaryX = (summaryText.left - with(compose.density) { 10.dp.toPx() }).toInt()
        val summaryBg = sampleMedianPixel(summaryImage, summaryX, summaryText.center.y.toInt())

        val dlLum = Contrast.luminance(downloadingBg)
        val sumLum = Contrast.luminance(summaryBg)
        assertTrue(
            "dark=$darkTheme transfer bar ($downloadingBg, lum=$dlLum) and summary bar ($summaryBg, lum=$sumLum) must share glass level",
            kotlin.math.abs(dlLum - sumLum) < 0.10,
        )
        val textContrast = Contrast.ratio(Contrast.over(colors.textPrimary, summaryBg), summaryBg)
        assertTrue(
            "dark=$darkTheme summary textPrimary on $summaryBg contrast=$textContrast < 4.5",
            textContrast >= Contrast.AA_TEXT,
        )
        val dismissContrast = Contrast.ratio(Contrast.over(colors.textSecondary, summaryBg), summaryBg)
        assertTrue(
            "dark=$darkTheme summary dismiss icon on $summaryBg contrast=$dismissContrast < 3.0",
            dismissContrast >= Contrast.AA_LARGE,
        )
    }

    @Test
    fun lightThemeTransferAndSummaryFloatingBarsShareSurfaceBrightness() {
        assertTransferAndSummaryBarsMatch(darkTheme = false)
    }

    @Test
    fun darkThemeTransferAndSummaryFloatingBarsShareSurfaceBrightness() {
        assertTransferAndSummaryBarsMatch(darkTheme = true)
    }
}
