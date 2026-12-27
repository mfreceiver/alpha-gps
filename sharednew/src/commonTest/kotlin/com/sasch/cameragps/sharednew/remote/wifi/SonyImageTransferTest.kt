package com.sasch.cameragps.sharednew.remote.wifi

import com.diamondedge.logging.KmLogging
import com.diamondedge.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SonyImageTransferTest : WifiLoggingTest() {
    private fun number(value: Long, size: Int) = ByteArray(size) { (value ushr (8 * it)).toByte() }
    private fun string(value: String) = byteArrayOf((value.length + 1).toByte()) +
            value.fold(byteArrayOf()) { bytes, char ->
                bytes + number(
                    char.code.toLong(),
                    2
                )
            } + byteArrayOf(0, 0)

    private fun info(size: Long, name: String = "DSC01234.JPG", format: Int = 0x3801,
                     storage: Long = 1, parent: Long = 0): ByteArray =
        (number(storage, 4) + number(format.toLong(), 2) + number(0, 2) + number(size, 4) +
                ByteArray(40) + string(name) + byteArrayOf(0, 0, 0))
            .also { number(parent, 4).copyInto(it, 38) }

    private fun properties(prepared: Boolean): ByteArray = number(1, 8) + number(0xd295, 2) +
            number(4, 2) + byteArrayOf(0, 1) + number(0, 2) + number(
        if (prepared) 1 else 0,
        2
    ) + byteArrayOf(0)

    private fun ready() = SonyPtpInitializationResult.Ready(
        "4.00", 310,
        SonyExtendedDeviceInfo(300, setOf(0xd295), emptySet()),
        PtpDeviceInfo(setOf(0x1004, 0x1007, 0x1008, 0x9211, 0x9212, 0x9209)), null
    )

    private inner class Transport(val size: Int = 600_000) : PtpIpCommandTransport {
        val replies = Channel<PtpIpPacket>(Channel.UNLIMITED)
        val operations = mutableListOf<Pair<Int, List<Long>>>()
        var objectCount = 1
        var metadata = emptyMap<Long, ByteArray>()
        var readyAfterPolls = 0
        var polls = 0
        var shortChunk = false
        var oversizedChunk = false
        var rejected = false
        var readRejection: Int? = null
        /** Codes the transport never answers, so the command queue times them out (Uncertain). */
        var hangCodes: Set<Int> = emptySet()
        /** Codes whose send fails, as a broken socket/protocol would. */
        var failCodes: Set<Int> = emptySet()
        var imageRange: ((Long, Int) -> ByteArray)? = null
        override suspend fun receive() = replies.receive()
        override suspend fun send(packet: PtpIpPacket) {
            if (packet.type != 6) return
            fun read(offset: Int, size: Int) = (0 until size).fold(0L) { n, i ->
                n or ((packet.body[offset + i].toLong() and 255) shl (8 * i))
            }

            val id = read(6, 4).toInt()
            val code = read(4, 2).toInt()
            val params = (10 until packet.body.size step 4).map { read(it, 4) }
            operations += code to params
            if (code in failCodes) throw IllegalStateException("connection reset by peer")
            if (code in hangCodes) return
            val data = when (code) {
                0x9209 -> properties(polls++ >= readyAfterPolls)
                0x1004 -> number(1, 4) + number(0x10001, 4)
                0x1007 -> number(
                    objectCount.toLong(),
                    4
                ) + (1..objectCount).fold(byteArrayOf()) { bytes, id ->
                    bytes + number(
                        id.toLong(),
                        4
                    )
                }

                0x1008 -> metadata[params.first()] ?: info(size.toLong(), "DSC${params.first()}.JPG")
                0x101b, 0x9211 -> {
                    val count = params.last()
                        .toInt() - (if (shortChunk) 1 else 0) + (if (oversizedChunk) 1 else 0)
                    imageRange?.invoke(params[1], count)
                        ?: ByteArray(count) { ((params[1] + it) % 251).toByte() }
                }

                else -> null
            }
            val rejection = if (code == 0x101b || code == 0x9211) readRejection else null
            if (data != null && !rejected && rejection == null) {
                replies.send(PtpIpOperations.startData(id, data.size))
                replies.send(PtpIpOperations.endData(id, data))
            }
            replies.send(
                PtpIpPacket(
                    7, number((rejection ?: if (rejected) 0x2019 else 0x2001).toLong(), 2) + number(id.toLong(), 4) +
                            if (code == 0x101b) number(data!!.size.toLong(), 4) else byteArrayOf()
                )
            )
        }
    }

    private class Destination : CameraImageDestination {
        var received = 0
        var committed = false
        var aborted = false
        var abortAttempts = 0
        var abortFailure: Throwable? = null
        var checkCancellationInAbort = false
        var cancelWrite: CancellationException? = null
        var blockWrite = false
        var failWrite = false
        var failCommit = false
        var failPrepare = false
        var blockPrepare = false
        var prepared = false
        override suspend fun write(bytes: ByteArray) {
            cancelWrite?.let { throw it }
            if (blockWrite) awaitCancellation()
            check(!failWrite)
            bytes.forEachIndexed { index, byte ->
                assertEquals(
                    ((received + index) % 251).toByte(),
                    byte
                )
            }
            received += bytes.size
        }

        override suspend fun prepare() {
            prepared = true
            if (blockPrepare) awaitCancellation()
            check(!failPrepare)
        }

        override suspend fun commit() {
            check(!failCommit); committed = true
        }

        override suspend fun abort() {
            if (checkCancellationInAbort) currentCoroutineContext().ensureActive()
            aborted = true
            abortAttempts++
            abortFailure?.let { throw it }
        }
    }

    private class RecordingLogger : Logger {
        val warnings = mutableListOf<Pair<String, String>>()
        var warnThrowable: Throwable? = null
        override fun verbose(tag: String, msg: String) = Unit
        override fun debug(tag: String, msg: String) = Unit
        override fun info(tag: String, msg: String) = Unit
        override fun warn(tag: String, msg: String, t: Throwable?) {
            warnings += tag to msg
            if (t != null) warnThrowable = t
        }

        override fun error(tag: String, msg: String, t: Throwable?) = Unit
        override fun isLoggingVerbose() = false
        override fun isLoggingDebug() = false
        override fun isLoggingInfo() = false
        override fun isLoggingWarning() = true
        override fun isLoggingError() = true
    }

    @Test
    fun rawPreviewUsesBoundedPartialReadsAndNeverCreatesADownload() = runTest {
        val transport = Transport(32_000_000).apply {
            metadata = mapOf(1L to info(size.toLong(), "ONLY.ARW", 0xb101))
            imageRange = { _, count -> ByteArray(count) }
        }
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val transfer = SonyImageTransfer(queue, ready()) { error("Preview must not save a file") }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
        assertEquals(
            null,
            transfer.preview(1L),
            "Unsupported RAW header falls back without downloading the original"
        )
        assertEquals(
            listOf(listOf(1L, 0L, 0L, 65536L)),
            transport.operations.filter { it.first == 0x9211 }.map { it.second })
        queue.close()
    }

    @Test
    fun browsesCatalogAndDownloadsSelectedOriginalInBoundedChunks() = runTest {
        val transport = Transport().apply { objectCount = 65; readyAfterPolls = 2 }
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val outputs = mutableListOf<Destination>()
        val progress = mutableListOf<WifiImageTransferState>()
        val transfer = SonyImageTransfer(queue, ready()) { Destination().also { outputs += it } }
        val dates = transfer.openCatalog()
        assertEquals(transport.objectCount, dates.sumOf { it.count })
        val day = transfer.dayPhotos(dates.first().key)
        assertEquals((transport.objectCount.toLong() downTo 1L).toList(), day.photos.map { it.handle })
        val result = transfer.download(4L) { progress += it }
        assertEquals(WifiImageTransferStatus.Saved, result.status)
        assertTrue(
            outputs.single().let { it.committed && !it.aborted && it.received == transport.size })
        val reads = transport.operations.filter { it.first == 0x9211 }.map { it.second }
        assertEquals(listOf(listOf(4L, 0L, 0L, 524288L), listOf(4L, 524288L, 0L, 75712L)), reads)
        assertEquals(0x9212 to listOf(2L, 1L, 0L), transport.operations.first())
        assertEquals(
            listOf(0x10001L, 0L, 0L),
            transport.operations.first { it.first == 0x1007 }.second
        )
        assertEquals(listOf(0L, 1L), transport.operations.first { it.first == 0x9209 }.second)
        assertEquals(600_000L, progress.last().bytesReceived)
        // Off-page handles resolve against the whole browsed catalog, not just the visible page.
        assertEquals(WifiImageTransferStatus.Saved, transfer.download(45L) {}.status)
        assertTrue(
            outputs.last().let { it.committed && !it.aborted && it.received == transport.size })
        transfer.closeBrowser()
        assertEquals(0x9212 to listOf(2L, 0L, 0L), transport.operations.last())
        // With the browser closed there is no catalog left to resolve handles against.
        assertEquals(WifiImageTransferStatus.Failed, transfer.download(4L) {}.status)
        assertEquals(0x9212 to listOf(2L, 0L, 0L), transport.operations.last())
        queue.close()
    }

    @Test
    fun downloadRefusesChangedMetadata() = runTest {
        val transport = Transport().apply {
            objectCount = 65
            readyAfterPolls = 2
            metadata = mapOf(45L to info(600_000L, "DSC45.JPG"))
        }
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val transfer = SonyImageTransfer(queue, ready()) { Destination() }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.first().key)
        // The camera rewrote the file between browsing and downloading.
        transport.metadata = mapOf(45L to info(600_001L, "DSC45.JPG"))
        val result = transfer.download(45L) {}
        assertEquals(WifiImageTransferStatus.Failed, result.status)
        assertEquals(WifiTransferFailureReason.CatalogChanged, result.failureReason)
        assertFalse(transport.operations.any { it.first == 0x9211 })
        queue.close()
    }

    /** Handles 6 and 7 as JPEGs taken on 2024-05-01; entries 1-5 stay undated. */
    private fun datedPair() = mapOf(
        6L to infoAt(600_000L, "DSC06.JPG", 0x3801, "20240501T100000"),
        7L to infoAt(600_000L, "DSC07.JPG", 0x3801, "20240501T100000"),
    )

    @Test
    fun downloadRechecksNameSizeAndCaptureTimeOneFieldAtATime() = runTest {
        val browsed = SonyImageInfo(600_000L, "DSC07.JPG", "image/jpeg", "20240501T100000")
        val changes = listOf(
            "name" to browsed.copy(filename = "DSC08.JPG"),
            "capture time" to browsed.copy(capturedAt = "20240501T100001"),
            "size" to browsed.copy(size = 600_001L),
        )
        for ((field, reread) in changes) {
            val transport = Transport().apply { objectCount = 7; metadata = datedPair() }
            val queue = PtpIpCommandQueue(transport, backgroundScope)
            val outputs = mutableListOf<Destination>()
            val transfer = SonyImageTransfer(queue, ready()) { Destination().also { outputs += it } }
            transfer.openCatalog()
            // Before the download re-reads entry 7, the camera's record for it differs from the
            // browsed one in exactly this one field.
            transport.metadata = transport.metadata +
                    (7L to infoAt(reread.size, reread.filename, 0x3801, reread.capturedAt))
            val result = transfer.download(7L) {}
            assertEquals(WifiImageTransferStatus.Failed, result.status, "Only the $field changed")
            assertEquals(
                WifiTransferFailureReason.CatalogChanged,
                result.failureReason,
                "Only the $field changed"
            )
            // Nothing is created for it and not one image byte is requested from the camera.
            assertTrue(outputs.isEmpty(), "Only the $field changed")
            assertFalse(transport.operations.any { it.first == 0x9211 }, "Only the $field changed")
            // The untouched neighbour still saves in full.
            assertEquals(
                WifiImageTransferStatus.Saved,
                transfer.download(6L) {}.status,
                "Only the $field changed"
            )
            assertTrue(
                outputs.single().let { it.committed && !it.aborted && it.received == transport.size },
                "Only the $field changed"
            )
            queue.close()
        }
    }

    @Test
    fun rejectedObjectFormatIsSkippableOnlyAfterSuccessfulCleanup() = runTest {
        for (cleanupFails in listOf(false, true)) {
            val transport = Transport().apply { readRejection = PtpResponse.INVALID_OBJECT_FORMAT }
            val queue = PtpIpCommandQueue(transport, backgroundScope)
            val destination = Destination().apply { if (cleanupFails) abortFailure = IllegalStateException() }
            val transfer = SonyImageTransfer(queue, ready()) { destination }
            transfer.openCatalog()
            val result = transfer.download(1L) {}
            assertEquals(WifiImageTransferStatus.Failed, result.status)
            assertEquals(!cleanupFails, result.skippableFileFailure)
            assertTrue(destination.aborted)
            queue.close()
        }
    }

    @Test
    fun otherReadRejectionsAreNotSkippable() = runTest {
        for (code in listOf(0x2005, 0x2019, 0x2002)) {
            val transport = Transport().apply { readRejection = code }
            val queue = PtpIpCommandQueue(transport, backgroundScope)
            val destination = Destination()
            val transfer = SonyImageTransfer(queue, ready()) { destination }
            transfer.openCatalog()
            val result = transfer.download(1L) {}
            assertEquals(WifiImageTransferStatus.Failed, result.status)
            assertFalse(result.skippableFileFailure)
            assertTrue(destination.aborted)
            queue.close()
        }
    }

    @Test
    fun downloadSavesAnEntryWhoseRereadRecordStillMatches() = runTest {
        val transport = Transport().apply { objectCount = 7; metadata = datedPair() }
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val outputs = mutableListOf<Destination>()
        val transfer = SonyImageTransfer(queue, ready()) { Destination().also { outputs += it } }
        transfer.openCatalog()
        // Every download re-reads the entry before saving; name, size and capture time all match.
        transport.metadata = datedPair()
        val result = transfer.download(7L) {}
        assertEquals(WifiImageTransferStatus.Saved, result.status)
        assertEquals("DSC07.JPG", result.filename)
        assertTrue(outputs.single().let { it.committed && !it.aborted && it.received == transport.size })
        // One record read while browsing, one re-read before saving.
        assertEquals(2, transport.operations.count { it.first == 0x1008 && it.second == listOf(7L) })
        queue.close()
    }

    @Test
    fun aDirectoryOfOneHundredAndOneEntriesIsBrowsedToItsLastEntry() = runTest {
        val transport = Transport().apply { objectCount = 101 }
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val outputs = mutableListOf<Destination>()
        val transfer = SonyImageTransfer(queue, ready()) { Destination().also { outputs += it } }
        val dates = transfer.openCatalog()
        assertEquals(101, dates.sumOf { it.count })
        val day = transfer.dayPhotos(dates.first().key)
        assertEquals((101L downTo 1L).toList(), day.photos.map { it.handle })
        // The entry just past a hundred is selectable and downloads in full, like the first one.
        for (handle in listOf(101L, 1L)) {
            assertEquals(WifiImageTransferStatus.Saved, transfer.download(handle) {}.status)
            assertTrue(outputs.last().let { it.committed && !it.aborted && it.received == transport.size })
        }
        assertEquals(2, outputs.size)
        queue.close()
    }

    @Test
    fun legacyPairsStayTogetherAndIdenticalNamesInOtherFoldersStaySeparate() = runTest {
        val transport = Transport().apply {
            objectCount = 122
            metadata = (1L..objectCount.toLong()).associateWith { handle ->
                val name = "DSC${(handle + 1) / 2}"
                if (handle % 2 == 0L) info(size.toLong(), "$name.ARW", 0xb101)
                else info(size.toLong(), "$name.JPG")
            }
        }
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val transfer = SonyImageTransfer(queue, ready()) { Destination() }
        val dates = transfer.openCatalog()
        assertEquals(61, dates.sumOf { it.count })
        val day = transfer.dayPhotos(dates.first().key)
        assertEquals(122, day.photos.size)
        assertEquals(122L, day.photos.first().handle)
        assertEquals(1L, day.photos.last().handle)
        assertEquals(WifiImageTransferStatus.Saved, transfer.download(1) {}.status)
        assertEquals(WifiImageTransferStatus.Saved, transfer.download(2) {}.status)
        val jpg = SonyImageInfo.parse(info(1, "DSC.JPG", parent = 10))
        val raw = SonyImageInfo.parse(info(1, "DSC.ARW", 0xb101, parent = 10))
        val otherFolder = SonyImageInfo.parse(info(1, "DSC.ARW", 0xb101, parent = 11))
        val otherCard = SonyImageInfo.parse(info(1, "DSC.ARW", 0xb101, storage = 2, parent = 10))
        assertEquals(jpg.captureId, raw.captureId)
        assertTrue(jpg.captureId != otherFolder.captureId)
        assertTrue(jpg.captureId != otherCard.captureId)
        queue.close()
    }

    @Test
    fun jpegConversionRunsAfterTransferAndOnlyPublishesSuccessfulCopies() = runTest {
        for (failConversion in listOf(false, true)) {
            val transport = Transport().apply { metadata = mapOf(1L to info(size.toLong(), "DSC.HIF", 0xb110)) }
            val queue = PtpIpCommandQueue(transport, backgroundScope)
            val output = Destination().apply { failPrepare = failConversion }
            val store = object : CameraImageStore {
                override val canConvertHeif = true
                override suspend fun create(info: SonyImageInfo): CameraImageDestination = error("Must convert")
                override suspend fun createJpeg(info: SonyImageInfo): CameraImageDestination {
                    assertEquals("image/heif", info.mimeType)
                    return output
                }
            }
            val transfer = SonyImageTransfer(queue, ready(), store = store)
            val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
            val progress = mutableListOf<WifiImageTransferState>()
            val result = transfer.download(1, WifiPhotoDownloadFormat.Jpeg) { progress += it }
            assertEquals("DSC.jpg", result.filename)
            assertEquals(transport.size, output.received)
            assertEquals(WifiImageTransferStatus.Converting, progress.last().status)
            assertTrue(progress.last().busy)
            assertTrue(output.prepared)
            assertEquals(!failConversion, output.committed)
            assertEquals(failConversion, output.aborted)
            assertEquals(if (failConversion) WifiImageTransferStatus.ConversionFailed else WifiImageTransferStatus.Saved,
                result.status)
            queue.close()
        }
    }

    @Test
    fun conversionClassificationRequiresSuccessfulCleanup() = runTest {
        for (cleanupFails in listOf(false, true)) {
            val transport = Transport().apply { metadata = mapOf(1L to info(size.toLong(), "DSC.HIF", 0xb110)) }
            val queue = PtpIpCommandQueue(transport, backgroundScope)
            val output = object : CameraImageDestination {
                override suspend fun write(bytes: ByteArray) = Unit
                override suspend fun prepare() { throw InvalidHeifFileException() }
                override suspend fun commit() = Unit
                override suspend fun abort() { if (cleanupFails) error("cleanup") }
            }
            val store = object : CameraImageStore {
                override val canConvertHeif = true
                override suspend fun create(info: SonyImageInfo) = output
                override suspend fun createJpeg(info: SonyImageInfo) = output
            }
            val transfer = SonyImageTransfer(queue, ready(), store = store)
            val dates = transfer.openCatalog()
            transfer.dayPhotos(dates.single().key)
            val result = transfer.download(1, WifiPhotoDownloadFormat.Jpeg) {}
            assertEquals(WifiImageTransferStatus.ConversionFailed, result.status)
            assertEquals(null, result.failureReason)
            assertEquals(if (cleanupFails) WifiConversionFailureReason.Unknown else WifiConversionFailureReason.InvalidFile,
                result.conversionFailureReason)
            queue.close()
        }
    }

    @Test
    fun unknownDecoderFailureIsNotTreatedAsBadFileOrStorage() = runTest {
        val transport = Transport().apply { metadata = mapOf(1L to info(size.toLong(), "DSC.HIF", 0xb110)) }
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val output = object : CameraImageDestination {
            override val conversionFailed = true
            override suspend fun write(bytes: ByteArray) = Unit
            override suspend fun prepare() { error("decoder failure") }
            override suspend fun commit() = Unit
            override suspend fun abort() = Unit
        }
        val store = object : CameraImageStore {
            override val canConvertHeif = true
            override suspend fun create(info: SonyImageInfo) = output
            override suspend fun createJpeg(info: SonyImageInfo) = output
        }
        val transfer = SonyImageTransfer(queue, ready(), store = store)
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
        val result = transfer.download(1, WifiPhotoDownloadFormat.Jpeg) {}
        assertEquals(WifiImageTransferStatus.ConversionFailed, result.status)
        assertEquals(WifiConversionFailureReason.Unknown, result.conversionFailureReason)
        assertNull(result.failureReason)
        queue.close()
    }

    @Test
    fun convertedCopyIsReportedUnderTheNameOfTheFileItIsSavedAs() = runTest {
        val transport = Transport().apply {
            metadata = mapOf(1L to info(size.toLong(), "DSC0123.ALBUM.HIF", 0xb110))
        }
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val jpeg = Destination()
        val original = Destination()
        val store = object : CameraImageStore {
            override val canConvertHeif = true
            var conversions = 0
            var originals = 0
            override suspend fun create(info: SonyImageInfo): CameraImageDestination {
                originals++; return original
            }

            override suspend fun createJpeg(info: SonyImageInfo): CameraImageDestination {
                conversions++; return jpeg
            }
        }
        val transfer = SonyImageTransfer(queue, ready(), store = store)
        transfer.openCatalog()
        val progress = mutableListOf<WifiImageTransferState>()
        val result = transfer.download(1, WifiPhotoDownloadFormat.Jpeg) { progress += it }
        // The user is told the name of the file that ends up on the phone: the camera's name with
        // only its last extension swapped, from the first progress report to the saved one.
        val savedAs = "DSC0123.ALBUM.jpg"
        assertEquals(WifiImageTransferStatus.Saved, result.status)
        assertEquals(savedAs, result.filename)
        assertEquals(listOf(savedAs), progress.map { it.filename }.distinct())
        assertTrue(jpeg.committed && !jpeg.aborted)
        assertEquals(1 to 0, store.conversions to store.originals)
        // Asked for the original instead, the same entry keeps the camera's name.
        val untouched = transfer.download(1) {}
        assertEquals(WifiImageTransferStatus.Saved, untouched.status)
        assertEquals("DSC0123.ALBUM.HIF", untouched.filename)
        assertEquals(1 to 1, store.conversions to store.originals)
        assertTrue(original.committed && !original.aborted)
        queue.close()
    }

    @Test
    fun cancellationDuringConversionAbortsAndDoesNotPublish() = runTest {
        val transport = Transport().apply { metadata = mapOf(1L to info(size.toLong(), "DSC.HIF", 0xb110)) }
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val output = Destination().apply { blockPrepare = true }
        val store = object : CameraImageStore {
            override val canConvertHeif = true
            override suspend fun create(info: SonyImageInfo): CameraImageDestination = error("Must convert")
            override suspend fun createJpeg(info: SonyImageInfo): CameraImageDestination = output
        }
        val transfer = SonyImageTransfer(queue, ready(), store = store)
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
        val job = launch { transfer.download(1, WifiPhotoDownloadFormat.Jpeg) {} }
        runCurrent()
        assertTrue(output.prepared)
        job.cancel()
        job.join()
        assertTrue(output.aborted)
        assertFalse(output.committed)
        queue.close()
    }

    @Test
    fun unsupportedConversionDoesNotTransferOrCreateFiles() = runTest {
        val transport = Transport().apply { metadata = mapOf(1L to info(size.toLong(), "DSC.HIF", 0xb110)) }
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val transfer = SonyImageTransfer(queue, ready()) { error("No file") }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
        val before = transport.operations.size
        assertEquals(WifiImageTransferStatus.ConversionFailed, transfer.download(1, WifiPhotoDownloadFormat.Jpeg) {}.status)
        assertEquals(before, transport.operations.size)
        queue.close()
    }

    @Test
    fun invalidChunksAreNotPublishedOrRetried() = runTest {
        for (oversized in listOf(false, true)) {
            val transport =
                Transport().apply { shortChunk = !oversized; oversizedChunk = oversized }
            val queue = PtpIpCommandQueue(transport, backgroundScope)
            val output = Destination()
            val transfer = SonyImageTransfer(queue, ready()) { output }
            val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
            val result = transfer.download(1L) {}
            assertEquals(WifiImageTransferStatus.Failed, result.status)
            assertEquals(WifiTransferFailureReason.Protocol, result.failureReason)
            assertTrue(output.aborted)
            assertFalse(output.committed)
            assertEquals(1, transport.operations.count { it.first == 0x9211 })
            queue.close()
        }
    }

    @Test
    fun cancellationRemovesPartialFileWithoutChangingCameraFiles() = runTest {
        val transport = Transport()
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val output = Destination().apply { blockWrite = true }
        val transfer = SonyImageTransfer(queue, ready()) { output }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
        val job = launch { transfer.download(1L) {} }
        runCurrent()
        job.cancel()
        job.join()
        assertTrue(output.aborted)
        assertFalse(output.committed)
        assertEquals(0x9211, transport.operations.last().first)
        queue.close()
    }

    @Test
    fun lowerLayerCancellationDuringWritePropagatesUnchangedAndAborts() = runTest {
        val logger = RecordingLogger().also { KmLogging.setLoggers(it) }
        val transport = Transport()
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val signal = CancellationException("simulated lower-layer cancellation")
        val output = Destination().apply { cancelWrite = signal }
        val transfer = SonyImageTransfer(queue, ready()) { output }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)

        val thrown = runCatching { transfer.download(1L) {} }.exceptionOrNull()

        // 栈恢复可能复制异常，原实例在 cause 上。
        assertTrue(thrown is CancellationException, "lower-layer cancellation must propagate: $thrown")
        assertEquals(signal.message, thrown?.message, "lower-layer cancellation message must match")
        assertTrue(
            thrown === signal || thrown?.cause === signal,
            "lower-layer cancellation must keep original signal or wrap it directly as cause",
        )
        assertTrue(output.aborted)
        assertEquals(1, output.abortAttempts)
        assertFalse(output.committed)
        assertEquals(emptyList(), logger.warnings)
        assertNull(logger.warnThrowable)
        queue.close()
    }

    @Test
    fun cancellationStillRunsCleanupThatChecksForCancellation() = runTest {
        val logger = RecordingLogger().also { KmLogging.setLoggers(it) }
        val transport = Transport()
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val output = Destination().apply {
            blockWrite = true
            checkCancellationInAbort = true
        }
        val transfer = SonyImageTransfer(queue, ready()) { output }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)

        val job = launch { transfer.download(1L) {} }
        runCurrent()
        job.cancel()
        job.join()

        assertTrue(output.aborted)
        assertEquals(1, output.abortAttempts)
        assertFalse(output.committed)
        assertEquals(emptyList(), logger.warnings)
        assertNull(logger.warnThrowable)
        queue.close()
    }

    @Test
    fun cancelledProgressMustNotIssueSecondRead() = runTest {
        val transport = Transport()
        // Dispatch commands eagerly so a second read enqueued after cancellation is sent right away.
        val workerScope = kotlinx.coroutines.CoroutineScope(
            backgroundScope.coroutineContext + kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)
        )
        val queue = PtpIpCommandQueue(transport, workerScope)
        val output = Destination()
        val transfer = SonyImageTransfer(queue, ready()) { output }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
        val job = launch {
            val owner = currentCoroutineContext()[Job]!!
            transfer.download(1L) { owner.cancel() }
        }
        job.join()
        queue.close()
        assertTrue(job.isCancelled)
        assertTrue(output.aborted)
        assertEquals(1, transport.operations.count { it.first == 0x9211 }, "reads after cancellation")
    }

    @Test
    fun callerCancelledInsideProgressCallbackBeforePlainFailureStillCancels() = runTest {
        val logger = RecordingLogger().also { KmLogging.setLoggers(it) }
        val transport = Transport()
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val output = Destination()
        val transfer = SonyImageTransfer(queue, ready()) { output }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
        var returned: WifiImageTransferState? = null
        var thrown: Throwable? = null
        val job = launch {
            val owner = currentCoroutineContext()[Job]!!
            try {
                returned = transfer.download(1L) {
                    owner.cancel()
                    error("progress failed")
                }
            } catch (failure: Throwable) {
                thrown = failure
            }
        }
        job.join()

        // 只看外层 Job 的取消状态不够：download() 自己必须抛取消，不能把普通异常归类成失败后返回状态。
        assertNull(returned, "download must not return a state: thrown=$thrown warnings=${logger.warnings}")
        assertTrue(thrown is CancellationException, "caller cancellation must win: $thrown")
        assertEquals(emptyList(), logger.warnings, "caller cancellation must not log failure warnings")
        assertTrue(output.aborted, "caller cancellation must abort incomplete destination")
        assertEquals(1, output.abortAttempts, "caller cancellation must abort destination exactly once")
        assertFalse(output.committed, "caller cancellation must never commit destination")
        queue.close()
    }

    @Test
    fun callerCancelledByACompletedWriteBeforeProgressStillCancels() = runTest {
        val logger = RecordingLogger().also { KmLogging.setLoggers(it) }
        val transport = Transport()
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val output = Destination()
        lateinit var caller: Job
        // The caller is cancelled after write() has stored this chunk and returned normally: the
        // cancellation lands between the write returning and the progress report.
        val destination = object : CameraImageDestination by output {
            override suspend fun write(bytes: ByteArray) {
                output.write(bytes)
                caller.cancel()
            }
        }
        val transfer = SonyImageTransfer(queue, ready()) { destination }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
        var returned: WifiImageTransferState? = null
        var thrown: Throwable? = null
        var progressCalls = 0
        val job = launch {
            caller = currentCoroutineContext()[Job]!!
            try {
                returned = transfer.download(1L) { progressCalls++ }
            } catch (failure: Throwable) {
                thrown = failure
            }
        }
        job.join()

        // The caller is cancelled: no progress for this chunk, and download() must not classify the
        // cancellation as a failure.
        assertEquals(0, progressCalls, "progress must not be reported after the caller was cancelled")
        assertNull(returned, "download must not return a state: thrown=$thrown warnings=${logger.warnings}")
        assertTrue(thrown is CancellationException, "caller cancellation must win: $thrown")
        assertEquals(emptyList(), logger.warnings, "caller cancellation must not log failure warnings")
        assertTrue(output.aborted, "caller cancellation must abort incomplete destination")
        assertEquals(1, output.abortAttempts, "caller cancellation must abort destination exactly once")
        assertFalse(output.committed, "caller cancellation must never commit destination")
        queue.close()
    }

    @Test
    fun callerCancelledWhileTheTimeoutUnwindsStillCancelsInsteadOfTimingOut() = runTest {
        val logger = RecordingLogger().also { KmLogging.setLoggers(it) }
        val transport = Transport()
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val output = Destination()
        lateinit var caller: Job
        val callerSignal = CancellationException("caller cancelled while the timeout unwound")
        // write() suspends until it is cancelled and cancels the caller in finally: when the
        // five-minute timeout fires, the caller's cancellation overlaps the timeout.
        val destination = object : CameraImageDestination by output {
            override suspend fun write(bytes: ByteArray) {
                try {
                    awaitCancellation()
                } finally {
                    caller.cancel(callerSignal)
                }
            }
        }
        val transfer = SonyImageTransfer(queue, ready()) { destination }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
        var returned: WifiImageTransferState? = null
        var thrown: Throwable? = null
        val job = launch {
            caller = currentCoroutineContext()[Job]!!
            try {
                returned = transfer.download(1L) {}
            } catch (failure: Throwable) {
                thrown = failure
            }
        }
        runCurrent()
        advanceTimeBy(5.minutes + 1.seconds)
        runCurrent()
        job.join()

        // Timeout and caller cancellation overlap: download() must throw the cancellation instead of
        // returning Failed(Timeout).
        assertNull(
            returned,
            "download must not return a state when the caller is cancelled during the timeout: returned=$returned"
        )
        assertTrue(thrown is CancellationException, "caller cancellation must win over the timeout: $thrown")
        // The timeout caught by download() is a CancellationException too, so that check alone cannot
        // tell the caller's cancellation from the timeout escaping as it: the signal must come back.
        assertEquals(
            callerSignal.message,
            thrown?.message,
            "the cancellation must be the caller's signal, not the timeout: $thrown"
        )
        assertFalse(thrown is TimeoutCancellationException, "the timeout must not escape as the cancellation: $thrown")
        assertEquals(emptyList(), logger.warnings, "caller cancellation must not log failure warnings")
        assertTrue(output.aborted, "caller cancellation must abort incomplete destination")
        assertEquals(1, output.abortAttempts, "caller cancellation must abort destination exactly once")
        assertFalse(output.committed, "caller cancellation must never commit destination")
        queue.close()
    }

    @Test
    fun storageFailureNeverClaimsSuccessOrRetriesAnImage() = runTest {
        for (commitFailure in listOf(false, true)) {
            val transport = Transport()
            val queue = PtpIpCommandQueue(transport, backgroundScope)
            val output =
                Destination().apply { failWrite = !commitFailure; failCommit = commitFailure }
            val transfer = SonyImageTransfer(queue, ready()) { output }
            val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
            val result = transfer.download(1L) {}
            assertEquals(WifiImageTransferStatus.Failed, result.status)
            assertEquals(WifiTransferFailureReason.Storage, result.failureReason)
            assertTrue(output.aborted)
            assertFalse(output.committed)
            queue.close()
        }
    }

    @Test
    fun downloadStallsReportTimeoutAfterFiveMinutes() = runTest {
        val transport = Transport()
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val output = Destination().apply { blockWrite = true }
        val transfer = SonyImageTransfer(queue, ready()) { output }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
        val result = async { transfer.download(1L) {} }
        runCurrent()
        advanceTimeBy(5.minutes + 1.seconds)
        runCurrent()
        val state = result.await()
        assertEquals(WifiImageTransferStatus.Failed, state.status)
        assertEquals(WifiTransferFailureReason.Timeout, state.failureReason)
        assertTrue(output.aborted)
        assertFalse(output.committed)
        queue.close()
    }

    @Test
    fun metadataCommandTimeoutReportsTimeoutNotCatalogChanged() = runTest {
        val transport = Transport()
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val transfer = SonyImageTransfer(queue, ready()) { Destination() }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
        // The pre-download metadata query gets no answer: a single-command timeout is a
        // communication failure, not proof that the photo or card changed.
        transport.hangCodes = setOf(0x1008)
        val result = transfer.download(1L) {}
        assertEquals(WifiImageTransferStatus.Failed, result.status)
        assertEquals(WifiTransferFailureReason.Timeout, result.failureReason)
        assertFalse(transport.operations.any { it.first == 0x9211 })
        queue.close()
    }

    @Test
    fun downloadAfterCommandQueueClosesReportsProtocolFailure() = runTest {
        val transport = Transport()
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val transfer = SonyImageTransfer(queue, ready()) { error("No destination on a closed queue") }
        val dates = transfer.openCatalog()
        val page = transfer.dayPhotos(dates.single().key)
        val photo = page.photos.first()
        queue.close()

        val result = transfer.download(photo.handle) { error("No progress on a closed queue") }

        assertEquals(WifiImageTransferStatus.Failed, result.status)
        assertEquals(WifiTransferFailureReason.Protocol, result.failureReason)
    }

    @Test
    fun metadataConnectionFailureReportsProtocolNotCatalogChanged() = runTest {
        val transport = Transport()
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val transfer = SonyImageTransfer(queue, ready()) { Destination() }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
        transport.failCodes = setOf(0x1008)
        val result = transfer.download(1L) {}
        assertEquals(WifiImageTransferStatus.Failed, result.status)
        assertEquals(WifiTransferFailureReason.Protocol, result.failureReason)
        queue.close()
    }

    @Test
    fun chunkReadCommandTimeoutReportsTimeoutNotProtocol() = runTest {
        val transport = Transport()
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val transfer = SonyImageTransfer(queue, ready()) { Destination() }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
        transport.hangCodes = setOf(0x9211)
        val result = transfer.download(1L) {}
        assertEquals(WifiImageTransferStatus.Failed, result.status)
        assertEquals(WifiTransferFailureReason.Timeout, result.failureReason)
        // One metadata read while browsing, one revalidation before the hanging chunk read.
        assertEquals(2, transport.operations.count { it.first == 0x1008 })
        assertEquals(1, transport.operations.count { it.first == 0x9211 })
        queue.close()
    }

    @Test
    fun chunkReadConnectionFailureReportsProtocol() = runTest {
        val transport = Transport()
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val transfer = SonyImageTransfer(queue, ready()) { Destination() }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
        transport.failCodes = setOf(0x9211)
        val result = transfer.download(1L) {}
        assertEquals(WifiImageTransferStatus.Failed, result.status)
        assertEquals(WifiTransferFailureReason.Protocol, result.failureReason)
        queue.close()
    }

    @Test
    fun unexpectedDownloadFailuresReportUnknownReason() = runTest {
        val transport = Transport()
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val transfer = SonyImageTransfer(queue, ready()) { Destination() }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
        val state = transfer.download(1L) { error("Listener crashed") }
        assertEquals(WifiImageTransferStatus.Failed, state.status)
        assertEquals(WifiTransferFailureReason.Unknown, state.failureReason)
        queue.close()
    }

    @Test
    fun unsupportedCamerasSendNothingAndOnlyListedHandlesCanBeDownloaded() = runTest {
        val transport = Transport()
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val unsupported = SonyImageTransfer(
            queue,
            ready().copy(deviceInfo = PtpDeviceInfo(emptySet()))
        ) { error("No file") }
        assertFalse(unsupported.supported)
        assertFailsWith<IllegalStateException> { unsupported.openCatalog() }
        assertTrue(transport.operations.isEmpty())
        val transfer = SonyImageTransfer(queue, ready()) { error("No file") }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
        val before = transport.operations.size
        val missing = transfer.download(999L) {}
        assertEquals(WifiImageTransferStatus.Failed, missing.status)
        assertEquals(WifiTransferFailureReason.CatalogChanged, missing.failureReason)
        assertEquals(before, transport.operations.size)
        queue.close()
    }

    @Test
    fun metadataHeadIsOneBoundedPartialReadFromTheStartOfAListedOriginal() = runTest {
        val transport = Transport()
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val transfer = SonyImageTransfer(queue, ready()) { error("No file") }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
        val before = transport.operations.size
        val head = transfer.metadataHead(1L, 65_536)
        assertEquals(65_536, head.size)
        assertEquals(
            listOf(0x9211 to listOf(1L, 0L, 0L, 65_536L)),
            transport.operations.drop(before)
        )
        // Only displayed handles, and never more than the file or the safety cap.
        assertFailsWith<PtpTransportException> { transfer.metadataHead(999L, 100) }.also {
            assertEquals(WifiTransferFailureReason.CatalogChanged, it.reason)
        }
        assertFailsWith<IllegalArgumentException> { transfer.metadataHead(1L, 0) }
        assertFailsWith<IllegalArgumentException> { transfer.metadataHead(1L, 600_001) }
        queue.close()
    }

    @Test
    fun metadataHeadSurfacesTheCameraResponseCodeAndTransportFailures() = runTest {
        val transport = Transport()
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val transfer = SonyImageTransfer(queue, ready()) { error("No file") }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
        transport.rejected = true
        val busy = assertFailsWith<PtpOperationRejected> { transfer.metadataHead(1L, 1000) }
        assertEquals(PtpResponse.DEVICE_BUSY, busy.code)
        assertEquals(PhotoMetadataFailureReason.CameraBusy, photoMetadataFailureReason(busy))
        transport.rejected = false
        transport.failCodes = setOf(0x9211)
        val broken = assertFailsWith<PtpTransportException> { transfer.metadataHead(1L, 1000) }
        assertEquals(WifiTransferFailureReason.Protocol, broken.reason)
        transport.failCodes = emptySet()
        transport.shortChunk = true
        val short = assertFailsWith<PtpTransportException> { transfer.metadataHead(1L, 1000) }
        assertEquals(WifiTransferFailureReason.Protocol, short.reason)
        queue.close()
    }

    @Test
    fun metadataHeadHangingCameraTimesOutAndLeavesTheQueueUsable() = runTest {
        val transport = Transport()
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val transfer = SonyImageTransfer(queue, ready()) { Destination() }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
        transport.hangCodes = setOf(0x9211)
        val timeout = assertFailsWith<PtpTransportException> { transfer.metadataHead(1L, 1000) }
        assertEquals(WifiTransferFailureReason.Timeout, timeout.reason)
        transport.hangCodes = emptySet()
        assertEquals(1000, transfer.metadataHead(1L, 1000).size)
        queue.close()
    }

    @Test
    fun standardPartialObjectFallbackUses32BitOffsetsAndChecksReturnedLength() = runTest {
        val transport = Transport()
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val capabilities =
            ready().copy(deviceInfo = PtpDeviceInfo(ready().deviceInfo.supportedOperations - 0x9211 + 0x101b))
        val transfer = SonyImageTransfer(queue, capabilities) { Destination() }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)
        assertEquals(WifiImageTransferStatus.Saved, transfer.download(1L) {}.status)
        assertEquals(
            listOf(1L, 0L, 524288L),
            transport.operations.first { it.first == 0x101b }.second
        )
        queue.close()
    }

    private fun infoAt(size: Long, name: String, format: Int, date: String): ByteArray =
        number(1, 4) + number(format.toLong(), 2) + number(0, 2) + number(size, 4) +
                ByteArray(40) + string(name) + string(date) + byteArrayOf(0, 0)

    @Test
    fun legacyDateCatalogEnumeratesOnceAndOnlyADatePageMakesItsHandlesAddressable() = runTest {
        val transport = Transport().apply {
            objectCount = 4
            metadata = mapOf(
                1L to infoAt(size.toLong(), "A.JPG", 0x3801, "20240501T100000"),
                2L to infoAt(size.toLong(), "A.ARW", 0xb101, "20240501T100000"),
                3L to infoAt(size.toLong(), "B.JPG", 0x3801, "20240502T090000"),
                4L to infoAt(size.toLong(), "C.JPG", 0x3801, "")
            )
        }
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val withThumbnails = ready().let {
            it.copy(deviceInfo = PtpDeviceInfo(it.deviceInfo.supportedOperations + 0x100a))
        }
        val transfer = SonyImageTransfer(queue, withThumbnails) { Destination() }
        assertEquals(
            listOf(
                DateGroup("2024-05-02", 1, 3L),
                DateGroup("2024-05-01", 1, 2L),
                DateGroup(UNKNOWN_DATE_KEY, 1, 4L),
            ), transfer.openCatalog(),
            "A JPG+RAW pair counts as one capture"
        )
        val enumerated = transport.operations.size
        // No day is displayed yet: non-cover handles and previews are refused with zero camera traffic.
        assertEquals(null, transfer.thumbnail(1L))
        assertEquals(null, transfer.preview(3L))
        assertEquals(enumerated, transport.operations.size)
        // Cover thumbnails of enumerated days ARE addressable from the date list.
        transfer.thumbnail(3L)
        assertTrue(transport.operations.any { it.first == 0x100a && it.second == listOf(3L) })
        val afterCover = transport.operations.size
        val pair = transfer.dayPhotos("2024-05-01")
        assertEquals(setOf(1L, 2L), pair.photos.map { it.handle }.toSet())
        assertEquals(1, pair.totalObjects)
        assertEquals(false, pair.hasMore)
        assertEquals(afterCover, transport.operations.size, "Date paging is local")
        // Non-cover handles of other days stay refused while 2024-05-01 is displayed.
        transfer.thumbnail(999L)
        assertEquals(afterCover, transport.operations.size)
        transfer.thumbnail(1L)
        assertTrue(transport.operations.any { it.first == 0x100a && it.second == listOf(1L) })
        // Downloads still resolve against the whole catalog, not just the displayed day.
        assertEquals(WifiImageTransferStatus.Saved, transfer.download(3L) {}.status)
        assertEquals(listOf(3L), transfer.dayPhotos("2024-05-02").photos.map { it.handle })
        assertEquals(listOf(4L), transfer.dayPhotos(UNKNOWN_DATE_KEY).photos.map { it.handle })
        assertFailsWith<IllegalArgumentException> { transfer.dayPhotos("2024-05-03") }
        // Re-enumerating replaces the snapshot and forgets the displayed page.
        transfer.openCatalog()
        assertEquals(null, transfer.preview(4L))
        queue.close()
    }

    @Test
    fun rejectsMalformedHandleLists() {
        assertFailsWith<IllegalArgumentException> {
            SonyImageTransfer.parseIds(
                number(100001, 4),
                100000
            )
        }
        assertFailsWith<IllegalArgumentException> {
            SonyImageTransfer.parseIds(
                number(
                    2,
                    4
                ) + number(1, 4), 100000
            )
        }
        assertFailsWith<IllegalArgumentException> {
            SonyImageTransfer.parseIds(
                number(
                    1,
                    4
                ) + number(0, 4), 100000
            )
        }
    }

    @Test
    fun objectInfoExposesPixelSizeWhenTheCameraProvidesIt() {
        fun withFields(protection: Long, width: Long, height: Long) = info(42).also {
            number(protection, 2).copyInto(it, 6)
            number(width, 4).copyInto(it, 26)
            number(height, 4).copyInto(it, 30)
        }
        val plain = SonyImageInfo.parse(withFields(1, 6000, 4000))
        assertEquals(6000, plain.width)
        assertEquals(4000, plain.height)
        val none = SonyImageInfo.parse(withFields(0, 0, 0))
        assertEquals(null, none.width)
        assertEquals(null, none.height)
        // Absurd sizes are "not provided", never an error; the ProtectionStatus word is not read at
        // all (the protection display was removed), so any value there parses the same.
        val odd = SonyImageInfo.parse(withFields(7, 0xffffffffL, 5))
        assertEquals(null, odd.width)
        assertEquals(5, odd.height)
        assertEquals(SonyImageInfo.parse(withFields(0, 6000, 4000)), plain)
    }

    @Test
    fun cancellationDuringWriteThatThrowsStillPropagatesCancellationAndAborts() = runTest {
        for (format in WifiPhotoDownloadFormat.entries) {
            val isJpeg = format == WifiPhotoDownloadFormat.Jpeg
            val transport = Transport().apply {
                metadata = mapOf(
                    1L to info(
                        size.toLong(),
                        if (isJpeg) "DSC.HIF" else "DSC1.JPG",
                        if (isJpeg) 0xb110 else 0x3801,
                    )
                )
            }
            val queue = PtpIpCommandQueue(transport, backgroundScope)
            val enteredWrite = CompletableDeferred<Unit>()
            val releaseWrite = CompletableDeferred<Unit>()
            var prepared = false
            var committed = false
            var aborted = false
            val output = object : CameraImageDestination {
                override suspend fun write(bytes: ByteArray) {
                    // Simulate a blocking storage write that ignores cancellation and throws an I/O error.
                    withContext(NonCancellable) {
                        enteredWrite.complete(Unit)
                        releaseWrite.await()
                        throw IllegalStateException("simulated write I/O error after cancel")
                    }
                }

                override suspend fun prepare() {
                    prepared = true
                }

                override suspend fun commit() {
                    committed = true
                }

                override suspend fun abort() {
                    aborted = true
                }
            }
            val store = object : CameraImageStore {
                override val canConvertHeif = isJpeg
                override suspend fun create(info: SonyImageInfo): CameraImageDestination = output
                override suspend fun createJpeg(info: SonyImageInfo): CameraImageDestination = output
            }
            val transfer = SonyImageTransfer(queue, ready(), store = store)
            val dates = transfer.openCatalog()
            transfer.dayPhotos(dates.single().key)

            var returned: WifiImageTransferState? = null
            var thrown: Throwable? = null
            val job = launch {
                try {
                    returned = transfer.download(1L, format) {}
                } catch (failure: Throwable) {
                    thrown = failure
                    throw failure
                }
            }
            enteredWrite.await()
            job.cancel()
            runCurrent()
            releaseWrite.complete(Unit)
            job.join()
            assertNull(returned, "format=$format must not return a transfer state on cancel+I/O overlap (got $returned)")
            assertIs<CancellationException>(
                thrown,
                "format=$format must propagate cancellation, not storage failure",
            )
            assertTrue(aborted, "format=$format must abort incomplete destination")
            assertFalse(committed, "format=$format must never commit")
            assertFalse(prepared, "format=$format must not enter prepare after write cancel")
            queue.close()
        }
    }

    @Test
    fun cancellationDuringPrepareThatThrowsStillPropagatesCancellationAndAborts() = runTest {
        for (format in WifiPhotoDownloadFormat.entries) {
            val isJpeg = format == WifiPhotoDownloadFormat.Jpeg
            val transport = Transport().apply {
                metadata = mapOf(
                    1L to info(
                        size.toLong(),
                        if (isJpeg) "DSC.HIF" else "DSC1.JPG",
                        if (isJpeg) 0xb110 else 0x3801,
                    )
                )
            }
            val queue = PtpIpCommandQueue(transport, backgroundScope)
            val enteredPrepare = CompletableDeferred<Unit>()
            val releasePrepare = CompletableDeferred<Unit>()
            var committed = false
            var aborted = false
            val output = object : CameraImageDestination {
                override suspend fun write(bytes: ByteArray) {}
                override suspend fun prepare() {
                    withContext(NonCancellable) {
                        enteredPrepare.complete(Unit)
                        releasePrepare.await()
                        throw IllegalStateException("simulated prepare I/O error after cancel")
                    }
                }

                override suspend fun commit() {
                    committed = true
                }

                override suspend fun abort() {
                    aborted = true
                }
            }
            val store = object : CameraImageStore {
                override val canConvertHeif = isJpeg
                override suspend fun create(info: SonyImageInfo): CameraImageDestination = output
                override suspend fun createJpeg(info: SonyImageInfo): CameraImageDestination = output
            }
            val transfer = SonyImageTransfer(queue, ready(), store = store)
            val dates = transfer.openCatalog()
            transfer.dayPhotos(dates.single().key)

            var returned: WifiImageTransferState? = null
            var thrown: Throwable? = null
            val job = launch {
                try {
                    returned = transfer.download(1L, format) {}
                } catch (failure: Throwable) {
                    thrown = failure
                    throw failure
                }
            }
            enteredPrepare.await()
            job.cancel()
            runCurrent()
            releasePrepare.complete(Unit)
            job.join()
            assertNull(returned, "format=$format must not return a transfer state on prepare cancel+I/O overlap (got $returned)")
            assertIs<CancellationException>(
                thrown,
                "format=$format must propagate cancellation from prepare",
            )
            assertTrue(aborted, "format=$format must abort incomplete destination")
            assertFalse(committed, "format=$format must never commit")
            queue.close()
        }
    }

    @Test
    fun pureStorageFailureAcrossWritePrepareAndCommitPreservesClassificationAndAllowsRetry() = runTest {
        for (format in WifiPhotoDownloadFormat.entries) {
            val isJpeg = format == WifiPhotoDownloadFormat.Jpeg
            for (stage in listOf("write", "prepare", "commit")) {
                val transport = Transport().apply {
                    metadata = mapOf(
                        1L to info(
                            size.toLong(),
                            if (isJpeg) "DSC.HIF" else "DSC1.JPG",
                            if (isJpeg) 0xb110 else 0x3801,
                        )
                    )
                }
                val queue = PtpIpCommandQueue(transport, backgroundScope)
                val first = Destination().apply {
                    failWrite = stage == "write"
                    failPrepare = stage == "prepare"
                    failCommit = stage == "commit"
                }
                val retry = Destination()
                var attempts = 0
                val store = object : CameraImageStore {
                    override val canConvertHeif = isJpeg
                    override suspend fun create(info: SonyImageInfo): CameraImageDestination =
                        if (attempts++ == 0) first else retry
                    override suspend fun createJpeg(info: SonyImageInfo): CameraImageDestination =
                        if (attempts++ == 0) first else retry
                }
                val transfer = SonyImageTransfer(queue, ready(), store = store)
                val dates = transfer.openCatalog()
                transfer.dayPhotos(dates.single().key)

                val failed = transfer.download(1L, format) {}
                val expectConversionFailed = isJpeg && stage != "write"
                assertEquals(
                    if (expectConversionFailed) WifiImageTransferStatus.ConversionFailed else WifiImageTransferStatus.Failed,
                    failed.status,
                    "format=$format stage=$stage",
                )
                assertEquals(
                    if (expectConversionFailed) null else WifiTransferFailureReason.Storage,
                    failed.failureReason,
                    "format=$format stage=$stage",
                )
                if (expectConversionFailed) assertEquals(WifiConversionFailureReason.Storage, failed.conversionFailureReason)
                assertTrue(first.aborted, "format=$format stage=$stage must abort failed destination")
                assertFalse(first.committed, "format=$format stage=$stage must not commit failed destination")

                val recovered = transfer.download(1L, format) {}
                assertEquals(WifiImageTransferStatus.Saved, recovered.status, "retry format=$format stage=$stage")
                assertTrue(retry.committed && !retry.aborted, "retry format=$format stage=$stage")
                queue.close()
            }
        }
    }

    @Test
    fun fiveMinuteTimeoutDuringWriteOrPrepareKeepsTimeoutAndConversionFailedClassification() = runTest {
        for (throwOnTimeout in listOf(false, true)) {
            for (format in WifiPhotoDownloadFormat.entries) {
                val isJpeg = format == WifiPhotoDownloadFormat.Jpeg
                val transport = Transport().apply {
                    metadata = mapOf(
                        1L to info(
                            size.toLong(),
                            if (isJpeg) "DSC.HIF" else "DSC1.JPG",
                            if (isJpeg) 0xb110 else 0x3801,
                        )
                    )
                }
                val queue = PtpIpCommandQueue(transport, backgroundScope)
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                var committed = false
                var aborted = false
                val output = object : CameraImageDestination {
                    override suspend fun write(bytes: ByteArray) {
                        if (!isJpeg) {
                            if (throwOnTimeout) {
                                withContext(NonCancellable) {
                                    entered.complete(Unit)
                                    release.await()
                                    throw IllegalStateException("simulated write I/O error on timeout")
                                }
                            } else {
                                entered.complete(Unit)
                                awaitCancellation()
                            }
                        }
                    }

                    override suspend fun prepare() {
                        if (isJpeg) {
                            if (throwOnTimeout) {
                                withContext(NonCancellable) {
                                    entered.complete(Unit)
                                    release.await()
                                    throw IllegalStateException("simulated prepare I/O error on timeout")
                                }
                            } else {
                                entered.complete(Unit)
                                awaitCancellation()
                            }
                        }
                    }

                    override suspend fun commit() {
                        committed = true
                    }

                    override suspend fun abort() {
                        aborted = true
                    }
                }
                val store = object : CameraImageStore {
                    override val canConvertHeif = isJpeg
                    override suspend fun create(info: SonyImageInfo): CameraImageDestination = output
                    override suspend fun createJpeg(info: SonyImageInfo): CameraImageDestination = output
                }
                val transfer = SonyImageTransfer(queue, ready(), store = store)
                val dates = transfer.openCatalog()
                transfer.dayPhotos(dates.single().key)

                val result = async { transfer.download(1L, format) {} }
                entered.await()
                advanceTimeBy(5.minutes + 1.seconds)
                runCurrent()
                if (throwOnTimeout) {
                    release.complete(Unit)
                    runCurrent()
                }
                val state = result.await()
                assertEquals(
                    if (isJpeg) WifiImageTransferStatus.ConversionFailed else WifiImageTransferStatus.Failed,
                    state.status,
                    "format=$format throwOnTimeout=$throwOnTimeout",
                )
                assertEquals(
                    if (isJpeg) null else WifiTransferFailureReason.Timeout,
                    state.failureReason,
                    "format=$format throwOnTimeout=$throwOnTimeout",
                )
                if (isJpeg) assertEquals(WifiConversionFailureReason.Timeout, state.conversionFailureReason)
                assertTrue(aborted, "format=$format throwOnTimeout=$throwOnTimeout must abort")
                assertFalse(committed, "format=$format throwOnTimeout=$throwOnTimeout must not commit")
                queue.close()
            }
        }
    }

    @Test
    fun abortFailureNeverReplacesClassifiedDownloadFailureAndLogsCategoryOnly() = runTest {
        val cleanupFailures = listOf<Throwable>(
            IllegalStateException("delete failed: /private/secret-partial.jpg"),
            CancellationException("cleanup cancelled: /private/secret-partial.jpg"),
            SecurityException("delete failed: /private/secret-partial.jpg"),
            Exception("delete failed: /private/secret-partial.jpg"),
        )
        for (cleanupFailure in cleanupFailures) {
            val cleanupName = cleanupFailure::class.simpleName
            val logger = RecordingLogger().also { KmLogging.setLoggers(it) }
            val transport = Transport()
            val queue = PtpIpCommandQueue(transport, backgroundScope)
            val output = Destination().apply {
                failWrite = true
                abortFailure = cleanupFailure
            }
            val transfer = SonyImageTransfer(queue, ready()) { output }
            val dates = transfer.openCatalog()
            transfer.dayPhotos(dates.single().key)

            val result = runCatching { transfer.download(1L) {} }.getOrElse { failure ->
                fail("cleanup=$cleanupName must not let the cleanup exception escape: $failure")
            }

            assertEquals(
                WifiImageTransferStatus.Failed, result.status,
                "cleanup=$cleanupName must not replace the classified failure",
            )
            assertEquals(
                WifiTransferFailureReason.Storage, result.failureReason,
                "cleanup=$cleanupName must not replace the failure reason",
            )
            assertTrue(output.aborted, "cleanup=$cleanupName must still call abort")
            assertEquals(1, output.abortAttempts, "cleanup=$cleanupName must abort exactly once")
            assertFalse(output.committed, "cleanup=$cleanupName must not commit")
            assertEquals(
                listOf(
                    "SonyImageTransfer" to "download failed: IllegalStateException reason=Storage",
                    "SonyImageTransfer" to "download cleanup failed: $cleanupName",
                ),
                logger.warnings,
                "cleanup=$cleanupName must log one category-only diagnostic without payload",
            )
            assertNull(logger.warnThrowable, "cleanup=$cleanupName diagnostic must not attach the exception")
            queue.close()
        }
    }

    @Test
    fun abortFailureDuringCancellationStillPropagatesCancellation() = runTest {
        val logger = RecordingLogger().also { KmLogging.setLoggers(it) }
        val transport = Transport()
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val output = Destination().apply {
            blockWrite = true
            abortFailure = IllegalStateException("delete failed: /private/secret-partial.jpg")
        }
        val transfer = SonyImageTransfer(queue, ready()) { output }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)

        var returned: WifiImageTransferState? = null
        var thrown: Throwable? = null
        val result = async {
            try {
                returned = transfer.download(1L) {}
            } catch (t: Throwable) {
                thrown = t
                throw t
            }
        }
        runCurrent()
        result.cancel()
        assertFailsWith<CancellationException> { result.await() }
        assertNull(returned, "download must not return a state after cancellation")
        assertTrue(
            thrown is CancellationException,
            "download must throw CancellationException, got: $thrown",
        )

        assertTrue(output.aborted, "cleanup failure must still call abort")
        assertEquals(1, output.abortAttempts, "cleanup failure must abort exactly once")
        assertFalse(output.committed, "cleanup failure must not commit")
        assertEquals(
            listOf("SonyImageTransfer" to "download cleanup failed: IllegalStateException"),
            logger.warnings,
            "cleanup failure must log one category-only diagnostic without payload",
        )
        assertNull(logger.warnThrowable, "cleanup diagnostic must not attach the exception")
        queue.close()
    }

    @Test
    fun normalCleanupKeepsFailureResultWithoutCleanupDiagnostic() = runTest {
        val logger = RecordingLogger().also { KmLogging.setLoggers(it) }
        val transport = Transport()
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val output = Destination().apply { failWrite = true }
        val transfer = SonyImageTransfer(queue, ready()) { output }
        val dates = transfer.openCatalog()
        transfer.dayPhotos(dates.single().key)

        val result = transfer.download(1L) {}

        assertEquals(WifiImageTransferStatus.Failed, result.status)
        assertEquals(WifiTransferFailureReason.Storage, result.failureReason)
        assertTrue(output.aborted)
        assertEquals(1, output.abortAttempts)
        assertFalse(output.committed)
        assertEquals(
            listOf("SonyImageTransfer" to "download failed: IllegalStateException reason=Storage"),
            logger.warnings,
            "cleanup success must not add a cleanup diagnostic",
        )
        assertNull(logger.warnThrowable)
        queue.close()
    }

    @Test
    fun cancellationDuringCommitStillReturnsSavedWithoutAborting() = runTest {
        for (format in WifiPhotoDownloadFormat.entries) {
            val isJpeg = format == WifiPhotoDownloadFormat.Jpeg
            val transport = Transport().apply {
                metadata = mapOf(
                    1L to info(
                        size.toLong(),
                        if (isJpeg) "DSC.HIF" else "DSC1.JPG",
                        if (isJpeg) 0xb110 else 0x3801,
                    )
                )
            }
            val queue = PtpIpCommandQueue(transport, backgroundScope)
            val enteredCommit = CompletableDeferred<Unit>()
            val releaseCommit = CompletableDeferred<Unit>()
            var committed = false
            var aborted = false
            val output = object : CameraImageDestination {
                override suspend fun write(bytes: ByteArray) {}
                override suspend fun prepare() {}
                override suspend fun commit() {
                    enteredCommit.complete(Unit)
                    releaseCommit.await()
                    committed = true
                }

                override suspend fun abort() {
                    aborted = true
                }
            }
            val store = object : CameraImageStore {
                override val canConvertHeif = isJpeg
                override suspend fun create(info: SonyImageInfo): CameraImageDestination = output
                override suspend fun createJpeg(info: SonyImageInfo): CameraImageDestination = output
            }
            val transfer = SonyImageTransfer(queue, ready(), store = store)
            val dates = transfer.openCatalog()
            transfer.dayPhotos(dates.single().key)

            var returned: WifiImageTransferState? = null
            var thrown: Throwable? = null
            val job = launch {
                try {
                    returned = transfer.download(1L, format) {}
                } catch (failure: Throwable) {
                    thrown = failure
                    throw failure
                }
            }
            enteredCommit.await()
            job.cancel()
            runCurrent()
            releaseCommit.complete(Unit)
            job.join()
            assertNull(thrown, "format=$format must return Saved instead of throwing after commit")
            val state = checkNotNull(returned)
            assertEquals(WifiImageTransferStatus.Saved, state.status, "format=$format")
            assertEquals(if (isJpeg) "DSC.jpg" else "DSC1.JPG", state.filename, "format=$format")
            assertTrue(committed, "format=$format must have committed")
            assertFalse(aborted, "format=$format must not abort after commit")
            queue.close()
        }
    }

    @Test
    fun parsesSupportedImageMetadataAndRejectsUnsafeOrTruncatedNames() {
        assertEquals(
            SonyImageInfo(42, "DSC01234.JPG", "image/jpeg", captureId = "object:1:0:DSC01234:"),
            SonyImageInfo.parse(info(42))
        )
        assertEquals("image/x-sony-arw", SonyImageInfo.parse(info(42, "DSC.ARW", 0xb101)).mimeType)
        assertEquals("image/heif", SonyImageInfo.parse(info(42, "DSC.HIF", 0xb110)).mimeType)
        for (name in listOf("../a.jpg", "a/b.jpg", "a\\b.jpg", "", "\u0000x.jpg")) {
            assertFailsWith<IllegalArgumentException> { SonyImageInfo.parse(info(42, name)) }
        }
        assertFailsWith<IllegalArgumentException> {
            SonyImageInfo.parse(
                info(42).dropLast(1).toByteArray()
            )
        }
    }
}
