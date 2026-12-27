package com.sasch.cameragps.sharednew.remote.wifi

/**
 * Reports the raw thumbnail bytes received from the camera (GET_THUMB or the content
 * catalog), measured from request start until the last byte arrived, before decoding.
 * Used by [WifiRemoteController] for the "AlphaThumb" diagnostics logs.
 */
internal fun interface ThumbnailStatsSink {
    fun onThumbnailBytes(handle: Long, bytes: Int, requestMs: Long)
}

/** One measured thumbnail fetch; [bitmapBytes] is null when decoding produced no bitmap. */
internal data class ThumbnailSample(
    val requestMs: Long,
    val bytes: Long,
    val bitmapBytes: Long? = null,
)

/** Pure aggregation of one browser page's thumbnail fetches into a single log line. */
internal fun thumbnailPageSummary(page: Int, expected: Int, samples: List<ThumbnailSample>): String {
    val stats = ThumbnailPageStats(page, expected)
    samples.forEach(stats::record)
    return stats.summaryLine()
}

/**
 * One loader batch: [fetched] of [requested] thumbnails arrived, [requestMs] is the summed camera
 * request time, [wallMs] the batch wall-clock time (includes pauses while a transfer ran).
 */
internal fun thumbnailBatchLine(
    page: Int, batch: Int, fetched: Int, requested: Int, requestMs: Long, wallMs: Long, bytes: Long,
): String = "page=$page batch=$batch n=$fetched/$requested reqMs=$requestMs wallMs=$wallMs bytes=$bytes"

internal fun thumbnailCancelledLine(page: Int, completed: Int, expected: Int): String =
    "page=$page cancelled after $completed/$expected thumbnails"

/**
 * Collects the thumbnails of one photo-browser page and yields each diagnostics line
 * at most once: the summary when the page finishes, or the cancellation line when the
 * page is switched away from or the coroutine is cancelled.
 */
internal class ThumbnailPageStats(private val page: Int, private val expected: Int) {
    private var count = 0
    private var requestTotalMs = 0L
    private var bytesTotal = 0L
    private var bitmapEstBytes = 0L
    private var maxMs: Long? = null
    private var reported = false

    val completed: Int get() = count

    fun record(sample: ThumbnailSample) {
        count++
        requestTotalMs += sample.requestMs
        bytesTotal += sample.bytes
        bitmapEstBytes += sample.bitmapBytes ?: 0L
        maxMs = maxMs?.let { maxOf(it, sample.requestMs) } ?: sample.requestMs
    }

    /** Page summary, returned at most once, and only once a thumbnail arrived. */
    fun takeSummary(): String? {
        if (reported || count == 0) return null
        reported = true
        return summaryLine()
    }

    internal fun summaryLine(): String {
        val avgMs = if (count == 0) 0L else requestTotalMs / count
        return "page=$page photos=$expected fetched=$count " +
                "reqTotalMs=$requestTotalMs reqAvgMs=$avgMs reqMaxMs=${maxMs ?: 0L} " +
                "bytesTotal=$bytesTotal bitmapEstBytes=$bitmapEstBytes"
    }

    /** Cancellation line, at most once, and never after the summary was taken. */
    fun takeCancelled(): String? {
        if (reported) return null
        reported = true
        return thumbnailCancelledLine(page, count, expected)
    }
}
