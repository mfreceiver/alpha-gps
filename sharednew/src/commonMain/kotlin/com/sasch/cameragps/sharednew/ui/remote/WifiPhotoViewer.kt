package com.sasch.cameragps.sharednew.ui.remote

import com.sasch.cameragps.sharednew.ui.components.motion.BackdropPauseReason
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import cameragps.sharednew.generated.resources.m7_viewer_download_busy
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarDuration
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHost
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHostState
import com.sasch.cameragps.sharednew.ui.components.glass.WindowTopEdge
import com.sasch.cameragps.sharednew.ui.components.glass.windowTopEdge
import com.sasch.cameragps.sharednew.ui.components.verticalScrollbar
import com.sasch.cameragps.sharednew.ui.theme.AlphaDimens
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import com.sasch.cameragps.sharednew.remote.wifi.PhotoMetadataState
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import cameragps.sharednew.generated.resources.b1_details_close
import cameragps.sharednew.generated.resources.b1_details_open
import cameragps.sharednew.generated.resources.b1_details_title
import cameragps.sharednew.generated.resources.b1_detail_captured
import cameragps.sharednew.generated.resources.b1_detail_files
import cameragps.sharednew.generated.resources.b1_detail_resolution
import cameragps.sharednew.generated.resources.b1_exif_aperture
import cameragps.sharednew.generated.resources.b1_exif_bias
import cameragps.sharednew.generated.resources.b1_exif_camera
import cameragps.sharednew.generated.resources.b1_exif_focal
import cameragps.sharednew.generated.resources.b1_exif_iso
import cameragps.sharednew.generated.resources.b1_exif_shutter
import cameragps.sharednew.generated.resources.d1_exif_focal_35mm
import cameragps.sharednew.generated.resources.info_24px
import cameragps.sharednew.generated.resources.close_24px
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.r_viewer_no_raw
import cameragps.sharednew.generated.resources.review_photo_limit
import cameragps.sharednew.generated.resources.viewer_also_download_raw
import cameragps.sharednew.generated.resources.viewer_raw_preview_tag
import cameragps.sharednew.generated.resources.arrow_back_24px
import cameragps.sharednew.generated.resources.check_24px
import cameragps.sharednew.generated.resources.download_24px
import cameragps.sharednew.generated.resources.m7_viewer_download_format
import cameragps.sharednew.generated.resources.m7_viewer_downloading
import cameragps.sharednew.generated.resources.m7_viewer_downloading_unknown
import cameragps.sharednew.generated.resources.m7_viewer_pan_down
import cameragps.sharednew.generated.resources.m7_viewer_pan_up
import cameragps.sharednew.generated.resources.m7_viewer_pan_right
import cameragps.sharednew.generated.resources.m7_viewer_pan_left
import cameragps.sharednew.generated.resources.m7_viewer_zoom_reset
import cameragps.sharednew.generated.resources.m7_viewer_zoom_in
import cameragps.sharednew.generated.resources.m7_viewer_file_size
import cameragps.sharednew.generated.resources.m7_viewer_filmstrip_item
import cameragps.sharednew.generated.resources.m7_viewer_histogram
import cameragps.sharednew.generated.resources.m7_viewer_lens
import cameragps.sharednew.generated.resources.m7_viewer_metadata_loading
import cameragps.sharednew.generated.resources.m7_viewer_only_format
import cameragps.sharednew.generated.resources.m7_viewer_other_transfer
import cameragps.sharednew.generated.resources.m7_viewer_selected_count
import cameragps.sharednew.generated.resources.wifi_remote_batch_progress
import cameragps.sharednew.generated.resources.wifi_remote_browser_empty
import cameragps.sharednew.generated.resources.wifi_remote_browser_failed
import cameragps.sharednew.generated.resources.wifi_remote_browser_loading
import cameragps.sharednew.generated.resources.wifi_remote_browser_title
import cameragps.sharednew.generated.resources.wifi_remote_conversion_failed
import cameragps.sharednew.generated.resources.wifi_remote_converting_jpeg
import cameragps.sharednew.generated.resources.wifi_remote_download
import com.sasch.cameragps.sharednew.remote.wifi.WifiFormatPolicy
import com.sasch.cameragps.sharednew.remote.wifi.planDownloads
import cameragps.sharednew.generated.resources.history_redownload
import cameragps.sharednew.generated.resources.history_redownload_format
import cameragps.sharednew.generated.resources.wifi_remote_download_saved
import cameragps.sharednew.generated.resources.wifi_remote_download_too_large
import cameragps.sharednew.generated.resources.wifi_remote_photo_no_jpg
import cameragps.sharednew.generated.resources.wifi_remote_preview_unavailable
import cameragps.sharednew.generated.resources.wifi_remote_storage_permission
import cameragps.sharednew.generated.resources.wifi_remote_transfer_cancel
import cameragps.sharednew.generated.resources.wifi_remote_transfer_cancelled
import cameragps.sharednew.generated.resources.wifi_remote_transfer_failed
import cameragps.sharednew.generated.resources.wifi_remote_transfer_failed_catalog_changed
import cameragps.sharednew.generated.resources.wifi_remote_transfer_file_format_rejected
import cameragps.sharednew.generated.resources.wifi_remote_transfer_failed_protocol
import cameragps.sharednew.generated.resources.wifi_remote_transfer_failed_storage
import cameragps.sharednew.generated.resources.wifi_remote_transfer_failed_timeout
import cameragps.sharednew.generated.resources.wifi_remote_viewer_back
import cameragps.sharednew.generated.resources.wifi_remote_viewer_deselect
import cameragps.sharednew.generated.resources.wifi_remote_viewer_position
import cameragps.sharednew.generated.resources.wifi_remote_viewer_retry
import cameragps.sharednew.generated.resources.wifi_remote_viewer_select
import cameragps.sharednew.generated.resources.wifi_remote_viewer_transfer_wait
import com.diamondedge.logging.logging
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraCapture
import com.sasch.cameragps.sharednew.remote.wifi.WifiDownloadFormatSetting
import com.sasch.cameragps.sharednew.remote.wifi.policy
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferState
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiPhotoDownload
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.remote.wifi.WifiTransferFailureReason
import com.sasch.cameragps.sharednew.remote.wifi.formatBadge
import com.sasch.cameragps.sharednew.remote.wifi.formatLabel
import com.sasch.cameragps.sharednew.remote.wifi.formatByteSize
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleButton
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleSize
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackdrop
import com.sasch.cameragps.sharednew.ui.components.glass.GlassCheckbox
import com.sasch.cameragps.sharednew.ui.components.glass.GlassIconButton
import com.sasch.cameragps.sharednew.ui.components.glass.GlassProgressCircle
import com.sasch.cameragps.sharednew.ui.components.glass.GlassProgressSize
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSurface
import com.sasch.cameragps.sharednew.ui.components.glass.InfoTag
import com.sasch.cameragps.sharednew.ui.components.glass.InfoTagStyle
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassBackdrop
import com.sasch.cameragps.sharednew.ui.components.glass.glassSource
import com.sasch.cameragps.sharednew.ui.components.glass.rememberGlassBackdrop
import com.sasch.cameragps.sharednew.ui.components.motion.LocalSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKey
import com.sasch.cameragps.sharednew.ui.components.motion.ScenePhotoRole
import com.sasch.cameragps.sharednew.ui.components.motion.sceneFallbackMotion
import com.sasch.cameragps.sharednew.ui.components.motion.scenePhotoEndpoint
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropPause
import com.sasch.cameragps.sharednew.ui.components.motion.hasSamePhotoAspect
import com.sasch.cameragps.sharednew.ui.components.motion.LocalMotionPolicy
import com.sasch.cameragps.sharednew.ui.components.motion.animateZoomProgress
import com.sasch.cameragps.sharednew.ui.components.motion.MotionEnter
import com.sasch.cameragps.sharednew.ui.components.motion.motionReplacement
import com.sasch.cameragps.sharednew.ui.components.motion.rememberCompositionSettled
import com.sasch.cameragps.sharednew.ui.components.motion.rememberEnterProgress
import com.sasch.cameragps.sharednew.ui.components.motion.rememberMotionFloat
import com.sasch.cameragps.sharednew.ui.components.motion.rememberReplacementProgress
import com.sasch.cameragps.sharednew.ui.theme.AlphaShapes
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.HistogramRed
import com.sasch.cameragps.sharednew.ui.theme.HistogramGreen
import com.sasch.cameragps.sharednew.ui.theme.HistogramBlue
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import com.sasch.cameragps.sharednew.ui.theme.GlassOpticalRole
import com.sasch.cameragps.sharednew.ui.theme.LocalGlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens.Pace
import com.sasch.cameragps.sharednew.ui.theme.WindowClass
import com.sasch.cameragps.sharednew.ui.theme.currentWindowClass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/** Width of the details panel of the near-square (B) and landscape (C) layouts (design page 21). */
private val DetailsPanelWidth = 360.dp

/** Info strip width caps: portrait / foldable never stretches it across a wide window. */
private val PortraitStripMaxWidth = 560.dp
private val WideStripMaxWidth = 420.dp

private val StripShape = RoundedCornerShape(20.dp)
private val DrawerShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
private val FilmstripCell = 40.dp
private val FilmstripTouchTarget = 48.dp
private val FilmstripShape = RoundedCornerShape(6.dp)

/**
 * Full-screen viewer of the open day (design v3 pages 20–21): top bar (name, capture time, k / N),
 * status tags, the photo pager, the single-layer glass info strip (format · the size the default
 * download format fetches), the filmstrip, the single download button and the selection check box.
 * Always dark. Layout follows [currentWindowClass]: A portrait = chrome above / below the photo, the
 * details (all readable metadata + histogram) in a bottom drawer opened by swiping up from the lower
 * photo area or tapping the strip; B near-square and C landscape = photo left and the same details
 * in a panel on the right with the download button.
 */
