package com.sasch.cameragps.sharednew.remote.wifi

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow

/** Optional, session-scoped photo source for a debug camera. An empty list disables browsing. */
interface VirtualPhotoLibrary {
    val cameraName: String
    val photos: List<WifiCameraPhoto>
    val phaseDelayMs: Long
    suspend fun image(handle: Long, preview: Boolean): ImageBitmap?

    /**
     * The downloads this camera serves. `null`, the default, keeps every photo non-downloadable and
     * the session's network request silent: no library offers downloads unless it says so.
     */
    val downloads: VirtualPhotoDownloads? get() = null
}

/** What a debug camera reports of a transfer; offered through [VirtualPhotoLibrary.downloads]. */
interface VirtualPhotoDownloads {
    /** The handles this camera serves; they, and only they, are downloadable in the catalog. */
    val downloadableHandles: Set<Long>

    /** Serves one photo in the caller's coroutine and honours its cancellation. */
    suspend fun download(
        handle: Long,
        format: WifiPhotoDownloadFormat,
        onProgress: (WifiImageTransferState) -> Unit,
    ): WifiImageTransferState

    /** The session's network request was released. */
    fun onNetworkRequestClosed() = Unit
}

internal class VirtualPhotoAutomaticConnector(
    private val real: WifiAutomaticConnector,
    private val prepare: suspend (String) -> CameraWifiCredentials?,
    private val libraryFor: (String) -> VirtualPhotoLibrary?,
) : WifiAutomaticConnector {
    override val phonePreconditions get() = real.phonePreconditions

    override suspend fun open(
        identifier: String,
        scope: CoroutineScope,
        onPhase: (WifiRemotePhase) -> Unit,
    ): WifiRemoteConnection = open(identifier, scope, WifiSessionPurpose.Browse, onPhase)

    override suspend fun open(
        identifier: String,
        scope: CoroutineScope,
        purpose: WifiSessionPurpose,
        onPhase: (WifiRemotePhase) -> Unit,
    ): WifiRemoteConnection {
        val library = libraryFor(identifier) ?: return real.open(identifier, scope, purpose, onPhase)
        if (purpose != WifiSessionPurpose.Browse || library.photos.isEmpty()) {
            throw WifiRemoteConnectException(WifiRemoteFailure.CameraUnavailable)
        }

        val phaseDelay = library.phaseDelayMs
        val downloads = library.downloads
        return AutomaticWifiRemoteConnector(
            prepare = {
                delay(phaseDelay)
                prepare(it)
            },
            request = { VirtualPhotoNetworkRequest(phaseDelay, downloads?.let { it::onNetworkRequestClosed } ?: {}) },
            openCamera = { _, _, _ ->
                delay(phaseDelay)
                VirtualPhotoConnection(library)
            },
        ).open(identifier, scope, purpose, onPhase)
    }
}

private class VirtualPhotoNetworkRequest(phaseDelayMs: Long, private val onClosed: () -> Unit = {}) : CameraNetworkRequest<Unit> {
    override val events: Flow<CameraNetworkEvent<Unit>> = flow {
        delay(phaseDelayMs)
        emit(CameraNetworkEvent.Available(Unit))
        delay(phaseDelayMs)
        emit(CameraNetworkEvent.Ready(Unit, "127.0.0.1"))
    }

    override fun close() = onClosed()
}

internal class VirtualPhotoConnection(private val library: VirtualPhotoLibrary) : WifiRemoteConnection {
    override val cameraName get() = library.cameraName
    override val canCapture = false
    override val canTransferImages = true
    override val hasLiveViewStream = false
    override val images = emptyFlow<ImageBitmap>()
    override val lost = flow<Unit> { awaitCancellation() }

    private val downloads = library.downloads
    private val catalog = CatalogSnapshot.of(
        groupCameraPhotos(
            library.photos.map { it.copy(downloadable = it.handle in downloads?.downloadableHandles.orEmpty()) },
        ),
    )
    private var catalogOpen = false
    private var displayed = emptySet<Long>()

    override suspend fun openCatalog(): List<DateGroup> {
        displayed = emptySet()
        catalogOpen = true
        return catalog.dates
    }

    override suspend fun dayPhotos(dateKey: String): CameraPhotoPage {
        check(catalogOpen)
        val page = catalog.day(dateKey)
        displayed = page.photos.mapTo(HashSet()) { it.handle }
        return page
    }

    override suspend fun photoThumbnail(handle: Long, stats: ThumbnailStatsSink?): ImageBitmap? =
        if (catalogOpen && (handle in displayed || catalog.isCoverHandle(handle))) library.image(handle, false) else null

    override suspend fun photoPreview(handle: Long): ImageBitmap? =
        if (handle in displayed) library.image(handle, true) else null

    override suspend fun closePhotoBrowser() {
        displayed = emptySet()
        catalogOpen = false
    }

    override suspend fun downloadPhoto(
        handle: Long,
        format: WifiPhotoDownloadFormat,
        onProgress: (WifiImageTransferState) -> Unit,
    ): WifiImageTransferState = downloads?.download(handle, format, onProgress) ?: WifiImageTransferState(WifiImageTransferStatus.Failed)

    override suspend fun capture() = WifiCaptureStatus.Rejected
    override suspend fun close() = closePhotoBrowser()
}
