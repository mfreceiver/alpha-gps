package com.sasch.cameragps.sharednew.remote.wifi

import androidx.compose.ui.graphics.ImageBitmap
import com.diamondedge.logging.logging
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Built off the caller thread; exclusively owned by the current browser generation afterward. */
internal class RestoredHistoryIndex {
    private val all = mutableMapOf<WifiPhotoDownload, Pair<WifiDownloadHistoryIdentity, MediaFingerprint?>>()
    private val byMediaId = mutableMapOf<Long, MutableMap<WifiPhotoDownload, Pair<WifiDownloadHistoryIdentity, MediaFingerprint?>>>()
    private val unknown = mutableMapOf<WifiPhotoDownload, Pair<WifiDownloadHistoryIdentity, MediaFingerprint?>>()

    fun add(photo: WifiPhotoDownload, record: Pair<WifiDownloadHistoryIdentity, MediaFingerprint?>) {
        all[photo] = record
        val id = record.second?.id
        if (id == null) unknown[photo] = record else byMediaId.getOrPut(id) { mutableMapOf() }[photo] = record
    }

    fun remove(photo: WifiPhotoDownload) {
        val record = all.remove(photo) ?: return
        val id = record.second?.id
        if (id == null) unknown.remove(photo) else byMediaId[id]?.let { entries ->
            entries.remove(photo)
            if (entries.isEmpty()) byMediaId.remove(id)
        }
    }

    suspend fun candidates(ids: Set<Long>?): Map<WifiPhotoDownload, Pair<WifiDownloadHistoryIdentity, MediaFingerprint?>> {
        val result = mutableMapOf<WifiPhotoDownload, Pair<WifiDownloadHistoryIdentity, MediaFingerprint?>>()
        val context = currentCoroutineContext()
        var count = 0
        fun addEntries(entries: Map<WifiPhotoDownload, Pair<WifiDownloadHistoryIdentity, MediaFingerprint?>>) {
            entries.forEach { (photo, record) ->
                if (count++ % 128 == 0) context.ensureActive()
                result[photo] = record
            }
        }
        if (ids == null) addEntries(all) else {
            addEntries(unknown)
            ids.forEach { id ->
                context.ensureActive()
                byMediaId[id]?.let(::addEntries)
            }
        }
        return result
    }
}

internal interface WifiRemoteConnection {
    val cameraName: String
    val deviceInfo: PtpDeviceInfo? get() = null
    val canCapture: Boolean
    val canFocus: Boolean get() = false
    val canRecordMovie: Boolean get() = false
    val canReadProperties: Boolean get() = false
    val canWriteProperties: Boolean get() = false
    val canTransferImages: Boolean get() = false
    val canConvertHeif: Boolean get() = false
    val photoHandlesSurviveModeSwitch: Boolean get() = true

    /**
     * Enumerates the whole card and returns its days (newest first, unknown last) without showing any
     * day: nothing is addressable until [dayPhotos] (except day cover thumbnails).
     */
    suspend fun openCatalog(): List<DateGroup> = error("Photo browsing unavailable")

    /**
     * Every photo of a single day from the enumerated catalog (unpaged: offset 0, no `hasMore`);
     * becomes the displayed set that thumbnails and previews are limited to.
     */
    suspend fun dayPhotos(dateKey: String): CameraPhotoPage =
        error("Photo browsing unavailable")

    suspend fun photoThumbnail(handle: Long, stats: ThumbnailStatsSink? = null): ImageBitmap? = null
    suspend fun photoPreview(handle: Long): ImageBitmap? = null

    /**
     * The first [length] bytes of the original of a displayed photo (for EXIF), or `null` when this
     * connection cannot read partial data. Failures throw; they never affect other operations.
     */
    suspend fun photoMetadataHead(handle: Long, length: Int): ByteArray? = null
    suspend fun downloadPhoto(
        handle: Long,
        format: WifiPhotoDownloadFormat,
        onProgress: (WifiImageTransferState) -> Unit
    ): WifiImageTransferState =
        WifiImageTransferState(WifiImageTransferStatus.Failed)

    fun historyIdentities(camera: String): Map<WifiPhotoDownload, WifiDownloadHistoryIdentity> = emptyMap()
    fun historyIdentitiesSnapshot(camera: String): suspend () -> Map<WifiPhotoDownload, WifiDownloadHistoryIdentity> =
        { historyIdentities(camera) }
    fun configureDownloadHistory(camera: String, history: DownloadHistory?) {}

    suspend fun closePhotoBrowser() {}

    /**
     * One-shot battery percentage (0..100) from the camera, `null` when the camera does not expose
     * it or the read failed. Best-effort and never throws.
     */
    suspend fun readBatteryPercent(): Int? = null

    /** End transfer mode without reopening a shooting session during teardown. */
    suspend fun prepareToDisconnect() = closePhotoBrowser()

    /**
     * Whether this connection exposes a live-view stream at all. Browse-only sessions
     * never start the live-view HTTP stream; the controller reports the preview as
     * [WifiPreviewStatus.Unavailable] instead of collecting an immediately-complete flow.
     */
    val hasLiveViewStream: Boolean get() = true
    val images: Flow<ImageBitmap>
    val liveViewFrames: Flow<WifiLiveViewFrame> get() = images.map { WifiLiveViewFrame(it) }
    fun liveViewFrames(diagnostics: WifiLiveViewDiagnostics): Flow<WifiLiveViewFrame> = liveViewFrames
    val lost: Flow<Unit>
    fun networkLost() {}
    val isPtpOpen: Boolean get() = true
    val propertyChangedEvents: Flow<Unit> get() = emptyFlow()
    suspend fun probeProperties(): PropertyProbeStatus = PropertyProbeStatus.Unsupported
    suspend fun readShootingProperties(): CameraPropertiesSnapshot? = null
    suspend fun setShootingProperty(
        key: CameraShootingPropertyKey,
        dataType: Int,
        rawValue: Long,
    ): PropertyWriteStatus = PropertyWriteStatus.Unsupported
    suspend fun focus(): RemoteActionStatus = RemoteActionStatus.Rejected
    suspend fun toggleMovieRecord(): RemoteActionStatus = RemoteActionStatus.Rejected
    suspend fun capture(): WifiCaptureStatus
    suspend fun turnOffWifi(): WifiShutdownStatus = WifiShutdownStatus.NotRequested
    suspend fun close()
}

internal fun interface WifiRemoteConnector {
    val supportsAddressDiscovery: Boolean get() = false

    /** A blank host requests address discovery when supported. */
    suspend fun open(host: String, scope: CoroutineScope): WifiRemoteConnection

    suspend fun open(
        host: String,
        scope: CoroutineScope,
        purpose: WifiSessionPurpose,
    ): WifiRemoteConnection = open(host, scope)
}

/**
 * Deliberately not a `fun interface` and without a default for [phonePreconditions]: every
 * implementation (including wrappers) must state whether it forwards the phone radio checks, so a
 * wrapper can no longer silently drop them and bypass the controller's preflight.
 */
internal interface WifiAutomaticConnector {
    suspend fun open(identifier: String, scope: CoroutineScope, onPhase: (WifiRemotePhase) -> Unit): WifiRemoteConnection

    suspend fun open(
        identifier: String,
        scope: CoroutineScope,
        purpose: WifiSessionPurpose,
        onPhase: (WifiRemotePhase) -> Unit,
    ): WifiRemoteConnection = open(identifier, scope, onPhase)

    /**
     * Phone-side preconditions the controller checks before anything else; null only when the
     * connector has no radio to ask. [AutomaticWifiRemoteConnector] exposes its [WifiPreconditions]
     * so the controller can fail fast without touching the camera's BLE control takeover.
     */
    val phonePreconditions: WifiPreconditions?
}

internal interface WifiManualSetupConnector {
    suspend fun prepare(identifier: String): CameraWifiCredentials?
    suspend fun open(
        credentials: CameraWifiCredentials,
        scope: CoroutineScope
    ): WifiRemoteConnection

    suspend fun open(
        credentials: CameraWifiCredentials,
        scope: CoroutineScope,
        purpose: WifiSessionPurpose,
    ): WifiRemoteConnection = open(credentials, scope)
}

internal class WifiRemoteConnectException(
    val failure: WifiRemoteFailure,
    cause: Throwable? = null
) :
    Exception("Wi-Fi remote connection failed", cause)

data class WifiPhotoPreview(
    val handle: Long,
    val image: ImageBitmap? = null,
    val loading: Boolean = true
)

/** A single route visit. The controller binds it to a session attempt when it accepts the entry. */
class WifiRemoteVisit(identifier: String, val purpose: WifiSessionPurpose) {
    val identifier = identifier.uppercase()
    internal var retired = false

    /** The page that created this visit has left, so its late results must stay silent. */
    val isRetired: Boolean
        get() = retired
}

enum class WifiEntryResult {
    Started, Reused, OtherCamera, DownloadBusy, Interrupted, SetupUnavailable, SessionChanged,
}

