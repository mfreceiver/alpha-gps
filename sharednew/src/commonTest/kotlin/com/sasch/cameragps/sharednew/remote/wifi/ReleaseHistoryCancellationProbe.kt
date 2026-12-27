package com.sasch.cameragps.sharednew.remote.wifi

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ReleaseHistoryCancellationProbe : WifiLoggingTest() {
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
    fun cancellationAfterCommitDoesNotWaitForOptionalHistory() = runTest {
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
        val recordingStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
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
                recordingStarted.complete(Unit)
                kotlinx.coroutines.delay(2_000)
                recordedRevision = expectedRevision
                if (expectedRevision == revision.value) recorded += identity to mediaId
            }
        }
        val transfer = SonyImageTransfer(queue, ready, events, decodeNonJpegThumbnail = { bytes ->
            decodedThumbnail = bytes
            null
        }, decodePreview = { bytes ->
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

        val result = kotlinx.coroutines.CompletableDeferred<WifiImageTransferState>()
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
    }
}