@Composable
internal fun WifiPhotoViewer(
    state: WifiRemoteState,
    viewModel: WifiRemoteViewModel,
    onDownload: (List<WifiPhotoDownload>) -> Unit,
    downloadFormat: WifiDownloadFormatSetting = WifiDownloadFormatSetting.Default,
    onRedownload: (List<WifiPhotoDownload>) -> Unit = {},
    /**
     * The portrait details drawer was opened (true — called from the opening tap / swipe, before the
     * drawer's first frame) or closed (false — also when the viewer leaves composition with the
     * drawer open). Diagnostics only (the Android host times the drawer's frames).
     */
    onDetailsVisibleChanged: (Boolean) -> Unit = {},
    onClose: () -> Unit = viewModel::closePhoto,
) {
    val sceneHost = LocalSceneTransitionHost.current
    BackdropPause(BackdropPauseReason.Viewer)
    val browser = state.photoBrowser
    val transfer = state.imageTransfer
    /** Null = "ask each time": the download button opens the format chooser. */
    val policy = downloadFormat.policy
    val captures = viewModel.captureIndex(browser).captures
    val controller = viewModel.controller
    val thumbnails by controller.thumbnails.collectAsState()
    val preview by controller.photoPreview.collectAsState()
    // The drawer's open flag lives in a stable holder that this function never reads: only the
    // background's semantics gate and the drawer layer (ViewerBody) observe it, so opening or
    // closing the drawer does not recompose this scope, the pager or the filmstrip.
    val visibilityCallback by rememberUpdatedState(onDetailsVisibleChanged)
    val drawer = rememberSaveable(saver = ViewerDrawerState.saver { visibilityCallback(it) }) {
        ViewerDrawerState(initiallyOpen = false) { visibilityCallback(it) }
    }
    DisposableEffect(viewModel) {
        onDispose {
            controller.clearPhotoPreview(viewModel.identifier)
            // Closing (Back, the back arrow, disconnect) stops any pending EXIF read.
            viewModel.stopViewerMetadata()
            if (drawer.open) visibilityCallback(false)
        }
    }
    val windowClass = currentWindowClass()
    val portrait = windowClass == WindowClass.Portrait
    CameraGpsTheme(darkTheme = true, glassRenderMode = LocalGlassRenderMode.current) {
        viewerCompositionProbe("viewer")
        val count = captures.size
        val initialPage = (viewModel.viewedPhotoIndex ?: 0).coerceIn(0, maxOf(0, count - 1))
        val pager = rememberPagerState(initialPage = initialPage) { count }
        val filmstrip = rememberLazyListState(
            initialFirstVisibleItemIndex = (initialPage - 2).coerceAtLeast(0)
        )
        val scope = rememberCoroutineScope()
        val currentIndex = pager.currentPage
        val current = captures.getOrNull(currentIndex)
        val zoom = remember(current?.id) { ViewerZoomState() }
        // Swiping and the filmstrip are locked while a download runs (design page 21 ⑥).
        val navigationEnabled = !transfer.busy

        // Metadata of the shown photo, extended (EXIF) included whether or not the details are
        // visible: asked on entry, after every settled swipe and after a download (which
        // interrupts a pending read); the loader's 250 ms debounce makes it "read once the user
        // stays on the photo". A swipe that starts pauses a pending read (the photo is being
        // left). The pager's motion is observed in the effect, not in composition.
        LaunchedEffect(viewModel.viewedPhotoIndex, browser.pageRevision, transfer.busy) {
            snapshotFlow { pager.isScrollInProgress }.distinctUntilChanged().collect { swiping ->
                when {
                    viewerWantsExtendedMetadata(transfer.busy, swiping) ->
                        viewModel.showViewerMetadata(extended = true)
                    swiping && !transfer.busy -> viewModel.pauseViewerMetadata()
                }
            }
        }

        // Thumbnails on demand: the shown capture, the visible filmstrip and a small margin —
        // never the whole day (the grid's loader and LRU cache serve them).
        LaunchedEffect(captures, browser.pageRevision) {
            snapshotFlow {
                val visible = filmstrip.layoutInfo.visibleItemsInfo
                pager.currentPage to
                        if (visible.isEmpty()) IntRange.EMPTY else visible.first().index..visible.last().index
            }.distinctUntilChanged().collect { (shown, visible) ->
                val (now, margin) = filmstripThumbnailDemand(shown, visible, captures.size)
                controller.requestThumbnails(
                    viewModel.identifier, browser.pageRevision,
                    now.map { captures[it].id }, margin.map { captures[it].id },
                )
            }
        }
        LaunchedEffect(pager.settledPage, browser.loading, browser.failed, transfer.busy) {
            if (captures.isNotEmpty()) {
                val settledIndex = pager.settledPage
                if (settledIndex in captures.indices || !browser.failed) {
                    viewModel.viewPhotoAt(settledIndex)
                }
            }
        }
        FilmstripFollow(currentIndex, captures.size, filmstrip)

        val shownPreview = preview?.takeIf { it.handle == current?.preview?.handle }
        val shownImage = shownPreview?.image ?: current?.let { thumbnails[it.thumbnail.handle] }
        val info = current?.let { viewerInfoStrip(it, policy, browser.savedDownloads) }
        val download = current?.let {
            viewerDownloadState(it, policy, browser.savedDownloads, transfer, browser.loading)
        }
        val selected = current != null && viewModel.isPhotoSelected(current.id)
        val openDetails: (() -> Unit)? = if (portrait) remember(drawer, sceneHost) {
            {
                sceneHost?.cancelPhoto()
                drawer.show()
            }
        } else null
        val parts = ViewerParts(
            title = current?.name ?: stringResource(Res.string.wifi_remote_browser_title),
            capturedAt = current?.let { viewerCaptureTimeText(it.preview.capturedAt) },
            position = current?.let {
                stringResource(
                    Res.string.wifi_remote_viewer_position,
                    currentIndex + 1,
                    captures.size,
                )
            },
            selectedCount = viewModel.selectedPhotoIds.size,
            info = info,
            capture = current,
            image = shownImage,
            metadata = controller.metadata,
            download = download,
            transfer = transfer,
            selected = selected,
            selectEnabled = current != null && !browser.loading && !transfer.busy,
            onBack = onClose,
            onToggleSelected = { value -> current?.let { viewModel.setPhotoSelected(it.id, value) } },
            onDownload = { downloads -> viewModel.downloadSingleCapture(downloads, onDownload) },
            onRedownload = { downloads -> viewModel.downloadSingleCapture(downloads, onRedownload) },
            redownloadPolicy = policy,
            savedDownloads = browser.savedDownloads,
            onCancel = { controller.cancelPhotoOperation(viewModel.identifier) },
            onOpenDetails = openDetails,
            showRawPreviewTag = current != null && isRawOnlyCapture(current) && shownImage != null,
        )
        val backdrop = rememberGlassBackdrop()
        // Focus home of the info strip: the details drawer returns focus here when it closes.
        val stripFocus = remember { FocusRequester() }
        val photo: @Composable (Modifier) -> Unit = { modifier ->
            ViewerPager(
                pager = pager,
                captures = captures,
                state = state,
                previewImage = { capture ->
                    preview?.takeIf { it.handle == capture.preview.handle }?.image
                },
                thumbnailImage = { capture -> thumbnails[capture.thumbnail.handle] },
                previewLoading = { capture ->
                    preview?.takeIf { it.handle == capture.preview.handle }?.loading == true
                },
                userScrollEnabled = navigationEnabled,
                zoomState = zoom,
                modifier = modifier,
                backdrop = backdrop,
            )
        }
        val strip: @Composable (Modifier) -> Unit = { modifier ->
            parts.info?.let {
                ViewerInfoStripBar(it, parts.onOpenDetails, modifier.focusRequester(stripFocus), parts.capture?.id)
            }
        }
        val film: @Composable (Modifier) -> Unit = { modifier ->
            // Read in the strip slot's own scope, so a policy change recomposes nothing above it.
            val animated by rememberUpdatedState(LocalMotionPolicy.current.animate)
            ViewerFilmstrip(
                captures = captures,
                thumbnails = thumbnails,
                current = currentIndex,
                enabled = navigationEnabled,
                state = filmstrip,
                highlighted = pager.settledPage,
                onSelect = { index ->
                    sceneHost?.cancelPhoto()
                    scope.launch {
                        // The user's own jump: animated while motion is on, at once otherwise.
                        if (animated) pager.animateScrollToPage(index) else pager.scrollToPage(index)
                    }
                },
                modifier = modifier,
            )
        }
        ViewerBody(
            windowClass, parts, drawer, stripFocus, photo, strip, film, zoom, backdrop,
            modifier = Modifier.sceneFallbackMotion(current?.id?.let(SceneKey::Photo), returning = false),
        )
    }
}

/**
 * Keeps the current photo in view on the filmstrip. A strip the user is scrolling freely on their
 * own is never pulled back: it only moves when the current photo is out of view, then so that the
 * photo sits with a margin. The motion policy is read here, in this scope, so the move animates
 * only while motion is on; a policy removed mid-move restarts the follow, which then lands at once.
 */
@Composable
private fun FilmstripFollow(currentIndex: Int, count: Int, filmstrip: LazyListState) {
    val animate = LocalMotionPolicy.current.animate
    LaunchedEffect(currentIndex, count, animate) {
        if (currentIndex in 0 until count) {
            val visible = filmstrip.layoutInfo.visibleItemsInfo
            val inView = visible.isNotEmpty() &&
                    currentIndex in (visible.first().index + 1) until visible.last().index
            val target = (currentIndex - 2).coerceAtLeast(0)
            if (!inView) {
                if (animate) filmstrip.animateScrollToItem(target) else filmstrip.scrollToItem(target)
            }
        }
    }
}

/**
 * Open flag of the portrait details drawer. A stable holder rather than a plain `Boolean` so the
 * composable that owns it ([WifiPhotoViewer]) never reads it: only the background's semantics gate
 * and the drawer layer do, which keeps the pager and the filmstrip out of the recomposition when the
 * drawer opens or closes. [show] / [hide] report the change to [onChanged] synchronously (diagnostics
 * hook, before the next frame).
 */
@Stable
internal class ViewerDrawerState(initiallyOpen: Boolean, private val onChanged: (Boolean) -> Unit = {}) {
    var open by mutableStateOf(initiallyOpen)
        private set

    /** True from the moment the drawer is opened until its exit animation finishes. */
    internal var leaving by mutableStateOf(initiallyOpen)
    internal var restoreFocusOnExit by mutableStateOf(false)

    /** Unified modal state covering both open and exit-animation phases. */
    val modalActive: Boolean get() = open || leaving

    fun show() {
        if (open) return
        leaving = true
        restoreFocusOnExit = false
        open = true
        onChanged(true)
    }

    fun hide() {
        if (!open) return
        restoreFocusOnExit = true
        open = false
        onChanged(false)
    }

    companion object {
        fun saver(onChanged: (Boolean) -> Unit): Saver<ViewerDrawerState, Boolean> =
            Saver(save = { it.open }, restore = { ViewerDrawerState(it, onChanged) })
    }
}

/**
 * Everything the three layouts place; built by [WifiPhotoViewer] when its data changes (not when
 * the drawer opens). Immutable by contract — every field is read-only and never mutated after
 * construction — so Compose may skip the layouts when the same instance is passed again.
 *
 * @property capture the shown capture; its details (metadata from [metadata], histogram of [image])
 *   are derived inside the drawer / side panel, so a metadata result or the histogram only
 *   recomposes the details, not the page.
 */
@Immutable
internal class ViewerParts(
    val title: String,
    val capturedAt: String?,
    val position: String?,
    val selectedCount: Int,
    val info: ViewerInfoStrip?,
    val capture: WifiCameraCapture?,
    val image: ImageBitmap?,
    val metadata: StateFlow<PhotoMetadataState>,
    val download: ViewerDownloadState?,
    val transfer: WifiImageTransferState,
    val selected: Boolean,
    val selectEnabled: Boolean,
    val onBack: () -> Unit,
    val onToggleSelected: (Boolean) -> Unit,
    val onDownload: (List<WifiPhotoDownload>) -> Unit,
    val onCancel: () -> Unit,
    val onRedownload: (List<WifiPhotoDownload>) -> Unit = {},
    val redownloadPolicy: WifiFormatPolicy? = WifiFormatPolicy.Original,
    val savedDownloads: Set<WifiPhotoDownload> = emptySet(),
    /** Opens the portrait details drawer; null in the wide layouts (their panel is always shown). */
    val onOpenDetails: (() -> Unit)?,
    val showRawPreviewTag: Boolean = false,
)

