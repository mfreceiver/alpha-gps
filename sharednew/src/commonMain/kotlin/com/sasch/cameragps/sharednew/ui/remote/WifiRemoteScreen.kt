package com.sasch.cameragps.sharednew.ui.remote

import com.sasch.cameragps.sharednew.ui.components.motion.BackdropPauseReason
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.arrow_back_24px
import cameragps.sharednew.generated.resources.back
import cameragps.sharednew.generated.resources.cancel_button
import cameragps.sharednew.generated.resources.review_back_to_camera
import cameragps.sharednew.generated.resources.review_edit_address_retry
import cameragps.sharednew.generated.resources.wifi_remote_browse
import cameragps.sharednew.generated.resources.wifi_remote_browse_unsupported
import cameragps.sharednew.generated.resources.wifi_remote_clear_selection_back
import cameragps.sharednew.generated.resources.wifi_remote_clear_selection_confirm
import cameragps.sharednew.generated.resources.wifi_remote_clear_selection_title
import cameragps.sharednew.generated.resources.wifi_remote_opening
import cameragps.sharednew.generated.resources.wifi_remote_other_camera
import cameragps.sharednew.generated.resources.wifi_remote_permission
import cameragps.sharednew.generated.resources.wifi_remote_settings
import cameragps.sharednew.generated.resources.wifi_remote_shutdown_requested
import cameragps.sharednew.generated.resources.wifi_remote_shutdown_unavailable
import cameragps.sharednew.generated.resources.wifi_remote_shutdown_unconfirmed
import cameragps.sharednew.generated.resources.wifi_remote_title
import com.diamondedge.logging.logging
import com.sasch.cameragps.sharednew.remote.wifi.WifiBatchSummary
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraCapture
import com.sasch.cameragps.sharednew.remote.wifi.WifiDownloadFormatSetting
import com.sasch.cameragps.sharednew.remote.wifi.WifiDownloadPlan
import com.sasch.cameragps.sharednew.remote.wifi.WifiFormatChoice
import com.sasch.cameragps.sharednew.remote.wifi.WifiFormatPolicy
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferState
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiPhotoBrowserState
import com.sasch.cameragps.sharednew.remote.wifi.WifiPhotoDownload
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteVisit
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteController
import com.sasch.cameragps.sharednew.remote.wifi.WifiSessionPurpose
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.remote.wifi.WifiShutdownStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiSkipReason
import com.sasch.cameragps.sharednew.remote.wifi.batchFormatChoices
import com.sasch.cameragps.sharednew.remote.wifi.groupCameraPhotos
import com.sasch.cameragps.sharednew.remote.wifi.isCaptureFullySaved
import com.sasch.cameragps.sharednew.remote.wifi.planDownloads
import com.sasch.cameragps.sharednew.remote.wifi.toSummary
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleButton
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleDialog
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.components.glass.DialogAction
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.glass.GlassIconButton
import com.sasch.cameragps.sharednew.ui.components.glass.GlassScrollingScaffold
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHost
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHostState
import com.sasch.cameragps.sharednew.ui.components.glass.GlassTopBar
import com.sasch.cameragps.sharednew.ui.components.glass.isScrolledUnderTopBar
import com.sasch.cameragps.sharednew.ui.components.glass.rememberGlassSnackbarHostState
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassNavigationTarget
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassOverlayHost
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKey
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropPause
import com.sasch.cameragps.sharednew.ui.components.motion.LocalSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.MotionEnter
import com.sasch.cameragps.sharednew.ui.components.motion.rememberCompositionSettled
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Entering the photo-transfer screen from the device page acts as a tap on the
 * one-tap "automatic connect" button, exactly once per entry. It waits for the
 * experimental notice to be acknowledged, never fires on top of a running
 * session (opening/connected stays untouched), but does allow the one attempt
 * when the previous entry ended in [WifiRemotePhase.Failed] — a fresh entry is
 * a new explicit user action, not a retry loop within one entry. It never
 * fights another camera's session.
 */
internal fun shouldAutoConnectOnEntry(
    autoConnectOnEntry: Boolean,
    alreadyAttempted: Boolean,
    noticeAcknowledged: Boolean,
    supportsAutomaticConnection: Boolean,
    phase: WifiRemotePhase,
    otherCamera: Boolean,
): Boolean = autoConnectOnEntry && !alreadyAttempted && noticeAcknowledged &&
        supportsAutomaticConnection &&
        (phase == WifiRemotePhase.Idle || phase == WifiRemotePhase.Failed) && !otherCamera

private val entryLog = logging("WifiBrowseEntry")

internal class WifiBatchResult(val summary: WifiBatchSummary, val total: WifiBatchSummary? = null) {
    var shownAt: TimeMark? = null
}

private val BatchResultDuration = 5.seconds

