package com.sasch.cameragps.sharednew.remote.wifi

import android.graphics.Bitmap
import androidx.exifinterface.media.ExifInterface
import com.diamondedge.logging.logging
import com.sasch.cameragps.heif.HeifDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * [onCancelCheck] hears every time the decoder asks whether the transfer still wants the photo, with the
 * number of the question; only tests pass it. The decoder asks in a fixed order: once before it decodes,
 * once before each tile of a grid image and once after it, so a whole decode of a grid of four tiles asks
 * six times and the third question comes after the first tile and before the second. (The tile loop of
 * libheif, as pinned, asks at the head of every round and still decodes the tile of that round.) Without
 * the hook the questions are not counted.
 */
internal suspend fun convertAndroidHeifToJpeg(source: File, target: File, onCancelCheck: ((check: Int) -> Unit)? = null) =
    withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        var stage = "decoding HEIF"
        try {
            val job = currentCoroutineContext()[Job]
            var questions = 0
            // Every decode, counted or not, is asked the same thing: whether the coroutine was cancelled.
            val bitmap = HeifDecoder.decodeFile(source.absolutePath, heifDecodeMemoryBudget()) {
                if (onCancelCheck != null) onCancelCheck(++questions)
                job?.isActive == false
            }

            try {
                currentCoroutineContext().ensureActive()
                stage = "encoding JPEG"
                writeEncodedJpeg({ target.outputStream() }) { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                currentCoroutineContext().ensureActive()
                stage = "copying EXIF"
                copyPhotoExif(source, target, bitmap.width, bitmap.height)
            } finally {
                bitmap.recycle()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // A decode the cancellation predicate stopped is reported as a decoding error; the caller asked for it.
            currentCoroutineContext().ensureActive()
            logging("CameraHeif").w(failure) { "JPEG conversion failed while $stage" }
            throw failure
        } catch (failure: OutOfMemoryError) {
            throw IOException("Insufficient memory for HEIF conversion", failure)
        }
}

internal class JpegStorageException(cause: IOException) : IOException("JPEG output storage failed", cause)

internal fun writeEncodedJpeg(open: () -> OutputStream, encode: (OutputStream) -> Boolean) {
    val stream = try {
        open()
    } catch (failure: IOException) {
        throw JpegStorageException(failure)
    }
    var writeFailure: IOException? = null
    fun record(failure: IOException): Nothing {
        if (writeFailure == null) writeFailure = failure
        throw failure
    }
    val tracked = object : OutputStream() {
        override fun write(value: Int) { try { stream.write(value) } catch (e: IOException) { record(e) } }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            try { stream.write(bytes, offset, length) } catch (e: IOException) { record(e) }
        }
        override fun flush() { try { stream.flush() } catch (e: IOException) { record(e) } }
        override fun close() { try { stream.close() } catch (e: IOException) { record(e) } }
    }
    try {
        val encoded = tracked.use { encode(it) }
        writeFailure?.let { throw JpegStorageException(it) }
        check(encoded)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        writeFailure?.let { throw JpegStorageException(it) }
        throw failure
    }
}

internal fun copyPhotoExif(
    source: File, target: File, width: Int, height: Int,
    readExif: (String) -> ByteArray = HeifDecoder::readExif,
    saveExif: (ExifInterface) -> Unit = { it.saveAttributes() },
) {
    val exif = readExif(source.absolutePath)
    val original = if (exif.isEmpty()) null else exif.inputStream().use {
        ExifInterface(it, ExifInterface.STREAM_TYPE_EXIF_DATA_ONLY)
    }
    val jpeg = ExifInterface(target)
    for (tag in PHOTO_EXIF_TAGS) original?.getAttribute(tag)?.let { jpeg.setAttribute(tag, it) }
    // libheif applies the HEIF rotation and mirroring to the pixels.
    jpeg.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
    jpeg.setAttribute(ExifInterface.TAG_IMAGE_WIDTH, width.toString())
    jpeg.setAttribute(ExifInterface.TAG_IMAGE_LENGTH, height.toString())
    jpeg.setAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION, width.toString())
    jpeg.setAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION, height.toString())
    jpeg.setAttribute(ExifInterface.TAG_COLOR_SPACE, "1")
    try {
        saveExif(jpeg)
    } catch (failure: IOException) {
        throw JpegStorageException(failure)
    }
}

private val PHOTO_EXIF_TAGS = listOf(
    ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_LENS_MAKE, ExifInterface.TAG_LENS_MODEL,
    ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
    ExifInterface.TAG_SUBSEC_TIME, ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
    ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
    ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
    ExifInterface.TAG_EXPOSURE_BIAS_VALUE, ExifInterface.TAG_EXPOSURE_PROGRAM, ExifInterface.TAG_EXPOSURE_MODE,
    ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
    ExifInterface.TAG_FLASH, ExifInterface.TAG_WHITE_BALANCE, ExifInterface.TAG_METERING_MODE,
    ExifInterface.TAG_ARTIST, ExifInterface.TAG_COPYRIGHT,
    ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
    ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
    ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
    ExifInterface.TAG_GPS_DATESTAMP, ExifInterface.TAG_GPS_TIMESTAMP,
    ExifInterface.TAG_GPS_IMG_DIRECTION, ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
)

internal fun heifDecodeMemoryBudget(): Long =
    (Runtime.getRuntime().maxMemory() * 2).coerceIn(256L * 1024 * 1024, 1024L * 1024 * 1024)