/**
 * The viewer's screen below the theme: the layout for [windowClass] and, in portrait, the details
 * drawer over it. Split out of [WifiPhotoViewer] so the drawer is an independent subtree: the drawer
 * flag ([ViewerDrawerState.open]) is read only by [ViewerSemanticsGate] and [ViewerDetailsDrawerLayer];
 * the layouts ([PortraitViewer] / [WideViewer]) receive the same arguments and are skipped.
 */
@Composable
internal fun ViewerBody(
    windowClass: WindowClass,
    parts: ViewerParts,
    drawer: ViewerDrawerState,
    stripFocus: FocusRequester,
    photo: @Composable (Modifier) -> Unit,
    strip: @Composable (Modifier) -> Unit,
    film: @Composable (Modifier) -> Unit,
    zoomState: ViewerZoomState = remember { ViewerZoomState() },
    backdrop: GlassBackdrop? = LocalGlassBackdrop.current,
    modifier: Modifier = Modifier,
) {
    val portrait = windowClass == WindowClass.Portrait
    val hasDetails = parts.capture != null
    ViewerStage(backdrop) {
        // While the portrait details drawer is up it is modal: the viewer below (photo, download,
        // selection, filmstrip) is hidden from accessibility services, exactly like a dialog behind
        // a GlassBackground overlay host — this screen has none, so the isolation is applied here.
        // The wide layouts' side panel is not modal and never hides the photo.
        ViewerSemanticsGate(
            modifier = modifier,
            hidden = { viewerHidesBackgroundSemantics(portrait, drawer.modalActive, hasDetails) },
        ) {
            when (windowClass) {
                WindowClass.Portrait -> PortraitViewer(parts, photo, film, zoomState, stripFocus)
                WindowClass.NearSquare -> WideViewer(parts, photo, strip, film, landscape = false)
                WindowClass.Landscape -> WideViewer(parts, photo, strip, film, landscape = true)
            }
        }
        if (portrait) ViewerDetailsDrawerLayer(drawer, parts, stripFocus)
    }
}

/**
 * Applies background focus gate (`focusProperties { onEnter }` + `focusGroup`) and
 * `clearAndSetSemantics` to [content] while [hidden] says so. [hidden] is read here, in this
 * small scope, so a change re-runs only this function; [content] is the same lambda and the layouts
 * inside it get unchanged arguments.
 */
@Composable
private fun ViewerSemanticsGate(modifier: Modifier, hidden: () -> Boolean, content: @Composable () -> Unit) {
    Box(
        modifier.fillMaxSize()
            .focusProperties { onEnter = { if (hidden()) cancelFocusChange() } }
            .focusGroup()
            .then(if (hidden()) Modifier.clearAndSetSemantics { } else Modifier)
    ) {
        content()
    }
}

/** Cells of the portrait EXIF bar, in display order: the live view's exposure order. */
internal enum class ViewerHudCell { Shutter, Aperture, Iso, FocalLength, Resolution }

/**
 * The four shooting parameters of the bar when the EXIF has them; until the extended read arrives
 * (and when it fails) the pixel size, which is known as soon as the capture is listed, so the bar
 * is on screen from the first frame and the photo below it never moves.
 */
internal fun viewerHudCells(details: ViewerDetails): List<Pair<ViewerHudCell, String>> {
    val exif = details.exif.toMap()
    fun cell(field: ViewerExifField, cell: ViewerHudCell) = exif[field]?.let { cell to it }
    val cells = listOfNotNull(
        cell(ViewerExifField.Shutter, ViewerHudCell.Shutter),
        cell(ViewerExifField.Aperture, ViewerHudCell.Aperture),
        cell(ViewerExifField.Iso, ViewerHudCell.Iso),
        cell(ViewerExifField.FocalLength, ViewerHudCell.FocalLength),
    )
    return cells.ifEmpty { details.resolutionText?.let { listOf(ViewerHudCell.Resolution to it) } ?: emptyList() }
}

/**
 * A — tall portrait: top bar, the EXIF bar, the photo in an area of its own, the action row, then
 * the filmstrip. The actions sit below the photo and keep their place whether or not the image has
 * loaded (v0.15.0: they used to float over the photo and climb into it once a wide image was
 * fitted). The capture's format is a tag after the title in the top bar and the details glyph at
 * the end of the EXIF bar, so under the photo there is only the download control, centred, with the
 * check box at the end of the row; the control changes in place from one download phase to the
 * next. Tapping the EXIF bar, or an upward swipe in the lower [DETAILS_SWIPE_ZONE_FRACTION] of
 * the photo area, opens the details drawer; see [detailsSwipeUpToOpen]. When the drawer closes it
 * hands focus back to the bar ([stripFocus], which the wide layouts give to their info strip).
 */
@Composable
private fun PortraitViewer(
    parts: ViewerParts,
    photo: @Composable (Modifier) -> Unit,
    film: @Composable (Modifier) -> Unit,
    zoomState: ViewerZoomState,
    stripFocus: FocusRequester,
) {
    viewerCompositionProbe("layout")
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        ViewerTopBar(parts)
        // The bar is the details opener in this layout, so it is where the drawer returns focus.
        ViewerExifHud(parts, Modifier.padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 8.dp), stripFocus)
        val isZoomed = { zoomState.value.scale > 1f }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            photo(Modifier.fillMaxSize().detailsSwipeUpToOpen(parts.onOpenDetails, isZoomed = isZoomed))
        }
        ViewerActionRow(
            parts,
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
            snackbar = rememberViewerTransferNotice(parts.transfer),
        )
        film(Modifier.fillMaxWidth().padding(top = 4.dp))
    }
}

/**
 * The portrait EXIF bar under the top bar: one viewer-glass capsule, a cell each for shutter,
 * aperture, ISO and focal length in the style of the live view's read-only strip, and with its
 * slim height (a 32 dp line, no 48 dp minimum). The details glyph sits at its right end (where the
 * info strip used to carry it): tapping the bar opens the details drawer. Until the extended read
 * arrives (and when it fails) the cells show the pixel size, known as soon as the capture is
 * listed, so the bar is on screen from the first frame and the photo below it never moves. With
 * nothing to show it shrinks to the glyph alone, the same 32 dp line with the glyph centred in
 * it; without a details drawer it is absent.
 *
 * The bar is one focus target — its click. Keyboard and D-pad users get the focus back here
 * when the details drawer closes; in touch mode a click does not take focus, so nothing is
 * focused then, as on any other button.
 */
@Composable
private fun ViewerExifHud(parts: ViewerParts, modifier: Modifier = Modifier, stripFocus: FocusRequester? = null) {
    val metadata by parts.metadata.collectAsState()
    val capture = parts.capture ?: return
    val details = remember(capture, metadata) { viewerDetails(capture, metadata) }
    val cells = viewerHudCells(details)
    val showDetails = parts.onOpenDetails != null
    if (cells.isEmpty() && !showDetails) return
    GlassSurface(
        // Only the click is a focus target (a second one in front of it would take the Tab stop
        // and leave Enter without an action).
        modifier
            .then(if (stripFocus != null && showDetails) Modifier.focusRequester(stripFocus) else Modifier)
            .then(if (cells.isEmpty()) Modifier.width(IntrinsicSize.Max) else Modifier.fillMaxWidth())
            .testTag(VIEWER_EXIF_HUD_TAG),
        level = GlassLevel.Viewer, shape = AlphaShapes.capsule,
        opticalRole = GlassOpticalRole.ViewerChrome,
        onClick = parts.onOpenDetails,
        onClickLabel = parts.onOpenDetails?.let { stringResource(Res.string.b1_details_open) },
        // The glyph alone keeps the line at 32 dp: a 20 dp glyph with 6 dp above and below.
        contentPadding = PaddingValues(
            start = if (cells.isEmpty()) 10.dp else 12.dp,
            end = if (cells.isEmpty() || showDetails) 10.dp else 12.dp,
            top = if (cells.isEmpty()) 6.dp else 7.dp,
            bottom = if (cells.isEmpty()) 6.dp else 7.dp,
        ),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            cells.forEach { (cell, value) ->
                Text(
                    value, color = AlphaTheme.colors.onPhoto, style = AlphaType.Caption,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f).motionReplacement(cell),
                )
            }
            if (showDetails) Image(
                painterResource(Res.drawable.info_24px), contentDescription = null,
                modifier = Modifier.padding(start = if (cells.isEmpty()) 0.dp else 8.dp)
                    .size(20.dp).testTag(VIEWER_DETAILS_INDICATOR_TAG),
                colorFilter = ColorFilter.tint(AlphaTheme.colors.onPhotoSecondary),
            )
        }
    }
}

/**
 * B near-square (photo yields width to a 360 dp details panel; strip bottom-left, filmstrip its own
 * row) and C landscape (top bar over the photo with the tags merged into it; strip and filmstrip
 * share the bottom row). The panel carries the details (same content as the portrait drawer), the
 * download button and the check box.
 */
@Composable
private fun WideViewer(
    parts: ViewerParts,
    photo: @Composable (Modifier) -> Unit,
    strip: @Composable (Modifier) -> Unit,
    film: @Composable (Modifier) -> Unit,
    landscape: Boolean,
) {
    viewerCompositionProbe("layout")
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        val panelWidth: Dp = minOf(DetailsPanelWidth, maxWidth * 0.45f)
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                if (landscape) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        photo(Modifier.fillMaxSize())
                        ViewerTopBar(
                            parts,
                            Modifier.align(Alignment.TopStart).padding(horizontal = 4.dp).viewerChromeScrim(),
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        strip(Modifier.weight(1f).widthIn(max = WideStripMaxWidth))
                        film(Modifier.weight(1f))
                    }
                } else {
                    ViewerTopBar(parts)
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        photo(Modifier.fillMaxSize())
                        strip(
                            Modifier.align(Alignment.BottomStart).padding(12.dp)
                                .widthIn(max = WideStripMaxWidth).fillMaxWidth(),
                        )
                    }
                    film(Modifier.fillMaxWidth().padding(vertical = 6.dp))
                }
            }
            ViewerDetailsPanel(parts, Modifier.width(panelWidth).fillMaxHeight().padding(8.dp))
        }
    }
}

/**
 * The viewer's top bar: back, the title with the capture time under it, the RAW preview tag, the
 * selection count and the position. The grid tile's format badge follows the title as a tag in
 * every layout (v0.15.0); the wide layouts also list the capture's files in the info strip over
 * the photo.
 */
