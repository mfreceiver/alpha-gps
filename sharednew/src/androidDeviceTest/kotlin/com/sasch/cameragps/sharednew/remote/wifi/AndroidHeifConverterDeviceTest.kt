package com.sasch.cameragps.sharednew.remote.wifi

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.fail
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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
    fun quadrantsWithoutRotationDecodesWithStoredCorners() = runTest {
        assertQuadrantCorners(
            fixture = HeifTestFixtures.quadrants,
            fileName = "DSC04120_Q0",
            expectedWidth = 128,
            expectedHeight = 64,
            topLeft = QuadrantColor.RED,
            topRight = QuadrantColor.GREEN,
            bottomLeft = QuadrantColor.BLUE,
            bottomRight = QuadrantColor.WHITE,
        )
    }

    @Test
    fun quadrantsRotated90CounterClockwiseTurnsPixelsUpright() = runTest {
        assertQuadrantCorners(
            fixture = HeifTestFixtures.quadrantsRot90,
            fileName = "DSC04120_Q90",
            expectedWidth = 64,
            expectedHeight = 128,
            topLeft = QuadrantColor.GREEN,
            topRight = QuadrantColor.WHITE,
            bottomLeft = QuadrantColor.RED,
            bottomRight = QuadrantColor.BLUE,
            checkPixelDimensions = true,
        )
    }

    @Test
    fun quadrantsRotated180TurnsPixelsUpright() = runTest {
        assertQuadrantCorners(
            fixture = HeifTestFixtures.quadrantsRot180,
            fileName = "DSC04120_Q180",
            expectedWidth = 128,
            expectedHeight = 64,
            topLeft = QuadrantColor.WHITE,
            topRight = QuadrantColor.BLUE,
            bottomLeft = QuadrantColor.GREEN,
            bottomRight = QuadrantColor.RED,
        )
    }

    @Test
    fun quadrantsRotated270CounterClockwiseTurnsPixelsUpright() = runTest {
        assertQuadrantCorners(
            fixture = HeifTestFixtures.quadrantsRot270,
            fileName = "DSC04120_Q270",
            expectedWidth = 64,
            expectedHeight = 128,
            topLeft = QuadrantColor.BLUE,
            topRight = QuadrantColor.RED,
            bottomLeft = QuadrantColor.WHITE,
            bottomRight = QuadrantColor.GREEN,
            checkPixelDimensions = true,
        )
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
     *
     * Two things are not shown here. The count of the questions cannot tell a decoder that stopped at the
     * question of the cancellation from one that went on decoding after it and reported the stop only at its
     * last question: that one asks four times all the same and passes. And the gallery is looked at after the
     * `abort()` of the destination, so a gallery without rows says that none is left behind, not that none
     * was registered along the way.
     */
    @Test
    fun aTransferCancelledWhileTheDecoderIsHalfWayEndsAsCancelledAndLeavesNothingBehind() = runTest {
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
        // How many times it was asked, no more than that: six are a whole decode, so the questions went on to
        // the end of the photo; fewer say that it was asked fewer times, not where the decoder stopped.
        assertTrue(
            questions.size in 3..5,
            "The decoder must be asked 3 to 5 times when the transfer is cancelled half way; it was asked " +
                "${questions.size} times, and a whole decode is asked 6 times",
        )
        assertEquals(emptyList<File>(), folder.listFiles()?.toList(), "No conversion file may be left behind")
        assertEquals(
            emptyList<GalleryRow>(),
            galleryRows.question(),
            "A conversion cancelled half way must leave no row behind",
        )
    }

    /**
     * The same four tiles decoded to the end: the decoder asks about the cancellation six times, once before
     * it decodes, before each tile and once after it. That is what the test above counts against: asked six
     * times there, the questions went on to the end of the photo. Asked fewer times says no more than that;
     * a decoder that went on decoding after the question of the cancellation and asked no more looks the
     * same as one that stopped at it.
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
     * Where in the photo the decoder reads from at each of its questions, read off the kernel while the decoder
     * is at work. The conversion nobody observes, below, is judged by this: so it is read here first, on this
     * device, every time the test runs.
     *
     * The decoder is asked once before every tile it decodes, and once more after the last one. It reads the
     * data of a tile when it decodes that tile, and only then: at the first two questions it has not come to
     * the data of the second tile, at each question that follows it has read the data of the tile before, and
     * at the question after the last tile it has read the photo to its end. How far the reading has come lies
     * beyond the data of that tile and short of the data of the next, with the gap between them.
     */
    @Test
    fun aGridWithGapsIsAskedOnceATileAndReadsTheDataOfATileWhenItDecodesThatTile() = runTest {
        val photo = PaddedGrid.of(TILES_ACROSS, TILES_DOWN, GAP)
        val folder = newFolder()
        val source = photo.bytes.writeTo(File(folder, "whole.HIF"))
        val inode = Os.stat(source.path).st_ino
        // The numbers of the questions the decoder asked so far, in order, and where the kernel said the reading
        // of the photo stood at each of them.
        val questions = mutableListOf<Int>()
        val places = mutableListOf<Long>()

        val copy = File(folder, "whole.jpg")
        convertAndroidHeifToJpeg(source, copy) { question ->
            questions += question
            places += thePhotoOpenForReading(source.name, inode)?.position
                ?: fail("At question $question the kernel does not list the photo as open for reading")
        }

        val asked = photo.tileCount + 2
        assertEquals(List(asked) { it + 1 }, questions, "The decoder is asked once a tile, and once more")
        for (question in 1..2) {
            val position = places[question - 1]
            assertTrue(
                position < photo.dataOfTileBeginsAt(2),
                "At question $question the decoder reads at ${photo.placeOf(position)}",
            )
        }
        for (question in 3..asked - 1) {
            val position = places[question - 1]
            assertEquals(
                question - 2,
                photo.tileBeingRead(position),
                "At question $question the decoder reads at ${photo.placeOf(position)}",
            )
        }
        assertEquals(
            photo.endOfTheFile,
            places[asked - 1],
            "At the question after the last tile the decoder reads at byte ${places[asked - 1]}",
        )
        Log.i(
            TAG,
            "the photo with gaps: at question 3 the decoder reads at byte ${places[2]}, " +
                "at question $asked at byte ${places[asked - 1]}",
        )

        val image = BitmapFactory.decodeFile(copy.path)
        assertEquals(photo.width, image.width, "The copy has the whole grid")
        assertEquals(photo.height, image.height)
        assertEveryTileIsRed(image, photo)
    }

    /**
     * Nobody counts the questions here: the conversion goes through its default entry, without the hook, so
     * whether the decoder is asked cannot be read off anything. What can be read is where in the photo the
     * kernel says the decoder reads from, watched by a thread of this test while the decoder is at work. The
     * transfer is cancelled while the decoder is at a tile of the photo, well away from both ends of the grid.
     *
     * A decoder that is asked reads on for one tile at the most after the question at which the transfer stands
     * cancelled, and for two at the most: for a round of the grid is asked for before it is decoded, and the
     * round asked for when the answer is already "cancelled" is decoded all the same. A decoder that is not
     * asked reads on to the end of the photo. So the reading must stop short of the data of the third tile
     * after the one the decoder was at once the cancellation was through, read at the first look after
     * `cancel()` returned. The look at which the watcher decided to cancel lies before that, and the decoder
     * goes on reading while `cancel()` is at work.
     *
     * An observed overrun fails immediately, even with a long gap between queries. To count an attempt as
     * evidence that the decoder stopped, [judge] requires a starting tile with room before EOF, an observed
     * close, and post-cancel sampling gaps shorter than a round, through the query that reports closure.
     * At least one of [ATTEMPTS] must meet those conditions. Synthetic queries exercise both the timing
     * verdict and the overrun assertion used by the real attempts.
     *
     * However an attempt ended, the destination and the transfer must end as a cancellation or as a success and
     * never as another failure, and what the folder and the gallery hold before and after a normal `abort()` of
     * the destination must be what the end of that attempt calls for. Four controls cover situations that
     * the window attempts need not encounter: one without cancellation, run first as the
     * looking of the watcher is warmed up on it, one cancelled only after the copy was registered, one cancelled
     * at the very end of the decode, and one whose watcher came too late to see the decoder at all.
     * EOF controls retry when the watcher misses the last tile or cancellation reaches the transfer too late.
     * Two extra attempts hold the watcher at observed EOF until registration or transfer completion.
     *
     * Not evidence, by `DECISIONS.md` D-028. What this test makes of an attempt stands or falls by the
     * scheduling of the watcher alone, as three rounds of review found: a cancellation that reached the
     * transfer only after the conversion had returned was counted as a control on the conversion, and a
     * correct transfer whose `cancel()` came a little late failed on the ending of its conversion, which
     * had returned a copy, while `prepare()` and the transfer ended as cancelled. A pass here is no sign
     * that the decoder stopped. What this test says about where the decoder stopped is not weighed at
     * sign-off; how the conversion and its destination end, and what they leave behind, is guarded by the
     * other tests of this file.
     *
     * It is kept, and still run, for one thing: a conversion that reports the cancellation only when the
     * hook is there turns red here and nowhere else, while every test that counts at sign-off stays green.
     * It does not say so in the same words every time, so a red here is read for what it says, ending by
     * ending: the conversion function, the destination's `prepare()` and the transfer are three, and the
     * line the failure carries names all three. A decoder read past the boundary, to the end of the file
     * or only to a tile far past the ones the verdict looks at, is the sign just described and is worth a
     * look at the conversion. A file or a gallery row left behind is a failure about the cleaning up,
     * dealt with like any other. A conversion that returned a copy, with `prepare()` and the transfer
     * cancelled, and a request of the watcher that came strictly after the time recorded once the conversion
     * had returned, says the cancellation came too late for this attempt to say anything about the decoder.
     * A request at that very time, or before it, is not called late or in time: the clock is read only after
     * the conversion has returned, and nothing notes when the conversion last looked at the cancellation, so
     * such a request may have come after the return or before it, to a conversion that took no notice; the
     * clock in the same line tells only its distance from the time recorded. A conversion that was never
     * called is not that: the transfer ended before the destination got as far as it.
     */
    @Test
    fun unobservedDecodePollReadsTheCancelledJob() = runTest {
        val photo = PaddedGrid.of(TILES_ACROSS, TILES_DOWN, GAP)
        // The shortest time between two questions of the decoder in this run, read off a reference decode with
        // a hook that notes nothing but the time of each question: a round of the grid takes at least that long
        // in that decode. The attempts go without the hook and are compared with it, which tells a watcher that
        // kept up from one held off for a tile's decoding only as far as a round without the hook is no shorter
        // than the shortest one with it, and as far as the sampled minimum is the minimum. It is read before
        // every attempt, as the device may quicken.
        var shortestRound = Long.MAX_VALUE

        // Not cancelled at all, and before any attempt: the looking of the watcher is warmed up on it as the work
        // of the decoder is, and the watcher must keep up with the decoder here, or it could not keep up in any
        // attempt that has to be judged.
        val whole = attemptWithObservedEnd(photo, Policy.NEVER)
        assertNull(whole.reading.decision, whole.described(photo))

        val report = mutableListOf<String>()
        var judged = 0
        repeat(ATTEMPTS) {
            shortestRound = minOf(shortestRound, shortestIntervalBetweenQuestions(photo))
            val one = transferThroughTheDefaultEntry(photo, Policy.IN_THE_WINDOW)
            val line = "attempt ${it + 1}: " + one.described(photo)
            val verdict = judgeAndCheckForOverrun(one.reading, photo, shortestRound, line)
            val said = "$line; ${verdict.described()}"
            Log.i(TAG, said)
            report += said
            if (verdict is Verdict.Judged) judged += 1
            one.assertHowItEnded(HowTheTransferEnded.of(one, photo), line)
        }
        assertTrue(
            judged > 0,
            "In none of the $ATTEMPTS attempts could it be judged whether the decoder was asked once the " +
                "transfer was cancelled; $report",
        )

        // The copy is made and registered, and only then the transfer is cancelled.
        val registered = attemptHeldTo(
            photo,
            HowTheTransferEnded.CANCELLED_LATE,
            Policy.NEVER,
            cancelAfterRegistering = true,
        )
        val registeredLine = "cancelled after the registration: " + registered.described(photo)
        Log.i(TAG, registeredLine)
        assertNull(registered.reading.decision, registeredLine)

        // The decoder has read the photo to its end and is still at work in it when the transfer is cancelled.
        val delayed = CancellationDelay.entries.map { delayedEndCancellation(photo, it) }
        val atTheEnd = attemptWithObservedEnd(photo, Policy.AT_THE_END, firstAttempts = delayed)
        assertTrue(atTheEnd !in delayed, "An EOF control accepted a delayed cancellation")
        val atTheEndLine = atTheEnd.described(photo)
        assertEquals(
            photo.endOfTheFile,
            atTheEnd.reading.decision?.position,
            "The watcher must cancel at the end of the file; $atTheEndLine",
        )
        val beforeTheEnd = checkNotNull(atTheEnd.reading.cameToTheEndFrom) { atTheEndLine }
        assertEquals(photo.tileCount, photo.tileBeingRead(beforeTheEnd), atTheEndLine)

        // The watcher comes too late to see the decoder at all: it is let go only once the transfer is over.
        val tooLate = attemptHeldTo(
            photo,
            HowTheTransferEnded.NOT_CANCELLED,
            Policy.IN_THE_WINDOW,
            CountDownLatch(1),
        )
        val tooLateLine = "the watcher saw nothing: " + tooLate.described(photo)
        Log.i(TAG, tooLateLine)
        assertEquals(0, tooLate.reading.sightings, tooLateLine)
        Log.i(TAG, "$judged of $ATTEMPTS attempts judged; a round takes ${millis(shortestRound)} at the least")
    }

    /**
     * Records of the test's own making, read by the same [Attempt.assertHowItEnded] as every real attempt, so
     * that a red of that test is read ending by ending. A conversion that was never called is not one that
     * returned a copy, one that ended with another exception is told as that exception, and only a copy
     * returned before a request that came strictly after the time recorded once the conversion had returned is
     * said to have come too late; a request at that time or before it is not called late or in time. The line
     * of each failure names how the conversion, `prepare()` and the transfer ended, each under its own label
     * and with the ending of that one alone, and what was left behind is looked at all the same. Of a watcher
     * that chose to cancel, the line tells where its request stood next to the time recorded, and next to
     * nothing that no clock has seen.
     */
    @Test
    fun aConversionThatWasNotCalledIsNotReadAsOneThatReturnedBeforeALateRequest() {
        val photo = PaddedGrid.of(TILES_ACROSS, TILES_DOWN, GAP)
        val folder = newFolder()
        val nothing = LeftBehind(emptyList(), emptyList(), jpegHasData = false)
        val reading = TheReadingOfThePhoto(photo, Policy.NEVER) {}.watching(null)
        // Two cancellations that no line can tell apart unless it names each under the label of its own, so
        // that the ending of the `prepare()` told as the ending of the transfer, or the other way round, is caught.
        val prepareCancelled = CancellationException("DeferredCoroutine was cancelled; job=prepare-marker")
        val transferCancelled = CancellationException("DeferredCoroutine was cancelled; job=transfer-marker")
        val overAt = 1_000_000_000L
        val askedHalfWay = HowTheTransferEnded.WHILE_READING

        fun attempt(
            call: CallOfTheConversion?,
            request: WatcherCancellation? = null,
            afterTheAbort: LeftBehind = nothing,
            seen: Watching = reading,
        ) = Attempt(
            "DSC04124.jpg",
            folder,
            null,
            request,
            call,
            prepareCancelled,
            transferCancelled,
            nothing,
            afterTheAbort,
            seen,
        )

        fun whatItSays(one: Attempt): String =
            assertFailsWith<AssertionError> { one.assertHowItEnded(askedHalfWay, one.described(photo)) }.message ?: ""

        // Boundaries of the fixed sections emitted by `Attempt.described`, so values containing "; " (such
        // as `CancellationException("...; job=...")`) are read whole instead of being split at the semicolon.
        val sectionBoundary = Regex(
            "; (?:" + listOf(
                "the decoder ",
                "the watcher ",
                "the look at ",
                "request started ",
                "cancel\\(\\) took ",
                "first and last ",
                "\\d+ observations, ",
                "the conversion ",
                "the store asked to register the copy: ",
                "prepare\\(\\) ",
                "the transfer ",
                "before the abort ",
                "after the abort ",
                "the kernel could not be asked: ",
            ).joinToString("|") + ")",
        )

        /** What follows `; [label]` up to the next section boundary in [said], without splitting on `; ` inside the value. */
        fun toldUnder(label: String, said: String): String {
            val token = "; $label"
            val hits = generateSequence(said.indexOf(token).takeIf { it >= 0 }) { prev ->
                said.indexOf(token, prev + token.length).takeIf { it >= 0 }
            }.toList()
            assertEquals(1, hits.size, "'$label' begins ${hits.size} parts of the line, one expected; $said")
            val valueStart = hits.single() + token.length
            val valueEnd = sectionBoundary.find(said, valueStart)?.range?.first ?: said.length
            return said.substring(valueStart, valueEnd)
        }

        /** The ending of `prepare()` and of the transfer is told under its own label, the whole of it. */
        fun namesBothEndings(said: String) {
            assertEquals("$prepareCancelled", toldUnder("prepare() ", said))
            assertEquals("$transferCancelled", toldUnder("the transfer ", said))
        }

        /** All that the line says ending by ending, in its order and up to its end: the copy was never registered. */
        fun endingsTold(conversion: String, afterTheAbort: LeftBehind = nothing): String =
            listOf(
                "the conversion $conversion",
                "the store asked to register the copy: false",
                "prepare() $prepareCancelled",
                "the transfer $transferCancelled",
                "before the abort $nothing",
                "after the abort $afterTheAbort",
            ).joinToString("; ")

        // Not called: the transfer ended before the destination got as far as the conversion. That is not late.
        val notCalled = whatItSays(attempt(call = null))
        assertTrue(notCalled.startsWith("The conversion was not called, not as cancelled; "), notCalled)
        namesBothEndings(notCalled)
        assertTrue(notCalled.endsWith(endingsTold("was not called")), notCalled)
        assertFalse("too late" in notCalled, notCalled)
        assertFalse("a success" in notCalled, notCalled)

        val made = CallOfTheConversion(overAt, Result.success(Unit))
        val lateRequest = WatcherCancellation(overAt + 3_407_000L, overAt + 3_500_000L)
        val sameTimeRequest = WatcherCancellation(overAt, overAt + 1_000_000L)
        val earlyRequest = WatcherCancellation(overAt - 30_000_000L, overAt - 29_000_000L)

        // The same line tells the distance of the request from the time recorded, and from nothing that it
        // does not measure. It tells of a request only when the watcher chose to cancel, so a watcher that
        // chose to is made here, from one look of the test's own making at the first tile it cancels at.
        val observedAt = overAt - 50_000_000L
        val deciding = TheReadingOfThePhoto(photo, Policy.IN_THE_WINDOW) {}
        val lookedAt = photo.dataOfTileBeginsAt(FIRST_TILE_TO_CANCEL_AT)
        deciding.look(Look(observedAt - 100_000L, observedAt, lookedAt))
        val choosing = deciding.watching(null)
        assertEquals(observedAt, choosing.decision?.observedAt)

        /** All the line says of the request of the watcher, each part under its own label and whole. */
        fun tellsTheRequest(said: String, afterObservation: String, fromTheTimeRecorded: String, took: String) {
            assertFalse("the watcher did not call cancel()" in said, said)
            assertEquals(
                "${photo.placeOf(lookedAt)} prompted cancel()",
                toldUnder("the look at ", said),
            )
            assertEquals(
                "$afterObservation ms after observation, $fromTheTimeRecorded ms relative to the time recorded " +
                    "once the conversion had returned and n/a relative to registration",
                toldUnder("request started ", said),
            )
            assertEquals("$took ms", toldUnder("cancel() took ", said))
            assertEquals(
                "retained open-file observations after return: none / none",
                toldUnder("first and last ", said),
            )
        }

        // Called, and it returned a copy; the request came strictly after the time recorded once the
        // conversion had returned, so after the return itself: too late.
        val late = whatItSays(attempt(made, lateRequest, seen = choosing))
        assertTrue(
            late.startsWith(
                "The conversion ended as a success, the request coming 3.407 ms after the time recorded once " +
                    "the conversion had returned: too late for this attempt to say anything about the decoder, " +
                    "not as cancelled; ",
            ),
            late,
        )
        tellsTheRequest(late, "53.407", "3.407", "0.093")
        namesBothEndings(late)
        assertTrue(late.endsWith(endingsTold("a success")), late)

        // The request at the very time recorded: said to be the same tick, and not called late or in time.
        val sameTick = whatItSays(attempt(made, sameTimeRequest, seen = choosing))
        assertTrue(
            sameTick.startsWith(
                "The conversion ended as a success, the request coming at the very time recorded once the " +
                    "conversion had returned, which does not tell which came first, not as cancelled; ",
            ),
            sameTick,
        )
        tellsTheRequest(sameTick, "50.000", "0.000", "1.000")
        namesBothEndings(sameTick)
        assertTrue(sameTick.endsWith(endingsTold("a success")), sameTick)
        assertFalse("too late" in sameTick, sameTick)

        // The request before the time recorded: said to be that, and not called late or in time. Whether the
        // conversion was still running when the request came, the record does not tell.
        val beforeIt = whatItSays(attempt(made, earlyRequest, seen = choosing))
        assertTrue(
            beforeIt.startsWith(
                "The conversion ended as a success, the request coming 30.000 ms before the time recorded once " +
                    "the conversion had returned, which does not tell whether the conversion was still running " +
                    "when the request came, not as cancelled; ",
            ),
            beforeIt,
        )
        tellsTheRequest(beforeIt, "20.000", "-30.000", "1.000")
        namesBothEndings(beforeIt)
        assertTrue(beforeIt.endsWith(endingsTold("a success")), beforeIt)
        assertFalse("too late" in beforeIt, beforeIt)

        // Called, and it ended with another exception: told as that one, not as late and not as a success.
        val failedOtherwise = IOException("conversion-marker")
        val failed = whatItSays(attempt(CallOfTheConversion(overAt, Result.failure(failedOtherwise)), lateRequest))
        assertTrue(failed.startsWith("The conversion ended as $failedOtherwise, not as cancelled; "), failed)
        namesBothEndings(failed)
        assertTrue(failed.endsWith(endingsTold("$failedOtherwise")), failed)
        assertFalse("too late" in failed, failed)
        assertFalse("a success" in failed, failed)

        // The like judgement of an attempt that cannot count as an EOF control concludes that the conversion
        // failed before the request only of a request strictly after the time recorded.
        fun toldByTheEofControl(one: Attempt): String =
            assertFailsWith<AssertionError> { one.assertHowItEndedAfterAnEofControl("the line") }.message ?: ""

        val failedAfterTheRequest = toldByTheEofControl(
            attempt(CallOfTheConversion(overAt, Result.failure(failedOtherwise)), lateRequest),
        )
        assertTrue(
            failedAfterTheRequest.startsWith("The conversion failed before the watcher called cancel(); the line"),
            failedAfterTheRequest,
        )
        val failedAtTheSameTime = toldByTheEofControl(
            attempt(CallOfTheConversion(overAt, Result.failure(failedOtherwise)), sameTimeRequest),
        )
        assertTrue(failedAtTheSameTime.startsWith("The conversion ended as $failedOtherwise; the line"), failedAtTheSameTime)
        assertFalse("failed before the watcher called cancel()" in failedAtTheSameTime, failedAtTheSameTime)
        // At the very same time nothing is said of what came first, so such an attempt is held to its ending
        // as any other, and nothing in it is found wrong.
        attempt(CallOfTheConversion(overAt, Result.failure(prepareCancelled)), sameTimeRequest)
            .assertHowItEndedAfterAnEofControl("the line")

        // Called, and it returned a copy, but no request of the watcher is on record: said so, and not called late.
        val noRequest = whatItSays(attempt(made))
        assertTrue(
            noRequest.startsWith(
                "The conversion ended as a success, no request of the watcher being recorded, not as cancelled; ",
            ),
            noRequest,
        )
        namesBothEndings(noRequest)
        assertTrue(noRequest.endsWith(endingsTold("a success")), noRequest)
        assertFalse("too late" in noRequest, noRequest)

        // What was left behind is looked at whatever became of the conversion.
        val endedCancelled = CallOfTheConversion(overAt, Result.failure(prepareCancelled))
        attempt(endedCancelled).assertHowItEnded(askedHalfWay, "as it should be")
        val left = LeftBehind(listOf("DSC04124.jpg"), emptyList(), jpegHasData = false)
        val leftBehind = whatItSays(attempt(endedCancelled, afterTheAbort = left))
        assertTrue(leftBehind.startsWith("A normal abort() left [DSC04124.jpg] behind in the folder; "), leftBehind)
        namesBothEndings(leftBehind)
        assertTrue(leftBehind.endsWith(endingsTold("$prepareCancelled", left)), leftBehind)

        // No line measures the request against the completion of the conversion, which no clock has seen.
        val everyLine = listOf(notCalled, late, sameTick, beforeIt, failed, noRequest, leftBehind)
        for (line in everyLine) {
            assertFalse("conversion completion" in line, line)
        }

        // Self-check: a missing label must fail with zero hits, and a repeated label must fail with its count.
        val repeatedMessage = assertFailsWith<AssertionError> {
            toldUnder("prepare() ", "$notCalled; prepare() $prepareCancelled")
        }.message ?: ""
        assertTrue("2 parts" in repeatedMessage, repeatedMessage)

        val missingOutcome = runCatching { toldUnder("the look at ", notCalled) }
        val missingFailure = missingOutcome.exceptionOrNull()
        assertTrue(
            missingFailure is AssertionError,
            "expected AssertionError for missing label, got ${
                missingOutcome.fold(onSuccess = { "returned '$it'" }, onFailure = { it.toString() })
            }",
        )
        val missingMessage = missingFailure?.message ?: ""
        assertTrue("0 parts" in missingMessage, missingMessage)
    }

    /**
     * What [TheReadingOfThePhoto] makes of looks of the test's own making. [looks] tells when each look was
     * made, in nanoseconds, and where it found the reading; `null` is a look that found the photo closed. They
     * are handed in one after the other until one finds the photo closed, as the watcher hands them in.
     */
    private fun watchedWith(
        photo: PaddedGrid,
        policy: Policy,
        looks: List<Pair<Long, Long?>>,
        canConfirmEnd: () -> Boolean = { true },
    ): Watching {
        val reading = TheReadingOfThePhoto(photo, policy, canConfirmEnd) {}
        looks.takeWhile { (at, position) -> reading.look(Look(at, at, position)) }
        return reading.watching(null)
    }

    /** The looks of the test's own making, for when an assertion on them fails. */
    private fun List<Pair<Long, Long?>>.described(photo: PaddedGrid): String =
        joinToString(" -> ") { (at, position) ->
            "${millis(at)} ms at ${position?.let(photo::placeOf) ?: "the photo closed"}"
        }

    /**
     * The watcher cancels in the window, and the look after finds the photo closed: the decoder may have read
     * on from there to the end of the photo unseen. The time from that last look at the open photo to the one
     * that found it closed is a pause like any other between two looks. When it is as long as a round the
     * attempt cannot be judged, whatever else was seen of it, and so it does not count among the attempts that
     * could be judged. While pauses were measured only between two looks at the open photo, it counted among
     * them.
     */
    @Test
    fun aWatcherHeldOffPastTheCloseOfThePhotoJudgesNothing() {
        val photo = PaddedGrid.of(TILES_ACROSS, TILES_DOWN, GAP_OF_A_SMALL_PHOTO)
        val round = 50_000L
        val inTile = { tile: Int -> photo.dataOfTileBeginsAt(tile) + 8 }
        val closed: Long? = null
        val heldOff = listOf(
            // Cancelled at a look into the data of tile 3; 0.3 ms on, `cancel()` has returned and the decoder is
            // seen one tile on; then nothing for 4 ms, and the photo is closed.
            listOf(0L to inTile(3), 300_000L to inTile(4), 4_300_000L to closed),
            // The same, with looks at the open photo in between, none of them as far apart as a round.
            listOf(0L to inTile(3), 300_000L to inTile(4), 310_000L to inTile(4), 320_000L to inTile(5), 4_320_000L to closed),
            // Held off for exactly a round.
            listOf(0L to inTile(3), 300_000L to inTile(4), 350_000L to closed),
        )
        val readings = heldOff.map { watchedWith(photo, Policy.IN_THE_WINDOW, it) }
        // By everything but the pause up to the close these pass for judged: the close was seen, and the
        // furthest reading seen is short of the boundary, which lies at the data of the sixth tile.
        val boundary = photo.dataOfTileBeginsAt(FIRST_TILE_TO_CANCEL_AT + TILES_READ_ON_AFTER_A_CANCEL + 1)
        heldOff.zip(readings).forEach { (looks, seen) ->
            assertTrue(
                seen.sawItClose && seen.decision != null && seen.furthest < boundary,
                looks.described(photo),
            )
        }
        heldOff.zip(readings).forEach { (looks, readingOfIt) ->
            val verdict = judge(readingOfIt, photo, round)
            assertTrue(
                verdict is Verdict.NotJudged,
                "Judged: ${verdict.described()}; looks: ${looks.described(photo)}",
            )
            assertTrue(
                verdict.why.startsWith("the possible gap between post-cancel observations was"),
                verdict.described(),
            )
        }
        assertEquals(4_000_000L, readings[0].longestPauseAfterTheCancel)
        assertEquals(4_000_000L, readings[1].longestPauseAfterTheCancel)
        assertEquals(50_000L, readings[2].longestPauseAfterTheCancel)

        // Held off for a hair less than a round, the attempt is judged, by the first look after the cancellation.
        val aHairShort = watchedWith(
            photo,
            Policy.IN_THE_WINDOW,
            listOf(0L to inTile(3), 300_000L to inTile(4), 349_999L to closed),
        )
        assertEquals(49_999L, aHairShort.longestPauseAfterTheCancel)
        val verdict = judge(aHairShort, photo, round)
        assertTrue(verdict is Verdict.Judged && verdict.tileWhenTheCancelReturned == 4, verdict.described())

        // The kernel answers early in the first post-cancel query. The watcher is preempted before it can
        // record the answer, and the decoder has time to finish before we query again.
        fun returnedThenClosed(firstQueryFinishedAt: Long): Watching {
            var now = 0L
            val reading = TheReadingOfThePhoto(photo, Policy.IN_THE_WINDOW) { now = 300_000L }
            reading.look(measureLook({ now }) { inTile(3) })
            reading.look(measureLook({ now }) {
                inTile(3).also { now = firstQueryFinishedAt }
            })
            now += 5_000L
            reading.look(measureLook({ now }) {
                closed.also { now += 5_000L }
            })
            return reading.watching(null)
        }
        val preempted = returnedThenClosed(firstQueryFinishedAt = 4_300_000L)
        val preemptedVerdict = judge(preempted, photo, round)
        assertIs<Verdict.NotJudged>(preemptedVerdict, "A delayed first fdinfo answer hid time before close")
        assertEquals(4_010_000L, preempted.longestPauseAfterTheCancel)
        assertEquals(4_010_000L, preempted.fromTheLastLookToTheClose)
        val quick = returnedThenClosed(firstQueryFinishedAt = 310_000L)
        assertEquals(20_000L, quick.longestPauseAfterTheCancel)
        assertIs<Verdict.Judged>(judge(quick, photo, round))
    }

    /**
     * Cancelled in the window, and from `cancel()` returning to the close no look is a round away from the one
     * before it, the one that found the photo closed included: the attempt is judged, by where the decoder was
     * at the first look after the cancellation. What was seen is held to the boundary: a decoder seen reading on
     * to the end of the photo after such a cancellation is caught by it, at the end of the file or short of it.
     */
    @Test
    fun aWatcherWithTheDecoderToTheCloseJudgesTheAttemptAndCatchesADecoderThatReadsOn() {
        val photo = PaddedGrid.of(TILES_ACROSS, TILES_DOWN, GAP_OF_A_SMALL_PHOTO)
        val round = 50_000L
        val inTile = { tile: Int -> photo.dataOfTileBeginsAt(tile) + 8 }
        val closed: Long? = null
        // Cancelled at a look into the data of tile 3, and seen in the data of tile 4 once `cancel()` returned:
        // the tile the judgement goes by.
        val stoppedShort = watchedWith(
            photo,
            Policy.IN_THE_WINDOW,
            listOf(0L to inTile(3), 300_000L to inTile(4), 310_000L to inTile(5), 320_000L to closed),
        )
        val verdict = assertIs<Verdict.Judged>(judgeAndCheckForOverrun(stoppedShort, photo, round, "stopped short"))
        assertEquals(4, verdict.tileWhenTheCancelReturned)

        // A length seek can report EOF and return to the very same tile after cancellation.
        val lengthSeek = watchedWith(
            photo,
            Policy.IN_THE_WINDOW,
            listOf(
                0L to inTile(3), 300_000L to inTile(3), 310_000L to photo.endOfTheFile,
                320_000L to (inTile(3) + 8), 330_000L to closed,
            ),
        )
        assertFalse(lengthSeek.sawTheEnd)
        assertEquals(inTile(3), lengthSeek.unconfirmedEndFrom)
        assertIs<Verdict.NotJudged>(judgeAndCheckForOverrun(lengthSeek, photo, round, "a length seek returned to tile 3"))
        assertEquals(inTile(3) + 8, lengthSeek.furthestAfterTheCancel)

        // Cancellation returned in tile 4. The next samples show a tile 7 overrun or a confirmed EOF.
        val readOn = listOf(
            listOf(0L to inTile(3), 300_000L to inTile(4), 310_000L to inTile(5), 320_000L to inTile(7), 330_000L to closed),
            listOf(
                0L to inTile(3), 300_000L to inTile(4), 310_000L to inTile(photo.tileCount),
                320_000L to photo.endOfTheFile, 330_000L to closed,
            ),
        )
        readOn.forEach { looks ->
            val seenReadingOn = watchedWith(photo, Policy.IN_THE_WINDOW, looks)
            assertEquals(looks[looks.lastIndex - 1].second, seenReadingOn.furthestAfterTheCancel)
            val trouble = assertFailsWith<AssertionError> {
                judgeAndCheckForOverrun(seenReadingOn, photo, round, "read on")
            }
            assertTrue(
                trouble.message.orEmpty().startsWith("The decoder read on to "),
                "The decoder was not caught; looks: ${looks.described(photo)}",
            )
        }

        // Identical timing in both attempts. The observed position past the boundary is sufficient to fail,
        // even though the long gap before close prevents either attempt from proving a timely stop.
        fun withAGap(laterPosition: Long): Watching = watchedWith(
            photo,
            Policy.IN_THE_WINDOW,
            listOf(0L to inTile(3), 300_000L to inTile(3), 310_000L to laterPosition, 410_000L to closed),
        )
        val withOverrun = withAGap(inTile(6))
        assertIs<Verdict.NotJudged>(judge(withOverrun, photo, round))
        val overrun = assertFailsWith<AssertionError>("A long gap hid an observed overrun") {
            judgeAndCheckForOverrun(withOverrun, photo, round, "observed overrun before a long gap")
        }
        assertTrue(overrun.message.orEmpty().startsWith("The decoder read on to "), overrun.message)
        val withoutOverrun = withAGap(photo.dataOfTileBeginsAt(6) - 1)
        assertIs<Verdict.NotJudged>(judgeAndCheckForOverrun(withoutOverrun, photo, round, "no observed overrun"))
    }

    /**
     * The decoder seeks to the end of the file when it opens the photo, to learn how long it is, before it
     * reads a byte of any tile. A look at the reading there at the opening of the photo is no sign that the
     * photo was read to its end, whatever the policy: the watcher that cancels at the end of the decode must
     * let the opening pass, and the watcher that cancels in the window must not be kept from cancelling. The
     * decoder may be held between that seek and its seek back to the beginning, so that look after look finds
     * the reading at the end of the file: it is the opening still.
     */
    @Test
    fun theSeekToTheEndOfTheFileAtTheOpeningOfThePhotoIsNotReadToTheEnd() {
        val photo = PaddedGrid.of(TILES_ACROSS, TILES_DOWN, GAP_OF_A_SMALL_PHOTO)
        val first = photo.dataOfTileBeginsAt(1)
        val inTile = { tile: Int -> photo.dataOfTileBeginsAt(tile) + 8 }
        val closed: Long? = null
        // The first look of all finds the reading at the end of the file; then the head of the file, before
        // the data of any tile, is read, and the data of tile 1 and of tile 2.
        val opening = listOf(
            0L to photo.endOfTheFile,
            5_000L to 0L,
            10_000L to (first - 16),
            20_000L to inTile(1),
            30_000L to inTile(2),
        )
        Policy.entries.forEach { policy ->
            // The photo closes, and the decoder was not seen reading to the end of it.
            val openingOnly = watchedWith(photo, policy, opening + (40_000L to closed))
            assertTrue(openingOnly.sawItClose, "$policy: ${opening.described(photo)}")
            assertNull(openingOnly.decision, "$policy: ${opening.described(photo)}")
            assertFalse(openingOnly.sawTheEnd, "$policy: ${opening.described(photo)}")
            // After the last tile, the EOF observation confirms a complete read.
            val readToTheEnd = watchedWith(
                photo,
                policy,
                opening + listOf(35_000L to inTile(photo.tileCount), 40_000L to photo.endOfTheFile, 45_000L to closed),
            )
            assertTrue(readToTheEnd.sawTheEnd, "$policy: ${opening.described(photo)}")
            val decisionAt = when (policy) {
                Policy.NEVER -> null
                Policy.IN_THE_WINDOW -> inTile(photo.tileCount)
                Policy.AT_THE_END -> photo.endOfTheFile
            }
            assertEquals(decisionAt, readToTheEnd.decision?.position, "$policy")
        }

        // The decoder is held between its seek to the end of the file and its seek back to the beginning, long
        // enough for three looks to find the reading there. Every look but the first has the look before it at
        // the end of the file too; it is the opening still.
        val heldAtTheOpening = listOf(
            0L to photo.endOfTheFile,
            5_000L to photo.endOfTheFile,
            10_000L to photo.endOfTheFile,
            15_000L to 0L,
            25_000L to (first - 16),
            35_000L to inTile(1),
            45_000L to inTile(2),
        )
        Policy.entries.forEach { policy ->
            val stillTheOpening = watchedWith(photo, policy, heldAtTheOpening + (50_000L to closed))
            assertTrue(stillTheOpening.sawItClose, "$policy: ${heldAtTheOpening.described(photo)}")
            assertNull(stillTheOpening.decision, "$policy: ${heldAtTheOpening.described(photo)}")
            assertFalse(stillTheOpening.sawTheEnd, "$policy: ${heldAtTheOpening.described(photo)}")
            // Repeated EOF samples at opening still allow a later final-tile-to-EOF observation.
            val readToTheEndAfter = watchedWith(
                photo,
                policy,
                heldAtTheOpening + listOf(50_000L to inTile(photo.tileCount), 55_000L to photo.endOfTheFile, 60_000L to closed),
            )
            assertTrue(readToTheEndAfter.sawTheEnd, "$policy: ${heldAtTheOpening.described(photo)}")
            assertEquals(inTile(photo.tileCount), readToTheEndAfter.cameToTheEndFrom, "$policy")
            val decisionAt = when (policy) {
                Policy.NEVER -> null
                Policy.IN_THE_WINDOW -> inTile(photo.tileCount)
                Policy.AT_THE_END -> photo.endOfTheFile
            }
            assertEquals(decisionAt, readToTheEndAfter.decision?.position, "$policy")
        }

        val cancelledInTheWindow = watchedWith(
            photo,
            Policy.IN_THE_WINDOW,
            heldAtTheOpening + listOf(
                55_000L to inTile(3),
                65_000L to inTile(4),
                75_000L to inTile(4),
                85_000L to closed,
            ),
        )
        val verdict = judgeAndCheckForOverrun(cancelledInTheWindow, photo, 50_000L, "startup seeks must leave the boundary intact")
        assertIs<Verdict.Judged>(verdict)
    }

    /** Only an EOF observation immediately after the final tile of the decode confirms a complete read. */
    @Test
    fun onlyTheLastTileFollowedByEofConfirmsTheEndOfThePhoto() {
        val photo = PaddedGrid.of(TILES_ACROSS, TILES_DOWN, GAP_OF_A_SMALL_PHOTO)
        val last = photo.tileCount
        val end = photo.endOfTheFile
        val inTile = { tile: Int -> photo.dataOfTileBeginsAt(tile) + 8 }
        val closed: Long? = null
        listOf(inTile(last), end - 1).forEach { whereTheReadingWas ->
            val readToTheEnd = watchedWith(
                photo,
                Policy.AT_THE_END,
                listOf(0L to inTile(1), 10_000L to inTile(2), 20_000L to whereTheReadingWas, 30_000L to end),
            )
            assertTrue(readToTheEnd.sawTheEnd, photo.placeOf(whereTheReadingWas))
            assertEquals(end, readToTheEnd.decision?.position)
            assertEquals(whereTheReadingWas, readToTheEnd.decision?.positionOfTheLookBefore)
            assertEquals(whereTheReadingWas, readToTheEnd.cameToTheEndFrom)
        }

        val skippedLastTile = listOf(0L to (photo.dataOfTileBeginsAt(last) - 1), 10_000L to end, 20_000L to closed)
        val soughtLengthAndResumed = listOf(
            0L to inTile(2), 10_000L to end, 20_000L to (inTile(2) + 8), 30_000L to closed,
        )
        val inconclusive = listOf(skippedLastTile, soughtLengthAndResumed)
        val readings = inconclusive.map { watchedWith(photo, Policy.AT_THE_END, it) }
        assertEquals(
            listOf(false, false), readings.map { it.sawTheEnd },
            "An EOF after skipping the last tile or seeking for length cannot confirm the end",
        )
        readings.zip(inconclusive).forEach { (reading, looks) ->
            assertTrue(reading.sawItClose)
            assertNull(reading.decision)
            assertNull(reading.cameToTheEndFrom)
            assertEquals(looks.first().second, reading.unconfirmedEndFrom)
        }

        // The descriptor may be reused for EXIF before another query notices the close. An EOF whose
        // decode phase cannot be confirmed is insufficient even after an observation of the final tile.
        val afterDecode = watchedWith(
            photo,
            Policy.AT_THE_END,
            listOf(0L to inTile(last), 10_000L to end, 20_000L to closed),
        ) { false }
        assertFalse(afterDecode.sawTheEnd)
        assertNull(afterDecode.decision)
        assertEquals(inTile(last), afterDecode.unconfirmedEndFrom)

        // The data of the last tile is not the end of the file: the decoder seen there and no further, the end
        // of the photo was not seen read to, whatever tile was read before.
        val shortOfTheEnd = listOf(
            listOf(0L to inTile(1), 10_000L to inTile(2), 20_000L to inTile(last), 30_000L to closed),
            listOf(0L to inTile(last - 1), 10_000L to inTile(last), 20_000L to closed),
            listOf(0L to 0L, 10_000L to (end - 1), 20_000L to closed),
        )
        shortOfTheEnd.forEach { looks ->
            val notToTheEnd = watchedWith(photo, Policy.AT_THE_END, looks)
            assertTrue(notToTheEnd.sawItClose, looks.described(photo))
            assertFalse(notToTheEnd.sawTheEnd, looks.described(photo))
            assertNull(notToTheEnd.decision, looks.described(photo))
        }

        // The end of the file found at the first look of all is the seek of the opening; so is the end of the
        // file found right after a look before the data of the second tile: the opening of the photo is not over
        // then.
        listOf(
            listOf(0L to end, 10_000L to closed),
            listOf(0L to 0L, 10_000L to end, 20_000L to closed),
            listOf(0L to 0L, 10_000L to inTile(1), 20_000L to end, 30_000L to closed),
        ).forEach { looks ->
            assertFalse(watchedWith(photo, Policy.AT_THE_END, looks).sawTheEnd, looks.described(photo))
        }
    }

    /**
     * From the first look after the cancellation on, the looks are kept, to measure the pauses between them; a
     * decoder slow to come to the end of the photo is looked at more times than any list should hold. Past the
     * bound no look more is kept: the first ones stay, whole and in order, and the attempt cannot be judged,
     * for all that the pauses between the looks kept are short, for the looks that came after are not there to
     * be measured. Up to the bound exactly, the look that found the photo closed included, all is kept.
     */
    @Test
    fun pastTheBoundNoLookMoreIsKeptAndTheAttemptIsNotJudged() {
        val photo = PaddedGrid.of(TILES_ACROSS, TILES_DOWN, GAP_OF_A_SMALL_PHOTO)
        // A round is twice the time between two looks of the dense run below.
        val round = 200_000L
        val inTile = { tile: Int -> photo.dataOfTileBeginsAt(tile) + 8 }
        val closed: Long? = null
        val opening = listOf(0L to photo.endOfTheFile, 5_000L to 0L, 10_000L to inTile(3))
        // `cancel()` returned 0.3 ms after the cancelling look; from then on the decoder is seen every 0.1 ms,
        // half a round apart, twice the bound of times.
        val seen = THE_MOST_LOOKS_KEPT * 2
        val dense = (0 until seen).map { (10_300_000L + it * 100_000L) to inTile(4 + it % 2) }
        val closeAt = { looks: Int -> 10_300_000L + looks * 100_000L }

        val pastTheBound = watchedWith(photo, Policy.IN_THE_WINDOW, opening + dense + (closeAt(seen) to closed))
        assertTrue(pastTheBound.cutOff)
        assertEquals(THE_MOST_LOOKS_KEPT, pastTheBound.looks.size)
        assertEquals(dense.take(THE_MOST_LOOKS_KEPT), pastTheBound.looks.map { it.finishedAt to it.position })
        assertEquals(inTile(4), pastTheBound.positionOnceTheCancelReturned)
        assertEquals(100_000L, pastTheBound.longestPauseAfterTheCancel)
        assertTrue(pastTheBound.sawItClose)
        assertEquals(opening.size + seen, pastTheBound.sightings)
        assertNull(pastTheBound.fromTheLastLookToTheClose)
        val verdict = judge(pastTheBound, photo, round)
        assertTrue(
            verdict is Verdict.NotJudged &&
                verdict.why.startsWith("the watcher kept $THE_MOST_LOOKS_KEPT looks after the cancellation and no more"),
            verdict.described(),
        )

        val retained = dense.take(THE_MOST_LOOKS_KEPT)
        val overrunAfterTheCap = watchedWith(
            photo,
            Policy.IN_THE_WINDOW,
            opening + retained + listOf(
                closeAt(retained.size) to inTile(7),
                closeAt(retained.size + 1) to inTile(4),
                closeAt(retained.size + 2) to closed,
            ),
        )
        assertNotNull(overrunAfterTheCap.lastLookAtTheOpenPhoto)
        assertEquals(retained.last().second, overrunAfterTheCap.lastLookAtTheOpenPhoto.position)
        assertEquals(inTile(7), overrunAfterTheCap.furthestAfterTheCancel)
        assertFailsWith<AssertionError>("An observed overrun after the sample cap must still fail") {
            judgeAndCheckForOverrun(overrunAfterTheCap, photo, round, "overrun after the sample cap")
        }

        // Up to the bound exactly, the look that found the photo closed included: every look is kept, and the
        // attempt is judged like any other, by the pauses from the first look after the cancellation to the close.
        val within = dense.take(THE_MOST_LOOKS_KEPT - 1)
        val toTheBound = watchedWith(photo, Policy.IN_THE_WINDOW, opening + within + (closeAt(within.size) to closed))
        assertFalse(toTheBound.cutOff)
        assertEquals(THE_MOST_LOOKS_KEPT, toTheBound.looks.size)
        assertEquals(100_000L, toTheBound.longestPauseAfterTheCancel)
        assertEquals(100_000L, toTheBound.fromTheLastLookToTheClose)
        assertTrue(judge(toTheBound, photo, round) is Verdict.Judged)
        val heldOffAtTheClose = watchedWith(
            photo,
            Policy.IN_THE_WINDOW,
            opening + within + ((closeAt(within.size) + round) to closed),
        )
        assertEquals(100_000L + round, heldOffAtTheClose.longestPauseAfterTheCancel)
        assertTrue(judge(heldOffAtTheClose, photo, round) is Verdict.NotJudged)
    }

    /**
     * The closing assertions of an attempt are no decoration where nothing tells where the decoder was when the
     * transfer was cancelled. The destination is handed one whose `abort()` keeps the row it registered, as a
     * faulty one would, and the attempt must be reported with what that left in the gallery.
     */
    @Test
    fun anAbortThatKeepsTheRowIsReportedByAnAttemptThatIsNotJudged() = runTest {
        val photo = PaddedGrid.of(TILES_ACROSS, TILES_DOWN, GAP)
        val kept = mutableListOf<KeepingWhatItShouldRemove>()
        try {
            val trouble = assertFailsWith<AssertionError> {
                attemptHeldTo(
                    photo,
                    HowTheTransferEnded.CANCELLED_LATE,
                    Policy.NEVER,
                    cancelAfterRegistering = true,
                    wrap = { destination -> KeepingWhatItShouldRemove(destination).also { kept += it } },
                )
            }
            val message = trouble.message.orEmpty()
            assertTrue(
                message.contains("behind in the gallery"),
                "The attempt was reported for another fault: $message",
            )
            assertFalse(message.contains("behind in the folder"), "The double keeps a row, not a file: $message")
        } finally {
            kept.forEach { it.abortForReal() }
        }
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

    /** How many transfers of the photo this test made; each has its photo, and so its copy, under a name of its own. */
    private var transfers = 0

    /**
     * What one transfer of the photo through the default entry of the conversion came to, read off once the
     * transfer was over, before and after its destination was aborted the way the product aborts it.
     */
    private class Attempt(
        /** The name the copy of the photo is registered under. */
        val copyName: String,
        /** The folder the photo was written to and the copy would be made in. */
        val folder: File,
        /** When the store finished registering the copy, or null if it never registered it. */
        val registeredAt: Long?,
        /** When the watcher entered and returned from the cancellation call, if it called. */
        val cancellation: WatcherCancellation?,
        /** The call of the conversion function; `null` when the destination did not get as far as calling it. */
        val call: CallOfTheConversion?,
        /** How the destination's `prepare()` ended; `null` when it made the copy. */
        val endingOfTheDestination: Throwable?,
        /** How waiting for the transfer ended; `null` when it came to its end. */
        val endingOfTheTransfer: Throwable?,
        /** What the folder held and the gallery listed under the name of the copy, before and after the abort. */
        val beforeTheAbort: LeftBehind,
        val afterTheAbort: LeftBehind,
        /** What the watcher saw of the decoder reading the photo. */
        val reading: Watching,
    ) {
        val registered: Boolean get() = registeredAt != null

        /** Whether the request reached the transfer during the conversion and before registration. */
        fun cancellationReachedTheConversion(): Boolean {
            val request = cancellation ?: return false
            val conversion = call ?: return false
            if (request.startedAt - conversion.overAt >= 0L) return false
            // The watcher can be preempted during cancel(). When its interval straddles conversion
            // completion, the conversion must itself show that it received the cancellation.
            val conversionObservedCancellation = conversion.ending.exceptionOrNull() is CancellationException
            if (request.returnedAt - conversion.overAt >= 0L && !conversionObservedCancellation) return false
            return registeredAt == null || request.returnedAt - registeredAt < 0L
        }
    }

    private class WatcherCancellation(val startedAt: Long, val returnedAt: Long)

    private enum class CancellationDelay { AFTER_TRANSFER, AFTER_REGISTRATION }

    /**
     * Holds the watcher between EOF confirmation and cancel(). The registration control holds
     * prepare() open after registration so the observer can cancel a transfer still in progress.
     */
    private class DelayedWatcherCancellation(private val delay: CancellationDelay) {
        private val release = CountDownLatch(1)
        private val called = CountDownLatch(1)
        private val endObserved = AtomicBoolean(false)

        fun observedEnd() {
            endObserved.set(true)
        }

        fun registered() {
            if (delay == CancellationDelay.AFTER_REGISTRATION) {
                release.countDown()
                if (endObserved.get()) {
                    check(called.await(5, TimeUnit.SECONDS)) { "The watcher did not cancel after registration" }
                }
            }
        }

        fun transferCompleted() = release.countDown()

        fun awaitRelease() {
            check(release.await(5, TimeUnit.SECONDS)) { "The delayed watcher was not released" }
        }

        fun cancellationReturned() = called.countDown()
    }

    /**
     * One call of the conversion function, as the destination that made it saw it: when it finished and how it ended. Whether the destination called the function at all, and how that went, is
     * read off the copy and the log alone otherwise, so the destination is handed one that keeps this.
     */
    private class CallOfTheConversion(var overAt: Long, var ending: Result<Unit>)

    /**
     * What a folder holds, and what the gallery lists under the name of the copy of a transfer; with whether
     * a JPEG in the folder has data in it, which only a conversion that made the copy writes.
     */
    private class LeftBehind(val files: List<String>, val rows: List<GalleryRow>, val jpegHasData: Boolean) {
        override fun toString(): String = "files $files in the folder and rows ${rows.map { it.name }} in the gallery"
    }

    /**
     * Writes the photo to a folder of its own, watches for the decoder reading it, and hands it to the
     * destination of the product through the default entry of the conversion, with the transfer cancelled as
     * the [policy] of the watcher says. The watcher is let go only once [gate] opens. With
     * [cancelAfterRegistering], the transfer is cancelled by the store the destination is given, right after
     * the copy was registered in the gallery.
     *
     * Nothing aborts the destination on the way: what the transfer came to is read once it is over, before and
     * after the destination is aborted the way the product aborts it. The destination the store of the product
     * made is handed through [wrap] first, which hands it on as it is unless a test says otherwise.
     */
    private suspend fun TestScope.transferThroughTheDefaultEntry(
        photo: PaddedGrid,
        policy: Policy,
        gate: CountDownLatch? = null,
        cancelAfterRegistering: Boolean = false,
        wrap: (CameraImageDestination) -> CameraImageDestination = { it },
        cancellationDelay: CancellationDelay? = null,
    ): Attempt = supervisorScope {
        val folder = newFolder()
        // Every attempt has the photo, and so the copy, under a name of its own: a copy the gallery is asked
        // to register under a name it already lists a row under gets another name, and the end of the test
        // would not find it.
        val name = "${photoNameOfThisTest()}-${transfers++}"
        galleryRows.reserve("$name.jpg")
        // A copy committed by an attempt before stays listed in the gallery: only the rows this attempt adds
        // are looked at.
        val listedBefore = galleryRows.question().map { it.uri }.toSet()
        // What the conversion function came to, as the destination that called it saw it. The function
        // completes this itself before it returns, so that what is read of it is the whole of it and never a
        // half; the transfer does not begin before this coroutine waits.
        val call = CompletableDeferred<CallOfTheConversion>()
        val conversion = CompletableDeferred<Result<Unit>>()
        lateinit var transfer: Deferred<Unit>
        // The destination keeps the photo in a file of its own, and that is the file the decoder reads: it is
        // named here once it is written, for the watcher to look for.
        val kept = AtomicReference<ThePhoto?>(null)
        val jpeg = AtomicReference<File?>(null)
        val storeOfTheProduct = AndroidCameraImageStore(context)
        // The destination is given a store of this test, which hands every request on to the store of the
        // product and notes whether the copy was registered. With [cancelAfterRegistering], it cancels the
        // transfer itself, right after that.
        val registeredAt = AtomicReference<Long?>(null)
        val delayed = cancellationDelay?.let(::DelayedWatcherCancellation)
        val store = CameraImageStore { info ->
            val destination = wrap(storeOfTheProduct.create(info))
            registeredAt.set(System.nanoTime())
            delayed?.registered()
            if (cancelAfterRegistering) transfer.cancel()
            destination
        }
        val destination = AndroidCameraJpegDestination.create(
            folder,
            SonyImageInfo(photo.bytes.size.toLong(), "$name.HIF", "image/heif", "20260924T100000"),
            store,
        ) { heif, target ->
            jpeg.set(target)
            val made = CallOfTheConversion(0L, Result.success(Unit))
            call.complete(made)
            val ending = runCatching { convertAndroidHeifToJpeg(heif, target) }
            made.overAt = System.nanoTime()
            made.ending = ending
            ending.getOrThrow()
        }
        var cancellation: WatcherCancellation? = null
        val watcher = WatcherOfTheReading(kept, jpeg, photo, policy, gate, delayed?.let { it::observedEnd }) {
            delayed?.awaitRelease()
            val startedAt = System.nanoTime()
            transfer.cancel()
            cancellation = WatcherCancellation(startedAt, System.nanoTime())
            delayed?.cancellationReturned()
        }
        // The transfer runs under a supervisor: however it ends is read off it below, and an ordinary
        // failure of it must not put an end to this test before what it left behind is looked at.
        transfer = async {
            try {
                destination.write(photo.bytes)
                // The photo is the one file in the folder until the conversion makes the copy.
                val file = folder.listFiles()?.singleOrNull()
                    ?: error("The destination keeps the photo nowhere in the folder")
                kept.set(ThePhoto(file.name, Os.stat(file.path).st_ino))
                conversion.complete(runCatching { destination.prepare() })
            } catch (failure: Throwable) {
                // The write ended the transfer: the one waiting for the conversion's ending is told at once.
                conversion.complete(Result.failure(failure))
                throw failure
            }
        }
        if (delayed != null) transfer.invokeOnCompletion { delayed.transferCompleted() }
        try {
            val endingOfTheTransfer = try {
                transfer.await()
                null
            } catch (failure: Throwable) {
                failure
            }
            currentCoroutineContext().ensureActive()
            // How the conversion and the destination came through is read only now that the transfer is
            // over: before, it may simply not have got that far.
            check(conversion.isCompleted) { "The transfer is over and the destination's prepare() is still to end" }
            val endingOfTheDestination = conversion.completedValue()?.exceptionOrNull()
            val before = whatIsLeft(folder, listedBefore)
            destination.abort()
            val after = whatIsLeft(folder, listedBefore)
            watcher.close()
            Attempt(
                "$name.jpg", folder, registeredAt.get(), cancellation, call.completedValue(), endingOfTheDestination,
                endingOfTheTransfer, before, after, watcher.watching(),
            )
        } finally {
            watcher.close()
        }
    }

    /** The value of a deferred that is completed by now, and `null` when it is not; this never waits. */
    private suspend fun <T> Deferred<T>.completedValue(): T? =
        if (isCompleted) runCatching { await() }.getOrNull() else null

    /**
     * One attempt whose end is held to [how] like every other attempt's, judged or not: nothing tells where the
     * decoder was when the transfer was cancelled in an attempt that was not cancelled at all, or cancelled
     * only once the copy was registered, or watched by a watcher that saw nothing. What such an attempt came
     * to, and what a normal `abort()` left behind, is asserted here all the same.
     */
    private suspend fun TestScope.attemptHeldTo(
        photo: PaddedGrid,
        how: HowTheTransferEnded,
        policy: Policy,
        gate: CountDownLatch? = null,
        cancelAfterRegistering: Boolean = false,
        wrap: (CameraImageDestination) -> CameraImageDestination = { it },
    ): Attempt {
        val one = transferThroughTheDefaultEntry(photo, policy, gate, cancelAfterRegistering, wrap)
        one.assertHowItEnded(how, "the attempt held to $how: " + one.described(photo))
        return one
    }

    private suspend fun TestScope.delayedEndCancellation(photo: PaddedGrid, delay: CancellationDelay): Attempt {
        repeat(ATTEMPTS) {
            val one = transferThroughTheDefaultEntry(photo, Policy.AT_THE_END, cancellationDelay = delay)
            val line = "$delay control ${it + 1}: ${one.described(photo)}"
            Log.i(TAG, line)
            if (one.reading.sawTheEnd) {
                val cancel = assertNotNull(one.cancellation, line)
                val registeredAt = assertNotNull(one.registeredAt, line)
                assertTrue(cancel.startedAt - registeredAt >= 0L, line)
                when (delay) {
                    CancellationDelay.AFTER_TRANSFER -> {
                        assertNull(one.endingOfTheTransfer, line)
                        return one
                    }
                    CancellationDelay.AFTER_REGISTRATION -> {
                        if (one.endingOfTheDestination is CancellationException) return one
                    }
                }
            }
            one.assertHowItEndedAfterAnEofControl(line)
        }
        fail("The watcher could not demonstrate $delay after observing EOF in $ATTEMPTS attempts")
    }

    /** Runs an EOF control until the observer sees the last tile followed by EOF, or reports exhaustion. */
    private suspend fun TestScope.attemptWithObservedEnd(
        photo: PaddedGrid,
        policy: Policy,
        firstAttempts: List<Attempt> = emptyList(),
    ): Attempt {
        val report = mutableListOf<String>()
        repeat(ATTEMPTS + firstAttempts.size) { index ->
            val one = firstAttempts.getOrNull(index) ?: transferThroughTheDefaultEntry(photo, policy)
            val cancelAtEnd = policy == Policy.AT_THE_END && one.reading.sawTheEnd &&
                one.cancellationReachedTheConversion()
            val finishedRead = policy == Policy.NEVER && one.reading.sawTheEnd && one.reading.sawItClose
            val status = when {
                cancelAtEnd -> "cancellation reached the conversion"
                finishedRead -> "confirmed EOF and close without cancellation"
                one.cancellation != null -> "retry: cancellation timing did not establish delivery during conversion"
                else -> "retry: incomplete EOF observation"
            }
            val line = "$policy control ${index + 1}: $status; ${one.described(photo)}"
            Log.i(TAG, line)
            report += line
            if (cancelAtEnd) {
                one.assertHowItEnded(HowTheTransferEnded.CANCELLED_LATE, line)
            } else {
                one.assertHowItEndedAfterAnEofControl(line)
            }
            if (cancelAtEnd || finishedRead) return one
        }
        fail("Insufficient end-of-file observation or cancellation timing after $ATTEMPTS attempts ($policy); $report")
    }

    /**
     * Checks the resulting files and gallery row even when this attempt cannot count as an EOF control. That
     * the conversion failed before the watcher called `cancel()` is said only of a request that came strictly
     * after the time recorded once the conversion had returned: at that very time nothing tells which came
     * first, and the attempt is held to its ending as any other.
     */
    private fun Attempt.assertHowItEndedAfterAnEofControl(line: String) {
        val request = cancellation
        if (request == null) {
            assertNull(reading.decision, line)
            assertHowItEnded(HowTheTransferEnded.NOT_CANCELLED, line)
            return
        }
        // The same reading of the clock on both sides does not say which came first, so only a request after
        // the time recorded is taken to have come after the conversion returned.
        if (call != null && request.startedAt - call.overAt > 0L) {
            assertTrue(call.ending.isSuccess, "The conversion failed before the watcher called cancel(); $line")
        }
        val outcome = when {
            endingOfTheDestination != null -> HowTheTransferEnded.CANCELLED_LATE
            endingOfTheTransfer is CancellationException -> HowTheTransferEnded.CANCELLED_AFTER_PREPARE
            else -> HowTheTransferEnded.NOT_CANCELLED
        }
        assertHowItEnded(outcome, line)
    }

    /**
     * The destination the store of the product made, with an `abort()` that does nothing: as a faulty one
     * would, it keeps the row it registered and its stream, for a test to see and to undo.
     */
    private class KeepingWhatItShouldRemove(
        private val inner: CameraImageDestination,
    ) : CameraImageDestination by inner {
        /** How many times the destination was asked to abort. */
        var aborts = 0

        override suspend fun abort() {
            aborts++
        }

        /** What the destination handed on does on `abort()`; this undoes what the double kept. */
        suspend fun abortForReal() = inner.abort()
    }

    /** What the folder holds, and what the gallery lists under the name of the copy that it did not list before. */
    private fun whatIsLeft(folder: File, listedBefore: Set<Uri>): LeftBehind {
        val files = folder.listFiles()?.map { it.name }?.sorted().orEmpty()
        return LeftBehind(
            files,
            galleryRows.question().filter { it.uri !in listedBefore },
            files.any { it.endsWith(".jpg") && File(folder, it).length() > 0 },
        )
    }

    /** What came of one attempt, for the log and for failures. */
    private fun Attempt.described(photo: PaddedGrid): String {
        val seen = if (reading.firstSeenAt == null) {
            "never seen"
        } else {
            "first seen at ${photo.placeOf(checkNotNull(reading.firstSeenAt))} " +
                "and furthest at ${photo.placeOf(reading.furthest)}"
        }
        val cancelled = reading.decision?.let { decision ->
            val position = photo.placeOf(decision.position)
            val request = cancellation ?: return@let "the watcher chose to cancel at $position but did not record a return"
            val fromTheTimeRecorded = call?.overAt?.let { millis(request.startedAt - it) } ?: "unknown"
            val fromRegistration = registeredAt?.let { "${millis(request.startedAt - it)} ms" } ?: "n/a"
            val first = reading.positionOnceTheCancelReturned?.let(photo::placeOf) ?: "none"
            val last = reading.lastLookAtTheOpenPhoto?.position?.let(photo::placeOf) ?: "none"
            val fromObservation = millis(request.startedAt - decision.observedAt)
            val duration = millis(request.returnedAt - request.startedAt)
            // The conversion's clock is read once its call has returned, not at the return and not at its last
            // look at the cancellation: the distance told here is to that time recorded.
            "the look at $position prompted cancel(); request started $fromObservation ms after observation, " +
                "$fromTheTimeRecorded ms relative to the time recorded once the conversion had returned " +
                "and $fromRegistration relative to registration; " +
                "cancel() took $duration ms; " +
                "first and last retained open-file observations after return: $first / $last"
        } ?: "the watcher did not call cancel()"
        val ends = listOf(
            "the conversion " + (call?.ending?.described() ?: "was not called"),
            "the store asked to register the copy: $registered",
            "prepare() " + (endingOfTheDestination?.toString() ?: "made the copy"),
            "the transfer " + (endingOfTheTransfer?.toString() ?: "came to its end"),
            "before the abort $beforeTheAbort",
            "after the abort $afterTheAbort",
        )
        val trouble = reading.trouble?.let { "; the kernel could not be asked: $it" } ?: ""
        val end = when {
            reading.sawTheEnd -> "confirmed from ${reading.cameToTheEndFrom?.let(photo::placeOf)}"
            reading.unconfirmedEndFrom != null ->
                "unconfirmed after ${photo.placeOf(reading.unconfirmedEndFrom)}"
            else -> "not observed"
        }
        val close = if (reading.sawItClose) "seen" else "not seen"
        val coverage = if (reading.cutOff) "retained prefix only" else "retained observations"
        val uncertain = if (reading.sawUnconfirmedEndAfterTheCancel) "; unconfirmed EOF after cancel() returned" else ""
        return "the decoder $seen; $cancelled; ${reading.sightings} observations, " +
            "${millis(reading.meanTimeBetweenTwoSightings)} ms apart at the mean; EOF $end, close $close$uncertain; " +
            "longest possible gap after cancel() returned (${coverage}): ${millis(reading.longestPauseAfterTheCancel)} ms; " +
            ends.joinToString("; ") + trouble
    }

    /**
     * Holds how this attempt had to end, and what a normal `abort()` had to come to, by where the cancellation
     * of the transfer reached to. However it ended, the destination and the transfer come through as a
     * cancellation or as a success and never as another failure, and a transfer that was not cancelled comes
     * through as a success. The copy is listed in the gallery before the abort exactly when the conversion
     * made it and the destination asked the store to register it. The abort leaves nothing in the folder and
     * nothing in the gallery: a copy that was made and not committed is removed with the rest.
     */
    private fun Attempt.assertHowItEnded(how: HowTheTransferEnded, line: String) {
        // For the destination's `prepare()` and for the transfer, no ending at all is a success. The conversion
        // is read by [howTheConversionEnded]: not called is not the same as having returned a copy.
        fun mustHaveEndedCancelled(ending: Throwable?, what: String) {
            assertTrue(
                ending is CancellationException,
                "$what ended as ${ending ?: "a success"}, not as cancelled; $line",
            )
        }
        val ofTheConversion = call?.ending?.exceptionOrNull()
        val copyIsMade = call != null && ofTheConversion == null
        val jpegHasData = beforeTheAbort.jpegHasData
        when (how) {
            HowTheTransferEnded.WHILE_READING -> {
                assertTrue(
                    ofTheConversion is CancellationException,
                    "The conversion ${howTheConversionEnded()}, not as cancelled; $line",
                )
                mustHaveEndedCancelled(endingOfTheDestination, "The destination's prepare()")
                mustHaveEndedCancelled(endingOfTheTransfer, "The transfer")
                assertFalse(
                    registered,
                    "The destination registered the copy though the transfer was cancelled while the decoder " +
                        "was reading; $line",
                )
            }
            HowTheTransferEnded.CANCELLED_LATE -> {
                assertTrue(
                    copyIsMade || ofTheConversion is CancellationException,
                    "The conversion ${howTheConversionEnded()}; $line",
                )
                mustHaveEndedCancelled(endingOfTheDestination, "The destination's prepare()")
                mustHaveEndedCancelled(endingOfTheTransfer, "The transfer")
            }
            HowTheTransferEnded.NOT_CANCELLED, HowTheTransferEnded.CANCELLED_AFTER_PREPARE -> {
                assertTrue(copyIsMade, "The conversion ${call?.ending?.described() ?: "was not called"}; $line")
                assertNull(
                    endingOfTheDestination,
                    "The destination's prepare() ended as $endingOfTheDestination; $line",
                )
                if (how == HowTheTransferEnded.NOT_CANCELLED) {
                    assertNull(endingOfTheTransfer, "The transfer ended as $endingOfTheTransfer; $line")
                } else {
                    mustHaveEndedCancelled(endingOfTheTransfer, "The transfer")
                }
                assertTrue(registered, "The destination did not register the copy; $line")
                assertTrue(
                    beforeTheAbort.files.isEmpty(),
                    "Successful prepare() left ${beforeTheAbort.files} behind in the folder; $line",
                )
            }
        }
        assertTrue(
            !jpegHasData || copyIsMade,
            "The JPEG in the folder has data in it while the conversion " +
                "${call?.ending?.described() ?: "was not called"}; $line",
        )
        assertEquals(
            if (copyIsMade && registered) listOf(copyName) else emptyList(),
            beforeTheAbort.rows.map { it.name },
            "What the gallery lists under the name of the copy before the abort, the copy having been made " +
                "$copyIsMade and registered $registered; $line",
        )
        assertTrue(
            afterTheAbort.files.isEmpty(),
            "A normal abort() left ${afterTheAbort.files} behind in the folder; $line",
        )
        assertEquals(
            emptyList<GalleryRow>(),
            afterTheAbort.rows,
            "A normal abort() left ${afterTheAbort.rows.map { it.name }} behind in the gallery; $line",
        )
    }

    /**
     * How the conversion ended, in the words of a failure that found it other than as cancelled. A conversion
     * that was never called is said so, apart from one that returned a copy, and one that ended with another
     * exception is told as that exception. Of one that returned a copy while the transfer was cancelled
     * afterwards it says when the request of the watcher came next to the time recorded once the conversion had
     * returned. That time is read only after the call has returned, and no thread notes when the conversion
     * last looked at the cancellation, so the difference is measured to the time recorded and to nothing
     * earlier. A request strictly after it came after the return as well: a cancellation too late for the
     * attempt to say anything about the decoder. A request at the very same time is only said to be there: one
     * reading of the clock does not tell which came first. A request before it came before the time was taken,
     * which is so whether the conversion had returned by then or was still running and took no notice: it is
     * not called late or in time, and is worth a look at the conversion.
     */
    private fun Attempt.howTheConversionEnded(): String {
        val made = call ?: return "was not called"
        made.ending.exceptionOrNull()?.let { return "ended as $it" }
        val request = cancellation ?: return "ended as a success, no request of the watcher being recorded"
        val gap = request.startedAt - made.overAt
        return when {
            gap > 0L ->
                "ended as a success, the request coming ${millis(gap)} ms after the time recorded once the " +
                    "conversion had returned: too late for this attempt to say anything about the decoder"
            gap == 0L ->
                "ended as a success, the request coming at the very time recorded once the conversion had " +
                    "returned, which does not tell which came first"
            else ->
                "ended as a success, the request coming ${millis(-gap)} ms before the time recorded once the " +
                    "conversion had returned, which does not tell whether the conversion was still running " +
                    "when the request came"
        }
    }

    /** How the cancellation of the transfer stood to the reading of the photo by its decoder. */
    private enum class HowTheTransferEnded {
        /** While the decoder was reading the data of the tiles of the photo. */
        WHILE_READING,

        /** Only once the decoder had read the photo to its end, or once the copy was registered. */
        CANCELLED_LATE,

        /** prepare() completed before cancellation reached the transfer. */
        CANCELLED_AFTER_PREPARE,

        /** The transfer was not cancelled. */
        NOT_CANCELLED;

        companion object {
            /**
             * How the attempt ended, by where the cancellation reached to. A cancellation that came too
             * late to reach the transfer left it as good as not cancelled; whether the decoder was asked is
             * judged all the same.
             */
            fun of(one: Attempt, photo: PaddedGrid): HowTheTransferEnded {
                if (one.endingOfTheTransfer !is CancellationException) return NOT_CANCELLED
                val decision = one.reading.decision ?: return CANCELLED_LATE
                return if (decision.position < photo.endOfTheFile) WHILE_READING else CANCELLED_LATE
            }
        }
    }

    /**
     * Decodes the photo to its end with a hook that notes nothing but the time of each question, and tells the
     * shortest time between two of them, in nanoseconds. Nothing is registered in the gallery.
     */
    private suspend fun shortestIntervalBetweenQuestions(photo: PaddedGrid): Long {
        val folder = newFolder()
        val source = photo.bytes.writeTo(File(folder, "timing.HIF"))
        val askedAt = mutableListOf<Long>()
        convertAndroidHeifToJpeg(source, File(folder, "timing.jpg")) { askedAt += System.nanoTime() }
        check(askedAt.size == photo.tileCount + 2) {
            "The decoder asked ${askedAt.size} times, not ${photo.tileCount + 2}"
        }
        return askedAt.zipWithNext().minOf { (before, after) -> after - before }
    }

    /** Whether every tile of the photo is in the copy, as the red frame it is made of. */
    private fun assertEveryTileIsRed(image: Bitmap, photo: PaddedGrid) {
        for (tile in 1..photo.tileCount) {
            val (x, y) = photo.middleOfTile(tile)
            assertTrue(isRed(image.getPixel(x, y)), "Tile $tile of ${photo.tileCount} is not in the copy")
        }
    }

    /** How a call of the conversion function ended, for failures: the failure, or that it returned as a success. */
    private fun Result<Unit>.described(): String = exceptionOrNull()?.toString() ?: "a success"

    /**
     * Whether the gallery still has a row under the address it gave. A question it does not answer is `false`,
     * which fails the assertion that asked for the row to still be there; the cleaning up at the end of a test
     * does not decide anything by this.
     */
    private fun galleryStillHas(uri: Uri): Boolean =
        gallery.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.moveToNext() } == true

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

    private suspend fun assertQuadrantCorners(
        fixture: ByteArray,
        fileName: String,
        expectedWidth: Int,
        expectedHeight: Int,
        topLeft: QuadrantColor,
        topRight: QuadrantColor,
        bottomLeft: QuadrantColor,
        bottomRight: QuadrantColor,
        checkPixelDimensions: Boolean = false,
    ) {
        val folder = newFolder()
        val source = fixture.writeTo(File(folder, "$fileName.HIF"))
        val target = File(folder, "$fileName.jpg")

        convertAndroidHeifToJpeg(source, target)

        assertEquals("image/jpeg", typeOf(target), "The copy is a JPEG, whatever the camera's file was named")
        val image = BitmapFactory.decodeFile(target.path)
        assertEquals(expectedWidth, image.width, "$fileName width")
        assertEquals(expectedHeight, image.height, "$fileName height")
        val copy = ExifInterface(target.path)
        assertEquals(
            ExifInterface.ORIENTATION_NORMAL.toString(),
            copy.getAttribute(ExifInterface.TAG_ORIENTATION),
            "Applying the rotation to the pixels must not leave one for the viewer",
        )
        if (checkPixelDimensions) {
            assertEquals(expectedWidth, copy.getAttributeInt(ExifInterface.TAG_PIXEL_X_DIMENSION, 0))
            assertEquals(expectedHeight, copy.getAttributeInt(ExifInterface.TAG_PIXEL_Y_DIMENSION, 0))
        }

        val inset = 8
        val corners = listOf(
            Triple("top-left", inset to inset, topLeft),
            Triple("top-right", (expectedWidth - 1 - inset) to inset, topRight),
            Triple("bottom-left", inset to (expectedHeight - 1 - inset), bottomLeft),
            Triple("bottom-right", (expectedWidth - 1 - inset) to (expectedHeight - 1 - inset), bottomRight),
        )
        val sampled = corners.joinToString(", ") { (label, coords, _) ->
            val px = image.getPixel(coords.first, coords.second)
            "$label@(${coords.first},${coords.second})=rgb(${Color.red(px)},${Color.green(px)},${Color.blue(px)})"
        }
        Log.i(TAG, "$fileName: $sampled")
        for ((label, coords, expected) in corners) {
            val pixel = image.getPixel(coords.first, coords.second)
            val r = Color.red(pixel)
            val g = Color.green(pixel)
            val b = Color.blue(pixel)
            assertTrue(
                expected.matches(r, g, b),
                "$fileName $label at (${coords.first},${coords.second}): expected $expected, actual rgb($r,$g,$b)",
            )
        }
    }

    private enum class QuadrantColor(val wantRed: Boolean, val wantGreen: Boolean, val wantBlue: Boolean) {
        RED(true, false, false),
        GREEN(false, true, false),
        BLUE(false, false, true),
        WHITE(true, true, true);

        fun matches(r: Int, g: Int, b: Int): Boolean =
            (if (wantRed) r > QUADRANT_HIGH else r < QUADRANT_LOW) &&
                (if (wantGreen) g > QUADRANT_HIGH else g < QUADRANT_LOW) &&
                (if (wantBlue) b > QUADRANT_HIGH else b < QUADRANT_LOW)
    }

    private companion object {
        const val TAG = "HeifConverterTest"
        const val QUADRANT_HIGH = 220
        const val QUADRANT_LOW = 35

        /** The photo with gaps: a grid of so many tiles across and so many down. */
        const val TILES_ACROSS = 8
        const val TILES_DOWN = 8

        /** How many bytes of nothing lie between the data of two tiles of the photo with gaps. */
        const val GAP = 64 * 1024

        /**
         * How many transfers are cancelled while the decoder is reading the photo, until one of them can be
         * judged. The watcher has to find the photo first, and under load, as right after the test app is
         * installed, it may come too late; most attempts can be judged once the device is quiet.
         */
        const val ATTEMPTS = 10

        /** The gap between the data of two tiles of a photo fed to the watcher as looks of the test's own making. */
        const val GAP_OF_A_SMALL_PHOTO = 1024
    }
}