class WifiRemoteViewModel internal constructor(
    val identifier: String,
    val controller: WifiRemoteController,
    private val timeSource: TimeSource,
    private val observerScope: CoroutineScope? = null,
) : ViewModel() {
    constructor(identifier: String, controller: WifiRemoteController) :
        this(identifier, controller, TimeSource.Monotonic)

    val visit = WifiRemoteVisit(identifier, WifiSessionPurpose.Browse)
    var host by mutableStateOf("")

    /** Cross-page selection snapshot: capture id -> metadata, in selection (insertion) order. */
    internal var selectedPhotos by mutableStateOf<Map<String, WifiCameraCapture>>(emptyMap())
        private set
    val selectedPhotoIds: Set<String> get() = selectedPhotos.keys

    /** Catalog generation the selection belongs to; mismatch means the catalog changed. */
    private var selectedGeneration: Long? = null

    var viewedPhotoIndex by mutableStateOf<Int?>(null)
        private set

    /**
     * Tap-to-view entry. Ignored while a selection exists: in selection mode a tap toggles
     * the tile, and previewing goes through [previewPhoto] instead.
     */
    fun openPhoto(captureId: String) {
        if (selectedPhotoIds.isNotEmpty()) return
        previewPhoto(captureId)
    }

    /**
     * Opens the full-screen viewer for a capture on the current page without touching the
     * selection (magnifier button in selection mode). Neither the selected set nor the
     * selection mode changes, and [closePhoto] leaves them alone too.
     */
    fun previewPhoto(captureId: String) {
        val state = sessionState() ?: return
        if (!state.photoBrowser.open) return
        // Opening the viewer while a catalog load or download is in flight would clear the
        // transfer result and, with it, the pending batch summary line. Refuse instead.
        if (state.photoBrowser.loading || state.imageTransfer.busy) return
        val index = captureIndex(state.photoBrowser).indexById[captureId]
        if (index != null) {
            noteBatchCompletion()
            controller.clearPhotoTransferResult(identifier)
            viewedPhotoIndex = index
            viewPhotoAt(viewedPhotoIndex!!)
        }
    }

    fun closePhoto() {
        if (!browseOnly || controller.ownsVisit(visit)) {
            noteBatchCompletion()
            controller.clearPhotoTransferResult(identifier)
            controller.clearPhotoPreview(identifier)
        }
        viewedPhotoIndex = null
    }

    fun viewPhotoAt(index: Int) {
        if (viewedPhotoIndex == null) return
        val state = sessionState() ?: return
        val browser = state.photoBrowser
        if (!browser.open) return
        noteBatchCompletion()
        val captures = captureIndex(browser).captures
        if (index in captures.indices) {
            if (viewedPhotoIndex != index) controller.clearPhotoTransferResult(identifier)
            viewedPhotoIndex = index
            controller.showPhotoPreview(identifier, captures[index].preview.handle)
        }
    }

    // ---- Day view interface (grid now, full-screen viewer later) ----------------------------------

    /**
     * The captures of the open day in grid order (newest first) — the whole day, never a page. Empty
     * on the day list or while no browser is open. Index `i` here is the viewer's [viewedPhotoIndex].
     */
    internal fun dayCaptures(): List<WifiCameraCapture> {
        val browser = sessionState()?.photoBrowser
            ?: return emptyList()
        if (!browser.open) return emptyList()
        return captureIndex(browser).captures
    }

    /** The capture the viewer shows, or null when it is closed. */
    internal fun viewedCapture(): WifiCameraCapture? {
        val index = viewedPhotoIndex ?: return null
        return dayCaptures().getOrNull(index)
    }

    fun isPhotoSelected(captureId: String): Boolean = captureId in selectedPhotos

    /**
     * Sets (rather than toggles) the selection of a capture of the open day — the viewer's check box.
     * Same rules as [togglePhotoSelection]; a no-op when the state already matches.
     */
    fun setPhotoSelected(captureId: String, selected: Boolean) {
        if (isPhotoSelected(captureId) != selected) togglePhotoSelection(captureId)
    }

    /**
     * Opens one day of the date list. Purely a view change on the same catalog generation: the
     * selection, saved markers and any finished batch summary survive. Refused while a load or
     * transfer is running.
     */
    fun openDate(dateKey: String) {
        val state = sessionState() ?: return
        val browser = state.photoBrowser
        if (!browser.open || browser.dateKey != null) return
        if (browser.loading || state.imageTransfer.busy) return
        noteBatchCompletion()
        controller.browseDate(identifier, dateKey, expectedRevision = browser.pageRevision)
    }

    var confirmClearSelectionBack by mutableStateOf(false)
        private set

    fun cancelClearSelectionBack() { confirmClearSelectionBack = false }

    fun confirmClearSelectionAndBack() {
        if (!confirmClearSelectionBack) return
        confirmClearSelectionBack = false
        if (browseOnly && !controller.ownsVisit(visit)) return
        val state = sessionState() ?: return
        val browser = state.photoBrowser
        if (!browser.open || browser.dateKey == null) return
        if (browser.loading || state.imageTransfer.busy) { backBlockedNotice = true; return }
        clearPhotoSelection()
        controller.showDates(identifier)
    }

    /** Set when Back was pressed while a load or transfer made leaving impossible; auto-dismissed by the UI. */
    var backBlockedNotice by mutableStateOf(false)
        private set

    fun dismissBackBlockedNotice() {
        backBlockedNotice = false
    }

    /**
     * Lifecycle token of the one live drag gesture. Every new begin — and every manual selection
     * change (toggle / select all / clear) plus the gesture's own end — retires the previous one,
     * so a stale update of an older gesture (two overlapping long-presses, or a manual change made
     * mid-drag) can never rebuild the selection from its outdated initial state.
     */
    private var selectionGestureToken = 0L

    /**
     * The session that currently owns the selection. A newer begin first undoes the retired
     * gesture's applied anchor by restoring its [RangeSelectionSession.initial], so only the
     * newest gesture's result is ever visible. Null once the gesture ends or a manual change
     * takes over the selection.
     */
    private var liveSelectionSession: RangeSelectionSession? = null

    fun togglePhotoSelection(captureId: String) {
        tryTogglePhotoSelection(captureId)
    }

    internal fun tryTogglePhotoSelection(captureId: String): Boolean {
        val state = sessionState() ?: return false
        // A failed later read keeps the photos on screen, so they stay selectable: only a load,
        // a transfer or a closed browser refuses.
        if (!state.photoBrowser.open || state.photoBrowser.loading || state.imageTransfer.busy) return false
        // Only captures on the current page can be toggled. The selection itself survives day changes.
        val index = captureIndex(state.photoBrowser)
        val capture = index.indexById[captureId]?.let(index.captures::get) ?: return false
        // A terminal result can arrive just before the observer resumes.
        noteBatchCompletion()
        // A manual toggle ends any running drag's authority over the selection.
        selectionGestureToken++
        liveSelectionSession = null
        recordBatchSummary(null)
        selectedPhotos = if (captureId in selectedPhotos) selectedPhotos - captureId
        else selectedPhotos + (captureId to capture)
        return true
    }

    private fun WifiPhotoBrowserState.identity() =
        PageIdentity(browserGeneration, dateKey, pageRevision)

    private var indexedPage: CaptureIndex? = null

    internal fun captureIndex(browser: WifiPhotoBrowserState): CaptureIndex {
        val page = browser.identity()
        indexedPage?.let { if (it.page == page && it.photos === browser.photos) return it }
        return CaptureIndex(page, browser.photos, groupCameraPhotos(browser.photos)).also {
            indexedPage = it
        }
    }

    private fun CaptureIndex.matches(browser: WifiPhotoBrowserState): Boolean =
        page.generation == browser.browserGeneration && page.dateKey == browser.dateKey &&
                page.revision == browser.pageRevision && photos === browser.photos &&
                (savedFilter == null || savedFilter == browser.savedDownloads)

    /**
     * Starts a long-press-and-drag selection at the capture [anchorId] of the current page and applies
     * the anchor itself right away (anchor selected -> the gesture deselects, otherwise it selects).
     * Refused (null) while the browser is loading, a transfer runs, the viewer is open or the anchor is
     * not on this page. A failed later read does not refuse: its photos are still on screen.
     */
    internal fun beginRangeSelection(
        anchorId: String,
        visibleIndex: CaptureIndex? = null,
    ): RangeSelectionSession? {
        val state = sessionState() ?: return null
        val browser = state.photoBrowser
        if (!browser.open || browser.loading || state.imageTransfer.busy || viewedPhotoIndex != null) return null
        val index = visibleIndex ?: captureIndex(browser)
        if (!index.matches(browser)) return null
        val anchor = index.indexById[anchorId] ?: return null
        noteBatchCompletion()
        // Beginning a new gesture retires any older one: overlapping long-presses leave only the
        // newest session with authority over the selection, and the retired gesture's applied
        // anchor is rolled back to its initial selection first.
        liveSelectionSession?.let { retired -> selectedPhotos = retired.initial }
        val token = ++selectionGestureToken
        val session = RangeSelectionSession(
            index = index,
            anchorIndex = anchor,
            select = anchorId !in selectedPhotos,
            initial = selectedPhotos,
            token = token,
        )
        liveSelectionSession = session
        recordBatchSummary(null)
        selectedPhotos = rangeSelectionResult(session.initial, index.captures, anchor, anchor, session.select)
        return session
    }

    /**
     * Moves the gesture's end to capture [endIndex] and sets or unsets the whole closed range against
     * the selection from before the gesture. Returns false when the gesture is stale — a newer gesture
     * or a manual selection change retired its token, another page, day or catalog generation, a
     * load/transfer started, or the viewer opened — and the caller must end it; a stale gesture never
     * writes into the selection.
     */
    internal fun updateRangeSelection(
        session: RangeSelectionSession,
        endIndex: Int,
        visibleIndex: CaptureIndex? = null,
    ): Boolean {
        if (session.token != selectionGestureToken) return false
        val state = sessionState() ?: return false
        val browser = state.photoBrowser
        // A failed read alone does not end a drag: the page below it is unchanged. The reload
        // that follows sets loading, and a new revision or generation fails matches().
        if (!browser.open || browser.loading || state.imageTransfer.busy || viewedPhotoIndex != null) return false
        if (visibleIndex != null && visibleIndex !== session.index) return false
        if (!session.index.matches(browser)) return false
        val captures = session.index.captures
        if (endIndex !in captures.indices) return false
        if (endIndex == session.endIndex) return true
        session.endIndex = endIndex
        selectedPhotos = rangeSelectionResult(session.initial, captures, session.anchorIndex, endIndex, session.select)
        return true
    }

    /** The drag ended (finger lifted or the gesture was cancelled): it loses its token for good. */
    internal fun endRangeSelection(session: RangeSelectionSession? = liveSelectionSession) {
        if (session !== liveSelectionSession) return
        selectionGestureToken++
        liveSelectionSession = null
    }

    fun clearPhotoSelection() {
        noteBatchCompletion()
        selectionGestureToken++
        liveSelectionSession = null
        selectedPhotos = emptyMap()
        recordBatchSummary(null)
    }

    /**
     * Drops any selected captures that are hidden by the "only unsaved" filter, so the selection
     * count and batch actions normally operate on visible tiles. Preserve a submitted batch's
     * selection for retry, even if a partial save hid some tiles. Preserves [batchSummary].
     */
    fun pruneHiddenSelection(onlyUnsaved: Boolean, saved: Set<WifiPhotoDownload>) {
        if (!onlyUnsaved || selectedPhotos.isEmpty()) return
        val batchSelection = pendingBatch?.selection.orEmpty()
        val remaining = selectedPhotos.filter { (id, capture) ->
            id in batchSelection || !isCaptureFullySaved(capture, saved)
        }
        if (remaining.size != selectedPhotos.size) {
            selectionGestureToken++
            liveSelectionSession = null
            selectedPhotos = remaining
        }
    }

    /** The download plan of the current cross-day selection under [policy] (see [planDownloads]). */
    internal fun batchPlan(policy: WifiFormatPolicy, state: WifiRemoteState): WifiDownloadPlan =
        planDownloads(selectedPhotos.values.toList(), policy, state.photoBrowser.savedDownloads)

    /** "Ask each time": the JPG / RAW / JPG+RAW choices for the current selection, each with its own plan. */
    internal fun batchChoices(state: WifiRemoteState): List<WifiFormatChoice> =
        batchFormatChoices(selectedPhotos.values.toList(), state.photoBrowser.savedDownloads)

    /**
     * The floating download action for the selection. Downloads straight away in the format the
     * settings name — JPG-only fetches the plan's JPEGs (captures without one are skipped and
     * counted), Original every original file — with no format question in between. The plan's skip
     * counts are remembered for the "downloaded N, skipped M" result line; recording it also drops
     * any earlier (possibly already settled) batch summary, so an old result can never re-appear
     * after this batch. A plan with nothing to download never submits an empty download: it records
     * a local, already-settled "downloaded 0, skipped N" summary so the tap is not silent. Nothing
     * happens for an empty selection or while a transfer is still busy.
     */
    internal fun requestBatchDownload(
        policy: WifiFormatPolicy,
        state: WifiRemoteState,
        onDownload: (List<WifiPhotoDownload>) -> Unit,
    ) {
        noteBatchCompletion()
        val liveState = sessionState() ?: state
        if (selectedPhotos.isEmpty() || liveState.imageTransfer.busy) return
        val plan = batchPlan(policy, liveState)
        val selection = selectedPhotoIds.toSet()
        clearPendingBatchRetry()
        if (plan.files.isEmpty()) {
            controller.clearPhotoTransferResult(identifier)
            settleBatch(plan.toSummary(), selection)
        } else {
            pendingBatch = PendingBatch(plan.downloads, liveState.photoBrowser.browserGeneration, plan.skipped, selection)
            startBatchAttempt(plan.downloads, liveState, onDownload)
        }
    }

    /** Explicit disconnect from the top bar: end the session and return to the caller. */
    fun disconnectAndExit(userCancelledConnection: Boolean = false, onClose: () -> Unit) {
        clearPendingBatchRetry()
        clearPhotoSelection()
        closePhoto()
        controller.exitVisit(visit, userCancelledConnection)
        onClose()
    }

    private fun sessionState() = controller.sessions.value[visit.identifier]?.wifiRemote
        ?.takeIf { !browseOnly || it.purpose == visit.purpose }

    private data class PendingBatch(
        val downloads: List<WifiPhotoDownload>,
        val generation: Long,
        val skipped: Map<WifiSkipReason, Int>,
        val selection: Set<String>,
        val userSkipped: Set<WifiPhotoDownload> = emptySet(),
    )

    private data class BatchAttempt(
        val downloads: List<WifiPhotoDownload>,
        val precedingTransfer: WifiImageTransferState,
        val retry: Boolean,
    )

    private var pendingBatch by mutableStateOf<PendingBatch?>(null)
    internal val protectedBatchSelection: Set<String> get() = pendingBatch?.selection.orEmpty()
    private var batchAttempt: BatchAttempt? = null
    private var batchAttemptsStarted = 0
    internal class SkippableBatchFailure(val transfer: WifiImageTransferState, val download: WifiPhotoDownload)

    private var skippableFailure by mutableStateOf<SkippableBatchFailure?>(null)
    private var batchObserver: Job? = null

    private fun stopBatchObservation() {
        batchAttempt = null
        batchObserver?.cancel()
        batchObserver = null
    }

    internal fun clearPendingBatchRetry() {
        stopBatchObservation()
        pendingBatch = null
        batchAttemptsStarted = 0
        skippableFailure = null
    }

    /** Failed or uncompleted files from the latest batch in the current catalog. */
    internal fun retryableBatchDownloads(state: WifiRemoteState): List<WifiPhotoDownload> {
        val batch = pendingBatch ?: return emptyList()
        if (state.phase != WifiRemotePhase.Ready || !state.photoBrowser.open ||
            batch.generation != state.photoBrowser.browserGeneration
        ) return emptyList()
        return batch.downloads.filter { it !in state.photoBrowser.savedDownloads && it !in batch.userSkipped }
    }

    internal fun canSkipFailedBatchFile(state: WifiRemoteState): Boolean {
        val failure = skippableFailure ?: return false
        return state.imageTransfer === failure.transfer && state.imageTransfer.skippableFileFailure &&
                retryableBatchDownloads(state).let { it.size > 1 && it.first() == failure.download }
    }

    internal fun skippableBatchFailure(state: WifiRemoteState): SkippableBatchFailure? =
        skippableFailure?.takeIf { canSkipFailedBatchFile(state) }

    internal fun skipFailedBatchFile(expectedFailure: SkippableBatchFailure, onDownload: (List<WifiPhotoDownload>) -> Unit) {
        val liveState = sessionState() ?: return
        if (skippableFailure !== expectedFailure || !canSkipFailedBatchFile(liveState)) return
        val failure = checkNotNull(skippableFailure)
        val batch = checkNotNull(pendingBatch)
        skippableFailure = null
        pendingBatch = batch.copy(userSkipped = batch.userSkipped + failure.download)
        startBatchAttempt(retryableBatchDownloads(liveState), liveState, onDownload)
    }

    internal fun retryFailedBatchDownloads(
        state: WifiRemoteState,
        onDownload: (List<WifiPhotoDownload>) -> Unit,
    ) {
        noteBatchCompletion()
        val liveState = sessionState() ?: state
        if (liveState.imageTransfer.busy) return
        val remaining = retryableBatchDownloads(liveState)
        if (remaining.isEmpty()) {
            clearPendingBatchRetry()
            return
        }
        startBatchAttempt(remaining, liveState, onDownload)
    }

    private fun startBatchAttempt(
        downloads: List<WifiPhotoDownload>,
        state: WifiRemoteState,
        onDownload: (List<WifiPhotoDownload>) -> Unit,
    ) {
        val batch = checkNotNull(pendingBatch)
        stopBatchObservation()
        skippableFailure = null
        recordBatchSummary(WifiBatchSummary(downloads.size, batch.skipped))
        batchAttempt = BatchAttempt(downloads, state.imageTransfer, retry = batchAttemptsStarted > 0)
        batchAttemptsStarted++
        batchObserver = (observerScope ?: viewModelScope).launch {
            controller.sessions.collect { noteBatchCompletion() }
        }
        onDownload(downloads)
        noteBatchCompletion()
    }

    internal fun dismissTransferResult() {
        recordBatchSummary(null)
        clearPendingBatchRetry()
        controller.clearPhotoTransferResult(identifier)
    }

    /** The requested batch summary; it becomes visible only after a successful settlement. */
    internal var batchSummary by mutableStateOf<WifiBatchSummary?>(null)
        private set
    internal var batchResult by mutableStateOf<WifiBatchResult?>(null)
        private set
    private var settledTransfer: WifiImageTransferState? = null

    internal fun recordBatchSummary(summary: WifiBatchSummary?) {
        batchResult = null
        batchSummary = summary
    }

    /** Single-photo downloads replace any previous batch result and cannot settle that batch. */
    internal fun downloadSingleCapture(
        downloads: List<WifiPhotoDownload>,
        onDownload: (List<WifiPhotoDownload>) -> Unit,
    ) {
        clearPendingBatchRetry()
        recordBatchSummary(null)
        if (downloads.isNotEmpty()) onDownload(downloads)
    }

    /**
     * Observe terminal state independently of the browser. Actions that can immediately clear a
     * terminal result also check synchronously before doing so.
     */
    private fun noteBatchCompletion() {
        val attempt = batchAttempt ?: return
        val batch = checkNotNull(pendingBatch)
        val state = sessionState()
        if (state?.phase != WifiRemotePhase.Ready || !state.photoBrowser.open ||
            batch.generation != state.photoBrowser.browserGeneration
        ) {
            clearPendingBatchRetry()
            recordBatchSummary(null)
            return
        }
        val transfer = state.imageTransfer
        if (transfer === attempt.precedingTransfer || transfer.busy ||
            transfer.status == WifiImageTransferStatus.Idle
        ) return

        stopBatchObservation()
        if (transfer.status == WifiImageTransferStatus.Failed && transfer.skippableFileFailure) {
            val remaining = attempt.downloads.filter { it !in state.photoBrowser.savedDownloads }
            if (remaining.size > 1) skippableFailure = SkippableBatchFailure(transfer, remaining.first())
        }
        if (transfer.status == WifiImageTransferStatus.Saved &&
            state.photoBrowser.savedDownloads.containsAll(attempt.downloads)
        ) {
            clearPendingBatchRetry()
            val total = if (attempt.retry) WifiBatchSummary(
                batch.downloads.toSet().count { it in state.photoBrowser.savedDownloads }, batch.skipped,
                batch.userSkipped.size,
            ) else null
            settleBatch(WifiBatchSummary(transfer.completedFiles, batch.skipped), batch.selection, transfer, total)
        }
    }

    private fun settleBatch(
        summary: WifiBatchSummary,
        selection: Set<String>,
        transfer: WifiImageTransferState? = null,
        total: WifiBatchSummary? = null,
    ) {
        endRangeSelection()
        selectedPhotos = selectedPhotos - selection
        settledTransfer = transfer
        batchSummary = summary
        batchResult = WifiBatchResult(summary, total)
    }

    /** Consumed batch saves must never reappear as a generic transfer line after dismissal. */
    internal fun showsTransfer(transfer: WifiImageTransferState): Boolean =
        transfer.status != WifiImageTransferStatus.Idle && transfer !== settledTransfer

    internal fun batchSummarySettled(): Boolean = batchResult != null

    internal fun noteBatchResultShown(result: WifiBatchResult) {
        if (batchResult === result && result.shownAt == null) result.shownAt = timeSource.markNow()
    }

    internal fun batchResultRemaining(result: WifiBatchResult): Duration =
        BatchResultDuration - (result.shownAt?.elapsedNow() ?: Duration.ZERO)

    internal fun expireBatchResult(result: WifiBatchResult) {
        if (batchResult === result && batchResultRemaining(result) <= Duration.ZERO) recordBatchSummary(null)
    }

    fun reconcilePhotoSelection() {
        val state = sessionState()
        if (state?.phase != WifiRemotePhase.Ready || !state.photoBrowser.open) {
            clearPendingBatchRetry()
            clearPhotoSelection()
            selectedGeneration = null
            closePhoto()
        } else {
            val generation = state.photoBrowser.browserGeneration
            if (pendingBatch?.generation?.let { it != generation } == true) {
                clearPendingBatchRetry()
            }
            if (selectedGeneration != null && selectedGeneration != generation) {
                // The catalog was refreshed or reopened: previous selections are stale.
                clearPhotoSelection()
            }
            selectedGeneration = generation
        }
    }

    /**
     * Browse-only mode: this connection exists to download photos, not to remote-shoot.
     * Set by the screen; drives both the auto-enter effect and back navigation.
     */
    var browseOnly: Boolean = false

    /**
     * The day list has been shown on this connection (the first catalog read finished, or failed and
     * shows "read again"). From then on a catalog read — refresh — keeps the list on screen instead
     * of covering it with the connection overlay again. Reset with the connection.
     */
    var catalogShown by mutableStateOf(false)
        private set

    /** Marks [catalogShown] once a ready session's browser is open and no longer reading. */
    fun noteCatalogShown() {
        val state = sessionState()
        if (state == null || state.phase != WifiRemotePhase.Ready) {
            catalogShown = false
            return
        }
        val browser = state.photoBrowser
        if (browser.open && (!browser.loading || browser.failed)) catalogShown = true
    }

    /** Guards the browse-only auto-enter so it fires once per connection, not after every close. */
    private var autoEnteredBrowser = false

    /**
     * Auto-opens the photo browser once per connection while in browse-only mode. Leaving
     * the browser deliberately (back) must strand the user on a "no live view" Ready
     * screen — so the effect never re-opens it while Ready holds. The once-flag is bound
     * to the session lifecycle, not just to non-Ready phases: any observation outside a
     * live Ready session (Closing/Failed/Idle, or the registry entry fully removed after
     * cleanup) resets it, so the next connection auto-enters again even when no
     * intermediate transition state was ever observed.
     */
    fun maybeAutoEnterBrowser() {
        val state = sessionState()
        if (state?.purpose != WifiSessionPurpose.Browse || state.phase != WifiRemotePhase.Ready) {
            autoEnteredBrowser = false
            catalogShown = false
            return
        }
        if (!browseOnly || !controller.ownsVisit(visit) || autoEnteredBrowser ||
            state.photoBrowser.open || !state.canTransferImages
        ) return
        autoEnteredBrowser = true
        controller.browseDates(identifier)
    }

    /**
     * Back: viewer -> grid; a day's grid -> the day list (confirm before clearing a selection);
     * a remaining selection -> cleared; then the existing exit. While a load or transfer runs the screen cannot
     * be left, and that is now said out loud ([backBlockedNotice]) instead of ignoring the press.
     */
    fun navigateBack(onClose: () -> Unit) {
        noteBatchCompletion()
        val state = sessionState()
        val browser = state?.photoBrowser
        when {
            browseOnly && !controller.ownsVisit(visit) -> disconnectAndExit(onClose = onClose)
            viewedPhotoIndex != null -> closePhoto()
            browser?.open == true && browser.dateKey != null -> {
                if (browser.loading || state.imageTransfer.busy) backBlockedNotice = true
                else if (selectedPhotoIds.isNotEmpty()) confirmClearSelectionBack = true
                else controller.showDates(identifier)
            }
            selectedPhotoIds.isNotEmpty() -> clearPhotoSelection()
            browser?.open == true && !browseOnly -> controller.leavePhotoBrowser(identifier)
            browser?.open == true && state.imageTransfer.busy -> backBlockedNotice = true
            browseOnly -> disconnectAndExit(onClose = onClose)
            else -> onClose()
        }
    }

    override fun onCleared() {
        stopBatchObservation()
        controller.onRemoteScreenDisposed(visit)
    }

    // ---- Viewer metadata (M7) ---------------------------------------------------------------------

    /**
     * Asks for the metadata of the capture the viewer shows. With [extended] JPEGs also get their
     * shooting parameters (a 64 KB read of the original, after the loader's 250 ms debounce); the
     * viewer asks for it whenever a photo is shown and the pager is at rest, whether the details are
     * visible or not ([viewerWantsExtendedMetadata]). Without it only the free catalog data, which
     * also cancels a pending extended read. The controller cancels the previous unfinished read, so
     * calling this after every settled swipe is enough. No-op while the viewer is closed.
     */
    internal fun showViewerMetadata(extended: Boolean) {
        val capture = viewedCapture() ?: return
        controller.loadMetadata(identifier, capture.metadataHandle, extended)
    }

    /** Stops a pending extended read but keeps what is shown (the pager started a swipe). */
    internal fun pauseViewerMetadata() {
        controller.pauseMetadata(identifier)
    }

    /** Stops any pending metadata read and resets it (viewer closed or left composition). */
    internal fun stopViewerMetadata() {
        controller.cancelMetadata(identifier)
    }
}