@Composable
private fun ViewerTopBar(
    parts: ViewerParts,
    modifier: Modifier = Modifier,
) {
    var askingRedownload by remember(parts.capture?.id) { mutableStateOf(false) }
    LaunchedEffect(parts.selectEnabled, parts.transfer.busy) {
        if (!parts.selectEnabled || parts.transfer.busy) askingRedownload = false
    }
    val savedCapture = parts.capture?.let { capture ->
        capture.copy(files = capture.files.filter { WifiPhotoDownload(it.handle) in parts.savedDownloads })
    }?.takeIf { it.files.isNotEmpty() }
    val redownload = savedCapture?.let {
        viewerDownloadState(it, parts.redownloadPolicy, emptySet(), WifiImageTransferState(), false)
    }
    if (askingRedownload && parts.selectEnabled && !parts.transfer.busy && redownload?.asks == true) {
        WifiFormatChooserDialog(
            options = singleChooserOptions(redownload.choices),
            onConfirm = { policy ->
                askingRedownload = false
                redownload.choices.firstOrNull { it.policy == policy }?.let { parts.onRedownload(it.plan.downloads) }
            },
            onDismiss = { askingRedownload = false },
        )
    }

    val settled = rememberCompositionSettled()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val positionMaxWidth = maxWidth * 0.25f
        val showSelection = maxWidth >= 320.dp && LocalDensity.current.fontScale <= 1.3f &&
            (parts.position?.length ?: 0) <= 9
        val countSlotWidth = if (showSelection) {
            val sample = stringResource(Res.string.m7_viewer_selected_count, 8888)
            val measurer = rememberTextMeasurer()
            with(LocalDensity.current) { measurer.measure(sample, AlphaType.Tag).size.width.toDp() } + 10.dp
        } else 0.dp
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GlassIconButton(
                painterResource(Res.drawable.arrow_back_24px),
                contentDescription = stringResource(Res.string.wifi_remote_viewer_back),
                onClick = parts.onBack,
                // Round GV glass keeps the arrow legible where the bar lies over the photo (layout C).
                container = GlassLevel.Viewer,
            )
            Column(Modifier.weight(1f)) {
                Row(
                    Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        parts.title, color = AlphaTheme.colors.onPhoto, style = AlphaType.Heading,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    // The grid tile's badge, same text and same tag: "JPG", "RAW", "J&R".
                    parts.capture?.formatBadge()?.let {
                        InfoTag(it, modifier = Modifier.testTag(VIEWER_FORMAT_TAG), style = InfoTagStyle.OnPhoto)
                    }
                }
                parts.capturedAt?.let {
                    Text(
                        it, color = AlphaTheme.colors.onPhotoMuted, style = AlphaType.Caption,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (parts.showRawPreviewTag) InfoTag(
                stringResource(Res.string.viewer_raw_preview_tag),
                modifier = Modifier.widthIn(max = 120.dp), style = InfoTagStyle.OnPhoto,
            )
            if (redownload?.downloads?.isNotEmpty() == true || redownload?.asks == true) {
                val downloads = redownload?.downloads.orEmpty()
                val files = parts.capture?.files.orEmpty()
                val selectedFiles = files.filter { file -> downloads.any { it.handle == file.handle } }
                val formatHint = if (redownload?.asks == false && selectedFiles.isNotEmpty() && selectedFiles.size < files.size) {
                    val formats = selectedFiles.map { if (it.formatLabel == "JPEG") "JPG" else it.formatLabel }.distinct().joinToString(" + ")
                    stringResource(Res.string.history_redownload_format, formats)
                } else null
                GlassIconButton(
                    painterResource(Res.drawable.download_24px),
                    contentDescription = stringResource(Res.string.history_redownload),
                    modifier = if (formatHint != null) Modifier.semantics { stateDescription = formatHint } else Modifier,
                    tooltipLabel = formatHint ?: stringResource(Res.string.history_redownload),
                    enabled = parts.selectEnabled && !parts.transfer.busy,
                    onClick = {
                        if (redownload?.asks == true) askingRedownload = true
                        else if (redownload?.downloads?.isNotEmpty() == true) parts.onRedownload(redownload.downloads)
                    },
                    container = GlassLevel.Viewer,
                )
            }
            if (showSelection) Box(Modifier.width(countSlotWidth), contentAlignment = Alignment.Center) {
                if (parts.selectedCount > 0) MotionEnter(settled, shiftY = 0.dp) {
                    InfoTag(
                        stringResource(Res.string.m7_viewer_selected_count, parts.selectedCount),
                        style = InfoTagStyle.OnPhoto,
                    )
                }
            }
            parts.position?.let {
                Text(
                    it, color = AlphaTheme.colors.onPhotoSecondary, style = AlphaType.Label,
                    modifier = Modifier.widthIn(max = positionMaxWidth),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Stable
internal class ViewerZoomState {
    var value by mutableStateOf(ViewerZoom())
}

@Composable
internal fun ViewerPager(
    pager: PagerState,
    captures: List<WifiCameraCapture>,
    state: WifiRemoteState,
    previewImage: (WifiCameraCapture) -> ImageBitmap?,
    previewLoading: (WifiCameraCapture) -> Boolean,
    userScrollEnabled: Boolean,
    zoomState: ViewerZoomState,
    modifier: Modifier,
    thumbnailImage: (WifiCameraCapture) -> ImageBitmap? = { null },
    backdrop: GlassBackdrop? = null,
) {
    val sceneHost = LocalSceneTransitionHost.current
    val browser = state.photoBrowser
    viewerCompositionProbe("pager")
    if (captures.isEmpty()) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(stringResource(Res.string.wifi_remote_browser_empty), color = AlphaTheme.colors.onPhoto, style = AlphaType.Body)
        }
        return
    }
    var zoom by zoomState::value
    val isAtBase by remember(zoomState) {
        derivedStateOf(structuralEqualityPolicy()) { zoomState.value.scale <= 1f }
    }
    HorizontalPager(
        state = pager, modifier = modifier,
        userScrollEnabled = userScrollEnabled && isAtBase,
        key = { page -> captures[page].id },
    ) { page ->
        viewerCompositionProbe("page")
        val capture = captures[page]
        val preview = previewImage(capture)
        val thumbnail = thumbnailImage(capture)
        val image = preview ?: thumbnail
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            when {
                // Bitmaps arrive already upright (EXIF orientation applied at decode).
                image != null -> {
                    var viewport by remember(capture.id) { mutableStateOf(Size.Zero) }
                    val imageSize = Size(image.width.toFloat(), image.height.toFloat())
                    val active = page == pager.currentPage
                    val animationScope = rememberCoroutineScope()
                    val animateMotion by rememberUpdatedState(LocalMotionPolicy.current.animate)
                    var animationJob by remember(capture.id) { mutableStateOf<Job?>(null) }
                    var animationTarget by remember(capture.id) { mutableStateOf(ViewerZoom()) }
                    fun animateZoom(target: ViewerZoom) {
                        sceneHost?.cancelPhoto()
                        animationJob?.cancel()
                        animationTarget = target
                        if (!animateMotion) {
                            zoom = viewerZoomAnimationFrame(zoom, target, 1f, viewport, imageSize)
                            return
                        }
                        val start = zoom
                        animationJob = animationScope.launch {
                            animateZoomProgress { fraction ->
                                zoom = viewerZoomAnimationFrame(start, target, fraction, viewport, imageSize)
                            }
                        }
                    }
                    LaunchedEffect(animateMotion) {
                        if (!animateMotion && animationJob?.isActive == true) animateZoom(animationTarget)
                    }
                    fun moveZoom(factor: Float = 1f, x: Float = 0f, y: Float = 0f): Boolean {
                        val center = Offset(viewport.width / 2f, viewport.height / 2f)
                        val target = viewerZoomTransform(
                            zoom, factor, Offset(center.x * x, center.y * y), center, viewport, imageSize,
                        )
                        if (target == zoom) return false
                        animateZoom(target)
                        return true
                    }
                    val zoomLabel = stringResource(Res.string.m7_viewer_zoom_in)
                    val resetLabel = stringResource(Res.string.m7_viewer_zoom_reset)
                    val leftLabel = stringResource(Res.string.m7_viewer_pan_left)
                    val rightLabel = stringResource(Res.string.m7_viewer_pan_right)
                    val upLabel = stringResource(Res.string.m7_viewer_pan_up)
                    val downLabel = stringResource(Res.string.m7_viewer_pan_down)
                    fun resetZoom(): Boolean {
                        if (zoom == ViewerZoom() && animationJob?.isActive != true) return false
                        animateZoom(ViewerZoom())
                        return true
                    }
                    val canZoomIn by remember(zoomState) {
                        derivedStateOf(structuralEqualityPolicy()) { zoomState.value.scale < 4f }
                    }
                    val zoomControls = if (active) Modifier
                        .onKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) false
                            else when (event.key) {
                                Key.Equals, Key.Plus -> moveZoom(factor = 2.5f)
                                Key.Minus, Key.Zero -> resetZoom()
                                Key.DirectionLeft -> zoom.scale > 1f && moveZoom(x = 1f)
                                Key.DirectionRight -> zoom.scale > 1f && moveZoom(x = -1f)
                                Key.DirectionUp -> zoom.scale > 1f && moveZoom(y = 1f)
                                Key.DirectionDown -> zoom.scale > 1f && moveZoom(y = -1f)
                                else -> false
                            }
                        }
                        .focusable()
                        .semantics {
                            contentDescription = capture.name
                            customActions = buildList {
                                if (canZoomIn) add(CustomAccessibilityAction(zoomLabel) { moveZoom(factor = 2.5f) })
                                if (!isAtBase) {
                                    add(CustomAccessibilityAction(resetLabel, ::resetZoom))
                                    add(CustomAccessibilityAction(leftLabel) { moveZoom(x = 1f) })
                                    add(CustomAccessibilityAction(rightLabel) { moveZoom(x = -1f) })
                                    add(CustomAccessibilityAction(upLabel) { moveZoom(y = 1f) })
                                    add(CustomAccessibilityAction(downLabel) { moveZoom(y = -1f) })
                                }
                            }
                        } else Modifier
                    LaunchedEffect(active, imageSize, viewport) {
                        animationJob?.cancel()
                        if (active) {
                            zoom = viewerZoomTransform(zoom, 1f, Offset.Zero, Offset.Zero, viewport, imageSize)
                        }
                    }
                    Box(
                        Modifier.fillMaxSize().clipToBounds()
                            .then(zoomControls)
                            .onSizeChanged { viewport = Size(it.width.toFloat(), it.height.toFloat()) }
                            .pointerInput(capture.id, active, imageSize) {
                                if (active) detectTapGestures(onDoubleTap = { point ->
                                    val target = if (zoom.scale > 1f) ViewerZoom() else
                                        viewerZoomTransform(zoom, 2.5f, Offset.Zero, point, viewport, imageSize)
                                    animateZoom(target)
                                })
                            }
                            .pointerInput(capture.id, active, imageSize, sceneHost) {
                                if (active) awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false)
                                    sceneHost?.cancelPhoto()
                                    var claimed = zoom.scale > 1f
                                    do {
                                        val event = awaitPointerEvent()
                                        val multi = event.changes.count { it.pressed } >= 2
                                        claimed = claimed || multi || zoom.scale > 1f
                                        if (claimed) {
                                            if (multi || event.changes.any { it.positionChanged() }) animationJob?.cancel()
                                            val centroid = event.calculateCentroid(useCurrent = false)
                                            if (centroid != Offset.Unspecified) {
                                                zoom = viewerZoomTransform(zoom, event.calculateZoom(), event.calculatePan(), centroid, viewport, imageSize)
                                            }
                                            event.changes.filter { it.pressed && it.positionChanged() }.forEach { it.consume() }
                                        }
                                    } while (event.changes.any { it.pressed })
                                    val target = viewerZoomOnRelease(zoom)
                                    if (target != zoom) animateZoom(target)
                                }
                            },
                    ) {
                        key(capture.preview.handle) {
                            ViewerPhotoLayers(
                                thumbnail = thumbnail,
                                preview = preview,
                                image = image,
                                canBlend = active && !pager.isScrollInProgress && isAtBase,
                                backdrop = backdrop,
                                modifier = if (active) Modifier.scenePhotoEndpoint(
                                    SceneKey.Photo(capture.id), image, thumbnail, ScenePhotoRole.Viewer,
                                ) {
                                    page == pager.currentPage && page == pager.settledPage &&
                                        !pager.isScrollInProgress && zoomState.value == ViewerZoom() &&
                                        animationJob?.isActive != true
                                } else Modifier,
                                transform = { if (active) zoom else ViewerZoom() },
                            )
                        }
                    }
                }
                browser.loading || previewLoading(capture) ->
                    GlassProgressCircle(onPhoto = true, size = GlassProgressSize.Large)
                else -> Text(stringResource(Res.string.wifi_remote_preview_unavailable), color = AlphaTheme.colors.onPhoto, style = AlphaType.Body)
            }
        }
    }
}

