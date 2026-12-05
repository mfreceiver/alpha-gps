package com.sasch.cameragps.sharednew.remote.wifi

import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import java.io.File
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [convertAndroidHeifToJpeg] with the device's HEIF decoder. */
class AndroidHeifConverterDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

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
}
