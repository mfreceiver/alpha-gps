package com.sasch.cameragps.sharednew.remote.wifi

import android.graphics.Bitmap
import kotlinx.coroutines.CancellationException
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidHeifExifOutputTest {
    @Test
    fun onlyExifOutputIoIsStorageAndCancellationIsPreserved() {
        val target = File.createTempFile("exif-output-", ".jpg")
        try {
            val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
            target.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            bitmap.recycle()
            val source = File("source.hif")
            val outputFailure = IOException("save")
            val storage = assertFailsWith<JpegStorageException> {
                copyPhotoExif(source, target, 2, 2, readExif = { byteArrayOf() }, saveExif = { throw outputFailure })
            }
            assertSame(outputFailure, storage.cause)
            val sourceFailure = IOException("source")
            assertSame(sourceFailure, assertFailsWith<IOException> {
                copyPhotoExif(source, target, 2, 2, readExif = { throw sourceFailure })
            })
            val cancellation = CancellationException("cancel")
            assertSame(cancellation, assertFailsWith<CancellationException> {
                copyPhotoExif(source, target, 2, 2, readExif = { byteArrayOf() }, saveExif = { throw cancellation })
            })
        } finally {
            target.delete()
        }
    }
}
