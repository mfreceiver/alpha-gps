package com.sasch.cameragps.sharednew.remote.wifi

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.jetbrains.compose.resources.decodeToImageBitmap
import kotlin.time.Duration.Companion.milliseconds

internal interface SonyLiveViewByteStream {
    /** Each chunk is owned by the caller and bounded to 64 KiB. Null means EOF. */
    suspend fun read(): ByteArray?
    suspend fun close()
}

internal fun interface SonyLiveViewHttpTransport {
    suspend fun open(endpoint: SonyLiveViewEndpoint): SonyLiveViewByteStream
}

internal class SonyLiveViewEof : Exception()
internal class SonyLiveViewDecodeFailed : Exception()

internal class SonyLiveViewHttpStatus(val status: Int) : Exception("Live-view HTTP status $status")

/** Collect on the session's Main.immediate scope. Leaving collection releases preview controls. */
internal class SonyLiveViewStream(
    private val commands: PtpIpCommandQueue,
    private val capabilities: SonyPtpInitializationResult.Ready,
    private val events: PtpIpEventMonitor,
    private val http: SonyLiveViewHttpTransport,
    private val decodeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private var collecting = false

    fun images(endpoint: SonyLiveViewEndpoint): Flow<ImageBitmap> =
        decodedFrames(endpoint).map { it.image }

    fun decodedFrames(
        endpoint: SonyLiveViewEndpoint,
        diagnostics: WifiLiveViewDiagnostics? = null,
    ): Flow<WifiLiveViewFrame> = frames(endpoint, diagnostics).map { frame ->
        val decoded = withContext(decodeDispatcher) {
            try {
                frame.imageBytes.decodeToImageBitmap().also {
                    require(it.width == frame.width && it.height == frame.height)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                throw SonyLiveViewDecodeFailed()
            }
        }
        WifiLiveViewFrame(image = decoded, jpegBytes = frame.imageBytes)
    }

    fun frames(
        endpoint: SonyLiveViewEndpoint,
        diagnostics: WifiLiveViewDiagnostics? = null,
    ): Flow<SonyLiveViewFrame> = flow {
        coroutineScope {
            check(!collecting) { "Live view is already running" }
            val enableControls = capabilities.isRemoteWithTransfer
            require(!enableControls || (capabilities.deviceInfo.supports(SonyPtpOperation.SDIO_CONTROL_DEVICE) &&
                capabilities.extendedInfo.supportsControl(SonyPtpControlCode.LIVE_VIEW_ENABLE))) {
                "Camera does not advertise live view"
            }
            collecting = true
            var stream: SonyLiveViewByteStream? = null
            var liveviewAttempted = false
            val eventWatcher = launch {
                events.isClosed.first { it }
                error("Live-view event channel closed")
            }
            try {
                // Remote shooting consumes only the live image. Do not request post-capture
                // review (0xd312); a valid JPEG alone cannot identify the camera's display mode.
                if (enableControls) {
                    liveviewAttempted = true
                    val enabled = control(SonyPtpControlCode.LIVE_VIEW_ENABLE, true)
                    diagnostics?.event("enable ${enabled.diagnosticSummary()}")
                    check(accepted(enabled)) { "Live-view enable failed" }
                } else diagnostics?.event("enable=notRequired")
                val opened = openWithRetry(endpoint, diagnostics)
                stream = opened
                val decoder = SonyLiveViewFrameDecoder()
                while (true) {
                    val frames = withTimeout(10_000.milliseconds) {
                        var decoded = emptyList<SonyLiveViewFrame>()
                        while (decoded.isEmpty()) {
                            val chunk = opened.read() ?: throw SonyLiveViewEof()
                            require(chunk.isNotEmpty() && chunk.size <= 64 * 1024) { "Invalid live-view chunk" }
                            decoded = withContext(decodeDispatcher) { decoder.feed(chunk) }
                        }
                        decoded
                    }
                    for (frame in frames) emit(frame)
                }
            } finally {
                eventWatcher.cancel()
                withContext(NonCancellable) {
                    try {
                        stream?.close()
                    } finally {
                        try {
                            if (liveviewAttempted) {
                                val released = control(SonyPtpControlCode.LIVE_VIEW_ENABLE, false)
                                diagnostics?.event("release ${released.diagnosticSummary()}")
                            }
                        } finally {
                            collecting = false
                        }
                    }
                }
            }
        }
    }.buffer(capacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private suspend fun openWithRetry(
        endpoint: SonyLiveViewEndpoint,
        diagnostics: WifiLiveViewDiagnostics?,
    ): SonyLiveViewByteStream {
        var opened: SonyLiveViewByteStream? = null
        try {
            return withTimeout(15_000.milliseconds) {
                repeat(3) { attempt ->
                    val trigger = if (attempt == 0) diagnostics?.trigger else "Http503Retry"
                    diagnostics?.event("httpOpen=${attempt + 1} trigger=$trigger")
                    try {
                        val stream = http.open(endpoint)
                        opened = stream
                        diagnostics?.event("httpStatus=200")
                        return@withTimeout stream
                    } catch (failure: SonyLiveViewHttpStatus) {
                        diagnostics?.event("httpStatus=${failure.status}")
                        if (failure.status != 503 || attempt == 2) throw failure
                        delay(500.milliseconds)
                    }
                }
                error("Live-view open failed")
            }
        } catch (failure: Throwable) {
            withContext(NonCancellable) { opened?.close() }
            throw failure
        }
    }

    private suspend fun control(code: Int, down: Boolean): PtpIpTransactionResult {
        val params = if ((capabilities.vendorCodeVersion ?: 0) >= 310) listOf(code.toLong(), 1L)
        else listOf(code.toLong())
        return commands.executeDataOut(SonyPtpOperation.SDIO_CONTROL_DEVICE, params,
            byteArrayOf(if (down) 2 else 1, 0), operationTimeoutMs = 3_000)
    }

    private fun accepted(result: PtpIpTransactionResult) =
        result is PtpIpTransactionResult.Response && result.response.code == 0x2001

}
