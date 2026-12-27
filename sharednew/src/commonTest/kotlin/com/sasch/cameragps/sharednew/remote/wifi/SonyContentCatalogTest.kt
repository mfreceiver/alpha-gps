package com.sasch.cameragps.sharednew.remote.wifi

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SonyContentCatalogTest : WifiLoggingTest() {
    private fun number(value: Long, size: Int) = ByteArray(size) { (value ushr (8 * it)).toByte() }
    private fun file(
        id: Int, format: Int, path: String, size: Long = 600_000
    ): ByteArray {
        val name = path.encodeToByteArray() + byteArrayOf(0)
        return number(id.toLong(), 2) + ByteArray(2) + number(name.size.toLong(), 4) + name +
                number(format.toLong(), 4) + number(size, 8) + ByteArray(32) +
                number(1, 4) + number(6000, 4) + number(4000, 4) + number(0, 4) + number(0, 4)
    }

    private fun content(id: Int, time: Long, vararg files: ByteArray): ByteArray =
        number(1, 4) + number(id.toLong(), 4) + ByteArray(20) + number(time, 8) + number(3000, 8) +
                number(time, 8) + number(3000, 8) + ByteArray(12) + number(
            0,
            4
        ) + number(files.size.toLong(), 4) +
                files.fold(byteArrayOf()) { bytes, file -> bytes + file }

    private fun batch(vararg records: ByteArray, identity: Byte = 1) =
        number(1, 2) + ByteArray(2) + number(0, 8) +
                ByteArray(128) { identity } + number(1, 4) + number(records.size.toLong(), 4) +
                records.fold(byteArrayOf()) { bytes, record -> bytes + record }

    private val jpeg get() = file(1, 0x3801, "DCIM/100MSDCF/DSC00001.JPG")
    private val raw get() = file(2, 0xb101, "DCIM/100MSDCF/DSC00001.ARW")
    private val heif get() = file(3, 0xb110, "DCIM/100MSDCF/DSC00001.HIF")

    @Test
    fun parsesPairedOriginalsWith64BitIdsAndRejectsTruncatedOrUnsafeMetadata() {
        val bytes = batch(content(42, 1000, jpeg, raw))
        val result = SonyContentParser.parse(bytes)
        assertEquals(listOf(1000L), result.timestamps)
        assertEquals(listOf("DSC00001.JPG", "DSC00001.ARW"), result.files.map { it.photo.filename })
        assertEquals(
            listOf(0x010000010000002aL, 0x010000020000002aL),
            result.files.map { it.photo.handle })
        assertEquals(3000L, result.files.first().modified)
        assertFailsWith<IllegalArgumentException> {
            SonyContentParser.parse(
                bytes.dropLast(1).toByteArray()
            )
        }
        assertFailsWith<IllegalArgumentException> { SonyContentParser.parse(bytes + byteArrayOf(0)) }
        assertFailsWith<IllegalArgumentException> {
            SonyContentParser.parse(
                batch(
                    content(
                        1,
                        1000,
                        file(1, 0x3801, "a/..")
                    )
                )
            )
        }
    }

    @Test
    fun historyRejectsMissingPhysicalCardIdEvenWhenDatabaseIdIsPresent() {
        fun parsed(physical: Byte, database: Byte): SonyContentBatch {
            val bytes = batch(content(42, 1000, jpeg))
            bytes.fill(physical, 12, 76)
            bytes.fill(database, 76, 140)
            return SonyContentParser.parse(bytes)
        }
        val unknownCard = parsed(0, 7)
        val replacedCard = parsed(0, 7)
        assertEquals(emptyMap(), catalogDownloadIdentities("camera", unknownCard.mediaIdentity, unknownCard.slot, unknownCard.files))
        assertEquals(emptyMap(), catalogDownloadIdentities("camera", replacedCard.mediaIdentity, replacedCard.slot, replacedCard.files))
        val unknownDatabase = parsed(1, 0)
        assertEquals(emptyMap(), catalogDownloadIdentities("camera", unknownDatabase.mediaIdentity, unknownDatabase.slot, unknownDatabase.files))
        val knownCard = parsed(1, 7)
        assertTrue(catalogDownloadIdentities("camera", knownCard.mediaIdentity, knownCard.slot, knownCard.files).isNotEmpty())
    }

    @Test
    fun skipsVideoAndAudioMetadataOnMixedCardsWithoutLosingFollowingPhoto() {
        val video = file(5, 0xb982, "PRIVATE/CLIP.MP4").dropLast(8).toByteArray() +
                number(1, 4) + ByteArray(19 * 4) + number(1, 4) + ByteArray(4 * 4)
        val result = SonyContentParser.parse(batch(content(1, 1000, video), content(2, 2000, jpeg)))
        assertEquals(listOf(1000L, 2000L), result.timestamps)
        assertEquals("DSC00001.JPG", result.files.single().photo.filename)
    }

    private class EventConnection : PtpIpPacketConnection {
        val packets = Channel<PtpIpPacket>(Channel.UNLIMITED)
        override suspend fun send(packet: PtpIpPacket) {}
        override suspend fun receive() = packets.receive()
        override suspend fun close() {
            packets.close()
        }
    }

    @Test
    fun versionFourUsesContentCommandsAndVendorEventBeforeListingAndDownload() = runTest {
        contentCommandsScenario(cancelHistory = false)
    }

    @Test
    fun cancellationAfterCommitDoesNotWaitForOptionalHistory() = runTest {
        contentCommandsScenario(cancelHistory = true)
    }

    private suspend fun TestScope.contentCommandsScenario(cancelHistory: Boolean) {
        val connection = EventConnection()
        val events = PtpIpEventMonitor(connection, backgroundScope)
        val requests = mutableListOf<Pair<Int, List<Long>>>()
        val replies = Channel<PtpIpPacket>(Channel.UNLIMITED)
        var cardIdentity: Byte = 1
        var returnedTimestamp = 3000L
        var paginated = false
        val heifThumbnail = byteArrayOf(0, 0, 0, 16) + "ftypheic".encodeToByteArray() + ByteArray(4)
        var decodedThumbnail: ByteArray? = null
        var decodedPreview: ByteArray? = null
        var previewResponse = 0x2001L
        var readResponse = 0x2001L
        val transport = object : PtpIpCommandTransport {
            override suspend fun receive() = replies.receive()
            override suspend fun send(packet: PtpIpPacket) {
                if (packet.type != 6) return
                fun read(at: Int, size: Int): Long = (0 until size).fold(0L) { n, i ->
                    n or ((packet.body[at + i].toLong() and 255) shl (i * 8))
                }

                val code = read(4, 2).toInt()
                val id = read(6, 4).toInt()
                val params = (10 until packet.body.size step 4).map { read(it, 4) }
                requests += code to params
                val data = when (code) {
                    0x923c -> if (!paginated) batch(
                        content(42, 1000, jpeg, raw, heif),
                        identity = cardIdentity
                    )
                    else if (params.first() == 0L) batch(*(1..100).map {
                        content(
                            it,
                            999L + it,
                            jpeg,
                            raw
                        )
                    }.toTypedArray())
                    else batch(content(100, 1099, jpeg, raw), content(101, 1100, jpeg, raw))

                    0x923d -> if (readResponse == 0x2001L) ByteArray(params.last().toInt()) { 7 } else null
                    0x923e -> if (params.last() == 1L || previewResponse == 0x2001L) heifThumbnail else null
                    0x9207 -> {
                        connection.packets.send(
                            PtpIpPacket(
                                8, number(0xc222, 2) + number(id.toLong(), 4) +
                                        number(0x9207d30f, 4) + number(1, 4)
                            )
                        )
                        null
                    }

                    else -> error("Unexpected operation $code")
                }
                if (data != null) {
                    replies.send(PtpIpOperations.startData(id, data.size))
                    replies.send(PtpIpOperations.endData(id, data))
                }
                replies.send(
                    PtpIpPacket(
                        7,
                        number(
                            if (code == 0x923d) readResponse
                            else if (code == 0x923e && params.last() == 2L) previewResponse else 0x2001,
                            2
                        ) + number(id.toLong(), 4) +
                                if (code == 0x923d) number(returnedTimestamp, 8) else byteArrayOf()
                    )
                )
            }
        }
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val ready = SonyPtpInitializationResult.Ready(
            "4.00", 310,
            SonyExtendedDeviceInfo(300, emptySet(), setOf(0xd30f)),
            PtpDeviceInfo(setOf(0x9207, 0x923c, 0x923d, 0x923e)), null
        )
        var committed = false
        var aborted = false
        var received = 0
        val recorded = mutableListOf<Pair<WifiDownloadHistoryIdentity, Long>>()
        var failHistory = false
        val recordingStarted = CompletableDeferred<Unit>()
        var clearOnCommit = false
        var recordedRevision: Long? = null
        val history = object : DownloadHistory {
            override val enabled = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override suspend fun setEnabled(value: Boolean) { enabled.value = value }
            override suspend fun clear() { revision.value++ }
            override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>) = emptySet<WifiDownloadHistoryIdentity>()
            override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) {
                if (failHistory) error("history write failed")
                assertTrue(committed)
                if (cancelHistory) {
                    recordingStarted.complete(Unit)
                    delay(2_000)
                }
                recordedRevision = expectedRevision
                if (expectedRevision == revision.value) recorded += identity to mediaId
            }
        }
        val transfer = SonyImageTransfer(queue, ready, events, decodeNonJpegThumbnail = { bytes ->
            decodedThumbnail = bytes
            null
        }, decodePreview = { bytes, _ ->
            decodedPreview = bytes
            null
        }) {
            object : CameraImageDestination {
                private var published = false
                override val committedMediaId: Long? get() = if (published) 7 else null
                override suspend fun write(bytes: ByteArray) {
                    received += bytes.size
                }

                override suspend fun commit() {
                    committed = true
                    published = true
                    if (clearOnCommit) history.clear()
                }

                override suspend fun abort() {
                    aborted = true
                }
            }
        }
        assertTrue(transfer.supported)
        val dates = transfer.openCatalog()
        transfer.configureDownloadHistory("camera", history)
        val page = transfer.dayPhotos(dates.first().key)
        val handle = page.photos.first { it.mimeType == "image/x-sony-arw" }.handle
        val previewHandle = page.photos.first { it.mimeType == "image/jpeg" }.handle
        assertEquals(3, page.photos.size)
        assertEquals(0x9207 to listOf(0xd30fL, 1L), requests.first())
        assertEquals(0x923c to listOf(0L, 0L, 100L, 1L, 0L), requests[1])
        val heifHandle = page.photos.first { it.mimeType == "image/heif" }.handle
        assertEquals(null, transfer.thumbnail(heifHandle))
        assertContentEquals(heifThumbnail, decodedThumbnail)
        assertEquals(0x923e to listOf(42L, 0x01000003L, 1L), requests.last())
        assertEquals(null, transfer.preview(previewHandle))
        assertContentEquals(heifThumbnail, decodedPreview)
        assertEquals(0x923e to listOf(42L, 0x01000001L, 2L), requests.last())
        assertTrue(requests.none { it.first == 0x923d }, "Preview must not fetch the original")
        val requestCount = requests.size
        assertEquals(null, transfer.preview(-1L))
        assertEquals(requestCount, requests.size)
        previewResponse = 0x2005
        decodedPreview = null
        assertEquals(null, transfer.preview(previewHandle))
        assertEquals(null, decodedPreview)
        assertEquals(null, transfer.thumbnail(heifHandle))
        assertEquals(
            1L,
            requests.last().second.last(),
            "Thumbnail remains available after rejected preview"
        )
        previewResponse = 0x2001
        if (cancelHistory) {
            val result = CompletableDeferred<WifiImageTransferState>()
            val download = backgroundScope.launch { result.complete(transfer.download(handle) {}) }
            recordingStarted.await()
            download.cancel()
            runCurrent()
            val didClose = download.isCompleted
            assertTrue(committed)
            assertTrue(!aborted)
            assertEquals(WifiImageTransferStatus.Saved, result.await().status)
            advanceTimeBy(2_001)
            runCurrent()
            assertTrue(didClose, "committed download stays active until optional history has finished")
            return
        }
        assertEquals(WifiImageTransferStatus.Saved, transfer.download(handle) {}.status)
        assertTrue(committed)
        assertEquals(7L, recorded.single().second)
        assertEquals(transfer.historyIdentities("camera").getValue(WifiPhotoDownload(handle, WifiPhotoDownloadFormat.Original)), recorded.single().first)
        assertEquals(600_000, received)
        assertEquals(
            listOf(42L, 0x01000002L, 0L, 0L, 524288L),
            requests.first { it.first == 0x923d }.second
        )
        decodedPreview = null
        assertEquals(null, transfer.preview(handle))
        assertContentEquals(
            heifThumbnail,
            decodedPreview,
            "Unrecognized RAW layout uses the camera preview"
        )
        assertEquals(
            listOf(42L, 0x01000002L, 0L, 0L, 65536L),
            requests.last { it.first == 0x923d }.second
        )
        assertEquals(0x923e to listOf(42L, 0x01000002L, 2L), requests.last())
        readResponse = 0x200b
        val rejected = transfer.download(handle) {}
        assertEquals(WifiImageTransferStatus.Failed, rejected.status)
        assertTrue(rejected.skippableFileFailure)
        readResponse = 0x2001
        returnedTimestamp = 3001
        assertEquals(WifiImageTransferStatus.Failed, transfer.download(handle) {}.status)
        assertTrue(aborted)
        cardIdentity = 2
        assertEquals(WifiImageTransferStatus.Failed, transfer.download(handle) {}.status)
        assertEquals(1, recorded.size, "Failed transfers must not add history")
        // Restore the card before exercising the paginated catalog.
        cardIdentity = 1
        returnedTimestamp = 3000L
        clearOnCommit = true
        assertEquals(WifiImageTransferStatus.Saved, transfer.download(handle) {}.status)
        assertEquals(0L, recordedRevision, "The task must pass the revision captured before publication")
        assertEquals(1L, history.revision.value)
        assertEquals(1, recorded.size, "Clearing after publication must prevent the old task from restoring history")
        clearOnCommit = false
        paginated = true
        val previousSnapshot = transfer.historyIdentitiesSnapshot("camera")
        val paginatedDates = transfer.openCatalog()
        assertEquals(4, previousSnapshot().size, "Refresh must not mutate the captured history snapshot")
        assertEquals(101, paginatedDates.sumOf { it.count })
        assertEquals(0x923c to listOf(1099L, 0L, 100L, 1L, 0L), requests.last())
        val catalogRequests = requests.count { it.first == 0x923c }
        val allDay = transfer.dayPhotos(paginatedDates.first().key)
        assertEquals(101, allDay.totalObjects)
        assertEquals(202, allDay.photos.size)
        assertEquals(101L, allDay.photos.first().handle and 0xffffffffL)
        assertEquals(1L, allDay.photos.last().handle and 0xffffffffL)
        assertEquals(false, allDay.hasMore)
        assertEquals(catalogRequests, requests.count { it.first == 0x923c })
        // Off-day download still succeeds if recording the committed file fails.
        failHistory = true
        val firstPageHandle = allDay.photos.first().handle
        assertEquals(WifiImageTransferStatus.Saved, transfer.download(firstPageHandle) {}.status)
        transfer.closeBrowser()
        assertEquals(0x9207, requests.last().first)
        queue.close()
        events.close()
    }

    @Test
    fun versionFourDateCatalogGroupsTheRecordedLocalDayAndServesPagesWithoutExtraTraffic() = runTest {
        val connection = EventConnection()
        val events = PtpIpEventMonitor(connection, backgroundScope)
        val requests = mutableListOf<Pair<Int, List<Long>>>()
        val replies = Channel<PtpIpPacket>(Channel.UNLIMITED)
        val may1Noon = 1714564800000L // 2024-05-01T12:00:00 camera-local
        val may2Early = 1714609800000L // 2024-05-02T00:30:00 camera-local
        val transport = object : PtpIpCommandTransport {
            override suspend fun receive() = replies.receive()
            override suspend fun send(packet: PtpIpPacket) {
                if (packet.type != 6) return
                fun read(at: Int, size: Int): Long = (0 until size).fold(0L) { n, i ->
                    n or ((packet.body[at + i].toLong() and 255) shl (i * 8))
                }

                val code = read(4, 2).toInt()
                val id = read(6, 4).toInt()
                requests += code to (10 until packet.body.size step 4).map { read(it, 4) }
                val data = when (code) {
                    0x9207 -> {
                        connection.packets.send(
                            PtpIpPacket(
                                8, number(0xc222, 2) + number(id.toLong(), 4) +
                                        number(0x9207d30f, 4) + number(1, 4)
                            )
                        )
                        null
                    }

                    0x923c -> batch(
                        content(1, may1Noon, jpeg, raw), content(2, may2Early, jpeg),
                        content(3, 1000, jpeg)
                    )

                    0x923e -> byteArrayOf(0, 0, 0, 16) + "ftypheic".encodeToByteArray() + ByteArray(4)
                    else -> error("Unexpected operation $code")
                }
                if (data != null) {
                    replies.send(PtpIpOperations.startData(id, data.size))
                    replies.send(PtpIpOperations.endData(id, data))
                }
                replies.send(PtpIpPacket(7, number(0x2001, 2) + number(id.toLong(), 4)))
            }
        }
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val ready = SonyPtpInitializationResult.Ready(
            "4.00", 310,
            SonyExtendedDeviceInfo(300, emptySet(), setOf(0xd30f)),
            PtpDeviceInfo(setOf(0x9207, 0x923c, 0x923d, 0x923e)), null
        )
        val transfer = SonyImageTransfer(queue, ready, events) { error("No file") }
        val may2Handle = (1L shl 56) or (1L shl 32) or 2L
        val may1ArwHandle = (1L shl 56) or (2L shl 32) or 1L
        val epochHandle = (1L shl 56) or (1L shl 32) or 3L
        assertEquals(
            listOf(
                DateGroup("2024-05-02", 1, may2Handle),
                DateGroup("2024-05-01", 1, may1ArwHandle),
                DateGroup("1970-01-01", 1, epochHandle),
            ), transfer.openCatalog(),
            "The recorded local day is used as is; the JPG+RAW pair is one capture"
        )
        val enumerated = requests.size
        // Non-cover handles and previews remain gated until a day is displayed.
        val may1JpgHandle = (1L shl 56) or (1L shl 32) or 1L
        assertEquals(null, transfer.thumbnail(may1JpgHandle))
        assertEquals(null, transfer.preview(may2Handle))
        assertEquals(enumerated, requests.size)
        val day = transfer.dayPhotos("2024-05-01")
        assertEquals(2, day.photos.size)
        assertEquals(1, day.totalObjects)
        // Full 64-bit handles are kept as they are; only a displayed page makes them addressable.
        assertEquals(
            setOf((1L shl 56) or (1L shl 32) or 1L, (1L shl 56) or (2L shl 32) or 1L),
            day.photos.map { it.handle }.toSet()
        )
        assertEquals(enumerated, requests.size)
        assertEquals(null, transfer.thumbnail(999_999L))
        assertEquals(enumerated, requests.size)
        transfer.thumbnail(day.photos.first().handle)
        assertEquals(0x923e, requests.last().first)
        queue.close()
        events.close()
    }

    @Test
    fun versionFourDownloadFailuresKeepTransportReasons() = runTest {
        val connection = EventConnection()
        val events = PtpIpEventMonitor(connection, backgroundScope)
        var hangCodes = emptySet<Int>()
        var failCodes = emptySet<Int>()
        var jpegSize = 600_000L
        val replies = Channel<PtpIpPacket>(Channel.UNLIMITED)
        val transport = object : PtpIpCommandTransport {
            override suspend fun receive() = replies.receive()
            override suspend fun send(packet: PtpIpPacket) {
                if (packet.type != 6) return
                fun read(at: Int, size: Int): Long = (0 until size).fold(0L) { n, i ->
                    n or ((packet.body[at + i].toLong() and 255) shl (i * 8))
                }

                val code = read(4, 2).toInt()
                val id = read(6, 4).toInt()
                val params = (10 until packet.body.size step 4).map { read(it, 4) }
                if (code in failCodes) throw IllegalStateException("connection reset by peer")
                if (code in hangCodes) return
                val data = when (code) {
                    0x9207 -> {
                        connection.packets.send(
                            PtpIpPacket(
                                8, number(0xc222, 2) + number(id.toLong(), 4) +
                                        number(0x9207d30f, 4) + number(1, 4)
                            )
                        )
                        null
                    }

                    0x923c -> batch(content(42, 1000, file(1, 0x3801, "DCIM/100MSDCF/DSC00001.JPG", jpegSize)))
                    0x923d -> ByteArray(params.last().toInt()) { 7 }
                    else -> error("Unexpected operation $code")
                }
                if (data != null) {
                    replies.send(PtpIpOperations.startData(id, data.size))
                    replies.send(PtpIpOperations.endData(id, data))
                }
                replies.send(
                    PtpIpPacket(
                        7, number(0x2001, 2) + number(id.toLong(), 4) +
                                if (code == 0x923d) number(2000, 8) else byteArrayOf()
                    )
                )
            }
        }
        val queue = PtpIpCommandQueue(transport, backgroundScope)
        val ready = SonyPtpInitializationResult.Ready(
            "4.00", 310,
            SonyExtendedDeviceInfo(300, emptySet(), setOf(0xd30f)),
            PtpDeviceInfo(setOf(0x9207, 0x923c, 0x923d)), null
        )
        var aborted = false
        val transfer = SonyImageTransfer(queue, ready, events) {
            object : CameraImageDestination {
                override suspend fun write(bytes: ByteArray) {}
                override suspend fun commit() {}
                override suspend fun abort() {
                    aborted = true
                }
            }
        }
        val dates = transfer.openCatalog()
        val handle = transfer.dayPhotos(dates.single().key).photos.single().handle
        // A hanging or broken catalog revalidation query is a communication failure.
        hangCodes = setOf(0x923c)
        assertEquals(WifiTransferFailureReason.Timeout, transfer.download(handle) {}.failureReason)
        hangCodes = emptySet()
        failCodes = setOf(0x923c)
        assertEquals(WifiTransferFailureReason.Protocol, transfer.download(handle) {}.failureReason)
        failCodes = emptySet()
        // Genuinely changed metadata still reports CatalogChanged.
        jpegSize = 600_001
        assertEquals(WifiTransferFailureReason.CatalogChanged, transfer.download(handle) {}.failureReason)
        jpegSize = 600_000
        // Chunk reads keep their transport reason too.
        hangCodes = setOf(0x923d)
        assertEquals(WifiTransferFailureReason.Timeout, transfer.download(handle) {}.failureReason)
        assertTrue(aborted)
        hangCodes = emptySet()
        failCodes = setOf(0x923d)
        assertEquals(WifiTransferFailureReason.Protocol, transfer.download(handle) {}.failureReason)
        queue.close()
        events.close()
    }
}