/**
 * Watches where in the photo the decoder reads from, and cancels the transfer as its [policy] says. What it
 * comes to know of the reading it writes down in [TheReadingOfThePhoto].
 *
 * The kernel lists every file this process has open in `/proc/self/fd`, each entry leading to the file, and
 * says of each in `/proc/self/fdinfo` how far the reading has come. The photo is [kept]: named by the
 * transfer once it is written, as the destination keeps it. The destination has it open for writing until
 * the conversion begins, and it is read once more, for its EXIF data, after the decode; a photo open for
 * reading is the decoder's.
 *
 * Once the photo is found, only it is looked at: a look through all the files open takes longer than a round
 * of the grid, and the entry of the one file found is read anew without being opened again for every look.
 * The photo is closed when the kernel says nothing of it any more, or when its entry tells of another file:
 * the number was given to a new opening. The descriptor can also be reused for EXIF on the same inode.
 * The JPEG already contains data by then. An EOF is attributed to the decode only if the temporary JPEG
 * still exists and is empty after the query.
 *
 * Each fdinfo query is timed from start to finish. [TheReadingOfThePhoto] uses those intervals to bound
 * the gap between kernel observations, including the first post-cancel query and the query that finds
 * the photo closed.
 */
private class WatcherOfTheReading(
    private val kept: AtomicReference<ThePhoto?>,
    private val jpeg: AtomicReference<File?>,
    photo: PaddedGrid,
    policy: Policy,
    private val gate: CountDownLatch?,
    private val onEndObserved: (() -> Unit)?,
    cancel: () -> Unit,
) : AutoCloseable {
    private val watching = AtomicBoolean(true)
    private var closed = false
    private val reading = TheReadingOfThePhoto(photo, policy, ::jpegStillEmpty, cancel)
    private var trouble: String? = null

    private val thread = Thread(::watch, "watcher-of-the-reading").apply {
        isDaemon = true
        start()
    }

    /** What was seen; whole only once the watcher is closed. */
    fun watching(): Watching = reading.watching(trouble)

    override fun close() {
        if (closed) return
        closed = true
        watching.set(false)
        gate?.countDown()
        thread.join(5_000)
        check(!thread.isAlive) { "The watcher did not come to an end" }
    }

    private fun watch() {
        try {
            gate?.await()
            while (watching.get()) {
                val the = kept.get()
                if (the == null) {
                    LockSupport.parkNanos(BETWEEN_TWO_LOOKS)
                    continue
                }
                val open = thePhotoOpenForReading(the.name, the.inode)
                if (open == null) {
                    LockSupport.parkNanos(BETWEEN_TWO_LOOKS)
                    continue
                }
                // The photo is found: its entry alone is read from here, as often as the kernel can be asked.
                // The entry is opened before the first look, so that the look after the cancellation is not
                // held up by it.
                try {
                    TheKernelsAccountOfTheFileOpenAs(open.descriptor).use { account ->
                        while (watching.get()) {
                            val look = measureLook {
                                account.says()?.takeIf { it.inode == the.inode }?.position
                            }
                            if (!reading.look(look)) return
                        }
                    }
                } catch (gone: ErrnoException) {
                    // Closed in the moment between the finding of the photo and the opening of its entry.
                    if (gone.errno != OsConstants.ENOENT) throw gone
                    reading.look(measureLook { null })
                }
                return
            }
        } catch (failure: Throwable) {
            trouble = failure.toString()
        }
    }

    private fun jpegStillEmpty(): Boolean {
        val target = jpeg.get() ?: return false
        return try {
            (Os.stat(target.path).st_size == 0L).also { if (it) onEndObserved?.invoke() }
        } catch (gone: ErrnoException) {
            if (gone.errno != OsConstants.ENOENT) throw gone
            false
        }
    }

    private companion object {
        /** How long the watcher waits between two looks through all the files open, while the photo is not found. */
        const val BETWEEN_TWO_LOOKS = 50_000L
    }
}