private class ViewerThumbnailHistory {
    var shown: ImageBitmap? = null
}

/** The thumbnail remains the glass source until the sharper image has fully covered it. */
@Composable
private fun ViewerPhotoLayers(
    thumbnail: ImageBitmap?,
    preview: ImageBitmap?,
    image: ImageBitmap,
    canBlend: Boolean,
    backdrop: GlassBackdrop?,
    modifier: Modifier,
    transform: () -> ViewerZoom,
) {
    val history = remember { ViewerThumbnailHistory() }
    val sameFit = preview != null && thumbnail != null && thumbnail.hasSamePhotoAspect(preview)
    val displayedPreview = preview
    val progress = rememberReplacementProgress(
        displayedPreview, enabled = canBlend && sameFit && history.shown === thumbnail,
    )
    // Only the completion boundary swaps the sampled layer and releases the thumbnail.
    val blending by remember(progress) {
        derivedStateOf(structuralEqualityPolicy()) { progress != null && progress.value < 1f }
    }
    SideEffect {
        if (displayedPreview == null) history.shown = thumbnail.takeIf { canBlend }
        else if (!blending) history.shown = null
    }
    val photoTransform = Modifier.fillMaxSize().graphicsLayer {
        val zoom = transform()
        scaleX = zoom.scale
        scaleY = zoom.scale
        translationX = zoom.offset.x
        translationY = zoom.offset.y
    }
    val source = if (backdrop != null) Modifier.glassSource(backdrop) else Modifier
    Box(Modifier.fillMaxSize().then(modifier)) {
        Box(Modifier.fillMaxSize().then(source)) {
            FittedThumbnail(if (blending) checkNotNull(thumbnail) else image, photoTransform)
        }
        if (blending && displayedPreview != null) {
            FittedThumbnail(displayedPreview, photoTransform.graphicsLayer {
                alpha = checkNotNull(progress).value
            })
        }
    }
}

/**
 * Single-layer glass info strip: "JPG + RAW · 24.6 MB" on one viewer-glass layer, no tag chips. The
 * size is what the default download format fetches (the grid tag's number, with its unit here). With
 * [onOpenDetails] (portrait) the strip is a button opening the details drawer, marked by an info icon.
 */
@Composable
internal fun ViewerInfoStripBar(
    info: ViewerInfoStrip,
    onOpenDetails: (() -> Unit)?,
    modifier: Modifier,
    captureId: String? = null,
) {
    GlassSurface(
        modifier = modifier.heightIn(min = AlphaDimens.minTouchTarget),
        level = GlassLevel.Viewer, shape = StripShape,
        onClick = onOpenDetails,
        onClickLabel = onOpenDetails?.let { stringResource(Res.string.b1_details_open) },
        contentPadding = PaddingValues(start = 14.dp, end = if (onOpenDetails != null) 8.dp else 14.dp, top = 8.dp, bottom = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        val sizeLabel = stringResource(Res.string.m7_viewer_file_size)
        val size = formatByteSize(info.sizeBytes)
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.weight(1f).motionReplacement(captureId),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val format = info.formatText
                if (format != null) Text(
                    if (info.missingFormat) stringResource(Res.string.m7_viewer_only_format, format) else format,
                    color = viewerFormatColor(info.missingFormat, AlphaTheme.colors),
                    style = AlphaType.Label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (format != null && info.sizeBytes > 0) {
                    Text("·", color = AlphaTheme.colors.onPhotoMuted, style = AlphaType.Label)
                }
                if (info.sizeBytes > 0) Text(
                    size, color = AlphaTheme.colors.onPhotoSecondary, style = AlphaType.Label,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).semantics { contentDescription = "$sizeLabel $size" },
                )
            }
            if (onOpenDetails != null) Image(
                painterResource(Res.drawable.info_24px), contentDescription = null,
                modifier = Modifier.size(20.dp).testTag(VIEWER_DETAILS_INDICATOR_TAG),
                colorFilter = ColorFilter.tint(AlphaTheme.colors.onPhotoSecondary),
            )
        }
    }
}

/**
 * Opens the details drawer on an upward swipe that starts in the lower part of the photo area
 * ([inDetailsSwipeZone]) and is clearly vertical ([detailsSwipeOpens]). It observes the pointer without
 * consuming it until the swipe qualifies, so the pager keeps horizontal page swipes (once the pager
 * consumes a drag, this gesture gives up) and taps still reach the strip.
 */
private fun Modifier.detailsSwipeUpToOpen(
    onOpen: (() -> Unit)?,
    fromAnywhere: Boolean = false,
    isZoomed: () -> Boolean,
): Modifier {
    if (onOpen == null) return this
    return pointerInput(onOpen, fromAnywhere, isZoomed) {
        val distance = DETAILS_SWIPE_DISTANCE_DP.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (isZoomed() || (!fromAnywhere && !inDetailsSwipeZone(down.position.y, size.height.toFloat()))) return@awaitEachGesture
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (isZoomed() || !change.pressed || change.isConsumed) break
                val moved = change.position - down.position
                if (detailsSwipeOpens(moved.x, moved.y, distance)) {
                    change.consume()
                    onOpen()
                    break
                }
            }
        }
    }
}

/** Enter / exit animation of the portrait details drawer (scrim fade + sheet slide), ms: the tall panel's tokens. */
const val VIEWER_DETAILS_ENTER_MILLIS = MotionTokens.LongMs
internal const val VIEWER_DETAILS_EXIT_MILLIS = MotionTokens.MediumMs
internal const val VIEWER_DETAILS_INDICATOR_TAG = "viewer-details-indicator"

/**
 * The portrait details drawer as its own subtree: the only place besides the semantics gate that
 * reads [ViewerDrawerState.open] / [ViewerDrawerState.modalActive]. The enter / exit transition is
 * a float state that follows the motion policy and is read only inside `graphicsLayer` blocks
 * (scrim alpha, sheet translationY), so animating redraws two layers and recomposes nothing.
 * It is an `animate*AsState`, not a started `Animatable`: the policy is read while the sheet
 * moves, so removing animations mid-way shows the target on the next frame. The drawer stays
 * composed until the exit has really finished, and focus returns to [stripFocus] after a finished
 * exit only, once.
 */
@Composable
private fun ViewerDetailsDrawerLayer(drawer: ViewerDrawerState, parts: ViewerParts, stripFocus: FocusRequester) {
    val capture = parts.capture
    val open = drawer.open && capture != null
    val animate = LocalMotionPolicy.current.animate
    val progress: State<Float> = if (animate) {
        animateFloatAsState(
            targetValue = if (open) 1f else 0f,
            animationSpec = MotionTokens.spec(
                if (open) Pace.Long else Pace.Medium,
                if (open) MotionTokens.Regular else MotionTokens.Leaving,
            ),
            label = "viewerDetails",
        )
    } else {
        rememberUpdatedState(if (open) 1f else 0f)
    }
    // Exit bookkeeping. Keyed on the open flag, the policy and the shown photo, so a reopen (or a
    // policy switch) mid-exit cancels the old one: focus returns once per finished exit.
    LaunchedEffect(open, animate, capture?.id) {
        if (open) {
            drawer.leaving = true
        } else {
            // Without a photo nothing is on screen to animate out: release at once.
            if (capture != null) snapshotFlow { progress.value }.first { it == 0f }
            drawer.leaving = false
            if (drawer.restoreFocusOnExit) {
                drawer.restoreFocusOnExit = false
                requestFocusGuarded("details strip") { stripFocus.requestFocus() }
            }
        }
    }
    if (capture == null || !drawer.modalActive) return
    val onClose = remember(drawer) { { drawer.hide() } }
    ViewerDetailsDrawer(
        capture = capture,
        metadata = parts.metadata,
        image = parts.image,
        open = open,
        modalActive = drawer.modalActive,
        progress = { progress.value },
        onClose = onClose,
    )
}

/**
 * Portrait details: an opaque dark sheet ([AlphaColors.viewerSheet]) over a scrim — no blur, so
 * nothing of the viewer shows through and opening it costs no backdrop pass. Closes on Back (before
 * the viewer itself, enabled for the full [modalActive] lifetime), a tap on the scrim, the close
 * button or a downward drag on its title row. [progress] (0 → 1) drives the scrim alpha and the
 * sheet's slide.
 */
