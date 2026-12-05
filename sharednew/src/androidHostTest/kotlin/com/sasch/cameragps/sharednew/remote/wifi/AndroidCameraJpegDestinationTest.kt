package com.sasch.cameragps.sharednew.remote.wifi

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AndroidCameraJpegDestinationTest {
    private val info = SonyImageInfo(4, "DSC.HIF", "image/heif", "20260924T100000")

    private class Destination : CameraImageDestination {
        val bytes = mutableListOf<Byte>()
        var committed = false
        var aborted = false
        override suspend fun write(bytes: ByteArray) { this.bytes += bytes.toList() }
        override suspend fun commit() { committed = true }
        override suspend fun abort() { aborted = true }
    }

    @Test
    fun newProcessReclaimsOnlyOrphanedConversionFilesAndKeepsActiveDestinations() = runTest {
        val cache = Files.createTempDirectory("conversion-cache-test").toFile()
        try {
            val oldDirectory = CameraConversionCache().directory(cache)
            val oldSource = File.createTempFile("alpha-heif-", ".hif", oldDirectory)
            val oldJpeg = File.createTempFile("alpha-jpeg-", ".jpg", oldDirectory)
            val legacyTemp = File.createTempFile("alpha-heif-", ".hif", cache)
            val otherCacheFile = File(cache, "alpha-heif-preview.hif").apply { writeText("keep") }
            val unrelated = File(oldDirectory, "unrelated.jpg").apply { writeText("keep") }

            val current = CameraConversionCache()
            val directory = current.directory(cache)
            assertEquals(oldDirectory, directory)
            assertTrue(listOf(oldSource, oldJpeg, legacyTemp).none { it.exists() })
            assertTrue(listOf(otherCacheFile, unrelated).all { it.exists() })

            val converted = Destination()
            val destination = AndroidCameraJpegDestination.create(directory, info,
                CameraImageStore { converted }) { source, target -> target.writeBytes(source.readBytes()) }
            try {
                destination.write(byteArrayOf(1, 2, 3, 4))
                assertEquals(directory, current.directory(cache))
                destination.prepare()
                destination.commit()
                assertContentEquals(byteArrayOf(1, 2, 3, 4), converted.bytes.toByteArray())
                assertEquals(listOf(unrelated), directory.listFiles()!!.toList())
            } finally { destination.abort() }
        } finally { cache.deleteRecursively() }
    }

    @Test
    fun publishesOnlyConvertedBytesWithJpegMetadataAndRemovesTemporaryFiles() = runTest {
        // A copy goes into storage under the original name with only its last extension replaced.
        // The name is observed through the real conversion destination, from the metadata it hands
        // to storage when it asks for the copy's entry.
        val names = listOf(
            "DSC.HIF" to "DSC.jpg",
            "DSC0123.ALBUM.HIF" to "DSC0123.ALBUM.jpg",
        )
        for ((originalName, copyName) in names) {
            val directory = Files.createTempDirectory("jpeg-test").toFile()
            try {
                val original = byteArrayOf(1, 2, 3, 4)
                val jpeg = ByteArray(150_000) { (it % 251).toByte() }
                val output = Destination()
                var savedInfo: SonyImageInfo? = null
                val source = info.copy(filename = originalName)
                val destination = AndroidCameraJpegDestination.create(directory, source,
                    CameraImageStore { savedInfo = it; output }) { sourceFile, targetFile ->
                        assertContentEquals(original, sourceFile.readBytes(), "$originalName: the original is converted")
                        targetFile.writeBytes(jpeg)
                    }
                destination.write(original)
                assertEquals(null, savedInfo, "$originalName: nothing is registered before the copy exists")
                destination.prepare()
                assertEquals(
                    source.copy(size = jpeg.size.toLong(), filename = copyName, mimeType = "image/jpeg"),
                    savedInfo,
                    "$originalName: the copy is registered with a .jpg extension and nothing else changed",
                )
                assertContentEquals(jpeg, output.bytes.toByteArray())
                assertTrue(directory.listFiles()!!.isEmpty(), "$originalName: no temporary file is left behind")
                assertFalse(output.committed)
                destination.commit()
                assertTrue(output.committed)
            } finally { directory.deleteRecursively() }
        }
    }

    @Test
    fun failedConversionCreatesNoGalleryEntryAndAbortRemovesBothTemporaryFiles() = runTest {
        val directory = Files.createTempDirectory("jpeg-test").toFile()
        try {
            val destination = AndroidCameraJpegDestination.create(directory, info,
                CameraImageStore { error("Must not publish") }) { _, target ->
                target.writeBytes(byteArrayOf(1))
                error("Unsupported HEIF")
            }
            destination.write(byteArrayOf(1, 2, 3, 4))
            assertFailsWith<IllegalStateException> { destination.prepare() }
            destination.abort()
            assertTrue(directory.listFiles()!!.isEmpty())
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun cancellationDuringConversionCleansUpWithoutPublishing() = runTest {
        val directory = Files.createTempDirectory("jpeg-test").toFile()
        try {
            val converting = CompletableDeferred<Unit>()
            val destination = AndroidCameraJpegDestination.create(directory, info,
                CameraImageStore { error("Must not publish") }) { _, _ ->
                converting.complete(Unit)
                awaitCancellation()
            }
            val job = launch {
                try {
                    destination.write(byteArrayOf(1, 2, 3, 4))
                    destination.prepare()
                    destination.commit()
                } finally { destination.abort() }
            }
            converting.await()
            job.cancel()
            job.join()
            assertTrue(directory.listFiles()!!.isEmpty())
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun cancellationWhileCreatingGalleryEntryStillAbortsTheOwnedDestination() = runTest {
        val directory = Files.createTempDirectory("jpeg-test").toFile()
        try {
            val creating = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            val output = Destination()
            val destination = AndroidCameraJpegDestination.create(directory, info,
                CameraImageStore {
                    creating.complete(Unit)
                    resume.await()
                    output
                }) { _, target -> target.writeBytes(byteArrayOf(1)) }
            val job = launch {
                try {
                    destination.prepare()
                    destination.commit()
                } finally { destination.abort() }
            }
            creating.await()
            job.cancel()
            resume.complete(Unit)
            job.join()
            assertTrue(output.aborted)
            assertFalse(output.committed)
            assertTrue(directory.listFiles()!!.isEmpty())
        } finally { directory.deleteRecursively() }
    }
}