/** A file open, as the kernel lists it: under which number, how far the reading has come, and which file it is. */
private class Open(val descriptor: String, val position: Long, val inode: Long)

/** The photo as the destination keeps it: under which name in its folder, and which file it is. */
private class ThePhoto(val name: String, val inode: Long)

/** What the kernel says of a file open: how far the reading has come, with which access mode, and which file it is. */
private class Said(val position: Long, val accessMode: Int, val inode: Long)

/** How a file is open for reading, for writing, or for both: the two lowest bits of the flags the kernel names. */
private const val ACCESS_MODE = 3

/** The access mode of a file open for reading only, `O_RDONLY` that is. */
private const val O_RDONLY_ACCESS = 0

/**
 * The photo open for reading, as the kernel lists it: an entry of `/proc/self/fd` leading to a file of this
 * [name] which is the file of this [inode], and open for reading only; `null` when there is none.
 */
private fun thePhotoOpenForReading(name: String, inode: Long): Open? {
    var found: Open? = null
    for (descriptor in File("/proc/self/fd").list().orEmpty()) {
        val leadsTo = try {
            Os.readlink("/proc/self/fd/$descriptor")
        } catch (gone: ErrnoException) {
            // A file closed in the meantime has no entry left to follow: that is a race, not the photo still open.
            if (gone.errno == OsConstants.ENOENT) continue
            throw gone
        }
        if (!leadsTo.endsWith("/$name")) continue
        // A file closed in the meantime has no entry left to read: that is a race, not the photo still open.
        val said = try {
            TheKernelsAccountOfTheFileOpenAs(descriptor).use { it.says() }
        } catch (gone: ErrnoException) {
            if (gone.errno == OsConstants.ENOENT) continue
            throw gone
        } ?: continue
        if (said.inode == inode && said.accessMode == O_RDONLY_ACCESS) {
            found = Open(descriptor, said.position, said.inode)
        }
    }
    return found
}