@Composable
private fun ViewerDetailsDrawer(
    capture: WifiCameraCapture,
    metadata: StateFlow<PhotoMetadataState>,
    image: ImageBitmap?,
    open: Boolean,
    modalActive: Boolean,
    progress: () -> Float,
    onClose: () -> Unit,
) {
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = modalActive,
        onBackCompleted = onClose,
    )
    val closeLabel = stringResource(Res.string.b1_details_close)
    val title = stringResource(Res.string.b1_details_title)
    // The drawer is its own accessibility pane (like CapsuleDialog) and takes focus on entry and re-open.
    val sheetFocus = remember { FocusRequester() }
    LaunchedEffect(open) { if (open) requestFocusGuarded("details drawer") { sheetFocus.requestFocus() } }
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer { alpha = progress() }
                .background(AlphaTheme.colors.scrim)
                .pointerInput(onClose) { detectTapGestures { onClose() } }
        )
        Box(
            Modifier.align(Alignment.BottomCenter)
                .widthIn(max = PortraitStripMaxWidth).fillMaxWidth()
                .maxHeightFraction(DRAWER_MAX_HEIGHT_FRACTION)
                .graphicsLayer { translationY = (1f - progress()) * size.height }
                .clip(DrawerShape)
                .background(AlphaTheme.colors.viewerSheet)
                // Taps on the sheet's plain areas must not fall through to the scrim (which closes).
                .pointerInput(Unit) { detectTapGestures { } }
                .semantics {
                    isTraversalGroup = true
                    paneTitle = title
                    // The standard way out for accessibility services (the close button's action);
                    // only while open, so a sheet on its way out offers nothing to act on.
                    if (open) dismiss(closeLabel) { onClose(); true }
                }
                .focusRequester(sheetFocus)
                .focusable(),
        ) {
            // The sheet is opaque: its controls must not sample (blur) the photo behind it.
            CompositionLocalProvider(LocalGlassBackdrop provides null) {
                Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))) {
                    Row(
                        Modifier.fillMaxWidth().detailsDragDownToClose(onClose)
                            .padding(start = 20.dp, end = 12.dp, top = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            title, color = AlphaTheme.colors.onPhoto, style = AlphaType.Heading,
                            modifier = Modifier.weight(1f),
                        )
                        GlassIconButton(
                            painterResource(Res.drawable.close_24px),
                            contentDescription = closeLabel,
                            onClick = onClose,
                            container = GlassLevel.Viewer,
                        )
                    }
                    val detailsScroll = rememberScrollState()
                    Column(
                        Modifier.fillMaxWidth()
                            .verticalScrollbar(detailsScroll.scrollIndicatorState)
                            .verticalScroll(detailsScroll)
                            .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(DetailsSpacing),
                    ) {
                        ViewerDetailsContent(capture, metadata, image)
                    }
                }
            }
        }
    }
}

private const val DRAWER_MAX_HEIGHT_FRACTION = 0.75f

/** Caps the height at [fraction] of the incoming maximum (a cheap layout modifier, no subcomposition). */
private fun Modifier.maxHeightFraction(fraction: Float): Modifier = layout { measurable, constraints ->
    val max = if (constraints.hasBoundedHeight) (constraints.maxHeight * fraction).toInt() else constraints.maxHeight
    val placeable = measurable.measure(constraints.copy(minHeight = minOf(constraints.minHeight, max), maxHeight = max))
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

/** Closes the drawer on a downward, clearly vertical drag ([detailsSwipeCloses]) of its title row. */
private fun Modifier.detailsDragDownToClose(onClose: () -> Unit): Modifier = pointerInput(onClose) {
    val distance = DETAILS_SWIPE_DISTANCE_DP.dp.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed || change.isConsumed) break
            val moved = change.position - down.position
            if (detailsSwipeCloses(moved.x, moved.y, distance)) {
                change.consume()
                onClose()
                break
            }
        }
    }
}

private val DetailsSpacing = 10.dp

/** Row height reserved by a details row and its placeholder, so a value replacing it does not jump. */
private val DetailRowHeight = 24.dp
private val HistogramHeight = 80.dp

/**
 * The details shared by the portrait drawer and the wide side panel, derived here (not in the page)
 * so a metadata result or the histogram recomposes only the details: capture time, resolution,
 * camera, lens, focal length (and the 35 mm equivalent when it differs), aperture / shutter / ISO /
 * exposure bias in a compact two-column grid, then each file's format and size and the RGB
 * histogram of the shown preview. Unknown values are left out; while the extended read is pending
 * the fields it may still fill show placeholders of the same height.
 */
@Composable
private fun ColumnScope.ViewerDetailsContent(
    capture: WifiCameraCapture,
    metadata: StateFlow<PhotoMetadataState>,
    image: ImageBitmap?,
) {
    val metadataState by metadata.collectAsState()
    val details = remember(capture, metadataState) { viewerDetails(capture, metadataState) }
    val pending = viewerPendingExifFields(details)
    val values = details.exif.associate { (field, value) ->
        field to if (field == ViewerExifField.FocalLength && details.focalLength35mm != null) {
            stringResource(Res.string.d1_exif_focal_35mm, value, details.focalLength35mm)
        } else value
    }
    val loading = if (pending.isNotEmpty()) stringResource(Res.string.m7_viewer_metadata_loading) else null
    val firstPending = pending.firstOrNull()
    details.capturedAt?.let { DetailRow(stringResource(Res.string.b1_detail_captured), it) }
    details.resolutionText?.let { DetailRow(stringResource(Res.string.b1_detail_resolution), it) }
    val exifModifiers = key(capture.id, capture.preview.handle) {
        ViewerExifField.entries.associateWith { field ->
            key(field) { Modifier.motionReplacement(values[field]) }
        }
    }
    ViewerExifField.entries.filter { !it.inGrid }.forEach { field ->
        val value = values[field]
        if (value != null || field in pending) {
            DetailRow(
                exifFieldLabel(field), value, exifModifiers.getValue(field),
                placeholderSemantics = Modifier.exifPlaceholderSemantics(loading.takeIf { field == firstPending }),
            )
        }
    }
    val grid = ViewerExifField.entries.filter { it.inGrid && (it in values || it in pending) }
    grid.chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            pair.forEach { field ->
                val value = values[field]
                val cell = Modifier.weight(1f)
                ExifGridCell(
                    exifFieldLabel(field), value, if (value == null) {
                        cell.exifPlaceholderSemantics(loading.takeIf { field == firstPending })
                    } else cell.semantics(mergeDescendants = true) {},
                    exifModifiers.getValue(field),
                )
            }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
    }
    if (details.files.isNotEmpty() || image != null) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
            if (details.files.isNotEmpty()) Column(Modifier.weight(1f)) {
                Text(stringResource(Res.string.b1_detail_files), color = AlphaTheme.colors.onPhotoMuted, style = AlphaType.Caption)
                details.files.forEach { file ->
                    val size = if (file.bytes > 0) " ${formatByteSize(file.bytes)}" else ""
                    Text(file.format + size, color = AlphaTheme.colors.onPhoto, style = AlphaType.Label)
                }
            }
            if (image != null) Box(Modifier.weight(1f).height(HistogramHeight).background(AlphaTheme.colors.onPhoto.copy(alpha = 0.05f))) {
                key(capture.id, capture.preview.handle, image) {
                    val histogram by produceState<List<FloatArray>?>(null) {
                        // A preview can be several megapixels. Sample it off the main thread.
                        value = withContext(Dispatchers.Default) { image.rgbHistogram() }
                    }
                    histogram?.let {
                        val progress = rememberEnterProgress(settled = true)
                        HistogramGraph(it, Modifier.fillMaxSize().graphicsLayer { alpha = progress.value })
                    }
                }
            }
        }
    }
}

@Composable
private fun exifFieldLabel(field: ViewerExifField): String = stringResource(
    when (field) {
        ViewerExifField.Aperture -> Res.string.b1_exif_aperture
        ViewerExifField.Shutter -> Res.string.b1_exif_shutter
        ViewerExifField.Iso -> Res.string.b1_exif_iso
        ViewerExifField.ExposureBias -> Res.string.b1_exif_bias
        ViewerExifField.FocalLength -> Res.string.b1_exif_focal
        ViewerExifField.Lens -> Res.string.m7_viewer_lens
        ViewerExifField.Camera -> Res.string.b1_exif_camera
    }
)

/** The label and value share one row, with the same minimum height while the value is pending. */
@Composable
private fun DetailRow(
    label: String,
    value: String?,
    valueModifier: Modifier = Modifier,
    placeholderSemantics: Modifier = Modifier,
) {
    val semantics = if (value == null) placeholderSemantics else Modifier.semantics(mergeDescendants = true) {}
    Row(
        Modifier.fillMaxWidth().heightIn(min = DetailRowHeight).then(semantics),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, color = AlphaTheme.colors.onPhotoMuted, style = AlphaType.Caption)
        Spacer(Modifier.weight(1f))
        if (value == null) PlaceholderBar(Modifier.width(96.dp))
        else Text(
            value, color = AlphaTheme.colors.onPhoto, style = AlphaType.Label,
            modifier = valueModifier, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * One cell of the exposure grid: label above, value (or its placeholder, same height) below. The
 * row height is a minimum, not a fixed one: a label or value that wraps at large text grows the
 * cell instead of being cut.
 */
@Composable
private fun ExifGridCell(label: String, value: String?, modifier: Modifier, valueModifier: Modifier) {
    Column(modifier) {
        Text(label, color = AlphaTheme.colors.onPhotoMuted, style = AlphaType.Caption)
        Box(Modifier.fillMaxWidth().heightIn(min = DetailRowHeight), contentAlignment = Alignment.CenterStart) {
            if (value != null) Text(
                value, color = AlphaTheme.colors.onPhoto, style = AlphaType.Label,
                modifier = valueModifier,
            )
            else PlaceholderBar(Modifier.fillMaxWidth(0.6f))
        }
    }
}

private fun Modifier.exifPlaceholderSemantics(loading: String?): Modifier = clearAndSetSemantics {
    if (loading == null) hideFromAccessibility()
    else {
        contentDescription = loading
        liveRegion = LiveRegionMode.Polite
    }
}

@Composable
private fun PlaceholderBar(modifier: Modifier) {
    Box(
        modifier.height(10.dp).clip(RoundedCornerShape(5.dp))
            .background(AlphaTheme.colors.onPhoto.copy(alpha = 0.14f))
    )
}

@Composable
private fun HistogramGraph(channels: List<FloatArray>, modifier: Modifier) {
    val label = stringResource(Res.string.m7_viewer_histogram)
    val colors = listOf(HistogramRed, HistogramGreen, HistogramBlue)
    Canvas(modifier.semantics { contentDescription = label }) {
        channels.forEachIndexed { channel, bins ->
            if (bins.isNotEmpty()) {
                val barWidth = size.width / bins.size
                bins.forEachIndexed { index, value ->
                    val h = value.coerceIn(0f, 1f) * size.height
                    if (h > 0f) drawRect(colors[channel].copy(alpha = 0.45f), Offset(index * barWidth, size.height - h), Size(barWidth, h))
                }
            }
        }
    }
}

/** Right-hand panel of the B / C layouts: the details on top, download and check box below. */
@Composable
private fun ViewerDetailsPanel(parts: ViewerParts, modifier: Modifier) {
    GlassSurface(
        modifier = modifier, level = GlassLevel.Viewer, shape = AlphaShapes.card,
        contentPadding = PaddingValues(16.dp),
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val detailsScroll = rememberScrollState()
            Column(
                Modifier.weight(1f).fillMaxWidth()
                    .verticalScrollbar(detailsScroll.scrollIndicatorState)
                    .verticalScroll(detailsScroll)
                    .padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(DetailsSpacing),
            ) {
                parts.capture?.let { ViewerDetailsContent(it, parts.metadata, parts.image) }
            }
            // The panel keeps its own transfer notice; it floats above this row (v0.15.0).
            ViewerActionRow(
                parts, Modifier.fillMaxWidth(), spacing = 8.dp, balanced = false,
                snackbar = rememberViewerTransferNotice(parts.transfer),
            )
        }
    }
}

/**
 * The bottom action row of the viewer: [ViewerDownloadControlSlot] and the check box. Its height is
 * fixed ([viewerActionSlotHeight]) and independent of the download phase, so starting / finishing /
 * failing a download never moves the photo or the filmstrip above it. [balanced] (portrait) puts a
 * 48 dp spacer at the start to mirror the check box and keep the download control centred. With
 * [snackbar] the row also anchors a transfer's result, shown just above its top edge.
 */
@Composable
private fun ViewerActionRow(
    parts: ViewerParts,
    modifier: Modifier,
    spacing: Dp = 0.dp,
    balanced: Boolean = true,
    snackbar: GlassSnackbarHostState? = null,
) {
    val measurer = rememberTextMeasurer()
    val rowTop = remember { WindowTopEdge() }
    val savedLabel = stringResource(Res.string.wifi_remote_download_saved)
    val rawLabel = stringResource(Res.string.viewer_also_download_raw)
    val density = LocalDensity.current
    val savedWidth = with(density) { measurer.measure(savedLabel, AlphaType.Tag).size.width.toDp() }
    val rawWidth = with(density) { measurer.measure(rawLabel, AlphaType.Label).size.width.toDp() }
    val labelLineHeight = with(density) { AlphaType.Label.lineHeight.toDp() }
    val tagLineHeight = with(density) { AlphaType.Tag.lineHeight.toDp() }
    val horizontalWidth = maxOf(17.dp, savedWidth + 10.dp) + 8.dp +
        maxOf(AlphaDimens.minTouchTarget, rawWidth + CapsuleSize.Regular.horizontalPadding * 2)
    BoxWithConstraints(modifier) {
        val sideWidth = AlphaDimens.minTouchTarget
        val inlineWidth = maxWidth - sideWidth * (if (balanced) 2 else 1) - spacing
        val stackSaved = inlineWidth < horizontalWidth
        val height = if (stackSaved) {
            viewerActionSlotHeight(labelLineHeight * 2) + maxOf(17.dp, tagLineHeight + 3.dp) + 4.dp
        } else {
            viewerActionSlotHeight(labelLineHeight)
        }
        Row(
            Modifier.fillMaxWidth().height(height).windowTopEdge(rowTop).testTag(VIEWER_ACTION_ROW_TAG),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing),
        ) {
            if (balanced && !stackSaved) Spacer(Modifier.size(sideWidth))
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                ViewerDownloadControlSlot(parts, Modifier.fillMaxSize(), stackSaved, viewerActionSlotHeight(labelLineHeight))
            }
            ViewerSelectionToggle(parts)
        }
        if (snackbar != null) GlassSnackbarHost(snackbar, above = rowTop, gap = 8.dp)
    }
}

