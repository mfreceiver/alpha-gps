package com.sasch.cameragps.sharednew.remote.wifi

/** In-memory evidence only. Do not persist or log this object without first hashing it. */
internal data class WifiDownloadHistoryIdentity(
    val camera: String,
    val media: List<Byte>,
    val slot: Int,
    val handle: Long,
    val filename: String,
    val size: Long,
    val mimeType: String,
    val capturedAt: String,
    val created: Long,
    val modified: Long,
    val format: WifiPhotoDownloadFormat,
) {
    override fun toString(): String = "WifiDownloadHistoryIdentity(redacted)"
}

/** Unknown card or file metadata never establishes that a download was previously saved. */
internal fun downloadHistoryIdentity(
    camera: String,
    media: List<Byte>,
    slot: Int,
    photo: WifiCameraPhoto,
    created: Long,
    modified: Long,
    format: WifiPhotoDownloadFormat,
    copyMedia: Boolean = true,
): WifiDownloadHistoryIdentity? {
    if (camera.isBlank() || media.isEmpty() || media.all { it == 0.toByte() } ||
        slot !in 1..2 || photo.filename.isBlank() || photo.size <= 0 ||
        photo.mimeType.isBlank() || photo.capturedAt.isBlank() || created <= 0 || modified <= 0
    ) return null
    return WifiDownloadHistoryIdentity(
        camera.uppercase(), if (copyMedia) media.toList() else media, slot, photo.handle, photo.filename, photo.size,
        photo.mimeType, photo.capturedAt, created, modified, format,
    )
}
