package com.sasch.cameragps.sharednew.remote.wifi

import android.content.ContentValues
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import android.system.Os
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.fail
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

    /** The folders this test filled; each one is removed when the test ends. */
    private val folders = mutableListOf<File>()

    /** Asks the gallery about the rows a test of this class may have left there, and removes them at the end. */
    private val galleryOfThisTest = GalleryOfTheDevice(gallery)

    /**
     * The rows of this test in the gallery, from the making of each one to the end of the test. A test names the
     * photo the conversion is going to register with [GalleryRowsRule.reserve] before it runs the conversion, and
     * makes a photo of its own with [GalleryRowsRule.insertPending] only, so that the end of the test has every
     * address and every name. Whether the end of the test removed them is the gallery's own answer, read by the
     * rule; a test that failed in its body gets both reasons in the one failure.
     */
    @get:Rule
    internal val galleryRows = GalleryRowsRule(galleryOfThisTest)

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
     * The transfer is cancelled while the decoder is half way through a photo. The fixture is a grid of four
     * tiles and the decoder asks about the cancellation once before it decodes, before each tile and once
     * after it; the third question comes after the first tile, so the decoder has begun its work there.
     *
     * Two endings are told apart. The conversion function itself, the one handed to the destination, has to end
     * as cancelled: the decoder reports a decode the question stopped as a decoding error, and the conversion
     * turns that into the cancellation. Without that, the conversion would end as a decoding error, though the
     * transfer was merely cancelled. What the destination's `prepare()` ends with is what the caller gets to
     * see, so that is looked at as well.
     */
    @Test
    fun aTransferCancelledWhileTheDecoderIsHalfWayEndsAsCancelledAndRegistersNothing() = runTest {
        // The conversion would register its copy under the name of the photo with the ending of a JPEG.
        galleryRows.reserve("${photoNameOfThisTest()}.jpg")
        val folder = newFolder()
        val heif = HeifTestFixtures.grid
        // The numbers of the questions the decoder asked so far, in order; they come from the decoding thread.
        val questions = mutableListOf<Int>()
        // How the conversion function itself ended, as the destination that called it saw it. The function
        // completes this itself before it returns, so that what is read of it is the whole of it and never a
        // half; the transfer does not begin before this coroutine waits.
        val endingOfTheConversion = CompletableDeferred<Result<Unit>>()
        val conversion = CompletableDeferred<Result<Unit>>()
        lateinit var transfer: Deferred<Unit>
        val destination = AndroidCameraJpegDestination.create(
            folder,
            SonyImageInfo(heif.size.toLong(), "${photoNameOfThisTest()}.HIF", "image/heif", "20260924T100000"),
            AndroidCameraImageStore(context),
        ) { source, target ->
            val ending = runCatching {
                convertAndroidHeifToJpeg(source, target) { question ->
                    questions += question
                    Log.i(TAG, "the decoder asked about the cancellation, question $question")
                    if (question == 3) {
                        Log.i(TAG, "cancelling the transfer")
                        transfer.cancel()
                    }
                }
            }
            endingOfTheConversion.complete(ending)
            ending.getOrThrow()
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

        // The transfer is waited for by the ending of the destination's `prepare()`, which comes last. Of the two
        // endings the conversion function's own is looked at first: it is the one that can end in another way
        // than as cancelled, say as a decoding error; a destination that never got as far as the conversion is
        // told by its own ending here.
        val endingOfTheDestination = conversion.await().exceptionOrNull()
        val callMade = endingOfTheConversion.completedValue()
        if (callMade == null) fail("The destination did not call the conversion function; its prepare() ended as $endingOfTheDestination")
        // A conversion that was called and came to its end is told apart from one that was never called: the
        // first is the worse ending, since a transfer was cancelled and the conversion still returned a photo.
        assertTrue(
            callMade.exceptionOrNull() is CancellationException,
            "The conversion function itself must end as cancelled; it ended as ${callMade.described()}",
        )
        // Then the ending the caller of the destination gets: it says the same, also when the write failed before.
        assertTrue(
            endingOfTheDestination is CancellationException,
            "The destination's prepare() must end as cancelled; it ended as $endingOfTheDestination",
        )
        assertFailsWith<CancellationException> { transfer.await() }
        Log.i(TAG, "the conversion function ended as ${callMade.described()}; the destination's prepare() ended as $endingOfTheDestination")
        assertTrue(
            questions.size in 3..5,
            "The decoder must have been asked after it began and must have stopped before it was done: it was " +
                "asked ${questions.size} times, and a whole decode is asked 6 times",
        )
        assertEquals(emptyList<File>(), folder.listFiles()?.toList(), "No conversion file may be left behind")
        assertEquals(
            emptyList<GalleryRow>(),
            galleryRows.question(),
            "A conversion cancelled half way must not be registered",
        )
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
     * Nobody counts the questions here: the conversion goes through its default entry, without the hook, so
     * whether the decoder is asked cannot be read off anything. What can be read is the time. The transfer is
     * cancelled while the decoder is at work, by a watcher thread that polls what the kernel lists as open in
     * this process and cancels as soon as it sees that the decoder has the photo open. A decoder that is asked
     * stops at its next question, and the conversion is over within the round that follows that question; one
     * that is not asked, because nobody counts, decodes the whole photo first and lets the conversion report
     * the cancellation afterwards. Both end as cancelled and leave nothing behind, and only the time tells them
     * apart. The measure is how long the decoder is at work in a conversion nobody cancels, from the beginning
     * of the conversion to its last question: a decoder which is never stopped needs all of that from the
     * beginning, so after a cancellation that came within the first quarter of it, it needs three quarters of it
     * more, while one that is asked is over within one round after its next question, and no round of this
     * photo takes more than about a third of that time. A whole conversion would be the wrong measure: the copy
     * is written only once the whole photo is decoded, and a conversion that ran to the end of the decode
     * reports the cancellation before that, about half of a whole conversion after such a cancellation, close
     * to what an asked one is allowed.
     *
     * The watcher polls, so it may be late as well: a cancellation that came after the first quarter of that
     * time, or that the conversion never saw because it came once the decoder had been asked for the last time,
     * tells nothing and is not judged. The attempt is made [ATTEMPTS] times and at least one of them has to be
     * judged; the time is read again before every attempt, since the device may have grown faster since the
     * first ones. An attempt whose cancellation the conversion saw is held to its ending, its folder and the
     * answer of the gallery every time.
     */
    @Test
    fun unobservedDecodePollReadsTheCancelledJob() = runTest {
        // The conversion would register its copy under the name of the photo with the ending of a JPEG.
        galleryRows.reserve("${photoNameOfThisTest()}.jpg")
        val heif = HeifTestFixtures.grid
        // How long the decoder is at work in a conversion nobody cancels, here and now, up to its last question.
        // The shortest of these is the least that a decoder which is never stopped needs from the beginning;
        // before every attempt below it is read again, since the device may have grown faster since these first
        // ones. Only these conversions are given the hook, to read that time; the ones under test are not.
        val decodes = List(DECODES) { decodeToItsLastQuestion(heif) }
        var shortestDecode = decodes.min()
        Log.i(
            TAG,
            "the decoder was at work up to its last question, in ms, in conversions nobody cancels: " +
                decodes.joinToString { millis(it) },
        )
        Log.i(TAG, "the number of questions cannot be observed here: the conversion under test is given no hook")

        val attempts = mutableListOf<String>()
        var judged = 0
        repeat(ATTEMPTS) {
            // A conversion that ran to the end of the decode is told by the time it needs after the
            // cancellation, against the least the decoder needs to its last question. That least is the least
            // of right now as well: taken from a slower moment only, it would be high enough to let such a
            // conversion through.
            shortestDecode = minOf(shortestDecode, decodeToItsLastQuestion(heif))
            val firstQuarter = shortestDecode / 4
            val one = cancelledAsSoonAsTheDecoderOpensThePhoto(heif)
            val call = one.call
            val cancelAt = one.cancelledAt
            val cameToItsEnd = call?.ending?.isSuccess == true
            // A conversion function that came to its end was not stopped by a question. That is its fault when
            // the cancellation came early, and the assertions below say so. When it came late, the decoder had
            // been asked for the last time already, and nothing is told about whether it is asked at all.
            if (call == null || cancelAt == null || (cameToItsEnd && cancelAt - call.beganAt > firstQuarter)) {
                attempts += "attempt ${it + 1}: " + (when {
                    call == null -> "the destination did not get as far as the conversion function"
                    cancelAt == null -> "the watcher never saw the decoder open the photo"
                    else -> "the transfer was cancelled ${millis(cancelAt - call.beganAt)} after the conversion began, " +
                        "which was too late for the decoder"
                }) + "; the conversion function ended as ${call?.ending?.described()} and the destination as " +
                    one.endingOfTheDestination
                assertTrue(cameToItsEnd, "A conversion function that was not stopped must come to its end; ${attempts.last()}")
                val cleaningUp = galleryRows.cleanUp()
                assertTrue(
                    cleaningUp.clean,
                    "The copy a conversion made must be out of the gallery before the next attempt; ${cleaningUp.describe()}",
                )
                return@repeat
            }
            // The transfer was cancelled and the conversion was stopped by a question after that.
            val cameAfter = cancelAt - call.beganAt
            val endedAfter = call.overAt - cancelAt
            attempts += "attempt ${it + 1}: the transfer was cancelled ${millis(cameAfter)} after the conversion began, " +
                "and the conversion ended ${millis(endedAfter)} after that; the conversion function ended as ${call.ending.described()} and " +
                "the destination as ${one.endingOfTheDestination}"
            assertTrue(
                call.ending.exceptionOrNull() is CancellationException,
                "The conversion function itself must end as cancelled; ${attempts.last()}",
            )
            assertTrue(
                one.endingOfTheDestination is CancellationException,
                "The destination's prepare() must end as cancelled; ${attempts.last()}",
            )
            assertEquals(
                emptyList<File>(),
                one.folder.listFiles()?.toList(),
                "No conversion file may be left behind; ${attempts.last()}; the folder holds ${one.folder.listFiles()?.map { it.name }}",
            )
            assertEquals(
                emptyList<GalleryRow>(),
                galleryRows.question(),
                "A conversion cancelled while the decoder was at work must not be registered; ${attempts.last()}",
            )
            if (cameAfter <= firstQuarter) {
                judged++
                assertTrue(
                    endedAfter < shortestDecode / 2,
                    "The decoder must stop at its next question: the transfer was cancelled within the first quarter " +
                        "of the time the decoder is at work in a conversion nobody cancels, and the conversion ended " +
                        "${millis(endedAfter)} after that, where that time is ${millis(shortestDecode)} at the least; " +
                        "$attempts",
                )
            }
        }
        Log.i(TAG, "$judged of the attempts are judged; the attempts came to: $attempts")

        assertTrue(
            judged > 0,
            "In none of the $ATTEMPTS attempts was the transfer cancelled within the first quarter of the time the " +
                "decoder is at work in a conversion nobody cancels, so it is not told whether the decoder is asked " +
                "when nobody counts; $attempts",
        )
    }

    /**
     * A photo of this test that is still pending is in the answer of the gallery to the question of this test.
     * Only so does an empty answer to the same question mean that nothing was left behind, and not that pending
     * rows are hidden.
     */
    @Test
    fun aPendingPhotoOfThisTestIsListedByTheGalleryQuestion() {
        val name = probeNameOfThisTest()
        val probe = galleryRows.insertPending(name)

        val listed = galleryRows.question()
        val row = listed.singleOrNull { it.name == name }
        assertNotNull(
            row,
            "The gallery question must list the pending photo of this test; it listed ${listed.map { it.name }}",
        )
        assertEquals(probe.uri, row.uri, "The listed photo is the one this test made")
        // Looked at by its address, as a held row is: still pending, and under the name it was given.
        val lookedAt = gallery.query(
            probe.uri,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.IS_PENDING),
            null, null, null,
        ) ?: error("The gallery did not answer the query by address")
        lookedAt.use { cursor ->
            assertTrue(cursor.moveToFirst(), "The gallery still has the photo under the address it was given")
            assertEquals(name, cursor.getString(0), "The photo is under the name this test gave it")
            assertEquals(1, cursor.getInt(1), "The photo is still pending, so only a question that includes pending rows lists it")
        }
    }

    /**
     * Two photos of this test under two names are both in the answer to one question, while a photo whose name
     * differs from one of them in one letter only is not: the question goes by whole names, and by all of them.
     */
    @Test
    fun twoPhotosOfThisTestAreListedByOneQuestionAndANearNameIsNot() {
        val first = probeNameOfThisTest()
        val second = "${photoNameOfThisTest()}-second.jpg"
        val firstRow = galleryRows.insertPending(first)
        val secondRow = galleryRows.insertPending(second)
        val lastOfTheStem = if (photoNameOfThisTest().last() == 'a') 'b' else 'a'
        val nearName = "${photoNameOfThisTest().dropLast(1)}$lastOfTheStem-probe.jpg"
        galleryRows.withARowOutsideTheQuestion(nearName) { near ->
            val listed = galleryRows.question()

            assertEquals(
                listOf(GalleryRow(firstRow.uri, first), GalleryRow(secondRow.uri, second)).sortedBy { it.name },
                listed.sortedBy { it.name },
                "One question lists both photos of this test, and only they",
            )
            assertTrue(listed.none { it.uri == near.uri }, "The photo under the near name is not one of this test's")
            assertTrue(galleryStillHas(near.uri), "It is in the gallery all the same; the question does not reach it")
        }
    }

    /**
     * The cleaning up at the end of a test removes a pending photo the test made, and the gallery itself says so
     * afterwards. The same rows are then handed to it a second time, as happens when a test cleaned up itself:
     * a row that is gone is not asked for again, and that is no failure.
     */
    @Test
    fun theCleaningUpRemovesAPendingPhotoOfThisTestAndTheGalleryNoLongerListsIt() {
        val probe = galleryRows.insertPending(probeNameOfThisTest())

        val cleanup = removeWhatTheTestLeftInTheGallery(galleryOfThisTest, listOf(probe), galleryRows.names())

        assertTrue(cleanup.clean, cleanup.describe())
        assertEquals(listOf<GalleryRow>(), galleryRows.question(), "The gallery must no longer list the photo of this test")

        val again = removeWhatTheTestLeftInTheGallery(galleryOfThisTest, listOf(probe), galleryRows.names())

        assertTrue(again.clean, again.describe())
    }

    /**
     * The gallery is asked only about the names of this test, and a row is removed by its address only under the
     * name it has: a pending photo of the same run under another name is neither listed, nor removed under a name
     * that is not its own (the gallery refuses that), until it is removed as the row it is.
     */
    @Test
    fun aPendingPhotoUnderAnotherNameIsNeitherListedNorRemovedByThisTest() {
        galleryRows.reserve("${photoNameOfThisTest()}.jpg")
        val other = "${photoNameOfThisTest()}-of-another-test.jpg"
        // While the body runs, the photo is not a row of this test as far as the gallery is asked; only its
        // address is held. From the end of the body on, whether it held or failed, it is a row of this test
        // under its own name: the cleaning up at the end of the test removes it by that and has the gallery
        // confirm that it is gone.
        galleryRows.withARowOutsideTheQuestion(other) { control ->
            val listed = galleryRows.question()
            assertTrue(
                listed.none { it.uri == control.uri },
                "The gallery question must not list the photo under another name; it listed ${listed.map { it.name }}",
            )

            // Refused, or asked and removing nothing: either way the name given is what decides, not the address.
            val removal = try {
                "removed ${galleryOfThisTest.remove(control.uri, "another-name.jpg")}"
            } catch (refused: SecurityException) {
                "refused"
            }

            assertTrue(
                removal == "removed 0" || removal == "refused",
                "A removal by address under a name that is not the row's must remove nothing; it $removal",
            )
            assertTrue(galleryStillHas(control.uri), "The gallery must still have the photo that was not removed")
        }
    }

    /**
     * The cleaning up reports a row the gallery refused to remove as left behind, with the gallery's own reason.
     * The gallery refuses a removal by address under a name that is not the row's. The name asked with is one of
     * this run, so that nobody's row can be listed under it and removed by mistake.
     */
    @Test
    fun aRowTheGalleryRefusesToRemoveIsReportedAsLeftBehindWithTheReason() {
        val probe = galleryRows.insertPending(probeNameOfThisTest())
        val notItsName = "${photoNameOfThisTest()}-not-its-name.jpg"
        galleryRows.reserve(notItsName)

        val ofTheGallery = removeWhatTheTestLeftInTheGallery(
            galleryOfThisTest,
            listOf(HeldGalleryRow(probe.uri, notItsName)),
            galleryRows.names(),
        )

        assertFalse(ofTheGallery.clean)
        assertEquals(listOf(GalleryRow(probe.uri, probe.name)), ofTheGallery.leftBehind, ofTheGallery.describe())
        // The gallery lists the row under the name it was made under too, a name of this test: that is said of it.
        val refusal = "removing ${probe.uri}, listed as $notItsName, was refused: "
        val underAnotherName =
            "${probe.uri} was asked for under another name as well, ${probe.name}: " +
                "it is removed once, as $notItsName"
        assertEquals(
            listOf(refusal, underAnotherName),
            ofTheGallery.reasons.map { if (it.startsWith(refusal)) refusal else it },
            "The refusal of the gallery is kept as the reason; the cleaning up said: ${ofTheGallery.describe()}",
        )
    }

    /**
     * A row this test made is found by its address under whatever name the gallery lists it, so that the end of
     * the test can tell a row that was changed by somebody from one that is gone. The name is put back before the
     * test ends, as the end of the test removes a row only under a name of this test.
     */
    @Test
    fun aRowThisTestMadeIsFoundByItsAddressUnderWhateverNameItIsListed() {
        val probe = galleryRows.insertPending(probeNameOfThisTest())
        val renamed = "${photoNameOfThisTest()}-renamed.jpg"
        fun listItUnder(name: String) =
            gallery.update(probe.uri, ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name) }, null, null)

        try {
            assertEquals(1, listItUnder(renamed), "The gallery must take the other name for the row of this test")

            assertEquals(listOf(GalleryRow(probe.uri, renamed)), galleryOfThisTest.rowsAt(setOf(probe.uri)))
        } finally {
            listItUnder(probe.name)
        }
    }

    /** The stem of the names of this run: the photo a conversion would register has it, and so has the probe. */
    private fun photoNameOfThisTest() = "DSC04123.MIDWAY$token"

    private fun probeNameOfThisTest() = "${photoNameOfThisTest()}-probe.jpg"

    /**
     * Converts the photo to the end, in a folder of its own, and tells how long the decoder was at work in it:
     * from the beginning of the conversion to the last time it was asked about a cancellation, in nanoseconds.
     * This conversion is given the hook for that alone. Nothing is registered in the gallery.
     */
    private suspend fun decodeToItsLastQuestion(heif: ByteArray): Long {
        val folder = newFolder()
        val source = heif.writeTo(File(folder, "whole.HIF"))
        val target = File(folder, "whole.jpg")
        var lastQuestionAt = 0L

        val beganAt = System.nanoTime()
        convertAndroidHeifToJpeg(source, target) { _ -> lastQuestionAt = System.nanoTime() }
        val overAt = System.nanoTime()

        check(target.length() > 0) { "The conversion made no copy" }
        check(lastQuestionAt > beganAt) { "The decoder was not asked about the cancellation once" }
        check(lastQuestionAt <= overAt)
        return lastQuestionAt - beganAt
    }

    /**
     * What came of one transfer that the watcher cancelled: the call of the conversion function, how the
     * destination ended, and when the watcher cancelled.
     */
    private class Observed(
        val folder: File,
        /** The call of the conversion function; `null` when the destination did not get as far as calling it. */
        val call: CallOfTheConversion?,
        /** How the destination's `prepare()` ended; `null` when it made the copy. */
        val endingOfTheDestination: Throwable?,
        /** When the watcher saw the decoder open the photo, and cancelled the transfer; `null` when it never did. */
        val cancelledAt: Long?,
    )

    /**
     * One call of the conversion function: when it began, when it was over, and how it ended. The function
     * makes this itself, once it is over, so that what is read of it is the whole of it and never a half.
     */
    private class CallOfTheConversion(val beganAt: Long, val overAt: Long, val ending: Result<Unit>)

    /** The value of a deferred that is completed by now, and `null` when it is not; this never waits. */
    private suspend fun <T> Deferred<T>.completedValue(): T? =
        if (isCompleted) runCatching { await() }.getOrNull() else null

    /**
     * Takes the photo through a destination, through the default entry of the conversion, and has the watcher
     * cancel the transfer as soon as the decoder has the photo open. This returns once the transfer is over and
     * its abort has run.
     */
    private suspend fun TestScope.cancelledAsSoonAsTheDecoderOpensThePhoto(heif: ByteArray): Observed {
        val folder = newFolder()
        // Completed by the conversion function itself. That the destination's `prepare()` is over and this is
        // not completed means that the destination never got as far as the conversion.
        val call = CompletableDeferred<CallOfTheConversion>()
        val conversion = CompletableDeferred<Result<Unit>>()
        lateinit var transfer: Deferred<Unit>
        val destination = AndroidCameraJpegDestination.create(
            folder,
            SonyImageInfo(heif.size.toLong(), "${photoNameOfThisTest()}.HIF", "image/heif", "20260924T100000"),
            AndroidCameraImageStore(context),
        ) { source, target ->
            val beganAt = System.nanoTime()
            val ending = runCatching { convertAndroidHeifToJpeg(source, target) }
            call.complete(CallOfTheConversion(beganAt, System.nanoTime(), ending))
            ending.getOrThrow()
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
        // The transfer does not run until this coroutine waits, so the watcher is there before the decoder can
        // have the photo open.
        val watcher = WatcherOfTheDecoder(folder) { transfer.cancel() }
        try {
            val endingOfTheDestination = conversion.await().exceptionOrNull()
            runCatching { transfer.await() }
            // The transfer is over, so the call is either made already or never will be.
            val callMade = call.completedValue()
            return Observed(folder, callMade, endingOfTheDestination, watcher.openedAt)
        } finally {
            watcher.close()
        }
    }

    /** A number of nanoseconds as milliseconds with three decimals, for the log and for failures. */
    private fun millis(nanoseconds: Long): String = String.format(Locale.ROOT, "%.3f", nanoseconds / 1e6)

    /** How a call of the conversion function ended, for failures: the failure, or that it returned as a success. */
    private fun Result<Unit>.described(): String = exceptionOrNull()?.toString() ?: "a success"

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

        /**
         * How many conversions to the end tell how long the decoder is at work up to its last question, the
         * shortest of them counting.
         */
        const val DECODES = 5

        /**
         * How many times the unobserved conversion is cancelled at most, until one attempt can be judged. The
         * watcher polls, so under load, as right after the test app is installed, many a cancellation comes too
         * late; most attempts are judged once the device is quiet.
         */
        const val ATTEMPTS = 10
    }
}

