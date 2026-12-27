package com.sasch.cameragps.sharednew.remote.wifi

import com.sasch.cameragps.heif.InvalidHeifFileException as NativeInvalidHeifFileException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream

internal class AndroidCameraJpegDestination private constructor(
    private val source: File,
    private val stream: OutputStream,
    private val info: SonyImageInfo,
    private val store: CameraImageStore,
    private val convert: suspend (File, File) -> Unit,
) : CameraImageDestination {
    private var jpeg: File? = null
    private var output: CameraImageDestination? = null
    override var conversionFailed: Boolean = false
        private set
    override val committedMediaId: Long? get() = output?.committedMediaId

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

    override suspend fun prepare() = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        try {
            stream.close()
            currentCoroutineContext().ensureActive()
            val target = File.createTempFile("alpha-jpeg-", ".jpg", source.parentFile).also { jpeg = it }
            try {
                convert(source, target)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (storage: JpegStorageException) {
                currentCoroutineContext().ensureActive()
                throw storage
            } catch (invalid: NativeInvalidHeifFileException) {
                currentCoroutineContext().ensureActive()
                throw InvalidHeifFileException(invalid)
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                conversionFailed = true
                throw failure
            }
            currentCoroutineContext().ensureActive()
            require(target.length() > 0)
            val convertedInfo = info.copy(
                filename = info.filename.substringBeforeLast('.') + ".jpg",
                mimeType = "image/jpeg", size = target.length()
            )
            // Retain ownership if cancellation happens while storage is being created.
            val destination = withContext(NonCancellable) { store.create(convertedInfo).also { output = it } }
            currentCoroutineContext().ensureActive()
            target.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    destination.write(if (count == buffer.size) buffer else buffer.copyOf(count))
                }
            }
            currentCoroutineContext().ensureActive()
            destination.prepare()
            currentCoroutineContext().ensureActive()
            source.delete()
            target.delete()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            throw failure
        }
        Unit
    }

    override suspend fun commit() = checkNotNull(output).commit()

    override suspend fun abort() = withContext(NonCancellable + Dispatchers.IO) {
        try {
            output?.abort()
        } finally {
            try {
                try {
                    stream.close()
                } catch (_: Exception) {
                }
            } finally {
                val sourceRemoved = source.delete() || !source.exists()
                val jpegFile = jpeg
                val jpegRemoved = jpegFile == null || jpegFile.delete() || !jpegFile.exists()
                check(sourceRemoved && jpegRemoved) { "Could not remove conversion files" }
            }
        }
        Unit
    }

    companion object {
        suspend fun create(
            directory: File, info: SonyImageInfo, store: CameraImageStore,
            convert: suspend (File, File) -> Unit,
        ): CameraImageDestination = create(directory, info, store, File::outputStream, convert)

        internal suspend fun create(
            directory: File, info: SonyImageInfo, store: CameraImageStore,
            openStream: (File) -> OutputStream,
            convert: suspend (File, File) -> Unit,
        ): CameraImageDestination = withContext(NonCancellable) {
            withContext(Dispatchers.IO) {
                val source = File.createTempFile("alpha-heif-", ".hif", directory)
                try {
                    AndroidCameraJpegDestination(source, openStream(source), info, store, convert)
                } catch (failure: Throwable) {
                    source.delete()
                    throw failure
                }
            }
        }
    }
}
