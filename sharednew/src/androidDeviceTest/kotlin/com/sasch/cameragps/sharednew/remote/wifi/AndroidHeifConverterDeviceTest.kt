package com.sasch.cameragps.sharednew.remote.wifi

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** [convertAndroidHeifToJpeg] with the device's HEIF decoder. */
class AndroidHeifConverterDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val gallery = context.contentResolver

    /** A token of this test in the names of its photos, so that the gallery is only asked about them. */
    private val token = UUID.randomUUID().toString().substring(0, 8)

    /** The folders this test filled; each one is removed when the test ends. */
    private val folders = mutableListOf<File>()

    /** The rows this test made in the gallery itself and holds the address of. */
    private val held = mutableListOf<Uri>()

    /**
     * Whether this test lets photos be registered in the gallery. Only then does its end ask the gallery for
     * what may have been left there; a test that decodes into a folder of its own has nothing to ask for.
     */
    private var registersPhotosInTheGallery = false

    @After
    fun removeTheFoldersThisTestFilled() = folders.forEach { it.deleteRecursively() }

    /**
     * Removes what this test left in the gallery, if it lets photos be registered there at all. The rows it
     * holds go by their address. A row that a conversion registered without anybody seeing it is asked for
     * by name: only an answer whose names carry this run's token counts as this test's, and the gallery is
     * handed the name again when such a row is removed.
     */
    @After
    fun removeWhatThisTestLeftInTheGallery() {
        if (!registersPhotosInTheGallery) return
        held.forEach { if (galleryHas(it)) gallery.delete(it, null, null) }
        galleryRowsOfThisTest(token, galleryRows()).forEach {
            gallery.delete(it, "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?", arrayOf("%$token%"))
        }
    }

    /** Whether the gallery still has a row at [uri]; an address that is gone, or not this test's, is left alone. */
    private fun galleryHas(uri: Uri): Boolean =
        try {
            gallery.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.moveToFirst() } == true
        } catch (refused: SecurityException) {
            false
        }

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
     * The transfer is cancelled while the decoder is half way through a photo. The fixture is a grid of four
     * tiles and the decoder asks about the cancellation once before it decodes, before each tile and once
     * after it; the third question comes after the first tile, so the decoder has begun its work there.
     */
    @Test
    fun aTransferCancelledWhileTheDecoderIsHalfWayEndsAsCancelledAndRegistersNothing() = runTest {
        registersPhotosInTheGallery = true
        val folder = newFolder()
        val heif = HeifTestFixtures.grid
        // The numbers of the questions the decoder asked so far, in order; they come from the decoding thread.
        val questions = mutableListOf<Int>()
        val conversion = CompletableDeferred<Result<Unit>>()
        lateinit var transfer: Deferred<Unit>
        val destination = AndroidCameraJpegDestination.create(
            folder,
            SonyImageInfo(heif.size.toLong(), "DSC04123.MIDWAY$token.HIF", "image/heif", "20260924T100000"),
            AndroidCameraImageStore(context),
        ) { source, target ->
            convertAndroidHeifToJpeg(source, target) { question ->
                questions += question
                Log.i(TAG, "the decoder asked about the cancellation, question $question")
                if (question == 3) {
                    Log.i(TAG, "cancelling the transfer")
                    transfer.cancel()
                }
            }
        }

        transfer = async {
            try {
                destination.write(heif)
                conversion.complete(runCatching { destination.prepare() })
            } catch (failure: Throwable) {
                // The write ended the transfer: the one waiting for the conversion's ending is told at once.
                conversion.complete(Result.failure(failure))
                throw failure
            } finally {
                destination.abort()
            }
        }

        // The conversion's own ending is looked at first: it says why, where the job only says that it was
        // cancelled; a write that failed before any conversion is told by its own cause here as well.
        val ending = conversion.await().exceptionOrNull()
        assertTrue(ending is CancellationException, "The conversion itself must end as cancelled; it ended as $ending")
        assertFailsWith<CancellationException> { transfer.await() }
        Log.i(TAG, "conversion ended as $ending")
        assertTrue(
            questions.size in 3..5,
            "The decoder must have been asked after it began and must have stopped before it was done: it was " +
                "asked ${questions.size} times, and a whole decode is asked 6 times",
        )
        assertEquals(emptyList<File>(), folder.listFiles()?.toList(), "No conversion file may be left behind")
        assertEquals(emptyList<GalleryRow>(), galleryRows(), "A conversion cancelled half way must not be registered")
    }

    /**
     * The same four tiles decoded to the end: the decoder asks about the cancellation six times, once before
     * it decodes, before each tile and once after it. Fewer questions in the test above therefore mean a
     * decode that was stopped, not one that asks less often.
     */
    @Test
    fun aGridDecodedToTheEndIsAskedSixTimesAndBecomesAWholeJpeg() = runTest {
        val folder = newFolder()
        val source = HeifTestFixtures.grid.writeTo(File(folder, "DSC04124.HIF"))
        val target = File(folder, "DSC04124.jpg")
        val questions = mutableListOf<Int>()

        convertAndroidHeifToJpeg(source, target) { questions += it }

        assertEquals(
            listOf(1, 2, 3, 4, 5, 6),
            questions,
            "A whole decode of four tiles asks about the cancellation six times, in order",
        )
        assertEquals("image/jpeg", typeOf(target), "The copy is a JPEG")
        val image = BitmapFactory.decodeFile(target.path)
        assertEquals(256, image.width, "The copy has the whole grid")
        assertEquals(128, image.height)
        assertTrue(isRed(image.getPixel(250, 120)), "The last tile of the grid is in the copy")
    }

    /**
     * A photo of this test that is still pending is in what [galleryRows] returns. Only so does an empty
     * answer to the same question mean that nothing was left behind, and not that pending rows are hidden.
     */
    @Test
    fun aPendingPhotoOfThisTestIsListedByTheGalleryQuestion() {
        registersPhotosInTheGallery = true
        val name = "DSC04123.MIDWAY$token-probe.jpg"
        val probe = insertPendingPhoto(name)
        held += probe

        val listed = galleryRows()
        val row = listed.singleOrNull { it.name == name }
        assertNotNull(
            row,
            "The gallery question must list the pending photo of this test; it listed ${listed.map { it.name }}",
        )
        assertEquals(probe, row.uri, "The listed photo is the one this test made")
        // Looked at by its address, as a held row is: still pending, and under a name of this run.
        val lookedAt = gallery.query(
            probe,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.IS_PENDING),
            null, null, null,
        ) ?: error("The gallery did not answer the query by address")
        lookedAt.use { cursor ->
            assertTrue(cursor.moveToFirst(), "The gallery still has the photo under the address it was given")
            assertTrue(cursor.getString(0)!!.contains(token), "The photo is under a name of this run: ${cursor.getString(0)}")
            assertEquals(1, cursor.getInt(1), "The photo is still pending, so only a question that includes pending rows lists it")
        }
    }

    /** Registers a photo in the gallery the way a transfer does before its first byte is written. */
    private fun insertPendingPhoto(name: String): Uri = checkNotNull(gallery.insert(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Alpha GPS")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        },
    ))

    /**
     * The rows the gallery holds for this test, pending ones included. What the answer is worth is shown by
     * [aPendingPhotoOfThisTestIsListedByTheGalleryQuestion].
     */
    private fun galleryRows(): List<GalleryRow> {
        val query = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("%$token%"))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        val cursor = gallery.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
            query, null,
        ) ?: error("The gallery did not answer the query")
        return cursor.use {
            check(it.extras.containsKey(ContentResolver.EXTRA_HONORED_ARGS)) {
                "The gallery did not apply the conditions of the query, so its answer cannot be trusted"
            }
            generateSequence {
                if (it.moveToNext()) {
                    GalleryRow(
                        ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it.getLong(0)),
                        it.getString(1),
                    )
                } else {
                    null
                }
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