/**
 * Watches for the decoder having a photo of the folder open and cancels the transfer the moment that is seen.
 *
 * The kernel lists every file this process has open in `/proc/self/fd`, each entry leading to the file, and
 * says of each how it was opened. The destination has the photo open for writing until the conversion begins,
 * and it is read once more, for its EXIF data, after the decode; a photo open for reading is the decoder's.
 */
private class WatcherOfTheDecoder(folder: File, cancel: () -> Unit) : AutoCloseable {
    /** When the decoder was seen to have the photo open, in nanoseconds; `null` while it was not seen. */
    @Volatile var openedAt: Long? = null
        private set

    private val watching = AtomicBoolean(true)
    private val thread = Thread({
        while (watching.get() && openedAt == null) {
            if (photoOpenForReadingIn(folder)) {
                openedAt = System.nanoTime()
                cancel()
            }
        }
    }, "watcher-of-the-decoder").apply {
        isDaemon = true
        start()
    }

    override fun close() {
        watching.set(false)
    }
}

/** Whether a photo of the [folder], by its `.hif` name, is open for reading by this process. */
private fun photoOpenForReadingIn(folder: File): Boolean {
    val descriptors = File("/proc/self/fd").list() ?: return false
    val canonicalFolder = folder.canonicalFile
    return descriptors.any { descriptor ->
        // A file closed in the meantime has no entry left to read; that is not the photo.
        val open = runCatching { Os.readlink("/proc/self/fd/$descriptor") }.getOrNull() ?: return@any false
        val file = File(open)
        file.name.endsWith(".hif") && file.parentFile?.canonicalFile == canonicalFolder && opensForReading(descriptor)
    }
}

/** Whether the kernel says the file open with this number was opened for reading only, `O_RDONLY` that is. */
private fun opensForReading(descriptor: String): Boolean = runCatching {
    File("/proc/self/fdinfo/$descriptor").useLines { lines ->
        lines.firstOrNull { it.startsWith("flags:") }?.let { (Integer.parseInt(it.substringAfter("flags:").trim(), 8) and 3) == 0 } == true
    }
}.getOrDefault(false)
