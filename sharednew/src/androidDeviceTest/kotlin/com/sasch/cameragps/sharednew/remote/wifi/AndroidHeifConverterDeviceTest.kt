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

    /**
     * The token of this run in the names of its photos. It is whole and unique, so that the name of a photo of this
     * run is this run's alone and no other name in the gallery is.
     */
    private val token = UUID.randomUUID().toString()

    /**
     * The names under which this run may have left photos in the gallery. A run that adds one lets photos be
     * registered there, and its end asks the gallery about them; a run that decodes into a folder of its own
     * has nothing to ask for.
     */
    private val names = mutableSetOf<String>()

    /** The folders this test filled; each one is removed when the test ends. */
    private val folders = mutableListOf<File>()

    /** The rows this run made in the gallery itself and holds the address of. */
    private val held = mutableListOf<HeldGalleryRow>()

    /** How the body of the current test ended when it did not hold; see [theBodyOfTheTest]. */
    private var endingOfTheBody: Throwable? = null

    private val galleryOfThisTest = object : GalleryOfThisTest {
        override fun remove(uri: Uri, name: String): Int =
            gallery.delete(uri, "${MediaStore.MediaColumns.DISPLAY_NAME} = ?", arrayOf(name))

        override fun list(): List<GalleryRow> = galleryRows()
    }

    @After
    fun removeTheFoldersThisTestFilled() = folders.forEach { it.deleteRecursively() }

    /**
     * Removes what this run left in the gallery. The gallery's own answer decides whether that is so: a run
     * whose rows the gallery still lists, or will not tell about, fails here even when its assertions held.
     *
     * The report of a run keeps only the last failure of a test, and this cleaning up is the last thing a test
     * does. When the body of the test failed as well, both reasons are given here, so that neither is lost.
     */
    @After
    fun cleanUpTheGallery() {
        if (names.isEmpty()) return
        val cleaningUp = runCatching { removeWhatTheTestLeftInTheGallery(galleryOfThisTest, held, names) }
        val ofTheCleaningUp = cleaningUp.exceptionOrNull()
            ?: cleaningUp.getOrNull()?.takeIf { !it.clean }?.let { AssertionError(it.describe()) }
        if (ofTheCleaningUp == null) return
        throw AssertionError(
            (ofTheCleaningUp.message ?: ofTheCleaningUp.toString()) +
                (endingOfTheBody?.let { "; before that, the body of the test ended with: $it" } ?: ""),
            ofTheCleaningUp,
        )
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
        // The conversion would register its copy under the name of the photo with the ending of a JPEG.
        names += "${photoNameOfThisTest()}.jpg"
        val folder = newFolder()
        val heif = HeifTestFixtures.grid
        // The numbers of the questions the decoder asked so far, in order; they come from the decoding thread.
        val questions = mutableListOf<Int>()
        val conversion = CompletableDeferred<Result<Unit>>()
        lateinit var transfer: Deferred<Unit>
        val destination = AndroidCameraJpegDestination.create(
            folder,
            SonyImageInfo(heif.size.toLong(), "${photoNameOfThisTest()}.HIF", "image/heif", "20260924T100000"),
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
        val name = probeNameOfThisTest()
        names += name
        val probe = insertPendingPhoto(name)
        held += HeldGalleryRow(probe, name)

        theBodyOfTheTest {
            val listed = galleryRows()
            val row = listed.singleOrNull { it.name == name }
            assertNotNull(
                row,
                "The gallery question must list the pending photo of this test; it listed ${listed.map { it.name }}",
            )
            assertEquals(probe, row.uri, "The listed photo is the one this test made")
            // Looked at by its address, as a held row is: still pending, and under the name it was given.
            val lookedAt = gallery.query(
                probe,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.IS_PENDING),
                null, null, null,
            ) ?: error("The gallery did not answer the query by address")
            lookedAt.use { cursor ->
                assertTrue(cursor.moveToFirst(), "The gallery still has the photo under the address it was given")
                assertEquals(name, cursor.getString(0), "The photo is under the name this test gave it")
                assertEquals(1, cursor.getInt(1), "The photo is still pending, so only a question that includes pending rows lists it")
            }
        }
    }

    /**
     * The cleaning up at the end of a test removes a pending photo the test made, and the gallery itself says so
     * afterwards. The same rows are then handed to it a second time, as happens when a test cleaned up itself:
     * a row that is gone is not asked for again, and that is no failure.
     */
    @Test
    fun theCleaningUpRemovesAPendingPhotoOfThisTestAndTheGalleryNoLongerListsIt() {
        val name = probeNameOfThisTest()
        names += name
        val probe = insertPendingPhoto(name)
        val heldRow = HeldGalleryRow(probe, name)
        held += heldRow

        theBodyOfTheTest {
            val cleanup = removeWhatTheTestLeftInTheGallery(galleryOfThisTest, listOf(heldRow), names)

            assertTrue(cleanup.clean, cleanup.describe())
            assertEquals(listOf<GalleryRow>(), galleryRows(), "The gallery must no longer list the photo of this test")

            val again = removeWhatTheTestLeftInTheGallery(galleryOfThisTest, listOf(heldRow), names)

            assertTrue(again.clean, again.describe())
        }
    }

    /**
     * Runs the body of a test and keeps how it ended, then does what is to be done either way: the cleaning up
     * at the end of the test names the ending of the body next to its own reason when it fails as well.
     */
    private inline fun theBodyOfTheTest(afterwards: () -> Unit = {}, body: () -> Unit) {
        val ending = runCatching(body)
        afterwards()
        endingOfTheBody = ending.exceptionOrNull()
        ending.getOrThrow()
    }

    /**
     * The gallery is asked only about the names of this test, and a row is removed by its address only under the
     * name it has: a pending photo of the same run under another name is neither listed, nor removed under a name
     * that is not its own (the gallery refuses that), until it is removed as the row it is.
     */
    @Test
    fun aPendingPhotoUnderAnotherNameIsNeitherListedNorRemovedByThisTest() {
        names += probeNameOfThisTest()
        val other = "${photoNameOfThisTest()}-of-another-test.jpg"
        val control = insertPendingPhoto(other)
        // While the body runs, the photo is not a row of this test as far as the gallery is asked; only its
        // address is held. From the end of the body on, whether it held or failed, it is a row of this test
        // under its own name: the cleaning up at the end of the test removes it by that and has the gallery
        // confirm that it is gone.
        theBodyOfTheTest(afterwards = {
            names += other
            held += HeldGalleryRow(control, other)
        }) {
            val listed = galleryRows()
            assertTrue(
                listed.none { it.uri == control },
                "The gallery question must not list the photo under another name; it listed ${listed.map { it.name }}",
            )

            // Refused, or asked and removing nothing: either way the name given is what decides, not the address.
            val removal = try {
                "removed ${galleryOfThisTest.remove(control, "another-name.jpg")}"
            } catch (refused: SecurityException) {
                "refused"
            }

            assertTrue(
                removal == "removed 0" || removal == "refused",
                "A removal by address under a name that is not the row's must remove nothing; it $removal",
            )
            assertTrue(galleryStillHas(control), "The gallery must still have the photo that was not removed")
        }
    }

    /**
     * The cleaning up reports a row the gallery refused to remove as left behind, with the gallery's own reason.
     * The gallery refuses a removal by address under a name that is not the row's. The name asked with is one of
     * this run, so that nobody's row can be listed under it and removed by mistake.
     */
    @Test
    fun aRowTheGalleryRefusesToRemoveIsReportedAsLeftBehindWithTheReason() {
        val name = probeNameOfThisTest()
        val probe = insertPendingPhoto(name)
        held += HeldGalleryRow(probe, name)
        val notItsName = "${photoNameOfThisTest()}-not-its-name.jpg"
        names += setOf(name, notItsName)

        theBodyOfTheTest {
            val ofTheGallery = removeWhatTheTestLeftInTheGallery(
                galleryOfThisTest,
                listOf(HeldGalleryRow(probe, notItsName)),
                names,
            )

            assertFalse(ofTheGallery.clean)
            assertEquals(listOf(GalleryRow(probe, name)), ofTheGallery.leftBehind, ofTheGallery.describe())
            assertTrue(
                ofTheGallery.reasons.singleOrNull()?.startsWith("removing $probe, listed as $notItsName, was refused: ") == true,
                "The refusal of the gallery is kept as the reason; the cleaning up said: ${ofTheGallery.describe()}",
            )
        }
    }

    /** The stem of the names of this run: the photo a conversion would register has it, and so has the probe. */
    private fun photoNameOfThisTest() = "DSC04123.MIDWAY$token"

    private fun probeNameOfThisTest() = "${photoNameOfThisTest()}-probe.jpg"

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
     * The rows the gallery lists under the names of this test, pending ones included; a row under another name is
     * not among them. What the answer is worth is shown by [aPendingPhotoOfThisTestIsListedByTheGalleryQuestion]
     * and by [aPendingPhotoUnderAnotherNameIsNeitherListedNorRemovedByThisTest].
     */
    private fun galleryRows(): List<GalleryRow> {
        check(names.isNotEmpty()) { "This test has no names of its own to ask the gallery about" }
        val query = Bundle().apply {
            putString(
                ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.MediaColumns.DISPLAY_NAME} IN (${names.joinToString { "?" }})",
            )
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, names.toTypedArray())
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        val cursor = gallery.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
            query, null,
        ) ?: error("The gallery did not answer the query")
        val rows = cursor.use {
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
        // The gallery reports none of the arguments of a question as applied in its extras on API 35, so that
        // is read off its answer instead: a row under another name means the names were not applied, and then
        // the answer says nothing about this test.
        check(rows.all { it.name in names }) {
            "The gallery listed a row under another name although it was asked only about the names of this test, " +
                "so its answer cannot be trusted; it listed $rows"
        }
        return rows
    }

    /**
     * Whether the gallery still has a row under the address it gave. A question it does not answer is `false`,
     * which fails the assertion that asked for the row to still be there; the cleaning up at the end of a test
     * does not decide anything by this.
     */
    private fun galleryStillHas(uri: Uri): Boolean =
        gallery.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.moveToFirst() } == true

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