/**
 * The kernel's account of the file open as this descriptor number, as `/proc/self/fdinfo` gives it. The
 * entry is read from its beginning by every [says]: the kernel then tells how far the reading has come at
 * that moment, and tells nothing — the file is closed by then — with `ENOENT`.
 */
private class TheKernelsAccountOfTheFileOpenAs(descriptor: String) : AutoCloseable {
    private val entry = Os.open("/proc/self/fdinfo/$descriptor", OsConstants.O_RDONLY, 0)
    private val text = ByteArray(2048)

    /** What the kernel says now; `null` when it says nothing because the file is closed. */
    fun says(): Said? = readTheEntry(entry, text)

    override fun close() = Os.close(entry)
}

/** The kernel's account of a file open as read from the beginning of its [entry]; `null` when the file is closed. */
private fun readTheEntry(entry: FileDescriptor, text: ByteArray): Said? {
    val count = try {
        Os.pread(entry, text, 0, text.size, 0)
    } catch (gone: ErrnoException) {
        if (gone.errno == OsConstants.ENOENT) return null
        throw gone
    }
    return saidOf(String(text, 0, count, Charsets.ISO_8859_1))
}

/** What the kernel says, read off its [account]: how far the reading has come, the flags, and which file it is. */
private fun saidOf(account: String): Said {
    var position = -1L
    var flags = -1
    var inode = -1L
    var line = account
    while (true) {
        val end = line.indexOf('\n')
        val said = if (end < 0) line else line.substring(0, end)
        when {
            said.startsWith("pos:") -> position = said.substringAfter("pos:").trim().toLong()
            said.startsWith("flags:") -> flags = said.substringAfter("flags:").trim().toInt(8)
            said.startsWith("ino:") -> inode = said.substringAfter("ino:").trim().toLong()
        }
        if (end < 0) break
        line = line.substring(end + 1)
    }
    return Said(position, flags and ACCESS_MODE, inode)
}
