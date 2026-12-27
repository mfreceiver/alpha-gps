package com.sasch.cameragps.sharednew.remote.wifi

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class AndroidCameraImageStore(private val context: Context) : CameraImageStore {
    private companion object {
        val conversionCache = CameraConversionCache()
    }

    override val canConvertHeif: Boolean get() = true

    override suspend fun createJpeg(info: SonyImageInfo): CameraImageDestination {
        check(canConvertHeif)
        require(info.mimeType == "image/heif")
        return withContext(NonCancellable) {
            val directory = withContext(Dispatchers.IO) { conversionCache.directory(context.cacheDir) }
            AndroidCameraJpegDestination.create(directory, info, this@AndroidCameraImageStore, ::convertAndroidHeifToJpeg)
        }
    }

    // Creation returns ownership even if cancelled during blocking storage I/O.
    override suspend fun create(info: SonyImageInfo): CameraImageDestination =
        withContext(NonCancellable) {
            withContext(Dispatchers.IO) { createMediaStoreImage(info) }
        }

    private fun createMediaStoreImage(info: SonyImageInfo): CameraImageDestination {
        val resolver = context.contentResolver
        val uri = checkNotNull(
            resolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, info.filename)
                    put(MediaStore.MediaColumns.MIME_TYPE, info.mimeType)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Alpha GPS")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                })
        )
        val stream = try {
            checkNotNull(resolver.openOutputStream(uri, "w"))
        } catch (failure: Throwable) {
            resolver.delete(uri, null, null); throw failure
        }
        return object : CameraImageDestination {
            private var committed = false
            override val committedMediaId: Long? get() = if (committed) uri.lastPathSegment?.toLongOrNull() else null
            override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                try {
                    stream.write(bytes)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    currentCoroutineContext().ensureActive()
                    throw failure
                }
                currentCoroutineContext().ensureActive()
            }

            override suspend fun commit() = withContext(NonCancellable + Dispatchers.IO) {
                stream.close()
                check(
                    resolver.update(
                        uri,
                        ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                        null,
                        null
                    ) == 1
                )
                committed = true
            }

            override suspend fun abort() = withContext(NonCancellable + Dispatchers.IO) {
                if (!committed) try {
                    try {
                        stream.close()
                    } catch (_: Exception) {
                    }
                } finally {
                    check(resolver.delete(uri, null, null) == 1) { "Pending gallery entry was not removed" }
                }
                Unit
            }
        }
    }
}
