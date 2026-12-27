package com.sasch.cameragps.sharednew.remote.wifi

internal data class WifiCameraCapture(val id: String, val files: List<WifiCameraPhoto>) {
    val previewCandidates: List<WifiCameraPhoto>
        get() = files.sortedBy {
            when (it.mimeType) {
                "image/jpeg" -> 0
                "image/heif" -> 1
                "image/x-sony-arw" -> 2
                else -> 3
            }
        }

    val preview: WifiCameraPhoto get() = previewCandidates.first()

    val thumbnail: WifiCameraPhoto
        get() = files.firstOrNull { it.mimeType == "image/x-sony-arw" } ?: preview

    val name: String get() = preview.filename.substringBeforeLast('.')
}

internal fun groupCameraPhotos(photos: List<WifiCameraPhoto>): List<WifiCameraCapture> =
    photos.groupBy { it.captureId ?: "file:${it.handle}" }
        .map { (id, files) -> WifiCameraCapture(id, files) }

internal val WifiCameraPhoto.formatLabel: String
    get() = when (mimeType) {
        "image/x-sony-arw" -> "RAW"
        "image/jpeg" -> "JPEG"
        "image/heif" -> "HEIF"
        else -> filename.substringAfterLast('.').uppercase()
    }

/** One published page; the first capture with a preview handle wins, as in a linear search. */
internal class PreviewCaptureIndex(
    private val owner: String,
    private val generation: Long,
    private val revision: Long,
    private val dateKey: String?,
    private val photos: List<WifiCameraPhoto>,
    captures: List<WifiCameraCapture>,
) {
    private val byHandle = buildMap {
        for (capture in captures) {
            val handle = capture.preview.handle
            if (handle !in this) put(handle, capture)
        }
    }

    fun matches(owner: String, browser: WifiPhotoBrowserState): Boolean =
        this.owner == owner && generation == browser.browserGeneration &&
            revision == browser.pageRevision && dateKey == browser.dateKey && photos === browser.photos

    fun find(handle: Long): WifiCameraCapture? = byHandle[handle]
}