@Composable
fun WifiRemoteScreen(viewModel: WifiRemoteViewModel, onConnect: (String) -> Unit,
                     onWifiSettings: () -> Unit,
                     onClose: () -> Unit,
                     isExperimentalNoticeAcknowledged: () -> Boolean,
                     onAcknowledgeExperimentalNotice: () -> Unit,
                     onConnectAutomatically: () -> Unit = {},
                     autoConnectOnEntry: Boolean = false,
                     onAutoEntryConsumed: () -> Unit = {},
                     wifiSettingsLabel: String = stringResource(Res.string.wifi_remote_settings),
                     networkPermissionMessage: String = stringResource(Res.string.wifi_remote_permission),
                     openingSessionMessage: String = stringResource(Res.string.wifi_remote_opening),
                     onAppSettings: (() -> Unit)? = null,
                     onVpnSettings: (() -> Unit)? = null,
                     downloadFormat: WifiDownloadFormatSetting = WifiDownloadFormatSetting.Default,
                     gridOptions: WifiGridOptions = WifiGridOptions(),
                     onGridOptionsChange: (WifiGridOptions) -> Unit = {},
                     onDownloadPhotos: (List<WifiPhotoDownload>) -> Unit = { downloads ->
                         viewModel.controller.downloadPhotos(viewModel.identifier, downloads)
                     },
                     /**
                      * The single-photo viewer's portrait details drawer was opened (true, called
                      * from the opening gesture, before the drawer's first frame) or closed (false).
                      * Diagnostics hook (frame timing); see [WifiPhotoViewer].
                      */
                     onViewerDetailsVisibleChanged: (Boolean) -> Unit = {},
                     /**
                      * The page's single message queue. The platform entry owns it, so its own
                      * results (a refused connection, a settings screen that cannot open) and the
                      * page's copy confirmations share one host and never stack two bars.
                      */
                     messages: GlassSnackbarHostState = rememberGlassSnackbarHostState(),
) {
    var noticeAcknowledged by remember { mutableStateOf(isExperimentalNoticeAcknowledged()) }
    val controller = viewModel.controller
    val sessions by controller.sessions.collectAsState()
    val owner by controller.owner.collectAsState()
    val id = viewModel.identifier.uppercase()
    val state = sessions[id]?.wifiRemote?.takeIf { it.purpose == WifiSessionPurpose.Browse } ?: WifiRemoteState()
    val ready = state.phase == WifiRemotePhase.Ready
    val otherCamera = owner != null && owner != id
    // Refusing an occupied entry also consumes automatic connection for this route.
    // The controls become available when the owner leaves, without starting a connection.
    var autoConnectAttempted by rememberSaveable(id) { mutableStateOf(false) }
    // A manual address retry: set when the connection controls submit an address, cleared by an
    // automatic connection. Kept per visit only — a restored page never replays the request.
    var manualAttempt by remember(viewModel.visit) { mutableStateOf(false) }
    // The user sent this failure card away (to edit the address); a new attempt shows it again.
    var failureCardDismissed by remember(viewModel.visit, state.phase, state.failure) {
        mutableStateOf(false)
    }
    val backToCamera = stringResource(Res.string.review_back_to_camera)
    val editAddressRetry = stringResource(Res.string.review_edit_address_retry)
    // Another camera holds the Wi-Fi: the address is not what failed, so there is nothing to edit.
    val editAndRetry = manualAttempt && !otherCamera
    // The controls submit through these two: only an address the user typed marks the attempt
    // as manual, so its failure card can offer to edit the address on this page.
    val submitManual: (String) -> Unit = {
        manualAttempt = true
        failureCardDismissed = false
        onConnect(it)
    }
    val submitAutomatic: () -> Unit = {
        manualAttempt = false
        failureCardDismissed = false
        onConnectAutomatically()
    }
    LaunchedEffect(viewModel) {
        controller.reuseVisit(viewModel.visit)
    }
    LaunchedEffect(noticeAcknowledged, state.phase, otherCamera) {
        entryLog.i {
            "Wi-Fi entry purpose=Browse notice=$noticeAcknowledged phase=${state.phase} " +
                "otherCamera=$otherCamera auto=$autoConnectOnEntry attempted=$autoConnectAttempted"
        }
        val shouldConnect = shouldAutoConnectOnEntry(
            autoConnectOnEntry, autoConnectAttempted, noticeAcknowledged,
            controller.supportsAutomaticConnection, state.phase, otherCamera,
        )
        val blocked = autoConnectOnEntry && !autoConnectAttempted && noticeAcknowledged &&
            controller.supportsAutomaticConnection && otherCamera
        if (shouldConnect || blocked) {
            autoConnectAttempted = true
            onAutoEntryConsumed()
            if (shouldConnect) {
                manualAttempt = false
                failureCardDismissed = false
                onConnectAutomatically()
            }
        }
    }
    val close = { viewModel.disconnectAndExit(onClose = onClose) }
    val browserStateHolder = rememberSaveableStateHolder()
    // Browse-only: as soon as the session is ready, walk straight into the day list — there is
    // no live view or shutter to show first. The once-per-connection guard lives in the
    // ViewModel: leaving the browser (back) must not re-open it.
    viewModel.browseOnly = true
    LaunchedEffect(ready, state.photoBrowser.open, state.canTransferImages, noticeAcknowledged) {
        if (noticeAcknowledged) viewModel.maybeAutoEnterBrowser()
    }
    LaunchedEffect(ready, state.photoBrowser.open, state.photoBrowser.loading, state.photoBrowser.dates) {
        viewModel.noteCatalogShown()
    }
    LaunchedEffect(
        ready,
        state.photoBrowser.open,
        state.photoBrowser.photos,
        state.photoBrowser.loading,
        state.photoBrowser.browserGeneration
    ) {
        viewModel.reconcilePhotoSelection()
    }
    // The connection overlay (automatic connection only): the frame is a pure mapping of the
    // controller state; the green "ready" frame is held briefly after the catalog read.
    // A failure card closed for the manual-address retry stays closed until the next phase or
    // failure. The manual fields stay expanded across the visit's pages, not only in one branch.
    var manualSetup by rememberSaveable(id) { mutableStateOf(false) }
    val frame = if (!controller.supportsAutomaticConnection) null else wifiConnectionFrame(
        state,
        awaitingAutoConnect = autoConnectOnEntry && !autoConnectAttempted && noticeAcknowledged && !otherCamera,
        catalogShown = viewModel.catalogShown,
    )?.takeUnless { it is WifiConnectionFrame.Failed && failureCardDismissed }
    val shownFrame = rememberShownWifiConnectionFrame(frame, ready, catalogFailed = state.photoBrowser.failed)
    val showViewer = shownFrame == null && viewModel.viewedPhotoIndex != null && ready && state.photoBrowser.open
    val handoffKey = rememberToolConnectionHandoff(
        visit = viewModel.visit,
        cardVisible = shownFrame.isToolConnectionCard() && noticeAcknowledged && !otherCamera &&
            !viewModel.confirmClearSelectionBack,
    )
    val sceneHost = LocalSceneTransitionHost.current
    val photoSceneAvailable = ready && state.photoBrowser.open && state.photoBrowser.dateKey != null &&
        !state.photoBrowser.failed && owner == id && shownFrame == null && noticeAcknowledged &&
        LocalGlassNavigationTarget.current
    DisposableEffect(sceneHost, viewModel.visit, photoSceneAvailable) {
        onDispose { if (photoSceneAvailable) sceneHost?.cancelPhoto() }
    }
    val capturePhotoReturn = {
        val key = viewModel.viewedCapture()?.id?.let(SceneKey::Photo)
        if (key != null && controller.ownsVisit(viewModel.visit)) {
            sceneHost?.capturePhoto(key, returning = true)
        } else {
            sceneHost?.cancelPhoto()
        }
    }
    val attemptLeave = remember(viewModel.visit) { WifiAttemptLeave() }
    // Shared by the Progress card's Cancel, the Disconnect button and system Back: while this
    // visit is really connecting, leaving ends the attempt as the user's own request. The
    // ownership snapshot is taken before the visit retires, so an old visit can close its own
    // page but never notify the camera or end a newer owner.
    val cancelAttemptAndLeave = {
        if (attemptLeave.take()) {
            sceneHost?.cancelPhoto()
            val ownedVisit = controller.ownsVisit(viewModel.visit)
            viewModel.disconnectAndExit(userCancelledConnection = true) {
                sceneHost.closeToolHandoff(handoffKey, ownedVisit, onClose)
            }
        }
    }
    // Judged at the moment of the Back on the latest controller snapshot plus the card actually
    // on screen — a stale Progress closure must not mark a visit that already reached Ready.
    val connectionInProgress = {
        val published = controller.sessions.value[id]?.wifiRemote ?: WifiRemoteState()
        wifiBackCancelsConnection(
            entry = controller.entryState(id, published),
            identifier = id,
            owner = controller.owner.value,
            purpose = viewModel.visit.purpose,
            visitActive = !viewModel.visit.isRetired,
            visitOwnsSession = controller.ownsVisit(viewModel.visit),
            catalogShown = viewModel.catalogShown,
            shownFrame = shownFrame,
        )
    }
    val back = {
        val ownedVisit = controller.ownsVisit(viewModel.visit)
        if (viewModel.viewedPhotoIndex != null && ownedVisit) {
            capturePhotoReturn()
        } else {
            sceneHost?.cancelPhoto()
        }
        if (connectionInProgress()) {
            cancelAttemptAndLeave()
        } else {
            val interrupted = sceneHost?.active?.value?.takeIf { handoffKey != null && it.key == handoffKey }
            viewModel.navigateBack { sceneHost.closeToolHandoff(handoffKey, ownedVisit, onClose) }
            // The back ladder may stay on this screen (for example during a catalog read).
            if (interrupted != null && sceneHost.active.value === interrupted) sceneHost.cancel()
        }
    }
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = true,
        // A cancelled attempt is already leaving; a second Back must not leave twice.
        onBackCompleted = { if (!attemptLeave.started) back() },
    )
    var viewerWasShown by remember { mutableStateOf(false) }
    SideEffect { viewerWasShown = showViewer }
    GlassBackground(contentIsBackdropSource = !state.photoBrowser.open) {
        if (state.photoBrowser.open) BackdropPause(BackdropPauseReason.PhotoBrowser)
        val settled = rememberCompositionSettled()
        if (viewModel.confirmClearSelectionBack) {
            CapsuleDialog(
                onDismissRequest = viewModel::cancelClearSelectionBack,
                title = stringResource(Res.string.wifi_remote_clear_selection_title),
                message = stringResource(Res.string.wifi_remote_clear_selection_back),
                dismiss = DialogAction(stringResource(Res.string.cancel_button), viewModel::cancelClearSelectionBack),
                confirm = DialogAction(
                    stringResource(Res.string.wifi_remote_clear_selection_confirm),
                    viewModel::confirmClearSelectionAndBack,
                ),
                destructive = true,
            )
        }
        // First entry: the one-time notice is a dialog over a blank glass background, never over the
        // manual connection controls. Continuing starts the automatic connection straight into the
        // overlay; the controls page only appears where automatic connection cannot run.
        if (!noticeAcknowledged) {
            WifiRemoteExperimentalNotice(
                onContinue = {
                    onAcknowledgeExperimentalNotice()
                    noticeAcknowledged = true
                },
                onCancel = close,
            )
        }
        when {
            !noticeAcknowledged && controller.supportsAutomaticConnection && autoConnectOnEntry && !otherCamera -> Unit

            shownFrame != null -> WifiConnectionOverlay(
                frame = shownFrame,
                networkPermissionMessage = networkPermissionMessage,
                // Cancel, the Disconnect button below and system Back while the attempt is really
                // running all end it the same way: the user's own request, then the device page.
                // Leaving a failure stays a plain close (entering again is the retry).
                onCancel = cancelAttemptAndLeave,
                onDismiss = close,
                onAppSettings = onAppSettings,
                onWifiSettings = onWifiSettings,
                onVpnSettings = onVpnSettings,
                modifier = Modifier.systemBarsPadding(),
                totalSteps = WifiConnectStep.entries.size,
                enterCard = settled,
                handoffKey = handoffKey,
                // Both the background and the return button leave for the camera page.
                dismissLabel = backToCamera,
                retryLabel = editAddressRetry.takeIf { editAndRetry },
                onRetry = if (editAndRetry) ({
                    // Only this card closes. The manual fields open on the same page with the
                    // address as it was; nothing is started until the user taps Connect again.
                    failureCardDismissed = true
                    manualSetup = true
                }) else null,
            )

            showViewer ->
                WifiPhotoViewer(
                    state, viewModel, onDownloadPhotos, downloadFormat,
                    onRedownload = { downloads -> viewModel.controller.redownloadPhotos(viewModel.identifier, downloads) },
                    onDetailsVisibleChanged = onViewerDetailsVisibleChanged,
                    onClose = {
                        capturePhotoReturn()
                        viewModel.closePhoto()
                    },
                )

            state.photoBrowser.open -> {
                // A return from the viewer keeps the existing immediate handoff to the grid.
                val enterBrowser = remember { settled && !viewerWasShown }
                MotionEnter(enterBrowser, shiftY = MotionTokens.PanelShift) {
                    Scaffold(
                        containerColor = Color.Transparent,
                        contentWindowInsets = WindowInsets.statusBars,
                        topBar = {
                            WifiPhotoBrowserTopBar(state, viewModel, gridOptions, onGridOptionsChange, onBack = back)
                        },
                    ) { padding ->
                        Box(Modifier.fillMaxSize().padding(padding)) {
                            browserStateHolder.SaveableStateProvider("photos-${viewModel.identifier}") {
                                WifiPhotoBrowser(
                                    state, viewModel, onDownloadPhotos, downloadFormat, gridOptions,
                                    onGridOptionsChange = onGridOptionsChange,
                                )
                            }
                        }
                    }
                }
            }

            else -> WifiConnectionControls(
                state = state, viewModel = viewModel, otherCamera = otherCamera,
                onConnect = submitManual, onConnectAutomatically = submitAutomatic,
                manual = manualSetup, onToggleManual = { manualSetup = !manualSetup },
                onWifiSettings = onWifiSettings, onBack = back,
                onDisconnect = { if (connectionInProgress()) cancelAttemptAndLeave() else back() },
                wifiSettingsLabel = wifiSettingsLabel,
                networkPermissionMessage = networkPermissionMessage,
                openingSessionMessage = openingSessionMessage,
                onAppSettings = onAppSettings,
                onVpnSettings = onVpnSettings,
                onCopied = { messages.show(it) },
            )
        }
        // The page's message host. It is not part of any branch above, and it waits while a modal
        // overlay (dialog, bottom sheet) has the page; the message appears once that overlay closes.
        if (LocalGlassOverlayHost.current?.hasOverlay != true) GlassSnackbarHost(messages)
    }
}