/**
 * Transfer results of the viewer: announced once when they happen while the viewer is up (never
 * for a state the viewer was opened with), cleared as soon as a new transfer starts.
 */
@Composable
private fun rememberViewerTransferNotice(transfer: WifiImageTransferState): GlassSnackbarHostState {
    val snackbar = remember { GlassSnackbarHostState() }
    val notice = viewerTransferNotice(transfer)
    var seenStatus by remember { mutableStateOf(transfer.status) }
    LaunchedEffect(transfer.status, transfer.failureReason) {
        val action = viewerNoticeAction(seenStatus, transfer.status)
        seenStatus = transfer.status
        when (action) {
            ViewerNoticeAction.Clear -> snackbar.clear()
            ViewerNoticeAction.Show -> notice?.let {
                snackbar.clear()
                snackbar.show(
                    it,
                    duration = if (transfer.status == WifiImageTransferStatus.Cancelled) {
                        GlassSnackbarDuration.Short
                    } else GlassSnackbarDuration.Long,
                )
            }
            ViewerNoticeAction.None -> Unit
        }
    }
    return snackbar
}

/**
 * Swaps the download controls in place. The slot reserves room for a stacked Saved tag and RAW
 * action when the width is limited ([stackSaved]). Long explanations are exposed as accessibility
 * state.
 */
@Composable
private fun ViewerDownloadControlSlot(
    parts: ViewerParts,
    modifier: Modifier,
    stackSaved: Boolean = false,
    singleControlHeight: Dp = AlphaDimens.minTouchTarget,
) {
    val download = parts.download ?: return
    val transfer = parts.transfer
    // "Ask each time": the button opens the in-page format chooser; the pick is used for this download only.
    var asking by remember(parts.capture?.id) { mutableStateOf(false) }
    if (asking && download.asks) {
        val options = singleChooserOptions(download.choices)
        WifiFormatChooserDialog(
            options = options,
            onConfirm = { policy ->
                asking = false
                download.choices.firstOrNull { it.policy == policy }?.let { parts.onDownload(it.plan.downloads) }
            },
            onDismiss = { asking = false },
        )
    } else if (asking) {
        SideEffect { asking = false }
    }
    Box(
        modifier.testTag(VIEWER_DOWNLOAD_SLOT_TAG).viewerDownloadCrossfade(download.phase),
        contentAlignment = Alignment.Center,
    ) {
        key(download.phase) {
            ViewerDownloadControl(download, transfer, parts, stackSaved, singleControlHeight, onAsk = { asking = true })
        }
    }
}

private class ViewerDownloadDrawing {
    var current: GraphicsLayer? = null
}

/** Keep only a drawing of the outgoing phase. Its actions and semantics leave with its composition. */
@Composable
private fun Modifier.viewerDownloadCrossfade(phase: ViewerDownloadPhase): Modifier {
    if (!LocalMotionPolicy.current.animate) return this
    val progress = rememberReplacementProgress(phase)
    val drawing = remember { ViewerDownloadDrawing() }
    val first = rememberGraphicsLayer()
    val second = rememberGraphicsLayer()
    val outgoing = remember(phase) { drawing.current }
    val incoming = if (outgoing === first) second else first
    SideEffect { drawing.current = incoming }
    return drawWithContent {
        incoming.record { this@drawWithContent.drawContent() }
        val fraction = progress?.value ?: 1f
        // End-anchored: the dock's compact controls sit at its end. A control that no longer
        // fits the slot (the wide progress capsule) leaves at once instead of being squeezed.
        val fits = outgoing != null && outgoing.size.width <= size.width &&
            outgoing.size.height <= size.height
        if (outgoing != null && fits && fraction < 1f) {
            outgoing.alpha = 1f - fraction
            outgoing.translationX = size.width - outgoing.size.width.toFloat()
            outgoing.translationY = (size.height - outgoing.size.height) / 2f
            drawLayer(outgoing)
            incoming.alpha = fraction
        } else {
            if (outgoing != null) {
                outgoing.translationX = 0f
                outgoing.translationY = 0f
                if (outgoing.size != IntSize.Zero) outgoing.record(size = IntSize.Zero) {}
            }
            incoming.alpha = 1f
        }
        drawLayer(incoming)
    }
}