/** App-owned, Main.immediate-confined. Images stay separate from per-camera session state. */
class WifiRemoteController internal constructor(
    private val scope: CoroutineScope,
    private val registry: CameraSessionRegistry,
    private val connector: WifiRemoteConnector,
    private val claimControls: suspend (String) -> Unit,
    private val releaseControls: (String) -> Unit,
    private val automaticConnector: WifiAutomaticConnector? = null,
    private val manualSetupConnector: WifiManualSetupConnector? = null,
    private val backgroundDownloadTimeoutMs: Long = 30 * 60 * 1_000L,
    /** Receives (identifier, model, firmware) once when a session has camera identification. */
    private val onDeviceInfoRead: (String, String?, String?) -> Unit = { _, _, _ -> },
    /**
     * Told, just before the attempt on a device is cancelled, that the user asked to end it
     * ([disconnectOnUserRequest]): the connection overlay's Cancel or system Back while the
     * attempt is still in progress. The camera preparation uses it to tell the user's decision
     * from every other way an attempt ends; the default hears nothing.
     */
    private val onUserCancelRequested: (String) -> Unit = {},
    /** Where the thumbnail letterbox diagnostics scan runs (a child of the loader); tests swap it. */
    private val diagnosticsDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val letterboxScan: (IntArray, Int, Int, () -> Unit) -> LetterboxBarCounts =
        { pixels, width, height, checkpoint -> letterboxBarCounts(pixels, width, height, checkpoint) },
    /** Delay without a newly decoded live-view frame before freezing the last frame and marking `liveViewPaused`. */
    private val liveViewStaleTimeoutMs: Long = 2_000L,
    private val downloadHistory: DownloadHistory? = null,
    private val historyDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val initialHistoryTimeoutMs: Long = 2_000L,
    private val historyTimeoutDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val log = logging("WifiRemoteController")

    /** Wi-Fi photo-browser thumbnail diagnostics (see ThumbnailDiagnostics.kt). */
    private val thumbLog = logging("AlphaThumb")

    /**
     * Letterbox scans run here, detached from every loader (a SupervisorJob: a scan can never fail a
     * loader) and tracked in [diagnosticJobs] (main-thread only) so [cancelDiagnostics] can stop them.
     */
    private val diagnosticsScope = CoroutineScope(SupervisorJob() + diagnosticsDispatcher)
    // A stuck provider must not become a child that delays the browser's cancellation.
    // Keep the slot until the detached operation actually exits, even after cancellation.
    private val initialHistoryScope = CoroutineScope(SupervisorJob() + historyDispatcher)
    private val initialHistoryLock = Mutex()
    private val diagnosticJobs = ArrayList<Job>()

    private fun cancelDiagnostics() {
        diagnosticJobs.forEach { it.cancel() }
        diagnosticJobs.clear()
    }
    private var attemptPurpose = WifiSessionPurpose.Browse
    private var attempt = 0
    val entryAttempt: Int get() = attempt
    private data class VisitBinding(val visit: WifiRemoteVisit, val attempt: Int)
    private var binding: VisitBinding? = null
    private var foregroundEpoch = 0L
    val supportsAutomaticConnection get() = automaticConnector != null
    val supportsManualSetup get() = manualSetupConnector != null
    val supportsAddressDiscovery get() = connector.supportsAddressDiscovery
    val sessions = registry.sessions
    private val _image = MutableStateFlow<ImageBitmap?>(null)
    val image = _image.asStateFlow()
    private val _liveViewFrame = MutableStateFlow<WifiLiveViewFrame?>(null)
    val liveViewFrame: StateFlow<WifiLiveViewFrame?> = _liveViewFrame.asStateFlow()
    private val _owner = MutableStateFlow<String?>(null)
    val owner = _owner.asStateFlow()
    private var job: Job? = null
    /** True while an attempt's phone preflight runs: nothing has been published or claimed yet. */
    private var preflightActive = false
    private val _thumbnails = MutableStateFlow<Map<Long, ImageBitmap>>(emptyMap())
    val thumbnails = _thumbnails.asStateFlow()
    private val _dateCoverThumbnails = MutableStateFlow<Map<Long, ImageBitmap>>(emptyMap())
    val dateCoverThumbnails = _dateCoverThumbnails.asStateFlow()
    private val _thumbnailsLoading = MutableStateFlow(false)
    /** True while the current page still has thumbnails to fetch (including while paused). */
    val thumbnailsLoading = _thumbnailsLoading.asStateFlow()
    private val _photoPreview = MutableStateFlow<WifiPhotoPreview?>(null)
    val photoPreview = _photoPreview.asStateFlow()
    private var photoPreviewJob: Job? = null
    private var releasePhotoPreviewHold: (() -> Unit)? = null
    private var sessionScope: CoroutineScope? = null
    private var activeConnection: WifiRemoteConnection? = null
    private var controlLinkLost = false
    private var previewJob: Job? = null
    private var photoJob: Job? = null
    private var userDownloadInProgress = false
    private var isForeground = true
    private var backgroundDownloadTimer: Job? = null
    private var backgroundEpoch = 0L

    /** Activity visibility is app-owned, not tied to the browser composition's lifetime. */
    fun onAppVisibilityChanged(visible: Boolean) {
        if (visible && !isForeground) signalMediaChange(null)
        if (!visible && isForeground) foregroundEpoch++
        isForeground = visible
        applyBackgroundPolicy()
    }

    fun ownsVisit(visit: WifiRemoteVisit): Boolean {
        val current = binding ?: return false
        return !visit.retired && current.visit === visit && current.attempt == attempt &&
            _owner.value == visit.identifier && attemptPurpose == visit.purpose
    }

    private fun bindVisit(visit: WifiRemoteVisit) {
        binding?.visit?.takeUnless { it === visit }?.retired = true
        binding = VisitBinding(visit, attempt)
    }

    /** Reattach a visible route that is already showing this purpose (including a retained download). */
    fun reuseVisit(visit: WifiRemoteVisit): Boolean {
        if (!isForeground || visit.retired || _owner.value != visit.identifier ||
            attemptPurpose != visit.purpose || job?.isActive != true
        ) return false
        val phase = registry.get(visit.identifier)?.wifiRemote?.phase
        if (!preflightActive && (phase == null || phase == WifiRemotePhase.Idle ||
                phase == WifiRemotePhase.Failed || phase == WifiRemotePhase.Closing)
        ) return false
        bindVisit(visit)
        return true
    }

    fun exitVisit(visit: WifiRemoteVisit, userCancelledConnection: Boolean = false) {
        val ownsSession = ownsVisit(visit)
        visit.retired = true
        if (!ownsSession) return
        if (userCancelledConnection) disconnectOnUserRequest(visit.identifier, visit.purpose)
        else disconnect(visit.identifier, visit.purpose)
    }

    /** Background disposal preserves an accepted download; both disposal paths retire the visit. */
    fun onRemoteScreenDisposed(visit: WifiRemoteVisit) {
        val ownsSession = ownsVisit(visit)
        visit.retired = true
        if (!ownsSession) return
        binding = null
        if (isForeground) disconnect(visit.identifier, visit.purpose) else applyBackgroundPolicy()
    }

    /** Entry decisions must also see a reserved owner whose preflight has not published a phase. */
    fun entryState(identifier: String, published: WifiRemoteState): WifiRemoteState =
        if (preflightActive && _owner.value.equals(identifier, true)) {
            WifiRemoteState(phase = WifiRemotePhase.PreparingCamera, purpose = attemptPurpose)
        } else published

    private fun cancelBackgroundDownloadTimer() {
        backgroundEpoch++
        backgroundDownloadTimer?.cancel()
        backgroundDownloadTimer = null
    }

    private fun applyBackgroundPolicy() {
        val id = _owner.value ?: return
        when (BackgroundWifiPolicy.decide(isForeground, userDownloadInProgress)) {
            BackgroundWifiPolicy.Action.Keep -> cancelBackgroundDownloadTimer()
            BackgroundWifiPolicy.Action.Close -> disconnect(id)
            BackgroundWifiPolicy.Action.FinishDownload -> {
                if (backgroundDownloadTimer != null) return
                val epoch = backgroundEpoch
                val sessionAttempt = attempt
                backgroundDownloadTimer = scope.launch {
                    delay(backgroundDownloadTimeoutMs)
                    // A cancelled timer must not close a later visit or a new same-camera session.
                    if (epoch == backgroundEpoch && attempt == sessionAttempt &&
                        _owner.value == id && !isForeground && userDownloadInProgress
                    ) {
                        log.w { "Wi-Fi background download retention timed out; attempt=$sessionAttempt" }
                        disconnect(id)
                    }
                }
            }
        }
    }
    /** Background batched thumbnail loader of the current day (independent of [photoJob]). */
    private var thumbJob: Job? = null
    /** Serial cover-thumbnail loader for visible rows of the date list (independent of [photoJob]). */
    private var dateCoverJob: Job? = null
    /**
     * While > 0 (a catalog load, download or screen preview is using the camera's single
     * command queue) the thumbnail loader waits between requests instead of competing.
     */
    private val thumbnailHolds = MutableStateFlow(0)
    /** What the grid currently shows (conflated); only the grouped browser's loader consumes it. */
    private val thumbDemand = MutableStateFlow(ThumbnailDemand(-1, emptyList(), emptyList()))
    private data class CoverDemand(val generation: Long, val handles: List<Long>)
    private val coverDemand = MutableStateFlow(CoverDemand(-1L, emptyList()))
    private val failedCoverHandles = HashSet<Long>()
    /** Monotonic catalog generation: every (re)open or refresh starts a new one. */
    private var browserGeneration = 0L
    /** Full handle index of pages that loaded successfully within the current generation. */
    private var photoCatalog = emptyMap<Long, WifiCameraPhoto>()
    private var previewIndex: PreviewCaptureIndex? = null
    private var sessionSavedDownloads = emptySet<WifiPhotoDownload>()
    private var restoredDownloads = emptySet<WifiPhotoDownload>()
    private var mediaObservationEpoch = 0L
    private var mediaObservationJob: Job? = null
    private var mediaChangeSignals: Channel<Unit>? = null
    private var pendingMediaIds: MutableSet<Long>? = mutableSetOf()

    private fun signalMediaChange(id: Long?) {
        mediaObservationEpoch++
        if (id == null) pendingMediaIds = null else pendingMediaIds?.let { ids ->
            ids.add(id)
            if (ids.size > 256) pendingMediaIds = null
        }
        mediaChangeSignals?.trySend(Unit)
    }

    private fun invalidateRestoredDownloads() {
        mediaObservationEpoch++
        val toRemove = restoredDownloads - sessionSavedDownloads
        restoredDownloads = emptySet()
        val id = _owner.value ?: return
        updateReady(id) { state -> state.copy(photoBrowser = state.photoBrowser.copy(
            savedDownloads = state.photoBrowser.savedDownloads - toRemove
        )) }
    }

    init {
        downloadHistory?.let { history ->
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                history.revision.drop(1).collect {
                    invalidateRestoredDownloads()
                }
            }
        }
    }
    private var captureRequests: Channel<Unit>? = null

    /**
     * Metadata of the photo the viewer shows (see [PhotoMetadataLoader]): basic data at once, EXIF on
     * request through one debounced, cancellable partial read that waits for an idle camera.
     */
    private val metadataLoader = PhotoMetadataLoader(
        scope,
        basicFor = { photoCatalog[it]?.toBasicMetadata() },
        fetchHead = { handle, length -> activeConnection?.photoMetadataHead(handle, length) },
        awaitIdle = { thumbnailHolds.first { it == 0 } },
        hold = ::holdThumbnails,
        release = ::releaseThumbnails,
    )
    val metadata: StateFlow<PhotoMetadataState> = metadataLoader.state
    private var manualJoin: CompletableDeferred<Unit>? = null

    internal fun connect(
        identifier: String,
        host: String,
        purpose: WifiSessionPurpose = WifiSessionPurpose.Browse,
        visit: WifiRemoteVisit? = null,
    ) {
        start(
            identifier, WifiRemotePhase.OpeningSession, purpose = purpose, visit = visit,
            phonePreconditions = automaticConnector?.phonePreconditions,
        ) { _, sessionScope ->
            connector.open(host.trim(), sessionScope, purpose)
        }
    }

    internal fun connectAutomatically(
        identifier: String,
        purpose: WifiSessionPurpose = WifiSessionPurpose.Browse,
        visit: WifiRemoteVisit? = null,
    ) {
        val automatic = automaticConnector ?: return
        start(
            identifier, WifiRemotePhase.PreparingCamera, purpose = purpose, visit = visit,
            phonePreconditions = automatic.phonePreconditions,
        ) { id, sessionScope ->
            automatic.open(id, sessionScope, purpose) { phase ->
                log.i { "Wi-Fi remote attempt=$attempt phase=$phase purpose=$purpose" }
                if (registry.get(id)?.wifiRemote?.phase != WifiRemotePhase.Closing) {
                    registry.updateWifiRemote(id, WifiRemoteState(phase = phase, purpose = purpose))
                }
            }
        }
    }

    /**
     * The failure the phone's radio state implies, or null when everything is satisfied. A check that
     * throws maps like the same failure inside the connector would: a typed
     * [WifiRemoteConnectException] keeps its failure, anything else is a protocol error;
     * cancellation propagates.
     */
    private suspend fun checkPhonePreconditions(radio: WifiPreconditions): WifiRemoteFailure? = try {
        when {
            !radio.isWifiEnabled() -> WifiRemoteFailure.WifiDisabled
            !radio.isLocationEnabled() -> WifiRemoteFailure.LocationServicesRequired
            else -> null
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failed: WifiRemoteConnectException) {
        failed.failure
    } catch (failed: Exception) {
        log.w { "Wi-Fi remote preflight failed: ${failed::class.simpleName}: ${failed.message}" }
        WifiRemoteFailure.ProtocolError
    }

    internal fun prepareManualConnection(
        identifier: String,
        purpose: WifiSessionPurpose = WifiSessionPurpose.Browse,
        visit: WifiRemoteVisit? = null,
    ) {
        val setup = manualSetupConnector ?: return
        start(identifier, WifiRemotePhase.PreparingCamera, purpose = purpose, visit = visit) { id, sessionScope ->
            val credentials = setup.prepare(id)
                ?: throw WifiRemoteConnectException(WifiRemoteFailure.CameraSetupFailed)
            currentCoroutineContext().ensureActive()
            val joined = CompletableDeferred<Unit>()
            manualJoin = joined
            try {
                registry.updateWifiRemote(
                    id, WifiRemoteState(
                        phase = WifiRemotePhase.AwaitingManualNetwork,
                        purpose = purpose,
                        manualNetwork = credentials,
                    )
                )
                log.i { "Wi-Fi remote attempt=$attempt waiting for manual network join" }
                joined.await()
                currentCoroutineContext().ensureActive()
                if (!isForeground) throw WifiRemoteConnectException(WifiRemoteFailure.EntryInterrupted)
                setup.open(credentials, sessionScope, purpose)
            } finally {
                manualJoin = null
            }
        }
    }

    fun continueManualConnection(visit: WifiRemoteVisit) {
        if (ownsVisit(visit)) continueManualConnection(visit.identifier, visit.purpose)
    }

    internal fun continueManualConnection(
        identifier: String,
        expectedPurpose: WifiSessionPurpose = WifiSessionPurpose.Browse,
    ) {
        val current = registry.get(identifier)?.wifiRemote ?: return
        if (isForeground && _owner.value.equals(identifier, true) &&
            attemptPurpose == expectedPurpose && current.purpose == expectedPurpose &&
            current.phase == WifiRemotePhase.AwaitingManualNetwork
        ) {
            registry.updateWifiRemote(
                identifier,
                WifiRemoteState(phase = WifiRemotePhase.OpeningSession, purpose = expectedPurpose),
            )
            manualJoin?.complete(Unit)
        }
    }

    internal suspend fun switchPurpose(
        identifier: String,
        purpose: WifiSessionPurpose,
        host: String? = null,
    ): WifiEntryResult = switchPurpose(WifiRemoteVisit(identifier, purpose), host)

    /** Revalidate after joining the previous attempt. A concurrent winner is never preempted. */
    suspend fun switchPurpose(
        visit: WifiRemoteVisit,
        host: String? = null,
        expectedAttempt: Int = attempt,
        isCurrent: () -> Boolean = { true },
    ): WifiEntryResult {
        val id = visit.identifier
        val purpose = visit.purpose
        val epoch = foregroundEpoch
        fun refusal(): WifiEntryResult? = when {
            !isForeground || epoch != foregroundEpoch || visit.retired || !isCurrent() -> WifiEntryResult.Interrupted
            _owner.value != null && _owner.value != id -> WifiEntryResult.OtherCamera
            userDownloadInProgress || (_owner.value == id && registry.get(id)?.wifiRemote?.imageTransfer?.busy == true) ->
                WifiEntryResult.DownloadBusy
            else -> null
        }
        fun result(value: WifiEntryResult): WifiEntryResult {
            log.i { "Wi-Fi entry purpose=$purpose result=$value attempt=$attempt" }
            return value
        }

        refusal()?.let { return result(it) }
        if (reuseVisit(visit)) return result(WifiEntryResult.Reused)
        if (host == null && !supportsAutomaticConnection && !supportsManualSetup) {
            return result(WifiEntryResult.SetupUnavailable)
        }
        if (attempt != expectedAttempt) return result(WifiEntryResult.SessionChanged)
        if (job != null) {
            closeAndJoin(id)
            currentCoroutineContext().ensureActive()
            refusal()?.let { return result(it) }
            if (reuseVisit(visit)) return result(WifiEntryResult.Reused)
            if (job != null || attempt != expectedAttempt) return result(WifiEntryResult.SessionChanged)
        }
        when {
            host != null -> connect(id, host, purpose, visit)
            supportsAutomaticConnection -> connectAutomatically(id, purpose, visit)
            else -> prepareManualConnection(id, purpose, visit)
        }
        return result(WifiEntryResult.Started)
    }

    /**
     * R2: Reopen only the HTTP live-view stream after a preview failure while the control channel
     * remains `Ready`.
     */
    fun retryLiveView(identifier: String) {
        val id = identifier.uppercase()
        val state = registry.get(id)?.wifiRemote ?: return
        val connection = activeConnection ?: return
        val parent = sessionScope ?: return
        if (_owner.value != id || state.phase != WifiRemotePhase.Ready ||
            !state.supportsLiveView || state.photoBrowser.open || photoJob != null ||
            (state.preview != WifiPreviewStatus.Failed && !state.liveViewPaused)
        ) return
        updateReady(id) { it.copy(preview = WifiPreviewStatus.Waiting, liveViewPaused = false) }
        startPreview(id, connection, parent, LiveViewTrigger.RetryButton)
    }

    /**
     * Starts one managed connection attempt. With [phonePreconditions] the attempt checks them inside the
     * job — before [phase] is published and before the BLE controls are claimed. A failing preflight
     * publishes `Failed` directly (no phase, no claim, no release); a cancelled one (disconnect, Back,
     * backgrounding) publishes nothing and starts nothing. The job/attempt gate is held for the whole
     * preflight, so a repeated start is ignored and a late result can never reach a newer session.
     */
    private fun start(identifier: String, phase: WifiRemotePhase,
                      purpose: WifiSessionPurpose = WifiSessionPurpose.Browse,
                      phonePreconditions: WifiPreconditions? = null,
                      visit: WifiRemoteVisit? = null,
                      open: suspend (String, CoroutineScope) -> WifiRemoteConnection) {
        if (job != null) {
            log.w { "Wi-Fi remote connect ignored: purpose=$purpose previous attempt=$attempt activePurpose=$attemptPurpose foreground=$isForeground" }
            return
        }
        // A connection is user-initiated from a visible activity; stale background callbacks
        // (for example a permission result) cannot silently start a new network request.
        if (!isForeground) {
            entryFailed(identifier, purpose, WifiRemoteFailure.EntryInterrupted)
            return
        }
        attemptPurpose = purpose
        cancelBackgroundDownloadTimer()
        attempt++
        val thisAttempt = attempt
        binding = visit?.let { VisitBinding(it, thisAttempt) }
        log.i { "Wi-Fi remote attempt=$attempt starting phase=$phase purpose=$purpose" }
        val id = identifier.uppercase()
        preflightActive = phonePreconditions != null
        var entered = false
        var preflightFailure: WifiRemoteFailure? = null
        val connecting = scope.launch(start = CoroutineStart.LAZY) {
            if (!isForeground) {
                preflightFailure = WifiRemoteFailure.EntryInterrupted
                return@launch
            }
            if (phonePreconditions != null) {
                val failure = checkPhonePreconditions(phonePreconditions)
                // A result that arrives after cancel/disconnect or for an older attempt is dropped.
                currentCoroutineContext().ensureActive()
                if (attempt != thisAttempt || !isForeground) return@launch
                preflightActive = false
                if (failure != null) {
                    log.i { "Wi-Fi remote attempt=$thisAttempt skipped by preflight: $failure" }
                    preflightFailure = failure
                    return@launch
                }
                registry.updateWifiRemote(id, WifiRemoteState(phase = phase, purpose = purpose))
            }
            entered = true
            runSession(id, purpose, open)
        }
        job = connecting
        connecting.invokeOnCompletion {
            if (!entered && job === connecting) {
                preflightActive = false
                val failure = preflightFailure
                registry.updateWifiRemote(
                    id, if (failure == null) WifiRemoteState()
                    else WifiRemoteState(WifiRemotePhase.Failed, failure, purpose = purpose)
                )
                binding = null
                job = null
                _owner.value = null
            }
        }
        if (job !== connecting) return
        if (registry.get(id) == null) registry.upsert(id) { it.copy(phase = BleSessionPhase.Disconnected) }
        _image.value = null
        _liveViewFrame.value = null
        _owner.value = id
        if (job !== connecting) return
        if (phonePreconditions == null) registry.updateWifiRemote(id, WifiRemoteState(phase = phase, purpose = purpose))
        connecting.start()
    }

    private var propertyProbe: Job? = null
    private var propertyJob: Job? = null
    private var actionJob: Job? = null

    fun probeProperties(identifier: String) {
        val id = identifier.uppercase()
        val state = registry.get(id)?.wifiRemote ?: return
        if (_owner.value != id || state.phase != WifiRemotePhase.Ready || state.photoBrowser.open ||
            state.capture == WifiCaptureStatus.Shooting || propertyProbe?.isActive == true) return
        val connection = activeConnection ?: return
        val parent = sessionScope ?: return
        updateReady(id) { it.copy(propertyProbe = PropertyProbeStatus.Reading, probeAttempt = it.probeAttempt + 1) }
        propertyProbe = parent.launch {
            val outcome = try {
                connection.probeProperties()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                PropertyProbeStatus.Failed
            }
            val parsed = if (outcome == PropertyProbeStatus.Recorded) {
                try { connection.readShootingProperties() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
            } else null
            if (activeConnection === connection) {
                updateReady(id) {
                    it.copy(
                        propertyProbe = outcome,
                        cameraProperties = if (parsed != null) {
                            it.cameraProperties.copy(
                                properties = parsed.properties,
                                batteryPercent = parsed.batteryPercent ?: it.cameraProperties.batteryPercent,
                                remainingShots = parsed.remainingShots ?: it.cameraProperties.remainingShots,
                                loading = false,
                            )
                        } else it.cameraProperties,
                    )
                }
            }
        }
    }

    /** Refreshes the live shooting-property snapshot for the Wi-Fi remote UI. */
    fun refreshProperties(identifier: String) {
        val id = identifier.uppercase()
        val state = registry.get(id)?.wifiRemote ?: return
        if (_owner.value != id || state.phase != WifiRemotePhase.Ready || state.photoBrowser.open ||
            state.capture == WifiCaptureStatus.Shooting || propertyJob?.isActive == true
        ) return
        val connection = activeConnection ?: return
        val parent = sessionScope ?: return
        if (!connection.canReadProperties) return
        updateReady(id) { it.copy(cameraProperties = it.cameraProperties.copy(loading = true)) }
        propertyJob = parent.launch {
            val parsed = try {
                connection.readShootingProperties()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (activeConnection === connection) {
                updateReady(id) {
                    it.copy(
                        cameraProperties = it.cameraProperties.copy(
                            properties = parsed?.properties ?: it.cameraProperties.properties,
                            batteryPercent = parsed?.batteryPercent ?: it.cameraProperties.batteryPercent,
                            remainingShots = parsed?.remainingShots ?: it.cameraProperties.remainingShots,
                            loading = false,
                        ),
                    )
                }
            }
        }
    }

    /** Writes one shooting property over `0x9205` and re-reads all properties from the camera. */
    fun setCameraProperty(identifier: String, key: CameraShootingPropertyKey, rawValue: Long) {
        val id = identifier.uppercase()
        val state = registry.get(id)?.wifiRemote ?: return
        if (_owner.value != id || state.phase != WifiRemotePhase.Ready || state.photoBrowser.open ||
            state.capture == WifiCaptureStatus.Shooting || propertyJob?.isActive == true
        ) return
        val prop = state.cameraProperties.byKey(key) ?: return
        if (!prop.writable) return
        val connection = activeConnection ?: return
        val parent = sessionScope ?: return
        updateReady(id) {
            it.copy(
                cameraProperties = it.cameraProperties.copy(
                    writingKey = key,
                    writeStatus = PropertyWriteStatus.Writing,
                ),
            )
        }
        propertyJob = parent.launch {
            val status = try {
                connection.setShootingProperty(key, prop.dataType, rawValue)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                PropertyWriteStatus.Failed
            }
            val refreshed = try {
                connection.readShootingProperties()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (activeConnection === connection) {
                updateReady(id) {
                    it.copy(
                        cameraProperties = it.cameraProperties.copy(
                            properties = refreshed?.properties ?: it.cameraProperties.properties,
                            batteryPercent = refreshed?.batteryPercent ?: it.cameraProperties.batteryPercent,
                            remainingShots = refreshed?.remainingShots ?: it.cameraProperties.remainingShots,
                            loading = false,
                            writingKey = null,
                            writeStatus = status,
                        ),
                    )
                }
            }
        }
    }

    fun clearPropertyWriteStatus(identifier: String) {
        val id = identifier.uppercase()
        if (_owner.value != id) return
        updateReady(id) {
            it.copy(cameraProperties = it.cameraProperties.copy(writeStatus = PropertyWriteStatus.Idle))
        }
    }

    /** Standalone half-press AF focus trigger (`0xD2C1`). */
    fun focus(identifier: String) {
        val id = identifier.uppercase()
        val state = registry.get(id)?.wifiRemote ?: return
        if (_owner.value != id || state.phase != WifiRemotePhase.Ready || !state.canFocus ||
            state.capture == WifiCaptureStatus.Shooting || state.photoBrowser.open ||
            photoJob != null || actionJob?.isActive == true
        ) return
        val connection = activeConnection ?: return
        val parent = sessionScope ?: return
        updateReady(id) { it.copy(focusStatus = RemoteActionStatus.Running) }
        actionJob = parent.launch {
            val result = try {
                connection.focus()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                RemoteActionStatus.Uncertain
            }
            if (activeConnection === connection) {
                updateReady(id) { it.copy(focusStatus = result) }
                if (result == RemoteActionStatus.Done) {
                    delay(2.seconds)
                    if (activeConnection === connection) {
                        updateReady(id) {
                            if (it.focusStatus == RemoteActionStatus.Done) it.copy(focusStatus = RemoteActionStatus.Idle)
                            else it
                        }
                    }
                }
            }
        }
    }

    /** Toggles movie recording (`0xD2C8`). */
    fun toggleMovieRecord(identifier: String) {
        val id = identifier.uppercase()
        val state = registry.get(id)?.wifiRemote ?: return
        if (_owner.value != id || state.phase != WifiRemotePhase.Ready || !state.canRecordMovie ||
            state.capture == WifiCaptureStatus.Shooting || state.photoBrowser.open ||
            photoJob != null || actionJob?.isActive == true
        ) return
        val connection = activeConnection ?: return
        val parent = sessionScope ?: return
        updateReady(id) { it.copy(movieActionStatus = RemoteActionStatus.Running) }
        actionJob = parent.launch {
            val result = try {
                connection.toggleMovieRecord()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                RemoteActionStatus.Uncertain
            }
            if (activeConnection === connection) {
                updateReady(id) { it.copy(movieActionStatus = result) }
                if (result == RemoteActionStatus.Done) {
                    delay(2.seconds)
                    if (activeConnection === connection) {
                        updateReady(id) {
                            if (it.movieActionStatus == RemoteActionStatus.Done) it.copy(movieActionStatus = RemoteActionStatus.Idle)
                            else it
                        }
                    }
                }
            }
        }
    }

    fun capture(identifier: String) {
        val id = identifier.uppercase()
        val state = registry.get(id)?.wifiRemote ?: return
        if (_owner.value != id || state.phase != WifiRemotePhase.Ready || !state.canCaptureStill ||
            state.capture == WifiCaptureStatus.Shooting || state.photoBrowser.open || photoJob != null
        ) return
        registry.updateWifiRemote(
            id,
            state.copy(
                capture = WifiCaptureStatus.Shooting,
                imageTransfer = WifiImageTransferState()
            )
        )
        if (captureRequests?.trySend(Unit)?.isSuccess != true) registry.updateWifiRemote(id, state)
    }

    /**
     * Date-grouped entry (a new catalog generation, like a refresh): enumerates the whole card and
     * publishes its days. No page is shown and no thumbnail is requested until [browseDate] (or
     * [requestDateCovers] for visible cover rows); a failure leaves `failed` set so the same call
     * can simply be retried.
     */
    fun browseDates(identifier: String) {
        var generation = 0L
        photoWork(identifier, { state ->
            generation = ++browserGeneration
            state.copy(
                photoBrowser = state.photoBrowser.copy(
                    open = true, loading = true, failed = false, browserGeneration = generation,
                    photos = emptyList(), totalObjects = 0,
                    savedDownloads = emptySet(), dates = emptyList(), dateKey = null
                )
            )
        }) { id, connection ->
            mediaObservationJob?.cancel()
            mediaObservationJob = null
            mediaChangeSignals = null
            mediaObservationEpoch++
            clearPhotoPreview(id)
            previewJob?.cancelAndJoin()
            previewJob = null
            _image.value = null
            _liveViewFrame.value = null
            thumbJob?.cancelAndJoin()
            thumbJob = null
            dateCoverJob?.cancelAndJoin()
            dateCoverJob = null
            coverDemand.value = CoverDemand(-1L, emptyList())
            failedCoverHandles.clear()
            photoCatalog = emptyMap()
            previewIndex = null
            _thumbnails.value = emptyMap()
            _dateCoverThumbnails.value = emptyMap()
            updateReady(id) { it.copy(hasLiveView = false, liveViewPaused = false) }
            val dates = connection.openCatalog()
            sessionSavedDownloads = emptySet()
            restoredDownloads = emptySet()
            connection.configureDownloadHistory(id, downloadHistory)
            val history = downloadHistory
            if (history != null && history.enabled.value) {
                val registered = CompletableDeferred<Boolean>()
                val initialLookupComplete = CompletableDeferred<Unit>()
                val observationEnded = CompletableDeferred<Unit>()
                val signals = Channel<Unit>(Channel.CONFLATED)
                mediaChangeSignals = signals
                pendingMediaIds = mutableSetOf()
                val snapshot = connection.historyIdentitiesSnapshot(id)
                var verified = RestoredHistoryIndex()
                var observationFailed = false
                val initialRevision = history.revision.value
                mediaObservationJob = sessionScope?.launch(start = CoroutineStart.UNDISPATCHED) {
                    coroutineScope {
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            try {
                                history.mediaChanges.collect { mediaId ->
                                    if (!registered.isCompleted) registered.complete(true) else signalMediaChange(mediaId)
                                }
                                registered.complete(false)
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) {
                                observationFailed = true
                                registered.complete(false)
                                observationEnded.complete(Unit)
                                invalidateRestoredDownloads()
                            }
                        }
                        initialLookupComplete.await()
                        for (ignored in signals) {
                            delay(250)
                            while (signals.tryReceive().isSuccess) { }
                            val ids = pendingMediaIds
                            pendingMediaIds = mutableSetOf()
                            if (!history.enabled.value || observationFailed || history.revision.value != initialRevision) continue
                            val revision = history.revision.value
                            val removed = try {
                                withContext(historyDispatcher) {
                                    val candidates = verified.candidates(ids)
                                    if (candidates.isEmpty()) emptySet<WifiPhotoDownload>() else {
                                        // Keep a stuck provider outside the observer, and retain its slot until it
                                        // really exits. A timed-out result must never publish into this session.
                                        val existing: Set<WifiDownloadHistoryIdentity> = if (!initialHistoryLock.tryLock()) emptySet() else {
                                            val lookup = initialHistoryScope.async {
                                                history.revalidate(candidates.values.associate { it.first to it.second })
                                            }
                                            lookup.invokeOnCompletion { initialHistoryLock.unlock() }
                                            val timeout = CoroutineScope(SupervisorJob() + historyTimeoutDispatcher).async {
                                                delay(2_000L)
                                            }
                                            try {
                                                select {
                                                    lookup.onAwait { it }
                                                    timeout.onAwait { emptySet() }
                                                }
                                            } catch (cancelled: CancellationException) { throw cancelled }
                                            catch (_: Exception) { emptySet() }
                                            finally {
                                                lookup.cancel()
                                                timeout.cancel()
                                            }
                                        }
                                        val context = currentCoroutineContext()
                                        buildSet<WifiPhotoDownload> {
                                            candidates.entries.forEachIndexed { index, entry ->
                                                if (index % 128 == 0) context.ensureActive()
                                                if (entry.value.first !in existing) add(entry.key)
                                            }
                                        }
                                    }
                                }
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { null }
                            if (removed != null && removed.isNotEmpty() && !observationFailed && history.enabled.value &&
                                history.revision.value == revision && browserGeneration == generation && _owner.value == id) {
                                removed.forEach { download ->
                                    verified.remove(download)
                                    restoredDownloads = restoredDownloads.withoutSavedDownload(download)
                                }
                                updateReady(id) { state ->
                                    var saved = state.photoBrowser.savedDownloads
                                    removed.forEach { download ->
                                        if (download !in sessionSavedDownloads) saved = saved.withoutSavedDownload(download)
                                    }
                                    state.copy(photoBrowser = state.photoBrowser.copy(savedDownloads = saved))
                                }
                            }
                        }
                    }
                }
                val timeout = CoroutineScope(SupervisorJob() + historyTimeoutDispatcher).async { delay(initialHistoryTimeoutMs) }
                var timedOut = false
                try {
                    val observing = if (mediaObservationJob != null) select {
                        registered.onAwait { it }
                        timeout.onAwait { timedOut = true; false }
                    } else false
                    val revision = initialRevision
                    if (observing) {
                        for (attempt in 0 until 3) {
                            val epoch = mediaObservationEpoch
                            if (!initialHistoryLock.tryLock()) break
                            val lookup = initialHistoryScope.async {
                                val identities = snapshot()
                                val context = currentCoroutineContext()
                                val candidates = HashSet<WifiDownloadHistoryIdentity>()
                                identities.values.forEachIndexed { index, identity ->
                                    if (index % 128 == 0) context.ensureActive()
                                    candidates.add(identity)
                                }
                                val existing = history.snapshot(candidates)
                                val result = RestoredHistoryIndex()
                                var saved: Set<WifiPhotoDownload> = SavedDownloads.empty
                                identities.entries.forEachIndexed { index, entry ->
                                    if (index % 128 == 0) context.ensureActive()
                                    if (entry.value in existing) {
                                        result.add(entry.key, entry.value to existing[entry.value])
                                        saved = saved.withSavedDownload(entry.key)
                                    }
                                }
                                result to saved
                            }
                            lookup.invokeOnCompletion { initialHistoryLock.unlock() }
                            val matched = try {
                                select<Pair<RestoredHistoryIndex, Set<WifiPhotoDownload>>?> {
                                    lookup.onAwait { it }
                                    observationEnded.onAwait { null }
                                    timeout.onAwait { timedOut = true; null }
                                }
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { null }
                            finally { lookup.cancel() }
                            if (matched == null) break
                            if (observationFailed || !history.enabled.value || history.revision.value != revision ||
                                browserGeneration != generation || _owner.value != id) break
                            if (epoch == mediaObservationEpoch) {
                                verified = matched.first
                                restoredDownloads = matched.second
                                break
                            }
                        }
                    }
                } finally { timeout.cancel() }
                if (timedOut || observationFailed) {
                    mediaObservationJob?.cancel()
                    mediaObservationJob = null
                }
                initialLookupComplete.complete(Unit)
            }
            if (browserGeneration != generation || _owner.value != id) return@photoWork
            updateReady(id) {
                it.copy(
                    photoBrowser = it.photoBrowser.copy(
                        dates = dates, totalObjects = dates.sumOf { group -> group.count },
                        savedDownloads = restoredDownloads,
                        pageRevision = it.photoBrowser.pageRevision + 1
                    )
                )
            }
        }
    }

    /**
     * Shows the whole day [dateKey] (no paging) from the already enumerated catalog. Never opens a new
     * generation: selections, saved markers and the handle index survive switching days, and the
     * camera is not asked to enumerate again. Every call publishes a new `pageRevision`, which is the
     * identity of this view of the day: thumbnail demand and range gestures of an earlier view are
     * ignored. [preferredPhotoIndex] (day index) names a capture whose thumbnail is wanted first.
     */
    fun browseDate(
        identifier: String, dateKey: String, preferredPhotoIndex: Int? = null,
        expectedRevision: Long? = null,
    ) {
        val browser = registry.get(identifier.uppercase())?.wifiRemote?.photoBrowser ?: return
        if (!browser.open || browser.dates.none { it.key == dateKey }) return
        // A request made against an earlier view of the grid (A -> B -> A) must not replace this one.
        if (expectedRevision != null && expectedRevision != browser.pageRevision) return
        photoWork(identifier, { state ->
            state.copy(
                photoBrowser = state.photoBrowser.copy(
                    loading = true, failed = false,
                    photos = if (state.photoBrowser.dateKey == dateKey) state.photoBrowser.photos
                    else emptyList()
                )
            )
        }) { id, connection ->
            clearPhotoPreview(id)
            previewJob?.cancelAndJoin()
            previewJob = null
            _image.value = null
            _liveViewFrame.value = null
            thumbJob?.cancelAndJoin()
            thumbJob = null
            dateCoverJob?.cancelAndJoin()
            dateCoverJob = null
            coverDemand.value = CoverDemand(-1L, emptyList())
            thumbDemand.value = ThumbnailDemand(-1, emptyList(), emptyList())
            val page = connection.dayPhotos(dateKey)
            _thumbnails.value = emptyMap()
            photoCatalog += page.photos.associateBy { it.handle }
            val revision = (registry.get(id)?.wifiRemote?.photoBrowser?.pageRevision ?: 0L) + 1
            updateReady(id) {
                it.copy(
                    photoBrowser = it.photoBrowser.copy(
                        photos = page.photos, totalObjects = page.totalObjects,
                        dateKey = dateKey, pageRevision = revision
                    )
                )
            }
            val captures = groupCameraPhotos(page.photos)
            previewIndex = PreviewCaptureIndex(id, browserGeneration, revision, dateKey, page.photos, captures)
            // Nothing is fetched until the grid reports its viewport (see requestThumbnails); a viewer
            // crossing into this page names the capture it is about to show instead.
            preferredPhotoIndex?.let { captures.getOrNull(it) }?.let { shown ->
                thumbDemand.value = ThumbnailDemand(revision, listOf(shown.id), emptyList())
            }
            thumbJob = sessionScope?.launch {
                loadThumbnailsOnDemand(connection, page.offset, revision, captures)
            }
        }
    }

    /**
     * Back from a day to the day list. Purely local: it neither talks to the camera nor opens a new
     * generation, so selections and saved markers are kept. Ignored while a load or transfer runs.
     */
    fun showDates(identifier: String) {
        val id = identifier.uppercase()
        val state = registry.get(id)?.wifiRemote ?: return
        val browser = state.photoBrowser
        if (_owner.value != id || state.phase != WifiRemotePhase.Ready || !browser.open ||
            browser.dateKey == null || browser.loading || photoJob != null ||
            state.imageTransfer.busy
        ) return
        clearPhotoPreview(id)
        previewIndex = null
        thumbJob?.cancel()
        _thumbnails.value = emptyMap()
        updateReady(id) {
            it.copy(
                photoBrowser = it.photoBrowser.copy(
                    photos = emptyList(), dateKey = null,
                    totalObjects = it.photoBrowser.dates.sumOf { group -> group.count },
                    pageRevision = it.photoBrowser.pageRevision + 1
                )
            )
        }
    }

    private fun holdThumbnails() = thumbnailHolds.update { it + 1 }
    private fun releaseThumbnails() = thumbnailHolds.update { (it - 1).coerceAtLeast(0) }

    private class ThumbnailFetch(val bytes: Long, val ms: Long)

    /**
     * One thumbnail request, published into [thumbnails] on success. A timeout, failure or missing
     * thumbnail is logged and yields null (it never fails the page); real cancellation propagates.
     */
    private suspend fun fetchThumbnail(
        connection: WifiRemoteConnection, pageOffset: Int, index: Int, photo: WifiCameraPhoto,
        pageStats: ThumbnailPageStats,
        publish: (ImageBitmap) -> Boolean,
    ): ThumbnailFetch? {
        var fetchedBytes = 0L
        var itemMs = 0L
        val bitmap = try {
            connection.photoThumbnail(photo.handle, ThumbnailStatsSink { _, received, ms ->
                fetchedBytes = received.toLong()
                itemMs = ms
            })
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive() // a real cancel still propagates
            thumbLog.w { "page=$pageOffset handle=${photo.handle} timed out" }
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            thumbLog.w { "page=$pageOffset handle=${photo.handle} failed: ${failure.message}" }
            null
        } ?: return null
        val bitmapEstBytes = thumbnailBytes(bitmap)
        pageStats.record(ThumbnailSample(itemMs, fetchedBytes, bitmapEstBytes))
        thumbLog.d {
            "page=$pageOffset #$index handle=${photo.handle} cid=${photo.captureId ?: "-"} " +
                    "bytes=$fetchedBytes reqMs=$itemMs bitmap=${bitmap.width}x${bitmap.height} " +
                    "estBytes=$bitmapEstBytes"
        }
        currentCoroutineContext().ensureActive()
        if (!publish(bitmap)) return ThumbnailFetch(fetchedBytes, itemMs)
        // Fire-and-forget: the pixel scan runs away from this loader so it can never delay the
        // next thumbnail, and nothing ever waits for it (it runs on a worker thread, so a loader that
        // had to join it would be held up by real time). It is not orphaned either: every cancel of a
        // loader (day switch, refresh, disconnect) and the end of the session cancel the scans still
        // pending via [cancelDiagnostics]; the log line is the only side effect.
        if (index < 3) {
            diagnosticJobs.removeAll { it.isCompleted }
            diagnosticJobs += diagnosticsScope.launch {
                logLetterboxDiagnostics(pageOffset, index, photo.handle, bitmap)
            }
        }
        return ThumbnailFetch(fetchedBytes, itemMs)
    }

    /**
     * "AlphaThumb" diagnostics for the first three thumbnails of a page: decoded size plus the
     * near-black edge lines measured off the composition thread (`diagnosticsDispatcher`); the scan
     * only produces a log line, never touches what is displayed. It checks for cancellation between
     * lines and never fails its loader: a real failure is logged with its class and message.
     */
    private suspend fun logLetterboxDiagnostics(pageOffset: Int, index: Int, handle: Long, bitmap: ImageBitmap) {
        val context = currentCoroutineContext()
        val bars = try {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.readPixels(pixels)
            yield()
            letterboxScan(pixels, bitmap.width, bitmap.height) { context.ensureActive() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            thumbLog.w {
                "page=$pageOffset #$index handle=$handle letterbox scan failed: " +
                        "${failure::class.simpleName}: ${failure.message}"
            }
            null
        }
        thumbLog.i {
            "page=$pageOffset #$index handle=$handle decoded=${bitmap.width}x${bitmap.height} " +
                    "nearBlackBars=${bars ?: "unavailable"}"
        }
    }

    /**
     * The grid reports which captures (stable keys) are on screen and which neighbours deserve a
     * margin. Latest report wins (conflated); a report for another page revision is ignored by the
     * loader, so a late layout of an earlier page can never steer the current one.
     */
    fun requestThumbnails(identifier: String, pageRevision: Long, visible: List<String>, margin: List<String>) {
        if (_owner.value.equals(identifier, true)) {
            thumbDemand.value = ThumbnailDemand(pageRevision, visible, margin)
        }
    }

    /**
     * Reports the cover handles currently visible in the date list. Loads missing visible covers,
     * serialized behind [thumbnailHolds] and guarded by
     * [browserGeneration] so stale responses never overwrite a refreshed or disconnected session.
     */
    fun requestDateCovers(identifier: String, generation: Long, visibleHandles: List<Long>) {
        val id = identifier.uppercase()
        if (_owner.value != id) return
        val state = registry.get(id)?.wifiRemote ?: return
        val browser = state.photoBrowser
        if (state.phase != WifiRemotePhase.Ready || !browser.open ||
            browser.dateKey != null || generation != browserGeneration
        ) return
        val distinct = visibleHandles.distinct()
        coverDemand.value = CoverDemand(generation, distinct)
        if (dateCoverJob?.isActive == true) return
        val hasPending = distinct.any { it !in failedCoverHandles && it !in _dateCoverThumbnails.value }
        if (!hasPending) return
        val connection = activeConnection ?: return
        dateCoverJob = sessionScope?.launch { loadDateCovers(connection, id, generation) }
    }

    private suspend fun loadDateCovers(
        connection: WifiRemoteConnection,
        id: String,
        generation: Long,
    ) {
        var lastDemand: CoverDemand? = null
        val attempted = HashSet<Long>()
        while (true) {
            val demand = coverDemand.value
            if (demand.generation != generation || generation != browserGeneration) break
            if (demand != lastDemand) {
                lastDemand = demand
                attempted.clear()
                attempted += demand.handles.filter { it in _dateCoverThumbnails.value }
            }
            val next = demand.handles.firstOrNull { it !in failedCoverHandles && it !in attempted }
            if (next == null) {
                val seen = demand
                val updated = coverDemand.first { it != seen }
                if (updated.generation != generation || generation != browserGeneration) break
                continue
            }
            thumbnailHolds.first { it == 0 }
            currentCoroutineContext().ensureActive()
            val current = coverDemand.value
            if (current.generation != generation || generation != browserGeneration) break
            if (next !in current.handles) continue
            if (next in failedCoverHandles || next in _dateCoverThumbnails.value) continue
            attempted += next
            val bitmap = try {
                connection.photoThumbnail(next)
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                thumbLog.w { "cover handle=$next timed out" }
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                thumbLog.w { "cover handle=$next failed: ${failure.message}" }
                null
            }
            currentCoroutineContext().ensureActive()
            if (generation == browserGeneration && _owner.value == id) {
                if (bitmap == null) {
                    failedCoverHandles += next
                } else {
                    val (covers, grid) = cacheThumbnail(
                        _dateCoverThumbnails.value, _thumbnails.value, next, bitmap,
                        coverDemand.value.handles.toSet(), emptySet(), ::thumbnailBytes,
                    )
                    _thumbnails.value = grid
                    _dateCoverThumbnails.value = covers
                }
            }
        }
    }

    /**
     * Demand-driven loader of one date page (the grouped browser). It sleeps without any camera
     * traffic until the grid reports what is visible, then serves visible captures first and their
     * margin second, at most [THUMBNAIL_BATCH_SIZE] per batch. Before every request it re-checks that
     * the target is still wanted and not yet cached; the request in flight is never cancelled because
     * the viewport moved. Failed captures are not retried until the page is loaded again.
     * Evicted captures can be requested again after the viewport changes. [thumbnailsLoading] is true
     * while the current demand has pending captures, including while paused by a hold.
     */
    private suspend fun loadThumbnailsOnDemand(
        connection: WifiRemoteConnection, pageOffset: Int, revision: Long,
        captures: List<WifiCameraCapture>
    ) {
        val indexOf = captures.withIndex().associate { it.value.id to it.index }
        val failed = HashSet<Int>()
        val seen = HashSet<Int>()
        // An oversized viewport can evict part of itself. Visit it once per demand so the loader
        // does not endlessly refetch entries it had to drop to stay within budget.
        val attempted = HashSet<Int>()
        var lastDemand: ThumbnailDemand? = null
        val pageStats = ThumbnailPageStats(pageOffset, captures.size)
        var batchNumber = 0
        fun window(demand: ThumbnailDemand): Pair<List<Int>, List<Int>> =
            if (demand.pageRevision != revision) emptyList<Int>() to emptyList()
            else demand.visible.mapNotNull { indexOf[it] } to demand.margin.mapNotNull { indexOf[it] }

        fun pick(demand: ThumbnailDemand): List<Int> {
            val (visible, margin) = window(demand)
            if (demand != lastDemand) {
                lastDemand = demand
                attempted.clear()
                attempted += (visible + margin).filter { captures[it].thumbnail.handle in _thumbnails.value }
            }
            return demandedThumbnailBatch(visible.filterNot(failed::contains), margin.filterNot(failed::contains), attempted)
        }
        try {
            while (true) {
                var demand = thumbDemand.value
                var batch = pick(demand)
                while (batch.isEmpty()) {
                    _thumbnailsLoading.value = false
                    if (seen.size == captures.size) pageStats.takeSummary()?.let { line -> thumbLog.i { line } }
                    val previous = demand
                    demand = thumbDemand.first { it != previous }
                    batch = pick(demand)
                }
                _thumbnailsLoading.value = true
                batchNumber++
                val started = TimeSource.Monotonic.markNow()
                var fetched = 0
                var requestMs = 0L
                var bytes = 0L
                for (index in batch) {
                    thumbnailHolds.first { it == 0 }
                    currentCoroutineContext().ensureActive()
                    if (thumbDemand.value != demand) break
                    val photo = captures[index].thumbnail
                    attempted += index
                    seen += index
                    if (photo.handle in _thumbnails.value) continue
                    val fetch = fetchThumbnail(connection, pageOffset, index, photo, pageStats) { bitmap ->
                        val (visible, margin) = window(thumbDemand.value)
                        val (grid, covers) = cacheThumbnail(
                            _thumbnails.value, _dateCoverThumbnails.value, photo.handle, bitmap,
                            visible.map { captures[it].thumbnail.handle }.toSet(),
                            margin.map { captures[it].thumbnail.handle }.toSet(),
                            ::thumbnailBytes,
                        )
                        _dateCoverThumbnails.value = covers
                        _thumbnails.value = grid
                        photo.handle in grid
                    }
                    if (fetch == null) {
                        failed += index
                        continue
                    }
                    fetched++
                    requestMs += fetch.ms
                    bytes += fetch.bytes
                }
                thumbLog.i {
                    thumbnailBatchLine(
                        pageOffset, batchNumber, fetched, batch.size, requestMs,
                        started.elapsedNow().inWholeMilliseconds, bytes
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            cancelDiagnostics()
            pageStats.takeCancelled()?.let { line -> thumbLog.i { line } }
            throw cancelled
        } finally {
            _thumbnailsLoading.value = false
        }
    }

    private fun thumbnailBytes(bitmap: ImageBitmap): Long = bitmap.width.toLong() * bitmap.height * 4

    fun showPhotoPreview(identifier: String, handle: Long) {
        val id = identifier.uppercase()
        val state = registry.get(id)?.wifiRemote ?: return
        val connection = activeConnection ?: return
        val parent = sessionScope ?: return
        if (_owner.value != id || state.phase != WifiRemotePhase.Ready ||
            !state.photoBrowser.open || state.imageTransfer.busy ||
            _photoPreview.value?.handle == handle
        ) return
        val browser = state.photoBrowser
        val index = previewIndex?.takeIf { it.matches(id, browser) }
            ?: PreviewCaptureIndex(id, browser.browserGeneration, browser.pageRevision, browser.dateKey,
                browser.photos, groupCameraPhotos(browser.photos)).also { previewIndex = it }
        val capture = index.find(handle) ?: return
        clearPhotoPreview(id)
        _photoPreview.value = WifiPhotoPreview(handle)
        holdThumbnails()
        val released = MutableStateFlow(false)
        val releaseHold = {
            if (released.compareAndSet(false, true)) releaseThumbnails()
        }
        releasePhotoPreviewHold = releaseHold
        photoPreviewJob = parent.launch {
            var image: ImageBitmap? = null
            for (photo in capture.previewCandidates) {
                currentCoroutineContext().ensureActive()
                image = try {
                    connection.photoPreview(photo.handle)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    log.w { "${photo.formatLabel} preview failed: ${failure.message}" }
                    null
                }
                currentCoroutineContext().ensureActive()
                if (image != null) break
                log.d { "${photo.formatLabel} preview unavailable; trying remaining capture formats" }
            }
            currentCoroutineContext().ensureActive()
            _photoPreview.value = WifiPhotoPreview(handle, image, loading = false)
            if (image == null) log.d { "Camera screen preview unavailable; retaining thumbnail" }
        }.also { it.invokeOnCompletion { releaseHold() } }
    }

    /**
     * Starts reading the metadata of [handle] (a photo of the displayed page) and publishes it on
     * [metadata]. Call on viewer entry and after every swipe; the previous unfinished read is
     * cancelled. With [extended] false only the free basic data is produced; with true, JPEGs get
     * their shooting parameters after a 250 ms debounce. Never affects preview or download.
     */
    fun loadMetadata(identifier: String, handle: Long, extended: Boolean = false) {
        val id = identifier.uppercase()
        val state = registry.get(id)?.wifiRemote ?: return
        if (_owner.value != id || state.phase != WifiRemotePhase.Ready || !state.photoBrowser.open) return
        metadataLoader.request(handle, browserGeneration, extended)
    }

    /** Stops any pending read and resets [metadata] to [PhotoMetadataState.Idle] (viewer closed). */
    fun cancelMetadata(identifier: String) {
        if (_owner.value.equals(identifier, true)) metadataLoader.cancel()
    }

    /**
     * Stops a pending / in-flight extended read without forgetting what is shown (a pending read
     * falls back to the basic data): the viewer's pager started moving away from the photo. The
     * next [loadMetadata] (the settled page) asks again; cached results are kept.
     */
    fun pauseMetadata(identifier: String) {
        if (_owner.value.equals(identifier, true)) metadataLoader.interrupt()
    }

    fun clearPhotoPreview(identifier: String) {
        if (!_owner.value.equals(identifier, true)) return
        releasePhotoPreviewHold?.invoke()
        releasePhotoPreviewHold = null
        photoPreviewJob?.cancel()
        photoPreviewJob = null
        _photoPreview.value = null
    }

    fun downloadPhoto(identifier: String, handle: Long, format: WifiPhotoDownloadFormat = WifiPhotoDownloadFormat.Original) {
        downloadPhotos(identifier, listOf(WifiPhotoDownload(handle, format)))
    }

    fun downloadPhotos(identifier: String, downloads: List<WifiPhotoDownload>) =
        downloadPhotosInternal(identifier, downloads, allowSaved = false)

    /** Explicit viewer action; normal and batch downloads continue to skip saved files. */
    fun redownloadPhotos(identifier: String, downloads: List<WifiPhotoDownload>) =
        downloadPhotosInternal(identifier, downloads, allowSaved = true)

    private fun downloadPhotosInternal(identifier: String, downloads: List<WifiPhotoDownload>, allowSaved: Boolean) {
        val state = registry.get(identifier)?.wifiRemote ?: return
        if (!state.photoBrowser.open) return
        // Freeze the request against the current catalog generation so a batch that was
        // assembled earlier (e.g. behind a permission prompt) cannot download stale handles.
        val generation = state.photoBrowser.browserGeneration
        val photos = photoCatalog
        val pending = downloads.distinct().filter { download ->
            val photo = photos[download.handle]
            photo != null && photo.downloadable && (allowSaved || download !in state.photoBrowser.savedDownloads) &&
                    (download.format == WifiPhotoDownloadFormat.Original ||
                            (state.canConvertHeif && photo.mimeType == "image/heif"))
        }
        if (pending.isEmpty()) return
        photoWork(
            identifier,
            {
                it.copy(
                    imageTransfer = WifiImageTransferState(
                        WifiImageTransferStatus.Downloading,
                        totalFiles = pending.size
                    )
                )
            }, userDownload = true) { id, connection ->
            currentCoroutineContext().ensureActive()
            val current = registry.get(id)?.wifiRemote
            if (current?.photoBrowser?.open != true ||
                current.photoBrowser.browserGeneration != generation
            ) {
                // The catalog was refreshed or closed after the batch was accepted.
                log.w { "Wi-Fi remote download batch expired: generation changed" }
                updateReady(id) {
                    it.copy(
                        imageTransfer = WifiImageTransferState(
                            WifiImageTransferStatus.Failed,
                            failureReason = WifiTransferFailureReason.CatalogChanged
                        )
                    )
                }
                return@photoWork
            }
            val workJob = currentCoroutineContext()[Job]
            for ((index, download) in pending.withIndex()) {
                currentCoroutineContext().ensureActive()
                updateReady(id) {
                    it.copy(
                        imageTransfer = WifiImageTransferState(
                            WifiImageTransferStatus.Downloading,
                            filename = photos.getValue(download.handle).filename,
                            completedFiles = index, totalFiles = pending.size
                        )
                    )
                }
                val result =
                    connection.downloadPhoto(download.handle, download.format) { progress ->
                        if (workJob?.isActive != true) return@downloadPhoto
                        updateReady(id) {
                            it.copy(
                                imageTransfer = progress.copy(
                                    completedFiles = index,
                                    totalFiles = pending.size
                                )
                            )
                        }
                    }
                val saved = result.status == WifiImageTransferStatus.Saved
                if (!saved) currentCoroutineContext().ensureActive()
                val cancelledAfterSave = saved && !currentCoroutineContext().isActive
                if (saved) sessionSavedDownloads = sessionSavedDownloads.withSavedDownload(download)
                updateReady(id) {
                    it.copy(
                        imageTransfer = result.copy(
                            status = when {
                                saved && index < pending.lastIndex ->
                                    if (cancelledAfterSave) WifiImageTransferStatus.Cancelled
                                    else WifiImageTransferStatus.Downloading
                                else -> result.status
                            },
                            completedFiles = index + if (saved) 1 else 0, totalFiles = pending.size
                        ),
                        photoBrowser = it.photoBrowser.copy(
                            savedDownloads = if (saved) it.photoBrowser.savedDownloads.withSavedDownload(download)
                            else it.photoBrowser.savedDownloads
                        )
                    )
                }
                if (!saved) break
                if (cancelledAfterSave && index < pending.lastIndex) {
                    currentCoroutineContext().ensureActive()
                }
            }
        }
    }

    fun leavePhotoBrowser(identifier: String) {
        photoWork(
            identifier,
            {
                it.copy(
                    photoBrowser = it.photoBrowser.copy(
                        loading = true,
                        failed = false
                    )
                )
            }) { id, connection ->
            mediaObservationJob?.cancel()
            mediaObservationJob = null
            mediaChangeSignals = null
            mediaObservationEpoch++
            clearPhotoPreview(id)
            previewJob?.cancelAndJoin()
            previewJob = null
            thumbJob?.cancelAndJoin()
            thumbJob = null
            dateCoverJob?.cancelAndJoin()
            dateCoverJob = null
            coverDemand.value = CoverDemand(-1L, emptyList())
            failedCoverHandles.clear()
            connection.closePhotoBrowser()
            photoCatalog = emptyMap()
            previewIndex = null
            _thumbnails.value = emptyMap()
            _dateCoverThumbnails.value = emptyMap()
            updateReady(id) {
                it.copy(
                    photoBrowser = WifiPhotoBrowserState(
                        savedDownloads =
                            if (connection.photoHandlesSurviveModeSwitch) it.photoBrowser.savedDownloads else emptySet()
                    ),
                    canCaptureStill = connection.canCapture,
                    canTransferImages = connection.canTransferImages,
                    supportsLiveView = connection.hasLiveViewStream,
                    liveViewPaused = false,
                    imageTransfer = WifiImageTransferState(), preview = WifiPreviewStatus.Waiting
                )
            }
            startPreview(id, connection, sessionScope!!, LiveViewTrigger.CatalogClosed)
        }
    }

    fun cancelPhotoOperation(identifier: String) {
        if (_owner.value.equals(identifier, true)) photoJob?.cancel()
    }

    fun clearPhotoTransferResult(identifier: String) {
        if (!_owner.value.equals(identifier, true)) return
        updateReady(identifier.uppercase()) {
            if (it.imageTransfer.busy) it else it.copy(imageTransfer = WifiImageTransferState())
        }
    }

    fun imageStoragePermissionDenied(identifier: String) {
        updateReady(identifier.uppercase()) {
            it.copy(
                imageTransfer = WifiImageTransferState(
                    WifiImageTransferStatus.PermissionDenied
                )
            )
        }
    }

    private fun photoWork(
        identifier: String, starting: (WifiRemoteState) -> WifiRemoteState,
        userDownload: Boolean = false,
        action: suspend (String, WifiRemoteConnection) -> Unit
    ) {
        val id = identifier.uppercase()
        val state = registry.get(id)?.wifiRemote ?: return
        val connection = activeConnection ?: return
        val parent = sessionScope ?: return
        if (_owner.value != id || state.phase != WifiRemotePhase.Ready || !state.canTransferImages ||
            state.capture == WifiCaptureStatus.Shooting || photoJob != null
        ) return
        releasePhotoPreviewHold?.invoke()
        releasePhotoPreviewHold = null
        photoPreviewJob?.cancel()
        photoPreviewJob = null
        metadataLoader.interrupt()
        _photoPreview.value =
            _photoPreview.value?.takeIf { it.image != null }?.copy(loading = false)
        registry.updateWifiRemote(id, starting(state))
        holdThumbnails()
        val work = parent.launch(start = CoroutineStart.LAZY) {
            fun publishCancelled() {
                updateReady(id) {
                    it.copy(
                        photoBrowser = it.photoBrowser.copy(failed = it.photoBrowser.loading),
                        imageTransfer = if (it.imageTransfer.busy)
                            it.imageTransfer.copy(status = WifiImageTransferStatus.Cancelled) else it.imageTransfer
                    )
                }
            }
            try {
                action(id, connection)
            } catch (_: TimeoutCancellationException) {
                if (!currentCoroutineContext().isActive) {
                    parent.coroutineContext.ensureActive()
                    publishCancelled()
                } else {
                    updateReady(id) {
                        it.copy(
                            photoBrowser = it.photoBrowser.copy(failed = true),
                            imageTransfer = if (it.imageTransfer.busy) it.imageTransfer.copy(
                                status = WifiImageTransferStatus.Failed,
                                failureReason = WifiTransferFailureReason.Timeout
                            ) else it.imageTransfer
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                parent.coroutineContext.ensureActive()
                publishCancelled()
            } catch (failure: Exception) {
                if (failure is WifiRemoteConnectException && failure.failure == WifiRemoteFailure.InitializationTimeout) {
                    throw failure
                }
                if (!currentCoroutineContext().isActive) {
                    parent.coroutineContext.ensureActive()
                    publishCancelled()
                } else {
                    // No protocol/store signal is available at this level; keep the generic cause.
                    log.w { "photo work failed: ${failure::class.simpleName}" }
                    updateReady(id) {
                        it.copy(
                            photoBrowser = it.photoBrowser.copy(failed = true),
                            imageTransfer = if (it.imageTransfer.busy) it.imageTransfer.copy(
                                status = WifiImageTransferStatus.Failed,
                                failureReason = WifiTransferFailureReason.Unknown
                            ) else it.imageTransfer
                        )
                    }
                }
            } finally {
                updateReady(id) { it.copy(photoBrowser = it.photoBrowser.copy(loading = false)) }
            }
        }
        photoJob = work
        if (userDownload) userDownloadInProgress = true
        work.invokeOnCompletion {
            val completedDownload = photoJob === work && userDownload
            if (photoJob === work) {
                photoJob = null
                if (userDownload) userDownloadInProgress = false
                updateReady(id) {
                    it.copy(
                        photoBrowser = it.photoBrowser.copy(loading = false),
                        imageTransfer = if (it.imageTransfer.busy) it.imageTransfer.copy(
                            status = WifiImageTransferStatus.Cancelled
                        ) else it.imageTransfer
                    )
                }
            }
            releaseThumbnails()
            if (completedDownload) applyBackgroundPolicy()
        }
        work.start()
    }

    fun disconnect(identifier: String? = null, expectedPurpose: WifiSessionPurpose? = null) {
        if (expectedPurpose != null && expectedPurpose != attemptPurpose) return
        val id = _owner.value ?: return
        if (identifier != null && !id.equals(identifier, true)) return
        val activeJob = job?.takeUnless { it.isCancelled || it.isCompleted } ?: return
        binding = null
        cancelBackgroundDownloadTimer()
        log.i { "Wi-Fi remote attempt=$attempt disconnect requested" }
        // Nothing exists to close while only the phone preflight runs: cancelling it publishes nothing.
        if (!preflightActive) registry.updateWifiRemote(id, WifiRemoteState(phase = WifiRemotePhase.Closing, purpose = attemptPurpose))
        activeJob.cancel()
    }

    /**
     * The user asked to end the attempt (the connection overlay's Cancel). The preparation
     * layer is told first, so that a camera preparation still in flight reports the user's
     * decision; the attempt then ends exactly as [disconnect] ends it. Every other way an
     * attempt ends — Back, the background policy, a shutdown — says nothing and is reported as
     * an ordinary cancellation. A link that drops outside a cancellation is not a cancel at
     * all: the preparation keeps its stage-specific end ([WifiPrepareEnd.linkLost] while the
     * credentials are polled, [WifiPrepareEnd.startFailed] while the start write waits, and
     * [WifiPrepareEnd.ready] once only the optional BSSID read is outstanding).
     */
    fun disconnectOnUserRequest(identifier: String? = null, expectedPurpose: WifiSessionPurpose? = null) {
        if (expectedPurpose != null && expectedPurpose != attemptPurpose) return
        val id = _owner.value ?: return
        if (identifier != null && !id.equals(identifier, true)) return
        if (job?.isActive == true) onUserCancelRequested(id)
        disconnect(identifier, expectedPurpose)
    }

    suspend fun closeAndJoin(identifier: String? = null) {
        if (identifier != null && !_owner.value.equals(identifier, true)) return
        val closing = job
        disconnect(identifier)
        closing?.join()
    }

    fun entryFailed(visit: WifiRemoteVisit, failure: WifiRemoteFailure) {
        if (!visit.retired) entryFailed(visit.identifier, visit.purpose, failure)
    }

    private fun entryFailed(identifier: String, purpose: WifiSessionPurpose, failure: WifiRemoteFailure) {
        log.w { "Wi-Fi entry purpose=$purpose failure=$failure foreground=$isForeground active=${job != null}" }
        if (_owner.value.equals(identifier, ignoreCase = true)) return
        if (registry.get(identifier) == null) registry.upsert(identifier) { it.copy(phase = BleSessionPhase.Disconnected) }
        registry.updateWifiRemote(identifier, WifiRemoteState(WifiRemotePhase.Failed, failure, purpose = purpose))
    }

    private suspend fun runSession(
        id: String,
        purpose: WifiSessionPurpose,
        open: suspend (String, CoroutineScope) -> WifiRemoteConnection,
    ) {
        var connection: WifiRemoteConnection? = null
        var failure: WifiRemoteFailure? = null
        var shutdown = WifiShutdownStatus.NotRequested
        try {
            log.i { "Wi-Fi remote attempt=$attempt claiming BLE remote controls" }
            claimControls(id)
            currentCoroutineContext().ensureActive()
            log.i { "Wi-Fi remote attempt=$attempt BLE remote controls claimed" }
            coroutineScope {
                val opened = open(id, this)
                connection = opened
                currentCoroutineContext().ensureActive()
                log.i { "Wi-Fi remote attempt=$attempt ready purpose=$purpose liveView=${opened.hasLiveViewStream}" }
                val requests = Channel<Unit>(Channel.RENDEZVOUS)
                captureRequests = requests
                sessionScope = this
                activeConnection = opened
                controlLinkLost = false
                registry.updateWifiRemote(
                    id,
                    WifiRemoteState(
                        phase = WifiRemotePhase.Ready,
                        purpose = purpose,
                        canCaptureStill = opened.canCapture,
                        canFocus = opened.canFocus,
                        canRecordMovie = opened.canRecordMovie,
                        supportsLiveView = opened.hasLiveViewStream,
                        cameraName = opened.cameraName,
                        canTransferImages = opened.canTransferImages,
                        canConvertHeif = opened.canConvertHeif,
                        cameraProperties = CameraPropertiesState(canWrite = opened.canWriteProperties),
                    ),
                )
                launch {
                    opened.lost.first()
                    controlLinkLost = true
                    throw WifiRemoteConnectException(WifiRemoteFailure.NetworkLost)
                }
                // Remote diagnostics keep their best-effort battery read; Browse has no consumer.
                if (purpose != WifiSessionPurpose.Browse) {
                    launch {
                        try { opened.readBatteryPercent() }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { }
                    }
                }
                opened.deviceInfo?.let { info ->
                    if (info.model != null || info.firmware != null) {
                        onDeviceInfoRead(id, info.model, info.firmware)
                    }
                }
                if (purpose == WifiSessionPurpose.RemoteControl && opened.canReadProperties) {
                    refreshProperties(id)
                    launch {
                        var debounceJob: Job? = null
                        opened.propertyChangedEvents.collect {
                            debounceJob?.cancel()
                            debounceJob = launch {
                                delay(300)
                                refreshProperties(id)
                            }
                        }
                    }
                }
                startPreview(id, opened, this)
                launch(start = CoroutineStart.UNDISPATCHED) {
                    var confirmationTimer: Job? = null
                    for (ignored in requests) {
                        confirmationTimer?.cancel()
                        val result = try { opened.capture() }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { WifiCaptureStatus.Uncertain }
                        updateReady(id) { it.copy(capture = result) }
                        if (opened.canReadProperties) refreshProperties(id)
                        confirmationTimer = if (result == WifiCaptureStatus.Captured) launch {
                            delay(3.seconds)
                            updateReady(id) {
                                if (it.capture == WifiCaptureStatus.Captured) it.copy(capture = WifiCaptureStatus.Idle)
                                else it
                            }
                        } else null
                    }
                }
                awaitCancellation()
            }
        } catch (cancelled: CancellationException) {
            log.i { "Wi-Fi remote attempt=$attempt cancelled" }
            throw cancelled
        } catch (failed: WifiRemoteConnectException) {
            failure = failed.failure
            log.w { "Wi-Fi remote attempt=$attempt failed: $failure" }
        } catch (failed: Exception) {
            failure = WifiRemoteFailure.ProtocolError
            log.w { "Wi-Fi remote attempt=$attempt failed: ${failed.message}" }
        }
        finally {
            mediaObservationJob?.cancel()
            mediaObservationJob = null
            mediaChangeSignals = null
            mediaObservationEpoch++
            cancelDiagnostics()
            sessionScope = null
            activeConnection = null
            previewJob = null
            propertyProbe = null
            propertyJob = null
            actionJob = null
            photoJob = null
            userDownloadInProgress = false
            cancelBackgroundDownloadTimer()
            thumbJob = null
            dateCoverJob = null
            coverDemand.value = CoverDemand(-1L, emptyList())
            failedCoverHandles.clear()
            _thumbnailsLoading.value = false
            releasePhotoPreviewHold?.invoke()
            releasePhotoPreviewHold = null
            thumbnailHolds.value = 0
            photoPreviewJob = null
            photoCatalog = emptyMap()
            previewIndex = null
            metadataLoader.clear()
            _photoPreview.value = null
            _thumbnails.value = emptyMap()
            _dateCoverThumbnails.value = emptyMap()
            captureRequests?.close()
            captureRequests = null
            withContext(NonCancellable) {
                try {
                    if (failure == null) {
                        try {
                            withTimeoutOrNull(5.seconds) { connection?.prepareToDisconnect() }
                        } catch (_: Exception) { /* Socket closure also ends transfer mode. */
                        }
                    }
                    if (connection != null && failure == null && registry.get(id)?.wifiRemote?.phase == WifiRemotePhase.Closing) {
                        shutdown = try {
                            connection.turnOffWifi()
                        } catch (_: Exception) {
                            WifiShutdownStatus.Unconfirmed
                        }
                    }
                } finally {
                    try {
                        connection?.close()
                    } catch (_: Exception) { /* Best-effort socket teardown. */
                    } finally {
                        _image.value = null
                        _liveViewFrame.value = null
                        registry.updateWifiRemote(
                            id, if (failure == null) WifiRemoteState(wifiShutdown = shutdown, purpose = purpose)
                            else WifiRemoteState(WifiRemotePhase.Failed, failure, purpose = purpose)
                        )
                        releaseControls(id)
                        binding = null
                        job = null
                        _owner.value = null
                        log.i { "Wi-Fi remote attempt=$attempt cleanup complete; failure=$failure shutdown=$shutdown" }
                    }
                }
            }
        }
    }

    private fun startPreview(
        id: String,
        connection: WifiRemoteConnection,
        parent: CoroutineScope,
        trigger: LiveViewTrigger = LiveViewTrigger.Initial,
    ) {
        if (!connection.hasLiveViewStream) {
            log.i { "Wi-Fi live view not used for this connection (photo transfer only)" }
            updateReady(id) {
                it.copy(
                    hasLiveView = false,
                    supportsLiveView = false,
                    liveViewPaused = false,
                    preview = WifiPreviewStatus.Unavailable,
                )
            }
            return
        }
        val previous = previewJob
        previewJob = parent.launch(start = CoroutineStart.UNDISPATCHED) {
            // A paused stream can still own the HTTP socket and LIVE_VIEW_ENABLE. Its teardown
            // must finish before the next collector enables the same controls.
            if (previous != null) {
                withContext(NonCancellable) { previous.cancelAndJoin() }
                currentCoroutineContext().ensureActive()
            }
            val diagnostics = WifiLiveViewDiagnostics(attempt, trigger)
            var receivedFrame = false
            var staleWatchdog: Job? = null
            var end = "Eof"
            try {
                connection.liveViewFrames(diagnostics).collect { frame ->
                    diagnostics.frame(frame)
                    receivedFrame = true
                    staleWatchdog?.cancel()
                    staleWatchdog = launch {
                        delay(liveViewStaleTimeoutMs)
                        updateReady(id) {
                            if (it.preview == WifiPreviewStatus.Streaming) it.copy(liveViewPaused = true)
                            else it
                        }
                    }
                    _image.value = frame.image
                    _liveViewFrame.value = frame
                    updateReady(id) {
                        it.copy(
                            hasLiveView = true,
                            supportsLiveView = true,
                            liveViewPaused = false,
                            preview = WifiPreviewStatus.Streaming,
                        )
                    }
                }
                updateReady(id) { it.copy(hasLiveView = false, liveViewPaused = false, preview = WifiPreviewStatus.Failed) }
            } catch (cancelled: CancellationException) {
                end = if (controlLinkLost) "ControlLost" else "Cancelled"
                currentCoroutineContext().ensureActive()
                end = if (cancelled is TimeoutCancellationException) {
                    if (receivedFrame) "FrameTimeout" else "FirstFrameTimeout"
                } else "StreamCancelled"
                updateReady(id) { it.copy(hasLiveView = false, liveViewPaused = false, preview = WifiPreviewStatus.Failed) }
            } catch (failure: Exception) {
                end = when (failure) {
                    is CameraHttpTruncated -> "HttpTruncated.${failure.part}"
                    is SonyLiveViewHttpStatus -> "HttpStatus.${failure.status}"
                    is SonyLiveViewEof -> "Eof"
                    is SonyLiveViewDecodeFailed -> "DecodeFailed"
                    else -> failure::class.simpleName ?: "StreamError"
                }
                updateReady(id) { it.copy(hasLiveView = false, liveViewPaused = false, preview = WifiPreviewStatus.Failed) }
            } finally {
                staleWatchdog?.cancel()
                val ptpReady = !controlLinkLost && connection.isPtpOpen &&
                    registry.get(id)?.wifiRemote?.phase == WifiRemotePhase.Ready
                diagnostics.end(end, ptpReady)
                _image.value = null
                _liveViewFrame.value = null
            }
        }
    }

    private fun updateReady(id: String, update: (WifiRemoteState) -> WifiRemoteState) {
        val state = registry.get(id)?.wifiRemote ?: return
        if (state.phase == WifiRemotePhase.Ready) registry.updateWifiRemote(id, update(state))
    }
}
