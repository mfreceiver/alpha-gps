package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.key
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.wifi_remote_viewer_deselect
import cameragps.sharednew.generated.resources.wifi_remote_viewer_select
import cameragps.sharednew.generated.resources.wifi_remote_batch_progress
import cameragps.sharednew.generated.resources.check_24px
import cameragps.sharednew.generated.resources.close_24px
import cameragps.sharednew.generated.resources.dismiss_button
import cameragps.sharednew.generated.resources.download_24px
import cameragps.sharednew.generated.resources.wifi_remote_batch_download_jpg
import cameragps.sharednew.generated.resources.wifi_remote_batch_download_raw
import cameragps.sharednew.generated.resources.wifi_remote_batch_download_none
import cameragps.sharednew.generated.resources.wifi_remote_batch_download_size
import cameragps.sharednew.generated.resources.search_24px
import cameragps.sharednew.generated.resources.m2_warning_24px
import cameragps.sharednew.generated.resources.mw_dates_reload
import cameragps.sharednew.generated.resources.b1_tile_size
import cameragps.sharednew.generated.resources.b1_tile_size_not_downloaded
import cameragps.sharednew.generated.resources.wifi_remote_browser_all_saved
import cameragps.sharednew.generated.resources.wifi_remote_browser_show_all
import cameragps.sharednew.generated.resources.wifi_remote_browser_empty
import cameragps.sharednew.generated.resources.wifi_remote_browser_failed
import cameragps.sharednew.generated.resources.wifi_remote_batch_skip_hint
import cameragps.sharednew.generated.resources.wifi_remote_batch_summary
import cameragps.sharednew.generated.resources.wifi_remote_batch_summary_no_skip
import cameragps.sharednew.generated.resources.wifi_remote_selection_named_photo
import cameragps.sharednew.generated.resources.wifi_remote_preview_named_photo
import cameragps.sharednew.generated.resources.wifi_remote_skip_no_jpg
import cameragps.sharednew.generated.resources.r_batch_download_ask
import cameragps.sharednew.generated.resources.r_skip_no_raw
import cameragps.sharednew.generated.resources.r_tile_size_not_downloaded_raw
import cameragps.sharednew.generated.resources.wifi_remote_skip_saved
import cameragps.sharednew.generated.resources.wifi_remote_skip_too_large
import cameragps.sharednew.generated.resources.d1_tile_too_large
import cameragps.sharednew.generated.resources.d1_tile_limit_short
import cameragps.sharednew.generated.resources.d1_tile_saved
import cameragps.sharednew.generated.resources.wifi_remote_conversion_failed
import cameragps.sharednew.generated.resources.wifi_remote_converting_jpeg
import cameragps.sharednew.generated.resources.wifi_remote_preview_unavailable
import cameragps.sharednew.generated.resources.wifi_remote_storage_permission
import cameragps.sharednew.generated.resources.wifi_remote_transfer_cancel
import cameragps.sharednew.generated.resources.wifi_remote_transfer_cancelled
import cameragps.sharednew.generated.resources.wifi_remote_transfer_failed
import cameragps.sharednew.generated.resources.wifi_remote_transfer_failed_catalog_changed
import cameragps.sharednew.generated.resources.wifi_remote_transfer_failed_protocol
import cameragps.sharednew.generated.resources.wifi_remote_transfer_failed_redownload_copy
import cameragps.sharednew.generated.resources.wifi_remote_transfer_failed_storage
import cameragps.sharednew.generated.resources.wifi_remote_transfer_failed_timeout
import cameragps.sharednew.generated.resources.wifi_remote_transfer_progress
import cameragps.sharednew.generated.resources.wifi_remote_transfer_saved
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferState
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiPhotoDownload
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.remote.wifi.WifiTransferFailureReason
import com.sasch.cameragps.sharednew.remote.wifi.WifiDownloadFormatSetting
import com.sasch.cameragps.sharednew.remote.wifi.WifiFormatPolicy
import com.sasch.cameragps.sharednew.remote.wifi.policy
import com.sasch.cameragps.sharednew.remote.wifi.WifiSkipReason
import com.sasch.cameragps.sharednew.remote.wifi.formatBadge
import com.sasch.cameragps.sharednew.remote.wifi.captureDownloadSize
import com.sasch.cameragps.sharednew.remote.wifi.isMissingFormat
import com.sasch.cameragps.sharednew.remote.wifi.formatByteSize
import com.sasch.cameragps.sharednew.remote.wifi.shouldShowBatchSummary
import com.sasch.cameragps.sharednew.remote.wifi.thumbnailWindow
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraCapture
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleButton
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.components.glass.GlassCheckbox
import com.sasch.cameragps.sharednew.ui.components.glass.GlassTileAction
import com.sasch.cameragps.sharednew.ui.components.glass.GlassProgressCircle
import com.sasch.cameragps.sharednew.ui.components.glass.GlassProgressLinear
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleSize
import com.sasch.cameragps.sharednew.ui.components.glass.GlassFloatingBar
import com.sasch.cameragps.sharednew.ui.components.glass.GlassIconButton
import com.sasch.cameragps.sharednew.ui.components.glass.rememberGlassSnackbarHostState
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHost
import com.sasch.cameragps.sharednew.ui.components.glass.InfoTag
import com.sasch.cameragps.sharednew.ui.components.glass.InfoTagStyle
import com.sasch.cameragps.sharednew.ui.theme.AlphaShapes
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import cameragps.sharednew.generated.resources.wifi_remote_back_busy
import cameragps.sharednew.generated.resources.wifi_remote_batch_retry_failed
import kotlinx.coroutines.flow.distinctUntilChanged
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun WifiPhotoBrowser(
    state: WifiRemoteState, viewModel: WifiRemoteViewModel,
    onDownload: (List<WifiPhotoDownload>) -> Unit,
    downloadFormat: WifiDownloadFormatSetting = WifiDownloadFormatSetting.Default,
    gridOptions: WifiGridOptions = WifiGridOptions(),
    onGridOptionsChange: (WifiGridOptions) -> Unit,
) {
    val controller = viewModel.controller
    val identifier = viewModel.identifier
    val browser = state.photoBrowser
    // Null = "ask each time": the batch asks for JPG / RAW / JPG+RAW when the button is tapped.
    val policy = downloadFormat.policy
    val thumbnails by controller.thumbnails.collectAsState()
    val coverThumbnails by controller.dateCoverThumbnails.collectAsState()
    val thumbnailsLoading by controller.thumbnailsLoading.collectAsState()
    val pageIndex = viewModel.captureIndex(browser)
    val savedFilter = browser.savedDownloads.takeIf { gridOptions.onlyUnsaved }
    val visibleIndex = remember(pageIndex, savedFilter) {
        if (savedFilter == null) pageIndex else CaptureIndex(
            pageIndex.page, pageIndex.photos, filterGridCaptures(pageIndex.captures, true, savedFilter), savedFilter,
        )
    }
    val captures = visibleIndex.captures
    LaunchedEffect(gridOptions.onlyUnsaved, browser.savedDownloads) {
        if (gridOptions.onlyUnsaved) {
            viewModel.pruneHiddenSelection(onlyUnsaved = true, saved = browser.savedDownloads)
        }
    }
    val transfer = state.imageTransfer
    val busy = browser.loading || transfer.busy
    val selection = viewModel.selectedPhotos
    val selectedIds = selection.keys
    val selecting = selectedIds.isNotEmpty()
    val gridSize = gridOptions.gridSize
    val gridState = rememberLazyGridState()
    val dateGridState = key(identifier, browser.browserGeneration) { rememberLazyGridState() }
    // A different day (or the legacy flat list) starts at the top; returning from the viewer keeps
    // the scroll position because the day key does not change.
    var gridDay by rememberSaveable { mutableStateOf(browser.dateKey) }
    LaunchedEffect(browser.dateKey) {
        if (gridDay != browser.dateKey) {
            gridState.scrollToItem(0)
            gridDay = browser.dateKey
        }
    }
    val dateKey = browser.dateKey
    val datesScreen = dateKey == null
    val showGrid = !datesScreen && !browser.failed && captures.isNotEmpty()
    // Long-press-and-drag range selection. The pointer handler is keyed on the day, never on the
    // selection, and reads the live day through rememberUpdatedState.
    val latestIndex by rememberUpdatedState(visibleIndex)
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val actionPx = with(density) { TileActionSize.toPx() }
    val drag = remember { RangeDragState() }
    var dragActive by remember { mutableStateOf(false) }
    val gestureEnabled = !busy && showGrid
    fun visibleTiles(): List<TileBounds> = gridState.layoutInfo.visibleItemsInfo
        .map {
            TileBounds(
                it.index, it.offset.x.toFloat(), it.offset.y.toFloat(),
                it.size.width.toFloat(), it.size.height.toFloat()
            )
        }
    // Moves the range end to the tile under the finger (a gap keeps the previous end). False = the
    // gesture is stale and stops writing.
    fun dragUpdate(): Boolean {
        val session = drag.session ?: return false
        val hit = hitTestTile(visibleTiles(), drag.x, drag.y, 0f)
        if (hit != null) drag.end = hit.captureIndex
        return viewModel.updateRangeSelection(session, drag.end, latestIndex)
    }
    // Resting at the top/bottom edge scrolls the day slowly; a range never crosses into another day.
    LaunchedEffect(dragActive) {
        if (!dragActive) return@LaunchedEffect
        val edge = with(density) { 56.dp.toPx() }
        val maxStep = with(density) { 8.dp.toPx() }
        var previousFrame = withFrameNanos { it }
        while (true) {
            val frame = withFrameNanos { it }
            val scale = ((frame - previousFrame) / 16_666_667f).coerceIn(0f, 2f)
            previousFrame = frame
            val session = drag.session ?: break
            if (!viewModel.updateRangeSelection(session, drag.end, latestIndex)) break
            val step = autoScrollStep(drag.y, gridState.layoutInfo.viewportSize.height.toFloat(), edge, maxStep) * scale
            if (step != 0f && gridState.scrollBy(step) != 0f && !dragUpdate()) break
        }
    }
    val actionsEnabled = !busy && !dragActive
    // A day loads only what the viewport shows: the visible captures plus two rows of margin.
    // Scrolling replaces the demand, so requests for tiles
    // that scrolled away are dropped before they reach the camera. The report is tied to the
    // page revision, so a layout of an earlier day can never steer the loader of the current one.
    LaunchedEffect(gridState, browser.pageRevision, captures, datesScreen, showGrid) {
        if (datesScreen) return@LaunchedEffect
        snapshotFlow {
            val items = if (showGrid) gridState.layoutInfo.visibleItemsInfo else emptyList()
            val firstRow = items.minOfOrNull { it.offset.y }
            items.map { it.index } to items.count { it.offset.y == firstRow }
        }.distinctUntilChanged().collect { (visible, columns) ->
            val window = thumbnailWindow(visible, columns, captures.size)
            controller.requestThumbnails(
                identifier, browser.pageRevision,
                window.visible.map { captures[it].id }, window.margin.map { captures[it].id }
            )
        }
    }
    // The batch covers the whole cross-day selection snapshot under the settings' download format:
    // JPG-only fetches the JPGs, RAW-only the RAWs (captures without one are skipped and counted),
    // JPG+RAW everything. "Ask each time" plans JPG+RAW for the button (is there anything at all?) and
    // lets the chooser plan each format.
    val plan = remember(selection, policy, browser.savedDownloads) {
        viewModel.batchPlan(policy ?: WifiFormatPolicy.Original, state)
    }
    var askingBatchFormat by remember { mutableStateOf(false) }
    val summary = viewModel.batchSummary
    // Completion is latched in the ViewModel (noteBatchCompletion), so a preview round-trip — which
    // clears the transfer result — keeps the finished batch line. A busy/failed/cancelled transfer
    // always shows its own status instead.
    val showSummary = summary != null && shouldShowBatchSummary(viewModel.batchSummarySettled(), transfer)
    val showTransfer = transfer.busy || transfer.status != WifiImageTransferStatus.Idle
    val dismissResult = {
        viewModel.recordBatchSummary(null)
        viewModel.dismissTransferResult()
    }
    val bottomBar = !datesScreen && (selecting || showSummary || showTransfer)
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val snackbar = rememberGlassSnackbarHostState()
    val backBlockedMessage = stringResource(Res.string.wifi_remote_back_busy)
    LaunchedEffect(viewModel.backBlockedNotice, backBlockedMessage) {
        if (viewModel.backBlockedNotice) {
            snackbar.show(backBlockedMessage)
            viewModel.dismissBackBlockedNotice()
        }
    }
    var footerHeightPx by remember { mutableIntStateOf(0) }
    val footerHeight = if (bottomBar) with(density) { footerHeightPx.toDp() } else 0.dp
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // One thin progress line for everything that is loading: the catalog or the thumbnails.
            // An active transfer takes precedence — the thumbnail loader is held during it anyway.
            Box(Modifier.fillMaxWidth().height(4.dp)) {
                if (browserProgressVisible(browser.loading, thumbnailsLoading, transfer.busy)) {
                    GlassProgressLinear(Modifier.fillMaxWidth())
                }
            }
            if (dateKey == null) {
                WifiPhotoDateList(
                    browser, gridState = dateGridState, enabled = !busy,
                    onOpen = viewModel::openDate,
                    onRetry = { controller.browseDates(identifier) },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    coverThumbnails = coverThumbnails,
                    onVisibleCovers = { gen, handles -> controller.requestDateCovers(identifier, gen, handles) },
                )
            } else if (!showGrid) {
                CenteredMessage(
                    modifier = Modifier.weight(1f).padding(
                        bottom = (footerHeight - navBottom).coerceAtLeast(0.dp)
                    ),
                ) {
                    if (browser.failed || !browser.loading) {
                        val allSaved = !browser.failed && gridOptions.onlyUnsaved && pageIndex.captures.isNotEmpty()
                        PhotoBrowserMessage(
                            message = stringResource(
                                when {
                                    browser.failed -> Res.string.wifi_remote_browser_failed
                                    allSaved -> Res.string.wifi_remote_browser_all_saved
                                    else -> Res.string.wifi_remote_browser_empty
                                },
                            ),
                            isError = browser.failed,
                            actionLabel = when {
                                browser.failed -> stringResource(Res.string.mw_dates_reload)
                                allSaved -> stringResource(Res.string.wifi_remote_browser_show_all)
                                else -> null
                            },
                            actionEnabled = !busy,
                            onAction = {
                                if (browser.failed) {
                                    controller.browseDate(identifier, dateKey, expectedRevision = browser.pageRevision)
                                } else {
                                    onGridOptionsChange(gridOptions.copy(onlyUnsaved = false))
                                }
                            },
                        )
                    }
                }
            } else {
                val tileShape = RoundedCornerShape(gridSize.cornerDp.dp)
                LazyVerticalGrid(
                    state = gridState,
                    // Small / medium / large: 4 / 3 / 2 columns on a phone, more on wider windows.
                    columns = GridCells.Adaptive(minSize = gridSize.minTileDp.dp),
                    modifier = Modifier.weight(1f).then(
                        if (gestureEnabled) Modifier.pointerInput(gestureEnabled, browser.pageRevision, gridOptions.onlyUnsaved) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                val hit = hitTestTile(visibleTiles(), down.position.x, down.position.y, actionPx)
                                // The checkbox / magnifier corners stay independent actions.
                                if (hit == null || hit.zone != TileZone.Body) return@awaitEachGesture
                                val pressed = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                                val index = latestIndex
                                val anchor = hitTestTile(visibleTiles(), pressed.position.x, pressed.position.y, actionPx)
                                if (anchor == null || anchor.zone != TileZone.Body) return@awaitEachGesture
                                val anchorId = index.captures.getOrNull(anchor.captureIndex)?.id ?: return@awaitEachGesture
                                val session = viewModel.beginRangeSelection(anchorId, index) ?: return@awaitEachGesture
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                drag.start(session, session.anchorIndex, pressed.position.x, pressed.position.y)
                                dragActive = true
                                pressed.consume()
                                try {
                                    var following = true
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        // Swallow everything until the finger lifts: the tile click and
                                        // the grid scroll must not react to a drag selection.
                                        event.changes.forEach { it.consume() }
                                        if (!change.pressed) break
                                        if (following) {
                                            drag.x = change.position.x
                                            drag.y = change.position.y
                                            following = dragUpdate()
                                        }
                                    }
                                } finally {
                                    drag.clear()
                                    dragActive = false
                                    viewModel.endRangeSelection(session)
                                }
                            }
                        } else Modifier
                    ),
                    contentPadding = PaddingValues(
                        start = GridMargin, end = GridMargin, top = 4.dp,
                        // The footer already includes the navigation inset.
                        bottom = maxOf(footerHeight, navBottom) + 8.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(captures, key = { it.id }) { capture ->
                        PhotoGridTile(
                            capture = capture,
                            image = thumbnails[capture.thumbnail.handle],
                            spinner = tileSpinnerVisible(browser.loading, thumbnailsLoading, transfer.busy),
                            isSelected = capture.id in selectedIds,
                            selecting = selecting,
                            actionsEnabled = actionsEnabled,
                            options = gridOptions,
                            policy = policy,
                            saved = browser.savedDownloads,
                            shape = tileShape,
                            viewModel = viewModel,
                        )
                    }
                }
            }
        }
        if (bottomBar) {
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .heightIn(max = maxHeight * 0.65f)
                    .onSizeChanged { footerHeightPx = it.height }
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, AlphaTheme.colors.scrim.copy(alpha = 0.28f))
                        )
                    )
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp + navBottom)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when {
                    showTransfer && !showSummary -> {
                        val retryable = if (!transfer.busy) viewModel.retryableBatchDownloads(state) else emptyList()
                        GlassFloatingBar(
                            Modifier.widthIn(max = 480.dp).fillMaxWidth(),
                            shape = AlphaShapes.row,
                            contentPadding = PaddingValues(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                PhotoTransferStatus(transfer)
                                if (retryable.isNotEmpty()) {
                                    CapsuleButton(
                                        text = stringResource(Res.string.wifi_remote_batch_retry_failed),
                                        onClick = { viewModel.retryFailedBatchDownloads(state, onDownload) },
                                        role = CapsuleRole.Secondary,
                                        size = CapsuleSize.Small,
                                    )
                                }
                            }
                            if (transfer.busy) GlassIconButton(
                                painterResource(Res.drawable.close_24px),
                                contentDescription = stringResource(Res.string.wifi_remote_transfer_cancel),
                                onClick = { controller.cancelPhotoOperation(identifier) },
                            ) else GlassIconButton(
                                painterResource(Res.drawable.close_24px),
                                contentDescription = stringResource(Res.string.dismiss_button),
                                onClick = dismissResult,
                            )
                        }
                    }
                    showSummary -> GlassFloatingBar(
                        Modifier.widthIn(max = 480.dp).fillMaxWidth(),
                        shape = AlphaShapes.row,
                        contentPadding = PaddingValues(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                    ) {
                        Text(
                            if (summary.skippedCount == 0) stringResource(
                                Res.string.wifi_remote_batch_summary_no_skip, summary.downloaded
                            ) else stringResource(
                                Res.string.wifi_remote_batch_summary, summary.downloaded,
                                summary.skippedCount, skipReasonsText(summary.skipped)
                            ),
                            style = AlphaType.Body,
                            color = if (summary.downloaded > 0) AlphaTheme.colors.success else AlphaTheme.colors.textSecondary,
                            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        GlassIconButton(
                            painterResource(Res.drawable.close_24px),
                            contentDescription = stringResource(Res.string.dismiss_button),
                            onClick = dismissResult,
                        )
                    }
                }
                if (selecting && !transfer.busy) {
                    // Under "ask each time" the skips depend on the format: the chooser lists them.
                    if (policy != null && plan.skippedCount > 0) {
                        GlassFloatingBar(
                            Modifier.widthIn(max = 480.dp),
                            level = GlassLevel.Viewer,
                            shape = AlphaShapes.row,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Text(
                                stringResource(
                                    Res.string.wifi_remote_batch_skip_hint,
                                    plan.skippedCount, skipReasonsText(plan.skipped),
                                ),
                                style = AlphaType.Caption,
                                color = AlphaTheme.colors.onPhotoSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                    // A plan with nothing in it stays tappable: the tap records the
                    // "downloaded 0, skipped N" result instead of doing nothing.
                    // The glass primary capsule floats on its own: no extra bar ring around it and no
                    // dark glow (the old Primary-in-GlassFloatingBar read as a thick dark outline).
                    CapsuleButton(
                        text = when {
                            plan.files.isEmpty() -> stringResource(Res.string.wifi_remote_batch_download_none)
                            policy == null -> stringResource(
                                Res.string.r_batch_download_ask, viewModel.selectedPhotoIds.size
                            )
                            policy == WifiFormatPolicy.JpegOnly -> stringResource(
                                Res.string.wifi_remote_batch_download_jpg,
                                plan.files.size, formatByteSize(plan.totalBytes)
                            )
                            policy == WifiFormatPolicy.RawOnly -> stringResource(
                                Res.string.wifi_remote_batch_download_raw,
                                plan.files.size, formatByteSize(plan.totalBytes),
                            )
                            else -> stringResource(
                                Res.string.wifi_remote_batch_download_size,
                                plan.files.size, formatByteSize(plan.totalBytes)
                            )
                        },
                        onClick = {
                            when {
                                policy != null -> viewModel.requestBatchDownload(policy, state, onDownload)
                                // Nothing to fetch in any format: record the "downloaded 0" result.
                                plan.files.isEmpty() ->
                                    viewModel.requestBatchDownload(WifiFormatPolicy.Original, state, onDownload)
                                else -> askingBatchFormat = true
                            }
                        },
                        icon = painterResource(Res.drawable.download_24px),
                        role = CapsuleRole.GlassPrimary,
                        size = CapsuleSize.Large,
                        enabled = !busy,
                    )
                }
            }
        }
    }
    // Keep the transient notice above the footer so dismiss/cancel stays available.
    GlassSnackbarHost(snackbar, Modifier.padding(bottom = (footerHeight - navBottom - 16.dp).coerceAtLeast(0.dp)))
    // The batch format chooser (in-page dialog). It follows the live selection and closes by itself
    // when there is no longer anything to ask about (selection ended, a transfer started, setting changed).
    val askOpen = askingBatchFormat && policy == null && selecting && !busy && !transfer.busy && plan.files.isNotEmpty()
    if (askOpen) {
        WifiFormatChooserDialog(
            options = batchChooserOptions(remember(selection, browser.savedDownloads) {
                viewModel.batchChoices(state)
            }),
            onConfirm = { chosen ->
                askingBatchFormat = false
                viewModel.requestBatchDownload(chosen, state, onDownload)
            },
            onDismiss = { askingBatchFormat = false },
        )
    } else if (askingBatchFormat) {
        SideEffect { askingBatchFormat = false }
    }
}

/**
 * One tile of the day grid: a fixed square *frame* (near-black fill, the theme's
 * `thumbnailFrame`) with the photo fitted whole and centred inside it — never cropped, and the
 * camera's baked-in letterbox bars are deliberately not trimmed (they blend into the frame).
 * The corner elements are anchored to the frame, not to the photo
 * ([tileCorner]): preview top-left, size tag top-right, format tag bottom-left, check box bottom-right,
 * each [TILE_CORNER_INSET_DP] from the edges. The preview never changes the selection.
 */
@Composable
private fun PhotoGridTile(
    capture: WifiCameraCapture,
    image: ImageBitmap?,
    spinner: Boolean,
    isSelected: Boolean,
    selecting: Boolean,
    actionsEnabled: Boolean,
    options: WifiGridOptions,
    /** Null = "ask each time": no size (nothing is assumed), only the saved / over-limit marks. */
    policy: WifiFormatPolicy?,
    saved: Set<WifiPhotoDownload>,
    shape: RoundedCornerShape,
    viewModel: WifiRemoteViewModel,
) {
    // The long-press label says what the gesture will do to this anchor tile.
    val toggleLabel = stringResource(
        if (isSelected) Res.string.wifi_remote_viewer_deselect
        else Res.string.wifi_remote_viewer_select
    )
    val inset = TILE_CORNER_INSET_DP.dp
    Box(
        Modifier.fillMaxWidth().aspectRatio(1f).clip(shape)
            .background(AlphaTheme.colors.thumbnailFrame)
    ) {
        // The clickable layer is a sibling of the preview button below, so the magnifier is its own
        // accessibility node and never toggles selection.
        val tileRole = if (selecting) Role.Checkbox else Role.Button
        val tileClick = if (actionsEnabled) Modifier.clickable(role = tileRole) {
            if (selecting) viewModel.togglePhotoSelection(capture.id)
            else viewModel.openPhoto(capture.id)
        } else Modifier.semantics {
            role = tileRole
            disabled()
        }
        Box(
            Modifier.fillMaxSize().then(tileClick).semantics {
                contentDescription = capture.name
                if (selecting) selected = isSelected
                // Accessibility long-click only: the pointer long press (and the drag after it) has
                // exactly one owner, the grid-level gesture, so a press can never toggle twice.
                if (actionsEnabled) onLongClick(label = toggleLabel) {
                    viewModel.tryTogglePhotoSelection(capture.id)
                }
            },
        ) {
            PhotoTile(image, spinner)
            if (isSelected) {
                Box(
                    Modifier.fillMaxSize()
                        .background(AlphaTheme.colors.accent.copy(alpha = 0.22f))
                        .border(3.dp, AlphaTheme.colors.accent, shape)
                )
            }
            if (options.showSize) {
                // The same saved-aware plan as the floating button: the tag shows what a download
                // will fetch; a capture whose files are all saved shows its saved state instead of a
                // size (nothing more will be downloaded); the tags' byte counts match the button's plan.
                val size = captureDownloadSize(capture, policy ?: WifiFormatPolicy.Original, saved)
                when (size.reason) {
                    WifiSkipReason.AlreadySaved -> InfoTag(
                        stringResource(Res.string.d1_tile_saved),
                        modifier = Modifier.align(tileCorner(TileElement.SizeTag).alignment).padding(inset),
                        style = InfoTagStyle.OnPhoto,
                        icon = painterResource(Res.drawable.check_24px),
                    )
                    WifiSkipReason.TooLarge -> {
                        val description = stringResource(Res.string.d1_tile_too_large)
                        InfoTag(
                            stringResource(Res.string.d1_tile_limit_short),
                            modifier = Modifier.align(tileCorner(TileElement.SizeTag).alignment)
                                .padding(start = TileActionSize, end = inset, top = inset)
                                .widthIn(max = 64.dp)
                                .clearAndSetSemantics { contentDescription = description },
                            style = InfoTagStyle.OnPhoto,
                            contentColor = AlphaTheme.colors.onPhotoWarning,
                        )
                    }
                    else -> formatSizeTag(size.bytes)?.takeIf { policy != null }?.let { text ->
                        val description = stringResource(
                            when (size.reason) {
                                WifiSkipReason.NoJpeg -> Res.string.b1_tile_size_not_downloaded
                                WifiSkipReason.NoRaw -> Res.string.r_tile_size_not_downloaded_raw
                                else -> Res.string.b1_tile_size
                            },
                            text
                        )
                        InfoTag(
                            text,
                            modifier = Modifier.align(tileCorner(TileElement.SizeTag).alignment).padding(inset)
                                .semantics { contentDescription = description },
                            style = InfoTagStyle.OnPhoto,
                            // Not part of a JPG-only (RAW-only) or RAW-only (JPG-only) download: marked,
                            // never implied.
                            icon = if (size.reason?.isMissingFormat == true) {
                                painterResource(Res.drawable.m2_warning_24px)
                            } else null,
                        )
                    }
                }
            }
            if (options.showFormat) capture.formatBadge()?.let { format ->
                InfoTag(
                    format,
                    modifier = Modifier.align(tileCorner(TileElement.FormatTag).alignment).padding(inset),
                    style = InfoTagStyle.OnPhoto,
                )
            }
        }
        // Checkbox and preview are always there, selecting or not. Both are siblings of the clickable
        // layer, so each is its own accessibility node and never double-fires the tile tap. A
        // load/transfer in flight disables them (the ViewModel refuses too).
        val checkboxCorner = tileCorner(TileElement.Checkbox).alignment
        GlassTileAction(
            onClick = { viewModel.togglePhotoSelection(capture.id) },
            contentDescription = stringResource(Res.string.wifi_remote_selection_named_photo, capture.name),
            modifier = Modifier.align(checkboxCorner),
            touchTarget = TileActionSize,
            enabled = actionsEnabled,
            role = Role.Checkbox,
            selected = isSelected,
            contentAlignment = checkboxCorner,
            contentPadding = inset,
        ) { GlassCheckbox(isSelected, onCheckedChange = null, onPhoto = true) }
        val previewLabel = stringResource(Res.string.wifi_remote_preview_named_photo, capture.name)
        val previewCorner = tileCorner(TileElement.Preview).alignment
        GlassTileAction(
            icon = painterResource(Res.drawable.search_24px),
            contentDescription = previewLabel,
            onClick = { viewModel.previewPhoto(capture.id) },
            modifier = Modifier.align(previewCorner),
            touchTarget = TileActionSize,
            enabled = actionsEnabled,
            contentAlignment = previewCorner,
            contentPadding = inset,
        )
    }
}

/** Compose alignment of a frame corner. */
private val TileCorner.alignment: Alignment
    get() = when (this) {
        TileCorner.TopStart -> Alignment.TopStart
        TileCorner.TopEnd -> Alignment.TopEnd
        TileCorner.BottomStart -> Alignment.BottomStart
        TileCorner.BottomEnd -> Alignment.BottomEnd
    }

@Composable
internal fun skipReasonsText(skipped: Map<WifiSkipReason, Int>): String =
    skipped.entries.filter { it.value > 0 }.map { (reason, count) ->
        stringResource(
            when (reason) {
                WifiSkipReason.NoJpeg -> Res.string.wifi_remote_skip_no_jpg
                WifiSkipReason.NoRaw -> Res.string.r_skip_no_raw
                WifiSkipReason.AlreadySaved -> Res.string.wifi_remote_skip_saved
                WifiSkipReason.TooLarge -> Res.string.wifi_remote_skip_too_large
            }, count
        )
    }.joinToString(" · ")

/** Outer margin of the day grid (design v3: tiles nearly edge to edge). */
private val GridMargin = 6.dp

/** Mutable state of the running drag selection (pointer position, session and range end). */
private class RangeDragState {
    var session: RangeSelectionSession? = null
    var end: Int = 0
    var x: Float = 0f
    var y: Float = 0f

    fun start(session: RangeSelectionSession, end: Int, x: Float, y: Float) {
        this.session = session; this.end = end; this.x = x; this.y = y
    }

    fun clear() {
        session = null
    }
}

/** Touch target of the checkbox / preview overlays on a grid tile. */
private val TileActionSize = TILE_ACTION_DP.dp

/**
 * Grid thumbnail: the whole picture fitted into the square frame and centred (never cropped). The
 * camera's baked-in letterbox bars are not trimmed; the near-black frame makes them invisible.
 * Bitmaps are already upright.
 */
@Composable
private fun PhotoTile(image: ImageBitmap?, loading: Boolean) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (image != null) {
            FittedThumbnail(image, Modifier.fillMaxSize())
        } else if (loading) {
            GlassProgressCircle(onPhoto = true)
        } else {
            // On the near-black thumbnail frame in both themes, hence the photo-overlay colour.
            Text(
                stringResource(Res.string.wifi_remote_preview_unavailable),
                style = AlphaType.Tag, color = AlphaTheme.colors.onPhotoSecondary,
                textAlign = TextAlign.Center, modifier = Modifier.padding(4.dp),
            )
        }
    }
}

