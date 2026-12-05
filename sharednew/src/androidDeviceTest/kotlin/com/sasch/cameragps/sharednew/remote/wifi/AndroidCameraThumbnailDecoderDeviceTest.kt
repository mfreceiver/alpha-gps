package com.sasch.cameragps.sharednew.remote.wifi

import android.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import org.junit.Test
import java.io.IOException
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** [decodeAndroidCameraThumbnail] and [decodeAndroidCameraPreview] with the device's HEIF decoder. */
class AndroidCameraThumbnailDecoderDeviceTest {
    @Test
    fun thumbnailAndPreviewOfTheSamePhotoAreBothDrawable() {
        val photo = HeifTestFixtures.preview.copyOf()

        val thumbnail = decodeAndroidCameraThumbnail(photo).asAndroidBitmap()
        val preview = decodeAndroidCameraPreview(photo).asAndroidBitmap()

        assertEquals(640, thumbnail.width, "A thumbnail stays within the decoder's 640 px limit")
        assertEquals(320, thumbnail.height)
        assertEquals(2048, preview.width, "A preview stays within the decoder's 2048 px limit")
        assertEquals(1024, preview.height)
        assertTrue(isRed(thumbnail.getPixel(320, 160)), "The thumbnail shows the photo")
        assertTrue(isRed(preview.getPixel(1024, 512)), "The preview shows the photo")
        assertContentEquals(HeifTestFixtures.preview, photo, "Decoding must not alter the bytes it was given")
    }

    @Test
    fun aPhotoWithoutASeparatePreviewStillYieldsAThumbnailAndAPreview() {
        val photo = HeifTestFixtures.original

        val thumbnail = decodeAndroidCameraThumbnail(photo).asAndroidBitmap()
        val preview = decodeAndroidCameraPreview(photo).asAndroidBitmap()

        assertEquals(128, thumbnail.width)
        assertEquals(64, thumbnail.height)
        assertEquals(128, preview.width)
        assertEquals(64, preview.height)
        assertTrue(isRed(preview.getPixel(64, 32)), "The preview shows the photo")
    }

    @Test
    fun bytesThatAreNotAPhotoAreRejectedInsteadOfShownAsAPicture() {
        val bytes = byteArrayOf(1, 2, 3, 4)

        assertFailsWith<IOException> { decodeAndroidCameraThumbnail(bytes) }
        assertFailsWith<IOException> { decodeAndroidCameraPreview(bytes) }
    }

    /** The fixture photos are a plain red frame. */
    private fun isRed(pixel: Int): Boolean =
        Color.red(pixel) > 240 && Color.green(pixel) < 15 && Color.blue(pixel) < 15
}