@Composable
internal fun rememberShownWifiConnectionFrame(
    frame: WifiConnectionFrame?, ready: Boolean, catalogFailed: Boolean = false,
): WifiConnectionFrame? {
    var readingCatalog by remember { mutableStateOf(false) }
    var holdReady by remember { mutableStateOf(false) }
    LaunchedEffect(frame, ready, catalogFailed) {
        when {
            // The first catalog read failed: no green frame, and a hold that was running ends here.
            catalogFailed -> {
                readingCatalog = false
                holdReady = false
            }
            frame == WifiConnectionFrame.Progress(WifiConnectStep.ReadCatalog) -> readingCatalog = true
            frame == null && readingCatalog && ready -> {
                readingCatalog = false
                holdReady = true
                delay(CONNECTION_READY_HOLD_MS)
                holdReady = false
            }
            frame != null || !ready -> {
                readingCatalog = false
                holdReady = false
            }
        }
    }
    return shownWifiConnectionFrame(frame, readingCatalog, holdReady, ready, catalogFailed)
}

/**
 * The plain connection page: the manual / non-automatic path (IP entry, manual network join) and
 * the rare idle state outside the overlay (another camera holds Wi-Fi, a finished session). The
 * automatic path never stops here — its progress is the overlay. [manual] and [onToggleManual]
 * belong to the page (the expanded state survives the overlay and back), the address to the
 * ViewModel, so a failed manual attempt can return here with everything as it was.
 */
