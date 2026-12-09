package com.sasch.cameragps.sharednew.remote.wifi

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withContext

/*
 * The rig shared by the WifiRemote controller tests: the camera connection with every failure
 * and gate a test can switch on, the ready-made connections, the background setup and the step
 * that opens the first day on the test scheduler. The only check in here is the background
 * setup's own precondition; what a test observes, the test observes itself.
 */
internal class PreviewBitmap(override val width: Int = 1600, override val height: Int = 800) :
    ImageBitmap {
    override val colorSpace = ColorSpaces.Srgb
    override val hasAlpha = false
    override val config = ImageBitmapConfig.Argb8888
    override fun prepareToDraw() = Unit
    override fun readPixels(
        buffer: IntArray, startX: Int, startY: Int, width: Int,
        height: Int, bufferOffset: Int, stride: Int
    ) = Unit
}

internal class Connection : WifiRemoteConnection {
    var probe: suspend () -> PropertyProbeStatus = { PropertyProbeStatus.Unsupported }
    override suspend fun probeProperties() = probe()
    override val cameraName = "Test camera"
    override val canCapture = true
    override val canTransferImages = true
    override var canConvertHeif = true
    var browsing = false
    var downloads = 0
    var failDownloadWith: Exception? = null
    var photos = listOf(WifiCameraPhoto(42L, "DSC.JPG", 100L, "image/jpeg", ""))
    val thumbnailRequests = mutableListOf<Long>()
    var thumbnailImage: ImageBitmap? = null
    /** Runs after the request is recorded; lets a test stall or observe a specific request. */
    var thumbnailHook: (suspend (Long) -> Unit)? = null
    val throwingThumbnails = mutableSetOf<Long>()
    val missingThumbnails = mutableSetOf<Long>()
    val screenPreviewRequests = mutableListOf<Long>()
    var screenPreviewGate: CompletableDeferred<Unit>? = null
    var screenPreviewImage: ImageBitmap? = PreviewBitmap()
    var ignorePreviewCancellation = false
    var failScreenPreview = false
    val unavailablePreviews = mutableSetOf<Long>()
    val failingPreviews = mutableSetOf<Long>()
    var dayGate: CompletableDeferred<Unit>? = null
    var failDay = false
    val downloadedHandles = mutableListOf<Long>()
    val downloadedFormats = mutableListOf<WifiPhotoDownloadFormat>()
    var failBrowserExit = false
    /** Held open by a test that wants the browser's exit (the bounded cleanup step) to never answer. */
    var browserExitGate: CompletableDeferred<Unit>? = null
    val downloadResult = CompletableDeferred<WifiImageTransferState>()
    var downloadResults: Channel<WifiImageTransferState>? = null
    var afterDownload: (() -> Unit)? = null
    var catalogOpens = 0
    val dayRequests = mutableListOf<String>()
    var failCatalog = false
    override suspend fun openCatalog(): List<DateGroup> {
        catalogOpens++
        check(!failCatalog)
        browsing = true
        cleanup += "browse"
        return CatalogSnapshot.of(groupCameraPhotos(photos)).dates
    }

    override suspend fun dayPhotos(dateKey: String): CameraPhotoPage {
        dayRequests += dateKey
        dayGate?.await()
        check(!failDay)
        return CatalogSnapshot.of(groupCameraPhotos(photos)).day(dateKey)
    }

    override suspend fun photoThumbnail(handle: Long, stats: ThumbnailStatsSink?): ImageBitmap? {
        thumbnailRequests += handle
        thumbnailHook?.invoke(handle)
        check(handle !in throwingThumbnails) { "thumbnail $handle failed" }
        if (handle in missingThumbnails) return null
        return thumbnailImage
    }

    override suspend fun photoPreview(handle: Long): ImageBitmap? {
        screenPreviewRequests += handle
        val gate = screenPreviewGate
        if (ignorePreviewCancellation) withContext(NonCancellable) { gate?.await() }
        else gate?.await()
        check(!failScreenPreview && handle !in failingPreviews)
        return screenPreviewImage.takeUnless { handle in unavailablePreviews }
    }

    override suspend fun downloadPhoto(
        handle: Long,
        format: WifiPhotoDownloadFormat,
        onProgress: (WifiImageTransferState) -> Unit
    ): WifiImageTransferState {
        downloads++
        failDownloadWith?.let { throw it }
        downloadedHandles += handle
        downloadedFormats += format
        return try {
            val filename = photos.first { it.handle == handle }.filename
            onProgress(
                WifiImageTransferState(
                    if (format == WifiPhotoDownloadFormat.Jpeg) WifiImageTransferStatus.Converting
                    else WifiImageTransferStatus.Downloading,
                    filename, bytesReceived = 20, totalBytes = 100
                )
            )
            (downloadResults?.receive() ?: downloadResult.await()).copy(filename = filename)
                .also { afterDownload?.invoke() }
        } finally {
            cleanup += "download"
        }
    }

    override suspend fun closePhotoBrowser() {
        if (!browsing) return
        check(!failBrowserExit)
        cleanup += "browse-close"
        browserExitGate?.await()
        browsing = false
    }
    val cleanup = mutableListOf<String>()
    val losses = Channel<Unit>(Channel.CONFLATED)
    var result = CompletableDeferred<WifiCaptureStatus>()
    var captures = 0
    var shutdownEnabled = false
    var previewStarts = 0
    override var hasLiveViewStream: Boolean = true
    override val images: Flow<ImageBitmap> = flow {
        previewStarts++
        try { awaitCancellation() } finally { cleanup += "preview" }
    }
    override val lost = losses.receiveAsFlow()
    override suspend fun capture(): WifiCaptureStatus {
        captures++
        return try { result.await() } finally { cleanup += "capture" }
    }
    var closeGate: CompletableDeferred<Unit>? = null
    override suspend fun close() {
        cleanup += "connection"
        closeGate?.await()
    }
    override suspend fun turnOffWifi(): WifiShutdownStatus {
        if (!shutdownEnabled) return WifiShutdownStatus.NotRequested
        cleanup += "wifi-off"
        return WifiShutdownStatus.Requested
    }
}

