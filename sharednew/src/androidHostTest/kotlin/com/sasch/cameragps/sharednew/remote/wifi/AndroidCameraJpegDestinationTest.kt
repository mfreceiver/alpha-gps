package com.sasch.cameragps.sharednew.remote.wifi

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AndroidCameraJpegDestinationTest : WifiLoggingTest() {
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

    @Test
    fun cancellationOverlappingWriteIoExceptionPropagatesCancellationAndCleansTempFiles() = runTest {
        for (failClose in listOf(false, true)) {
            val directory = Files.createTempDirectory("jpeg-write-cancel-io").toFile()
            try {
                val enteredWrite = CompletableDeferred<Unit>()
                val releaseWrite = CountDownLatch(1)
                val blockingStream = object : OutputStream() {
                    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        enteredWrite.complete(Unit)
                        assertTrue(releaseWrite.await(5, TimeUnit.SECONDS))
                        throw IOException("simulated write IOException after cancel")
                    }

                    override fun close() {
                        if (failClose) throw IOException("simulated close IOException")
                    }
                }
                val destination = AndroidCameraJpegDestination.create(
                    directory = directory,
                    info = info,
                    store = CameraImageStore { error("Must not create gallery entry") },
                    openStream = { blockingStream },
                ) { _, _ -> error("Must not convert") }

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
                    "failClose=$failClose: write() must propagate CancellationException when cancelled before IOException",
                )
                assertTrue(directory.listFiles()!!.isEmpty(), "failClose=$failClose: temp source file must be removed")
            } finally {
                directory.deleteRecursively()
            }
        }
    }

    @Test
    fun cancellationOverlappingPrepareConvertIoExceptionPropagatesCancellationAndCleansUp() = runTest {
        val directory = Files.createTempDirectory("jpeg-prepare-convert-cancel-io").toFile()
        try {
            val enteredConvert = CompletableDeferred<Unit>()
            val releaseConvert = CompletableDeferred<Unit>()
            var storeCreateCalls = 0
            val destination = AndroidCameraJpegDestination.create(
                directory = directory,
                info = info,
                store = CameraImageStore { storeCreateCalls++; Destination() },
            ) { _, target ->
                target.writeBytes(byteArrayOf(9, 8, 7))
                withContext(NonCancellable) {
                    enteredConvert.complete(Unit)
                    releaseConvert.await()
                    throw IOException("simulated convert IOException after cancel")
                }
            }
            destination.write(byteArrayOf(1, 2, 3, 4))

            var caught: Throwable? = null
            val job = launch {
                try {
                    destination.prepare()
                    destination.commit()
                } catch (failure: Throwable) {
                    caught = failure
                    throw failure
                } finally {
                    destination.abort()
                }
            }
            enteredConvert.await()
            job.cancel()
            releaseConvert.complete(Unit)
            job.join()

            assertIs<CancellationException>(
                caught,
                "prepare() must propagate CancellationException when convert throws IOException after cancel",
            )
            assertEquals(0, storeCreateCalls)
            assertTrue(directory.listFiles()!!.isEmpty(), "source and jpeg temp files must both be removed")
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun cancellationOverlappingPrepareOutputWriteIoExceptionPropagatesCancellationAndAbortsPending() = runTest {
        val directory = Files.createTempDirectory("jpeg-prepare-output-cancel-io").toFile()
        try {
            val enteredOutputWrite = CompletableDeferred<Unit>()
            val releaseOutputWrite = CompletableDeferred<Unit>()
            var committed = false
            var aborted = false
            val pending = object : CameraImageDestination {
                override suspend fun write(bytes: ByteArray) {
                    withContext(NonCancellable) {
                        enteredOutputWrite.complete(Unit)
                        releaseOutputWrite.await()
                        throw IOException("simulated gallery write IOException after cancel")
                    }
                }

                override suspend fun commit() {
                    committed = true
                }

                override suspend fun abort() {
                    aborted = true
                }
            }
            val destination = AndroidCameraJpegDestination.create(
                directory = directory,
                info = info,
                store = CameraImageStore { pending },
            ) { _, target -> target.writeBytes(byteArrayOf(1, 2, 3, 4)) }
            destination.write(byteArrayOf(5, 6, 7, 8))

            var caught: Throwable? = null
            val job = launch {
                try {
                    destination.prepare()
                    destination.commit()
                } catch (failure: Throwable) {
                    caught = failure
                    throw failure
                } finally {
                    destination.abort()
                }
            }
            enteredOutputWrite.await()
            job.cancel()
            releaseOutputWrite.complete(Unit)
            job.join()

            assertIs<CancellationException>(
                caught,
                "prepare() must propagate CancellationException when destination.write throws IOException after cancel",
            )
            assertTrue(aborted, "pending gallery row must be aborted")
            assertFalse(committed, "pending gallery row must not be committed")
            assertTrue(directory.listFiles()!!.isEmpty(), "all temporary files must be removed")
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun pureIoFailureDuringWriteOrPrepareSurfacesIoExceptionAndCleansUp() = runTest {
        // 1. Pure IOException in write()
        run {
            val directory = Files.createTempDirectory("jpeg-write-pure-io").toFile()
            try {
                val failingStream = object : OutputStream() {
                    override fun write(b: Int) = throw IOException("ENOSPC on temp write")
                    override fun write(b: ByteArray, off: Int, len: Int) = throw IOException("ENOSPC on temp write")
                }
                val destination = AndroidCameraJpegDestination.create(
                    directory = directory,
                    info = info,
                    store = CameraImageStore { error("Must not create gallery entry") },
                    openStream = { failingStream },
                ) { _, _ -> error("Must not convert") }
                try {
                    assertFailsWith<IOException> { destination.write(byteArrayOf(1, 2, 3, 4)) }
                } finally {
                    destination.abort()
                }
                assertTrue(directory.listFiles()!!.isEmpty())
            } finally {
                directory.deleteRecursively()
            }
        }
        // 2. Pure IOException in convert() during prepare()
        run {
            val directory = Files.createTempDirectory("jpeg-convert-pure-io").toFile()
            try {
                val destination = AndroidCameraJpegDestination.create(
                    directory = directory,
                    info = info,
                    store = CameraImageStore { error("Must not create gallery entry") },
                ) { _, target ->
                    target.writeBytes(byteArrayOf(1))
                    throw IOException("ENOSPC on convert output")
                }
                try {
                    destination.write(byteArrayOf(1, 2, 3, 4))
                    assertFailsWith<IOException> { destination.prepare() }
                } finally {
                    destination.abort()
                }
                assertTrue(directory.listFiles()!!.isEmpty())
            } finally {
                directory.deleteRecursively()
            }
        }
        // 3. Pure IOException in destination.write() during prepare()
        run {
            val directory = Files.createTempDirectory("jpeg-output-pure-io").toFile()
            try {
                var aborted = false
                var committed = false
                val failingPending = object : CameraImageDestination {
                    override suspend fun write(bytes: ByteArray) = throw IOException("ENOSPC on gallery write")
                    override suspend fun commit() { committed = true }
                    override suspend fun abort() { aborted = true }
                }
                val destination = AndroidCameraJpegDestination.create(
                    directory = directory,
                    info = info,
                    store = CameraImageStore { failingPending },
                ) { _, target -> target.writeBytes(byteArrayOf(1, 2, 3, 4)) }
                try {
                    destination.write(byteArrayOf(1, 2, 3, 4))
                    assertFailsWith<IOException> { destination.prepare() }
                } finally {
                    destination.abort()
                }
                assertTrue(aborted)
                assertFalse(committed)
                assertTrue(directory.listFiles()!!.isEmpty())
            } finally {
                directory.deleteRecursively()
            }
        }
    }

    @Test
    fun transferWithRealJpegDestinationClassifiesCancelIoOverlapAsCancellationAndPureIoAsConversionFailed() = runBlocking {
        val directory = Files.createTempDirectory("jpeg-transfer-e2e").toFile()
        try {
            fun number(value: Long, size: Int) = ByteArray(size) { (value ushr (8 * it)).toByte() }
            fun ptpString(value: String) = byteArrayOf((value.length + 1).toByte()) +
                value.fold(byteArrayOf()) { bytes, char -> bytes + number(char.code.toLong(), 2) } + byteArrayOf(0, 0)
            val payload = byteArrayOf(1, 2, 3, 4)
            val heifInfo = number(1, 4) + number(0xb110, 2) + number(0, 2) + number(payload.size.toLong(), 4) +
                ByteArray(40) + ptpString("DSC.HIF") + byteArrayOf(0, 0, 0)
            val ready = SonyPtpInitializationResult.Ready(
                "4.00", 310,
                SonyExtendedDeviceInfo(300, setOf(0xd295), emptySet()),
                PtpDeviceInfo(setOf(0x1004, 0x1007, 0x1008, 0x9211, 0x9212, 0x9209)), null,
            )
            val transport = object : PtpIpCommandTransport {
                val replies = Channel<PtpIpPacket>(Channel.UNLIMITED)
                override suspend fun receive() = replies.receive()
                override suspend fun send(packet: PtpIpPacket) {
                    if (packet.type != 6) return
                    fun read(offset: Int, size: Int) = (0 until size).fold(0L) { n, i ->
                        n or ((packet.body[offset + i].toLong() and 255) shl (8 * i))
                    }
                    val id = read(6, 4).toInt()
                    val code = read(4, 2).toInt()
                    val data = when (code) {
                        0x9209 -> number(1, 8) + number(0xd295, 2) + number(4, 2) + byteArrayOf(0, 1) +
                            number(0, 2) + number(1, 2) + byteArrayOf(0)
                        0x1004 -> number(1, 4) + number(0x10001, 4)
                        0x1007 -> number(1, 4) + number(1, 4)
                        0x1008 -> heifInfo
                        0x9211 -> payload
                        else -> null
                    }
                    if (data != null) {
                        replies.send(PtpIpOperations.startData(id, data.size))
                        replies.send(PtpIpOperations.endData(id, data))
                    }
                    replies.send(PtpIpPacket(7, number(0x2001, 2) + number(id.toLong(), 4)))
                }
            }
            val queue = PtpIpCommandQueue(transport, this)
            var nextGalleryFactory: () -> CameraImageDestination = { Destination() }
            var failEncodingWrite = false
            val store = object : CameraImageStore {
                override val canConvertHeif = true
                override suspend fun create(info: SonyImageInfo): CameraImageDestination = nextGalleryFactory()
                override suspend fun createJpeg(info: SonyImageInfo): CameraImageDestination =
                    AndroidCameraJpegDestination.create(directory, info, this) { source, target ->
                        if (failEncodingWrite) {
                            writeEncodedJpeg({ object : OutputStream() {
                                override fun write(b: Int) { throw IOException("storage full") }
                            } }) { stream ->
                                try { stream.write(1); true } catch (_: IOException) { false }
                            }
                        } else target.writeBytes(source.readBytes())
                    }
            }
            val transfer = SonyImageTransfer(queue, ready, store = store)
            val dates = transfer.openCatalog()
            transfer.dayPhotos(dates.single().key)

            // A: Cancel overlapping real IOException during prepare() gallery write -> CancellationException
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var cancelledPendingAborted = false
            var cancelledPendingCommitted = false
            nextGalleryFactory = {
                object : CameraImageDestination {
                    override suspend fun write(bytes: ByteArray) {
                        withContext(NonCancellable) {
                            entered.complete(Unit)
                            release.await()
                            throw IOException("ENOSPC during cancelled conversion write")
                        }
                    }

                    override suspend fun commit() { cancelledPendingCommitted = true }
                    override suspend fun abort() { cancelledPendingAborted = true }
                }
            }
            var returned: WifiImageTransferState? = null
            var thrown: Throwable? = null
            val job = launch {
                try {
                    returned = transfer.download(1L, WifiPhotoDownloadFormat.Jpeg) {}
                } catch (failure: Throwable) {
                    thrown = failure
                    throw failure
                }
            }
            entered.await()
            job.cancel()
            release.complete(Unit)
            job.join()
            assertNull(returned, "must propagate cancellation rather than returning $returned")
            assertIs<CancellationException>(thrown)
            assertTrue(cancelledPendingAborted)
            assertFalse(cancelledPendingCommitted)
            assertTrue(directory.listFiles()!!.isEmpty())

            // B: Pure real IOException during prepare() gallery write (no cancel) -> ConversionFailed, then retry succeeds
            var failedPendingAborted = false
            var failedPendingCommitted = false
            nextGalleryFactory = {
                object : CameraImageDestination {
                    override suspend fun write(bytes: ByteArray) = throw IOException("ENOSPC pure failure")
                    override suspend fun commit() { failedPendingCommitted = true }
                    override suspend fun abort() { failedPendingAborted = true }
                }
            }
            val failed = transfer.download(1L, WifiPhotoDownloadFormat.Jpeg) {}
            assertEquals(WifiImageTransferStatus.ConversionFailed, failed.status)
            assertEquals(null, failed.failureReason)
            assertTrue(failedPendingAborted)
            assertFalse(failedPendingCommitted)
            assertTrue(directory.listFiles()!!.isEmpty())

            // Bitmap.compress may report false after its output stream threw an I/O error.
            failEncodingWrite = true
            val encodingFailed = transfer.download(1L, WifiPhotoDownloadFormat.Jpeg) {}
            assertEquals(WifiImageTransferStatus.ConversionFailed, encodingFailed.status)
            assertEquals(WifiConversionFailureReason.Storage, encodingFailed.conversionFailureReason)
            assertNull(encodingFailed.failureReason)
            assertTrue(directory.listFiles()!!.isEmpty())
            failEncodingWrite = false

            val recoveredOutput = Destination()
            nextGalleryFactory = { recoveredOutput }
            val recovered = transfer.download(1L, WifiPhotoDownloadFormat.Jpeg) {}
            assertEquals(WifiImageTransferStatus.Saved, recovered.status)
            assertTrue(recoveredOutput.committed && !recoveredOutput.aborted)
            assertContentEquals(payload, recoveredOutput.bytes.toByteArray())
            assertTrue(directory.listFiles()!!.isEmpty())
            queue.close()
        } finally {
            directory.deleteRecursively()
        }
    }
}
