package com.sasch.cameragps.sharednew.remote.wifi

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Failure paths of [AndroidCameraImageStore] against a gallery that keeps what it was asked to do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidCameraImageStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val info = SonyImageInfo(8, "DSC0123.JPG", "image/jpeg", "20260924T100000")

    @Test
    fun publishedRowIsAvailableOnlyAfterSuccessfulCommit() = runBlocking {
        Gallery(context.contentResolver) { java.io.ByteArrayOutputStream() }
        val destination = AndroidCameraImageStore(context).create(info)
        assertEquals(null, destination.committedMediaId)
        destination.write(byteArrayOf(1, 2, 3))
        destination.commit()
        assertEquals(1L, destination.committedMediaId)
    }

    @Test
    fun writeFailingMidwaySurfacesTheFailureAndAbortRemovesThePendingEntry() = runBlocking {
        val stream = FailingOutputStream(acceptedBytes = 4)
        val gallery = Gallery(context.contentResolver) { stream }

        val destination = AndroidCameraImageStore(context).create(info)
        val failure = try {
            assertFailsWith<IOException> {
                destination.write(byteArrayOf(1, 2, 3, 4))
                destination.write(byteArrayOf(5, 6, 7, 8))
            }
        } finally {
            // What the transfer does with a destination it owns once writing has failed.
            destination.abort()
        }

        assertEquals("write failed: ENOSPC (No space left on device)", failure.message)
        assertEquals(4, stream.accepted)
        assertTrue(stream.closed, "The failed entry's stream must not be left open")
        val entry = gallery.registered.single()
        assertEquals("DSC0123.JPG", entry.getAsString(MediaStore.MediaColumns.DISPLAY_NAME))
        assertEquals("image/jpeg", entry.getAsString(MediaStore.MediaColumns.MIME_TYPE))
        assertEquals(1, entry.getAsInteger(MediaStore.MediaColumns.IS_PENDING))
        assertEquals(gallery.rows, gallery.removed, "The half-written entry must not stay registered")
        assertTrue(gallery.published.isEmpty(), "A half-written entry must never be published")
    }

    @Test
    fun abortRejectsUnconfirmedGalleryDeletion() = runBlocking {
        val gallery = Gallery(context.contentResolver) { FailingOutputStream(8) }
        val destination = AndroidCameraImageStore(context).create(info)
        gallery.deleteResult = 0
        assertFailsWith<IllegalStateException> { destination.abort() }
        Unit
    }

    @Test
    fun entryThatCannotBeOpenedSurfacesTheFailureAndIsDeregistered() = runBlocking {
        val gallery = Gallery(context.contentResolver) { throw FileNotFoundException("Permission denied") }

        val failure = assertFailsWith<FileNotFoundException> { AndroidCameraImageStore(context).create(info) }

        assertEquals("Permission denied", failure.message)
        assertEquals(1, gallery.registered.size, "The entry is registered before its stream is opened")
        assertEquals(gallery.rows, gallery.removed, "An entry without a stream must be deregistered")
        assertTrue(gallery.published.isEmpty())
    }

    @Test
    fun cancellationOverlappingWriteIoExceptionPropagatesCancellationAndRemovesPendingEntry() = runBlocking {
        val enteredWrite = CompletableDeferred<Unit>()
        val releaseWrite = CountDownLatch(1)
        val stream = object : OutputStream() {
            override fun write(buffer: ByteArray, offset: Int, length: Int) {
                enteredWrite.complete(Unit)
                assertTrue(releaseWrite.await(5, TimeUnit.SECONDS))
                throw IOException("write failed: ENOSPC after cancel")
            }

            override fun write(oneByte: Int) = write(byteArrayOf(oneByte.toByte()), 0, 1)

            override fun close() {
                throw IOException("close failed after broken write")
            }
        }
        val gallery = Gallery(context.contentResolver) { stream }
        val destination = AndroidCameraImageStore(context).create(info)

        var caught: Throwable? = null
        val job = launch {
            try {
                destination.write(byteArrayOf(1, 2, 3, 4))
            } catch (failure: Throwable) {
                caught = failure
                throw failure
            } finally {
                destination.abort()
            }
        }
        enteredWrite.await()
        job.cancel()
        releaseWrite.countDown()
        job.join()

        assertIs<CancellationException>(
            caught,
            "write() must propagate CancellationException when cancelled before IOException",
        )
        assertEquals(gallery.rows, gallery.removed, "The pending gallery entry must be deleted on abort")
        assertTrue(gallery.published.isEmpty(), "A cancelled entry must never be published")
    }

    /**
     * The picture gallery as the store sees it through [resolver]. Every entry it hands out gets its own
     * row address and the stream [openStream] produces; what the store registers, removes or publishes
     * stays on record.
     */
    private class Gallery(
        private val resolver: ContentResolver,
        private val openStream: () -> OutputStream,
    ) : ContentProvider() {
        val registered = mutableListOf<ContentValues>()
        val rows = mutableListOf<Uri>()
        val removed = mutableListOf<Uri>()
        val published = mutableListOf<ContentValues>()
        var deleteResult = 1

        init {
            ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, this)
        }

        override fun onCreate() = true

        override fun getType(uri: Uri): String? = null

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            registered += ContentValues(requireNotNull(values))
            val row = uri.buildUpon().appendPath("${rows.size + 1}").build()
            rows += row
            shadowOf(resolver).registerOutputStreamSupplier(row) { openStream() }
            return row
        }

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            removed += uri
            return deleteResult
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            published += ContentValues(requireNotNull(values))
            return 1
        }
    }

    /** Accepts the first [acceptedBytes] bytes, then fails like a full disk on every later write. */
    private class FailingOutputStream(private val acceptedBytes: Int) : OutputStream() {
        var accepted = 0
            private set
        var closed = false
            private set

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            if (accepted + length > acceptedBytes) throw IOException("write failed: ENOSPC (No space left on device)")
            accepted += length
        }

        override fun write(oneByte: Int) = write(byteArrayOf(oneByte.toByte()), 0, 1)

        override fun close() {
            closed = true
        }
    }
}