internal data class BackgroundFixture(
    val controller: WifiRemoteController,
    val registry: CameraSessionRegistry,
    val connection: Connection,
)

@OptIn(ExperimentalCoroutinesApi::class)
internal fun TestScope.backgroundFixture(
    connection: Connection = batchConnection(),
    timeoutMs: Long = 30 * 60 * 1_000L,
): BackgroundFixture {
    val registry = CameraSessionRegistry().apply {
        upsert("camera") { it.copy(phase = BleSessionPhase.Transmitting) }
        upsert("other") { it.copy(phase = BleSessionPhase.Transmitting) }
    }
    val controller = WifiRemoteController(
        backgroundScope, registry, { _, _ -> connection }, {}, {},
        backgroundDownloadTimeoutMs = timeoutMs,
    )
    controller.connect("camera", "127.0.0.1")
    runCurrent()
    openFirstDay(controller)
    // No assertion here: the rig only assembles. Every caller checks the precondition itself
    // (the first day is open) right after this call, before it does anything else.
    return BackgroundFixture(controller, registry, connection)
}

internal val pageSize = 60

@OptIn(ExperimentalCoroutinesApi::class)
internal fun TestScope.openFirstDay(
    controller: WifiRemoteController,
    id: String = "camera",
) {
    controller.browseDates(id)
    runCurrent()
    val dateKey = controller.sessions.value[id.uppercase()]?.wifiRemote?.photoBrowser?.dates?.firstOrNull()?.key
    if (dateKey != null) {
        controller.browseDate(id, dateKey)
        runCurrent()
    }
}

internal fun pagedConnection() = Connection().apply {
    photos = (0 until pageSize + 2).flatMap { index ->
        listOf(
            WifiCameraPhoto(
                index * 2L,
                "$index.JPG",
                100,
                "image/jpeg",
                "",
                captureId = "photo:$index"
            ),
            WifiCameraPhoto(
                index * 2L + 1,
                "$index.ARW",
                100,
                "image/x-sony-arw",
                "",
                captureId = "photo:$index"
            ),
        )
    }
}

internal fun datedConnection() = Connection().apply {
    photos = listOf(
        WifiCameraPhoto(1L, "A.JPG", 100, "image/jpeg", "20240501T100000", captureId = "a"),
        WifiCameraPhoto(2L, "A.ARW", 100, "image/x-sony-arw", "20240501T100000", captureId = "a"),
        WifiCameraPhoto(3L, "B.JPG", 100, "image/jpeg", "20240502T100000", captureId = "b"),
    )
}

internal fun twoDayConnection() = Connection().apply {
    photos = listOf(
        WifiCameraPhoto(0L, "0.JPG", 100, "image/jpeg", "20240502T100000", captureId = "photo:0"),
        WifiCameraPhoto(1L, "0.ARW", 100, "image/x-sony-arw", "20240502T100000", captureId = "photo:0"),
        WifiCameraPhoto(2L, "1.JPG", 100, "image/jpeg", "20240502T090000", captureId = "photo:1"),
        WifiCameraPhoto(3L, "1.ARW", 100, "image/x-sony-arw", "20240502T090000", captureId = "photo:1"),
        WifiCameraPhoto(4L, "2.JPG", 100, "image/jpeg", "20240501T100000", captureId = "photo:2"),
        WifiCameraPhoto(5L, "2.ARW", 100, "image/x-sony-arw", "20240501T100000", captureId = "photo:2"),
        WifiCameraPhoto(6L, "3.JPG", 100, "image/jpeg", "20240501T090000", captureId = "photo:3"),
        WifiCameraPhoto(7L, "3.ARW", 100, "image/x-sony-arw", "20240501T090000", captureId = "photo:3"),
    )
}

internal fun batchConnection() = Connection().apply {
    photos = listOf(
        WifiCameraPhoto(42, "ONE.HIF", 100, "image/heif", "", captureId = "one"),
        WifiCameraPhoto(43, "ONE.ARW", 100, "image/x-sony-arw", "", captureId = "one"),
        WifiCameraPhoto(44, "TWO.JPG", 100, "image/jpeg", "", captureId = "two"),
        WifiCameraPhoto(
            45,
            "LARGE.ARW",
            600_000_000,
            "image/x-sony-arw",
            "",
            downloadable = false
        ),
    )
    downloadResults = Channel(Channel.UNLIMITED)
}

internal fun plannerConnection() = Connection().apply {
    photos = listOf(
        WifiCameraPhoto(1L, "H.HIF", 100, "image/heif", "20240501T100000", captureId = "h"),
        WifiCameraPhoto(2L, "J.JPG", 100, "image/jpeg", "20240501T100001", captureId = "jr"),
        WifiCameraPhoto(3L, "J.ARW", 100, "image/x-sony-arw", "20240501T100001", captureId = "jr"),
        WifiCameraPhoto(4L, "BIG.JPG", 100, "image/jpeg", "20240501T100002", downloadable = false, captureId = "big"),
    )
}