@Composable
private fun ViewerDownloadControl(
    download: ViewerDownloadState,
    transfer: WifiImageTransferState,
    parts: ViewerParts,
    stackSaved: Boolean,
    singleControlHeight: Dp,
    onAsk: () -> Unit,
) {
    // Only Saved + RAW fills the taller stacked slot. A lone control keeps its regular capsule
    // height and is centred, rather than stretching when the slot grows for large text.
    val fill = if (stackSaved) Modifier.height(singleControlHeight) else Modifier.fillMaxHeight()
    val reason = when (download.phase) {
        ViewerDownloadPhase.NoJpeg -> stringResource(Res.string.wifi_remote_photo_no_jpg)
        ViewerDownloadPhase.NoRaw -> stringResource(Res.string.r_viewer_no_raw)
        ViewerDownloadPhase.OtherTransfer -> stringResource(Res.string.m7_viewer_other_transfer)
        ViewerDownloadPhase.TooLarge -> stringResource(Res.string.wifi_remote_download_too_large)
        else -> null
    }
    val described = reason?.let { fill.semantics { stateDescription = it } } ?: fill
    when (download.phase) {
        ViewerDownloadPhase.Downloading -> DownloadProgressCapsule(transfer, parts.onCancel, fill)
        // The Viewer-glass variant keeps controls readable on both the photo and the wide panel.
        // Saved is a state, not an action: a tag (icon + text) centred in the slot, like the one
        // above the RAW action.
        ViewerDownloadPhase.Saved -> if (download.alsoDownloadRaw.isNotEmpty()) {
            ViewerSavedWithRaw(stackSaved) { parts.onDownload(download.alsoDownloadRaw) }
        } else {
            Box(fill, contentAlignment = Alignment.Center) {
                InfoTag(
                    stringResource(Res.string.wifi_remote_download_saved),
                    style = InfoTagStyle.OnPhoto,
                    contentColor = AlphaTheme.colors.onPhotoSecondary,
                    icon = painterResource(Res.drawable.check_24px),
                )
            }
        }
        // The info strip already says "Only RAW" in the warning colour; the full reason is the
        // button's state for TalkBack.
        ViewerDownloadPhase.NoJpeg, ViewerDownloadPhase.NoRaw -> CapsuleButton(
            text = stringResource(Res.string.m7_viewer_download_format, download.manualFormat.orEmpty()),
            onClick = { parts.onDownload(download.downloads) },
            modifier = described,
            role = CapsuleRole.Secondary,
            icon = painterResource(Res.drawable.download_24px),
            enabled = download.enabled,
            glass = true, glassLevel = GlassLevel.Viewer,
        )
        // Busy with another transfer: disabled, with the reason as the label itself (the full
        // sentence is the state).
        ViewerDownloadPhase.OtherTransfer -> CapsuleButton(
            text = stringResource(Res.string.m7_viewer_download_busy),
            onClick = {},
            modifier = described,
            role = CapsuleRole.GlassPrimary,
            enabled = false,
            glassLevel = GlassLevel.Viewer,
        )
        // Over the size limit: nothing can be tapped here, so the limit is said as a readable
        // line in the same slot height rather than as a button that cannot be pressed. The full
        // sentence is the accessibility state.
        ViewerDownloadPhase.TooLarge -> Box(described, contentAlignment = Alignment.Center) {
            Text(
                stringResource(Res.string.review_photo_limit),
                style = AlphaType.Caption,
                color = AlphaTheme.colors.onPhotoSecondary,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        else -> CapsuleButton(
            text = stringResource(Res.string.wifi_remote_download),
            onClick = { if (download.asks) onAsk() else parts.onDownload(download.downloads) },
            modifier = fill,
            // Frosted Viewer glass tinted with the accent (not an opaque light-blue fill).
            role = CapsuleRole.GlassPrimary,
            icon = painterResource(Res.drawable.download_24px),
            enabled = download.enabled,
            glassLevel = GlassLevel.Viewer,
        )
    }
}

@Composable
private fun ViewerSavedWithRaw(stacked: Boolean, onDownloadRaw: () -> Unit) {
    val saved: @Composable () -> Unit = {
        InfoTag(
            stringResource(Res.string.wifi_remote_download_saved),
            style = InfoTagStyle.OnPhoto,
            contentColor = AlphaTheme.colors.onPhotoMuted,
        )
    }
    val download: @Composable (Modifier) -> Unit = { modifier ->
        CapsuleButton(
            text = stringResource(Res.string.viewer_also_download_raw),
            onClick = onDownloadRaw,
            modifier = modifier,
            role = CapsuleRole.Secondary,
            maxLines = if (stacked) 2 else 1,
            glass = true,
            glassLevel = GlassLevel.Viewer,
        )
    }
    if (stacked) {
        Column(
            Modifier.fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            saved()
            download(Modifier.weight(1f))
        }
    } else {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            saved()
            download(Modifier.fillMaxHeight().weight(1f, fill = false))
        }
    }
}

/** Message of a finished transfer worth telling (a save shows as the greyed "Saved" button instead). */
@Composable
private fun viewerTransferNotice(transfer: WifiImageTransferState): String? = when (transfer.status) {
    WifiImageTransferStatus.Failed -> stringResource(
        if (transfer.skippableFileFailure) Res.string.wifi_remote_transfer_file_format_rejected
        else when (transfer.failureReason) {
            WifiTransferFailureReason.CatalogChanged -> Res.string.wifi_remote_transfer_failed_catalog_changed
            WifiTransferFailureReason.Timeout -> Res.string.wifi_remote_transfer_failed_timeout
            WifiTransferFailureReason.Storage -> Res.string.wifi_remote_transfer_failed_storage
            WifiTransferFailureReason.Protocol -> Res.string.wifi_remote_transfer_failed_protocol
            null, WifiTransferFailureReason.Unknown -> Res.string.wifi_remote_transfer_failed
        }
    )
    WifiImageTransferStatus.ConversionFailed -> conversionFailureText(transfer)
    WifiImageTransferStatus.Cancelled -> stringResource(Res.string.wifi_remote_transfer_cancelled)
    WifiImageTransferStatus.PermissionDenied -> stringResource(Res.string.wifi_remote_storage_permission)
    else -> null
}

/**
 * Glass progress capsule, the same height as the button it replaces: ring + "Downloading 43%" and,
 * when there is room on the line, the bytes (and files of a two-file capture) + a ✕ that cancels.
 */
@Composable
private fun DownloadProgressCapsule(transfer: WifiImageTransferState, onCancel: () -> Unit, modifier: Modifier) {
    val fraction = viewerTransferFraction(transfer)
    GlassSurface(
        modifier = modifier, level = GlassLevel.Viewer, shape = AlphaShapes.capsule,
        opticalRole = GlassOpticalRole.ViewerChrome,
        contentPadding = PaddingValues(start = 14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            Modifier.fillMaxHeight(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Determinate while bytes arrive, indeterminate while converting / without a size.
            GlassProgressCircle(
                progress = fraction?.takeIf { transfer.status == WifiImageTransferStatus.Downloading },
                onPhoto = true,
                strokeWidth = 3.dp,
            )
            val title = if (transfer.status == WifiImageTransferStatus.Converting) {
                stringResource(Res.string.wifi_remote_converting_jpeg)
            } else if (fraction == null) {
                stringResource(Res.string.m7_viewer_downloading_unknown)
            } else {
                stringResource(Res.string.m7_viewer_downloading, "${(fraction * 100).toInt()}%")
            }
            val bytes = if (transfer.totalBytes > 0) {
                formatByteSize(transfer.bytesReceived) + " / " + formatByteSize(transfer.totalBytes)
            } else null
            val files = if (transfer.totalFiles > 1) {
                stringResource(Res.string.wifi_remote_batch_progress, transfer.completedFiles, transfer.totalFiles)
            } else null
            ProgressLine(
                title = title,
                detail = listOfNotNull(bytes, files).takeIf { it.isNotEmpty() }?.joinToString(" · "),
                modifier = Modifier.weight(1f, fill = false),
            )
            GlassIconButton(
                icon = painterResource(Res.drawable.close_24px),
                contentDescription = stringResource(Res.string.wifi_remote_transfer_cancel),
                onClick = onCancel,
                tint = AlphaTheme.colors.onPhoto,
            )
        }
    }
}

/**
 * One line: [title] (Label, ellipsized only if it alone is too wide) then [detail] (Caption) on the
 * same baseline — the detail is dropped whole rather than cut when the line has no room for it.
 */
@Composable
private fun ProgressLine(title: String, detail: String?, modifier: Modifier) {
    Layout(
        content = {
            Text(
                title, color = AlphaTheme.colors.onPhoto, style = AlphaType.Label,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (detail != null) {
                Text(detail, color = AlphaTheme.colors.onPhotoMuted, style = AlphaType.Caption, maxLines = 1)
            }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val gap = 8.dp.roundToPx()
        val head = measurables[0].measure(loose)
        val room = if (constraints.hasBoundedWidth) constraints.maxWidth - head.width - gap else Int.MAX_VALUE
        val tail = measurables.getOrNull(1)
            ?.takeIf { room > 0 && it.maxIntrinsicWidth(Constraints.Infinity) <= room }
            ?.measure(loose.copy(maxWidth = room.coerceAtLeast(0)))
        val headBase = head[FirstBaseline].takeIf { it != AlignmentLine.Unspecified } ?: head.height
        val tailBase = tail?.let { t -> t[FirstBaseline].takeIf { it != AlignmentLine.Unspecified } ?: t.height } ?: 0
        val ascent = maxOf(headBase, tailBase)
        val height = maxOf(ascent - headBase + head.height, tail?.let { ascent - tailBase + it.height } ?: 0)
        val width = head.width + (tail?.let { gap + it.width } ?: 0)
        layout(width, height) {
            head.place(0, ascent - headBase)
            tail?.place(head.width + gap, ascent - tailBase)
        }
    }
}

/** Square check box (the grid's), always shown; shares the grid's selection set. */
@Composable
private fun ViewerSelectionToggle(parts: ViewerParts) {
    val label = stringResource(
        if (parts.selected) Res.string.wifi_remote_viewer_deselect else Res.string.wifi_remote_viewer_select
    )
    Box(
        Modifier.size(48.dp).clip(RoundedCornerShape(8.dp))
            .toggleable(
                value = parts.selected, enabled = parts.selectEnabled, role = Role.Checkbox,
                onValueChange = parts.onToggleSelected,
            )
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        // Visual only: the 48 dp cell above owns the toggle and its semantics.
        GlassCheckbox(parts.selected, onCheckedChange = null, enabled = parts.selectEnabled, onPhoto = true)
    }
}

/** Small translucent thumbnails of the whole day; the current one framed, a tap jumps to it. */
@Composable
internal fun ViewerFilmstrip(
    captures: List<WifiCameraCapture>,
    thumbnails: Map<Long, ImageBitmap>,
    current: Int,
    enabled: Boolean,
    state: LazyListState,
    onSelect: (Int) -> Unit,
    modifier: Modifier,
    highlighted: Int = current,
) {
    viewerCompositionProbe("filmstrip")
    val settled = rememberCompositionSettled()
    if (captures.size < 2) return
    MotionEnter(settled, modifier.height(FilmstripTouchTarget), shiftY = 0.dp) {
        Box(Modifier.fillMaxSize().alpha(if (enabled) 1f else 0.5f).clipToBounds()) {
            LazyRow(
                state = state,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = FilmstripPadding),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                itemsIndexed(captures, key = { _, capture -> capture.id }) { index, capture ->
                    val isCurrent = index == current
                    val label = stringResource(Res.string.m7_viewer_filmstrip_item, index + 1, captures.size)
                    Box(
                        Modifier.size(FilmstripTouchTarget)
                            .clickable(enabled = enabled && !isCurrent, role = Role.Button) { onSelect(index) }
                            .semantics {
                                contentDescription = label
                                selected = isCurrent
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(FilmstripCell).clip(FilmstripShape)
                                .background(AlphaTheme.colors.thumbnailFrame)
                                .then(
                                    if (isCurrent) Modifier.border(
                                        2.dp, AlphaTheme.colors.thumbnailBadgeStroke, FilmstripShape,
                                    ) else Modifier
                                )
                        ) {
                            thumbnails[capture.thumbnail.handle]?.let {
                                // Fitted whole like the grid tiles: the strip never crops a photo.
                                FittedThumbnail(it, Modifier.fillMaxSize().alpha(if (isCurrent) 1f else 0.62f))
                            }
                        }
                    }
                }
            }
            FilmstripHighlight(
                highlighted.coerceIn(captures.indices), state,
                Modifier.align(Alignment.CenterStart),
            )
        }
    }
}

private val FilmstripPadding = 12.dp
private val FilmstripHighlightSize = 44.dp

@Composable
private fun FilmstripHighlight(index: Int, state: LazyListState, modifier: Modifier) {
    val position = rememberMotionFloat(index.toFloat(), Pace.Medium, "filmHighlight")
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
    Box(
        modifier.size(FilmstripHighlightSize)
            .graphicsLayer {
                val inset = (FilmstripTouchTarget - FilmstripHighlightSize) / 2
                val current = position.value
                val distance = (FilmstripPadding + inset).roundToPx() +
                    (current - state.firstVisibleItemIndex) * FilmstripTouchTarget.roundToPx() -
                    state.firstVisibleItemScrollOffset
                translationX = direction * distance
                alpha = if (current == index.toFloat()) 0f else 1f
            }
            .border(1.dp, AlphaTheme.colors.thumbnailBadgeStroke.copy(alpha = 0.6f), FilmstripShape),
    )
}

private val focusLog = logging("WifiPhotoViewer")

/**
 * Moves focus for accessibility (drawer entry / return to the strip). Compose throws
 * [IllegalStateException] when the target is not attached yet or already left the composition —
 * the only failure that is expected here (logged, the user just keeps the current focus). Anything
 * else is a real bug and propagates instead of being swallowed; cancellation is always rethrown.
 * Returns whether focus was requested.
 */
internal fun requestFocusGuarded(what: String, request: () -> Unit): Boolean =
    try {
        request()
        true
    } catch (cancelled: CancellationException) {
        throw cancelled // on the JVM a CancellationException *is* an IllegalStateException
    } catch (failure: IllegalStateException) {
        focusLog.w { "focus request ($what) skipped: ${failure::class.simpleName}: ${failure.message}" }
        false
    }

/**
 * Test hook: called with a slot name ("viewer" = the page scope, "layout", "pager", "page", "filmstrip") each time that slot composes, so
 * a JVM Compose test can count recompositions of the real viewer. Null (and free) in the app.
 */
internal val LocalViewerCompositionProbe = staticCompositionLocalOf<((String) -> Unit)?> { null }

// Non-restartable, hence never skipped: it runs whenever the calling scope (re)composes.
@Composable
@NonRestartableComposable
private fun viewerCompositionProbe(slot: String) {
    val probe = LocalViewerCompositionProbe.current ?: return
    SideEffect { probe(slot) }
}