@Composable
private fun PhotoTransferStatus(transfer: WifiImageTransferState) {
    val colors = AlphaTheme.colors
    val statusColor = when (transfer.status) {
        WifiImageTransferStatus.Saved -> colors.success
        WifiImageTransferStatus.Failed,
        WifiImageTransferStatus.ConversionFailed,
        WifiImageTransferStatus.PermissionDenied -> colors.danger
        else -> colors.textSecondary
    }
    if (transfer.totalFiles > 1) {
        Text(
            stringResource(
                Res.string.wifi_remote_batch_progress,
                transfer.completedFiles,
                transfer.totalFiles
            ),
            style = AlphaType.Label, color = colors.textPrimary,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    when (transfer.status) {
        WifiImageTransferStatus.Downloading -> {
            StatusText(stringResource(Res.string.wifi_remote_transfer_progress, transfer.filename), statusColor)
            GlassProgressLinear(
                Modifier.fillMaxWidth(),
                progress = viewerTransferFraction(transfer),
            )
        }
        WifiImageTransferStatus.Converting -> {
            StatusText(stringResource(Res.string.wifi_remote_converting_jpeg), statusColor)
            GlassProgressLinear(Modifier.fillMaxWidth())
        }
        WifiImageTransferStatus.ConversionFailed -> StatusText(stringResource(Res.string.wifi_remote_conversion_failed), statusColor)
        WifiImageTransferStatus.Saved -> StatusText(stringResource(Res.string.wifi_remote_transfer_saved, transfer.filename), statusColor)
        WifiImageTransferStatus.Failed -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            StatusText(
                stringResource(
                    when (transfer.failureReason) {
                        WifiTransferFailureReason.CatalogChanged -> Res.string.wifi_remote_transfer_failed_catalog_changed
                        WifiTransferFailureReason.Timeout -> Res.string.wifi_remote_transfer_failed_timeout
                        WifiTransferFailureReason.Storage -> Res.string.wifi_remote_transfer_failed_storage
                        WifiTransferFailureReason.Protocol -> Res.string.wifi_remote_transfer_failed_protocol
                        null, WifiTransferFailureReason.Unknown -> Res.string.wifi_remote_transfer_failed
                    }
                ),
                statusColor,
            )
            // Already-saved files are session-memory only: re-downloading after a reconnect
            // duplicates them, so connection-related failures warn about that explicitly.
            if (transfer.failureReason == WifiTransferFailureReason.Timeout ||
                transfer.failureReason == WifiTransferFailureReason.Protocol
            ) {
                Text(
                    stringResource(Res.string.wifi_remote_transfer_failed_redownload_copy),
                    style = AlphaType.Caption, color = AlphaTheme.colors.textSecondary,
                )
            }
        }
        WifiImageTransferStatus.Cancelled -> StatusText(stringResource(Res.string.wifi_remote_transfer_cancelled), statusColor)
        WifiImageTransferStatus.PermissionDenied -> StatusText(stringResource(Res.string.wifi_remote_storage_permission), statusColor)
        WifiImageTransferStatus.Idle -> Unit
    }
}

/** One line of [PhotoTransferStatus] on the floating glass bar. */
@Composable
private fun StatusText(text: String, color: Color) {
    Text(
        text, style = AlphaType.Body, color = color,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/**
 * The top progress bar covers catalog pages and the thumbnail loader, but an
 * active transfer takes precedence — during it the loader is held and its
 * "loading" flag is a paused wait, not progress.
 */
internal fun browserProgressVisible(
    browserLoading: Boolean,
    thumbnailsLoading: Boolean,
    transferBusy: Boolean,
): Boolean = !transferBusy && (browserLoading || thumbnailsLoading)

/**
 * A tile shows the in-progress spinner for catalog/thumbnail loading only; while
 * a transfer holds the loader, pending tiles sit silent instead.
 */
internal fun tileSpinnerVisible(
    browserLoading: Boolean,
    thumbnailsLoading: Boolean,
    transferBusy: Boolean,
): Boolean = browserLoading || (thumbnailsLoading && !transferBusy)
