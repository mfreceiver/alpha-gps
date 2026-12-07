package com.sasch.cameragps.sharednew.remote.wifi

import android.content.ContentResolver
import android.content.ContentUris
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [convertAndroidHeifToJpeg] with the device's HEIF decoder. */
class AndroidHeifConverterDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** A token of this test in the names of its photos, so that the gallery is only asked about them. */
    private val token = UUID.randomUUID().toString().substring(0, 8)

    /** The folders this test filled; each one is removed when the test ends. */
    private val folders = mutableListOf<File>()

    @After
    fun removeTheFoldersThisTestFilled() = folders.forEach { it.deleteRecursively() }

    @Test
    fun conversionYieldsAJpegTheCameraNameIsKeptInAndThatNeedsNoRotation() = runTest {
        val folder = newFolder()
        val source = HeifTestFixtures.original.writeTo(File(folder, "DSC04119.HIF"))
        val target = File(folder, "DSC04119.jpg")

        convertAndroidHeifToJpeg(source, target)

        assertEquals("image/jpeg", typeOf(target), "The copy is a JPEG, whatever the camera's file was named")
        val image = BitmapFactory.decodeFile(target.path)
        assertEquals(128, image.width, "The copy has the photo's own size")
        assertEquals(64, image.height)
        assertTrue(isRed(image.getPixel(64, 32)), "The copy shows the photo")
        val copy = ExifInterface(target.path)
        assertEquals("Alpha GPS test", copy.getAttribute(ExifInterface.TAG_MAKE), "The camera's name travels with the copy")
        assertEquals(
            ExifInterface.ORIENTATION_NORMAL.toString(),
            copy.getAttribute(ExifInterface.TAG_ORIENTATION),
            "The copy is marked as upright, so no viewer rotates it",
        )
    }

    @Test
    fun aPhotoStoredSidewaysIsTurnedUprightInThePixels() = runTest {
        val folder = newFolder()
        val source = HeifTestFixtures.rotated.writeTo(File(folder, "DSC04120.HIF"))
        val target = File(folder, "DSC04120.jpg")

        convertAndroidHeifToJpeg(source, target)

        assertEquals("image/jpeg", typeOf(target), "The copy is a JPEG, whatever the camera's file was named")
        val image = BitmapFactory.decodeFile(target.path)
        assertEquals(64, image.width, "The stored rotation is applied to the copy's pixels")
        assertEquals(128, image.height)
        val copy = ExifInterface(target.path)
        assertEquals(
            ExifInterface.ORIENTATION_NORMAL.toString(),
            copy.getAttribute(ExifInterface.TAG_ORIENTATION),
            "Applying the rotation to the pixels must not leave one for the viewer",
        )
        assertEquals(64, copy.getAttributeInt(ExifInterface.TAG_PIXEL_X_DIMENSION, 0))
        assertEquals(128, copy.getAttributeInt(ExifInterface.TAG_PIXEL_Y_DIMENSION, 0))
    }

    @Test
    fun aFileThatIsNotAPhotoProducesNoJpeg() = runTest {
        val folder = newFolder()
        val target = File(folder, "DSC04121.jpg")

        val source = HeifTestFixtures.original.copyOf(40).writeTo(File(folder, "truncated.HIF"))
        assertFailsWith<IOException> { convertAndroidHeifToJpeg(source, target) }
        assertFalse(target.exists(), "A photo that cannot be decoded must not yield a file")

        val notHeif = byteArrayOf(1, 2, 3, 4).writeTo(File(folder, "not-a-photo.HIF"))
        assertFailsWith<IOException> { convertAndroidHeifToJpeg(notHeif, target) }
        assertFalse(target.exists())
    }

    @Test
    fun aCallFromACancelledTransferEndsAsCancelledAndProducesNoJpeg() = runTest {
        val folder = newFolder()
        val source = HeifTestFixtures.original.writeTo(File(folder, "DSC04122.HIF"))
        val target = File(folder, "DSC04122.jpg")
        // What the conversion call itself ended with. Awaiting the job only tells that the job was
        // cancelled; it would say so even if the conversion had run to the end or swallowed its ending.
        val conversion = CompletableDeferred<Result<Unit>>()

        val transfer = async {
            // The transfer's job ends before the conversion gets to run.
            currentCoroutineContext().cancel()
            conversion.complete(runCatching { convertAndroidHeifToJpeg(source, target) })
        }

        assertFailsWith<CancellationException> { transfer.await() }
        val ending = conversion.await().exceptionOrNull()
        assertTrue(ending is CancellationException, "The conversion itself must end as cancelled; it ended as $ending")
        assertFalse(target.exists(), "A conversion the transfer no longer wants must not yield a file")
    }

    /**
     * The transfer is cancelled while the decoder is half way through a photo: the fixture is a grid of four
     * tiles, and the decoder itself reports each tile it finishes. Its first report is where the cancellation
     * is asked for, so the decoder has begun its work and is stopped before the last two tiles.
     */
    @Test
    fun aTransferCancelledWhileTheDecoderIsHalfWayEndsAsCancelledAndRegistersNothing() = runTest {
        val folder = newFolder()
        val heif = HeifTestFixtures.grid
        // The tiles the decoder reported as finished, in order; the reports come from the decoding thread.
        val finished = mutableListOf<String>()
        val conversion = CompletableDeferred<Result<Unit>>()
        lateinit var transfer: Deferred<Unit>
        val destination = AndroidCameraJpegDestination.create(
            folder,
            SonyImageInfo(heif.size.toLong(), "DSC04123.MIDWAY$token.HIF", "image/heif", "20260924T100000"),
            AndroidCameraImageStore(context),
        ) { source, target ->
            convertAndroidHeifToJpeg(source, target) { decoded, total ->
                finished += "$decoded/$total"
                Log.i(TAG, "tiles decoded: $decoded of $total")
                if (decoded == 1) {
                    Log.i(TAG, "cancelling the transfer")
                    transfer.cancel()
                }
            }
        }

        transfer = async {
            try {
                destination.write(heif)
                conversion.complete(runCatching { destination.prepare() })
            } finally {
                destination.abort()
            }
        }

        assertFailsWith<CancellationException> { transfer.await() }
        val ending = conversion.await().exceptionOrNull()
        Log.i(TAG, "conversion ended as $ending")
        assertTrue(ending is CancellationException, "The conversion itself must end as cancelled; it ended as $ending")
        assertEquals(
            listOf("1/4", "2/4"),
            finished,
            "The decoder must have finished the first tile before the cancellation and stopped before the last two; it reported $finished",
        )
        assertEquals(emptyList<File>(), folder.listFiles()?.toList(), "No conversion file may be left behind")
        assertEquals(emptyList<Uri>(), galleryRows(), "A conversion cancelled half way must not be registered")
    }

    @After
    fun removeWhatThisTestRegistered() = galleryRows().forEach { context.contentResolver.delete(it, null, null) }

    /**
     * The rows the gallery holds for this test, pending ones included. A passing test never has one: a photo
     * that was registered by mistake is removed afterwards, so it is looked for again at the end.
     */
    private fun galleryRows(): List<Uri> {
        val query = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("%$token%"))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        val cursor = context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID), query, null,
        ) ?: error("The gallery did not answer the query")
        return cursor.use {
            check(it.extras.containsKey(ContentResolver.EXTRA_HONORED_ARGS)) {
                "The gallery did not apply the conditions of the query, so its answer cannot be trusted"
            }
            generateSequence {
                if (it.moveToNext()) ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it.getLong(0)) else null
            }.toList()
        }
    }

    private fun newFolder(): File =
        File(context.cacheDir, "heif-converter-${System.nanoTime()}").apply {
            check(mkdirs())
            folders.add(this)
        }

    private fun ByteArray.writeTo(file: File): File = file.apply { writeBytes(this@writeTo) }

    /** The type the platform itself reads from the file, without decoding it. */
    private fun typeOf(file: File): String? =
        BitmapFactory.Options().apply { inJustDecodeBounds = true }.let {
            BitmapFactory.decodeFile(file.path, it)
            it.outMimeType
        }

    /** The fixture photos are a plain red frame. */
    private fun isRed(pixel: Int): Boolean =
        Color.red(pixel) > 240 && Color.green(pixel) < 15 && Color.blue(pixel) < 15

    private companion object {
        const val TAG = "HeifConverterTest"
    }
}