@Composable
private fun WifiConnectionControls(
    state: WifiRemoteState,
    viewModel: WifiRemoteViewModel,
    otherCamera: Boolean,
    onConnect: (String) -> Unit,
    onConnectAutomatically: () -> Unit,
    manual: Boolean,
    onToggleManual: () -> Unit,
    onWifiSettings: () -> Unit,
    onBack: () -> Unit,
    onDisconnect: () -> Unit,
    wifiSettingsLabel: String,
    networkPermissionMessage: String,
    openingSessionMessage: String,
    onAppSettings: (() -> Unit)?,
    onVpnSettings: (() -> Unit)?,
    onCopied: (String) -> Unit,
) {
    val controller = viewModel.controller
    val id = viewModel.identifier.uppercase()
    val scroll = rememberScrollState()
    val shutdownMessage = when (state.wifiShutdown) {
        WifiShutdownStatus.Requested -> Res.string.wifi_remote_shutdown_requested
        WifiShutdownStatus.Unavailable -> Res.string.wifi_remote_shutdown_unavailable
        WifiShutdownStatus.Unconfirmed -> Res.string.wifi_remote_shutdown_unconfirmed
        WifiShutdownStatus.NotRequested -> null
    }
    GlassScrollingScaffold(
        topBar = {
            GlassTopBar(
                title = stringResource(Res.string.wifi_remote_title),
                scrolled = scroll.isScrolledUnderTopBar,
                navigationIcon = {
                    GlassIconButton(
                        painterResource(Res.drawable.arrow_back_24px),
                        contentDescription = stringResource(Res.string.back),
                        onClick = onBack,
                    )
                },
            )
        },
    ) { padding ->
        WifiConnectFallbackContent(
            state = state,
            supportsAutomaticConnection = controller.supportsAutomaticConnection,
            supportsManualSetup = controller.supportsManualSetup,
            supportsAddressDiscovery = controller.supportsAddressDiscovery,
            host = viewModel.host,
            onHostChange = { viewModel.host = it.take(64) },
            manual = manual,
            onToggleManual = onToggleManual,
            onAutoConnect = onConnectAutomatically,
            onManualConnect = { onConnect(viewModel.host) },
            onWifiSettings = onWifiSettings,
            onContinueManualJoin = { controller.continueManualConnection(viewModel.visit) },
            onDisconnect = onDisconnect,
            networkPermissionMessage = networkPermissionMessage,
            onCopied = onCopied,
            modifier = Modifier.fillMaxSize(),
            contentPadding = padding,
            scrollState = scroll,
            notice = if (otherCamera) stringResource(Res.string.wifi_remote_other_camera) else null,
            connectionBlocked = otherCamera,
            onAppSettings = onAppSettings,
            onVpnSettings = onVpnSettings,
            wifiSettingsLabel = wifiSettingsLabel,
            openingSessionMessage = openingSessionMessage,
            idleMessage = shutdownMessage?.let { stringResource(it) },
        ) {
            if (state.canTransferImages) {
                CapsuleButton(
                    text = stringResource(Res.string.wifi_remote_browse),
                    onClick = { if (controller.ownsVisit(viewModel.visit)) controller.browseDates(id) },
                    role = CapsuleRole.Tonal,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Text(
                    stringResource(Res.string.wifi_remote_browse_unsupported),
                    style = AlphaType.Body,
                    color = AlphaTheme.colors.textPrimary,
                )
            }
        }
    }
}

/**
 * Whether a completed system Back on [identifier]'s page should end the connection attempt the
 * way the Cancel button does, instead of the page's normal back ladder.
 *
 * True only while this visit is really connecting — the phases that own a preparation job, or the
 * first catalog read still covered by its cancellable progress card (Browse), including the
 * manual path once it prepares, joins or opens the session. Idle (no attempt yet), Ready (the
 * 400 ms hold is not an attempt), Failed, Unsupported and Closing keep the old semantics: a
 * failed card is left with a plain close, and a ready remote session is never cancelled by Back.
 *
 * [entry] must be the latest controller entry state, [shownFrame] the card actually on screen,
 * [visitOwnsSession] the controller's claim that this visit is the bound attempt, and
 * [visitActive] read before the visit retires; a page whose visit retired, that is not the
 * owner, or whose purpose differs never cancels. This also keeps a stale page of the same
 * camera from ending a newer visit's attempt.
 */
internal fun wifiBackCancelsConnection(
    entry: WifiRemoteState,
    identifier: String,
    owner: String?,
    purpose: WifiSessionPurpose,
    visitActive: Boolean,
    visitOwnsSession: Boolean,
    catalogShown: Boolean,
    shownFrame: WifiConnectionFrame?,
): Boolean {
    if (!visitActive) return false
    if (owner != null && !owner.equals(identifier, ignoreCase = true)) return false
    if (entry.purpose != purpose) return false
    return when (entry.phase) {
        // The synthetic first-entry card can retire this visit (no late connection may land) even
        // while no preparation job exists yet; without an owner there is no one to notify. It is
        // deliberately not tied to ownership: at this point no attempt exists yet.
        WifiRemotePhase.Idle -> shownFrame is WifiConnectionFrame.Progress
        WifiRemotePhase.PreparingCamera,
        WifiRemotePhase.AwaitingNetworkApproval,
        WifiRemotePhase.AwaitingManualNetwork,
        WifiRemotePhase.JoiningNetwork,
        WifiRemotePhase.OpeningSession,
        -> visitOwnsSession
        // Only the first catalog read (before the day list was ever shown) is covered by a
        // cancellable card; later refreshes keep the browser's busy ladder ("cannot leave yet").
        WifiRemotePhase.Ready -> visitOwnsSession && !catalogShown &&
            shownFrame == WifiConnectionFrame.Progress(WifiConnectStep.ReadCatalog)
        WifiRemotePhase.Closing,
        WifiRemotePhase.Failed,
        -> false
    }
}

/**
 * One-shot latch for the cancel-and-leave path: the Progress card's Cancel, the Disconnect button
 * and system Back can arrive in the same frame, but the page leaves and the camera is notified at
 * most once. Main-thread only; deliberately not snapshot state (it must not recompose anything).
 */
internal class WifiAttemptLeave {
    var started: Boolean = false
        private set

    fun take(): Boolean {
        if (started) return false
        started = true
        return true
    }
}
