package com.saschl.cameragps.service

import androidx.compose.ui.graphics.ImageBitmap
import com.sasch.cameragps.sharednew.remote.wifi.VirtualPhotoDownloads
import com.sasch.cameragps.sharednew.remote.wifi.VirtualPhotoLibrary
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraPhoto
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferState
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiPhotoDownloadFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * A virtual camera every photo of which is downloadable, through a download that streams for as
 * long as the session lets it: over a minute of the main thread's clock, several times what the
 * test's waits move it (the rig steps that clock by 50 ms behind a pause of at least 5 ms), so a
 * download that ended was ended by the phone.
 *
 * This is the camera's side of a transfer. What it records is what the camera sees of the phone:
 * the progress it reported, whether it was cut off or ran to the end, and how often the phone
 * released the network request it had opened for this session.
 *
 * Pictures are not part of it: [image] answers `null`, so no thumbnail or preview drawing runs on
 * the host while the transfer is observed.
 */
internal class SuspendableDownloadLibrary(
    cameraName: String,
    override val photos: List<WifiCameraPhoto>,
) : VirtualPhotoLibrary, VirtualPhotoDownloads {
    override val cameraName = cameraName
    override val phaseDelayMs = 0L
    override val downloads get() = this
    override val downloadableHandles = photos.mapTo(HashSet()) { it.handle }

    /** Every progress report the camera made, oldest first. */
    val progressReports = CopyOnWriteArrayList<WifiImageTransferState>()

    /** How often the phone released this session's network request. */
    val networkRequestCloses = AtomicInteger()

    /** How many downloads were cut off before the last byte. */
    val cutOff = AtomicInteger()

    /** How many downloads ran to the last byte. */
    val finished = AtomicInteger()

    override suspend fun image(handle: Long, preview: Boolean): ImageBitmap? = null

    override suspend fun download(
        handle: Long,
        format: WifiPhotoDownloadFormat,
        onProgress: (WifiImageTransferState) -> Unit,
    ): WifiImageTransferState {
        val filename = photos.first { it.handle == handle }.filename
        var received = 0L
        try {
            while (received < PHOTO_BYTES) {
                delay(CHUNK_MILLIS)
                received = minOf(PHOTO_BYTES, received + CHUNK_BYTES)
                val report = WifiImageTransferState(
                    status = WifiImageTransferStatus.Downloading,
                    filename = filename,
                    bytesReceived = received,
                    totalBytes = PHOTO_BYTES,
                    totalFiles = 1,
                )
                progressReports += report
                onProgress(report)
            }
            finished.incrementAndGet()
            return WifiImageTransferState(
                status = WifiImageTransferStatus.Saved,
                filename = filename,
                bytesReceived = PHOTO_BYTES,
                totalBytes = PHOTO_BYTES,
                completedFiles = 1,
                totalFiles = 1,
            )
        } catch (e: CancellationException) {
            cutOff.incrementAndGet()
            throw e
        }
    }

    override fun onNetworkRequestClosed() {
        networkRequestCloses.incrementAndGet()
    }

    private companion object {
        const val PHOTO_BYTES = 40L * 1024 * 1024
        const val CHUNK_BYTES = 64L * 1024
        const val CHUNK_MILLIS = 100L
    }
}
