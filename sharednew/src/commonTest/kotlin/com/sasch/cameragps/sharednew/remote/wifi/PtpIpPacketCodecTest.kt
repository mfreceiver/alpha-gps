package com.sasch.cameragps.sharednew.remote.wifi

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PtpIpPacketCodecTest {
    @Test
    fun fragmentedHeaderAndBodyThenCombinedPackets() {
        val decoder = PtpIpPacketCodec()
        val first = PtpIpPacket(6, byteArrayOf(1, 2, 3))
        val second = PtpIpPacket(7, byteArrayOf(4, 5))
        val encoded = PtpIpPacketCodec.encode(first) + PtpIpPacketCodec.encode(second)

        assertTrue(decoder.feed(encoded.copyOfRange(0, 3)).isEmpty())
        assertTrue(decoder.feed(encoded.copyOfRange(3, 9)).isEmpty())
        val result = decoder.feed(encoded.copyOfRange(9, encoded.size))
        assertEquals(listOf(6, 7), result.map { it.type })
        assertContentEquals(first.body, result[0].body)
        assertContentEquals(second.body, result[1].body)
    }

    @Test
    fun rejectsMalformedAndOversizedLengthsBeforeBufferingBody() {
        val decoder = PtpIpPacketCodec(maxPacketBytes = 16)
        assertFailsWith<IllegalArgumentException> {
            decoder.feed(byteArrayOf(7, 0, 0, 0, 1, 0, 0, 0))
        }
        decoder.reset()
        assertFailsWith<IllegalArgumentException> {
            decoder.feed(byteArrayOf(17, 0, 0, 0, 1, 0, 0, 0))
        }
        assertFailsWith<IllegalArgumentException> {
            PtpIpPacketCodec.encode(PtpIpPacket(1, ByteArray(9)), maxPacketBytes = 16)
        }
    }

    @Test
    fun headerAloneOverTheDefaultLimitIsRejectedBeforeAnyBodyIsRead() = runTest {
        // The connection the camera talks to is built with the codec's default limit: 8 MiB per packet.
        val limit = 8L * 1024 * 1024
        // Headers written out by hand, delivered without a body: four bytes of length (little endian,
        // 0x00800000 = the limit), then packet type 6.
        val overTheLimit = listOf(
            limit + 1 to byteArrayOf(0x01, 0x00, 0x80.toByte(), 0x00, 0x06, 0x00, 0x00, 0x00),
            0xFFFF_FFFFL to byteArrayOf(0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0x06, 0x00, 0x00, 0x00),
        )
        for ((declared, header) in overTheLimit) {
            var reads = 0
            val connection = CameraPtpIpConnection(object : CameraByteConnection {
                override suspend fun write(bytes: ByteArray) = Unit
                override suspend fun read(): ByteArray? {
                    reads += 1
                    // The first read delivers the header alone; every further read would be body.
                    return if (reads == 1) header else null
                }
                override suspend fun close() = Unit
            })
            val failure = assertFailsWith<CameraByteStreamClosed> { connection.receive() }
            assertEquals("Invalid PTP/IP packet length: $declared", failure.cause?.message)
            assertEquals(1, reads, "a header declaring $declared bytes must not get its body requested")
        }
        // Exactly at the limit the header is accepted and the body is asked for.
        val atTheLimit = byteArrayOf(0x00, 0x00, 0x80.toByte(), 0x00, 0x06, 0x00, 0x00, 0x00)
        var reads = 0
        val connection = CameraPtpIpConnection(object : CameraByteConnection {
            override suspend fun write(bytes: ByteArray) = Unit
            override suspend fun read(): ByteArray? {
                reads += 1
                return if (reads == 1) atTheLimit else null
            }
            override suspend fun close() = Unit
        })
        assertFailsWith<CameraByteStreamClosed> { connection.receive() }
        assertEquals(2, reads)
    }

    // ---- Frames written out by hand from the PTP/IP packet layout ------------------------------
    // Bytes 0-3: the packet length, little endian, header included. Bytes 4-7: the packet type.
    // The decoder tests never call the encoder; the encoder tests never call the decoder.

    /** A Cmd_Response as a camera sends it: type 7, code 0x2001 (OK), transaction 5, one parameter. */
    private val okResponse = byteArrayOf(
        0x12, 0x00, 0x00, 0x00, // 18 bytes in total
        0x07, 0x00, 0x00, 0x00, // operation response
        0x01, 0x20, // response code 0x2001 = OK
        0x05, 0x00, 0x00, 0x00, // transaction 5
        0x78, 0x56, 0x34, 0x12, // parameter 0x12345678
    )
    private val okResponsePayload = byteArrayOf(0x01, 0x20, 0x05, 0x00, 0x00, 0x00, 0x78, 0x56, 0x34, 0x12)

    @Test
    fun decodesAHandWrittenResponseArrivingOneByteAtATime() {
        val decoder = PtpIpPacketCodec()
        var delivered = emptyList<PtpIpPacket>()
        okResponse.forEachIndexed { index, byte ->
            val packets = decoder.feed(byteArrayOf(byte))
            if (index < okResponse.lastIndex) assertTrue(packets.isEmpty(), "byte $index must not complete a packet")
            else delivered = packets
        }
        val packet = delivered.single()
        assertEquals(7, packet.type, "packet type")
        assertContentEquals(okResponsePayload, packet.body, "payload: code, transaction, parameter; header dropped")
        val response = PtpIpOperations.response(packet)
        assertEquals(0x2001, response.code)
        assertEquals(5, response.transactionId)
        assertEquals(listOf(0x12345678L), response.parameters)
    }

    @Test
    fun decodesTwoHandWrittenFramesThatArriveInOneRead() {
        val startData = byteArrayOf(
            0x14, 0x00, 0x00, 0x00, // 20 bytes in total
            0x09, 0x00, 0x00, 0x00, // start of data
            0x05, 0x00, 0x00, 0x00, // transaction 5
            0x03, 0x00, 0x00, 0x00, // 3 bytes announced
            0x00, 0x00, 0x00, 0x00, // reserved
        )
        val packets = PtpIpPacketCodec().feed(startData + okResponse)
        assertEquals(listOf(9, 7), packets.map { it.type })
        assertContentEquals(byteArrayOf(0x05, 0x00, 0x00, 0x00, 0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00), packets[0].body)
        assertEquals(5, packets[0].dataTransactionId())
        assertContentEquals(okResponsePayload, packets[1].body)
    }

    @Test
    fun encodesTheLengthBeforeTheTypeAndThePayloadAfterThem() {
        // 8 + 300 = 308 = 0x134 bytes in total, type 12 (end of data), then the 300 payload bytes as they are.
        val payload = ByteArray(300) { (it * 7 + 3).toByte() }
        assertContentEquals(
            byteArrayOf(0x34, 0x01, 0x00, 0x00, 0x0c, 0x00, 0x00, 0x00) + payload,
            PtpIpPacketCodec.encode(PtpIpPacket(12, payload)),
        )
    }

    @Test
    fun dataPacketsMatchTheLittleEndianLayout() {
        // Start_Data: 20 bytes, type 9, transaction 9, 0x12345 bytes announced, reserved 0.
        assertContentEquals(
            byteArrayOf(0x14, 0x00, 0x00, 0x00, 0x09, 0x00, 0x00, 0x00, 0x09, 0x00, 0x00, 0x00, 0x45, 0x23, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00),
            PtpIpPacketCodec.encode(PtpIpOperations.startData(transactionId = 9, byteCount = 0x12345)),
        )
        // End_Data: 8 + 4 + 3 = 15 bytes, type 12, transaction 9, the data as it is.
        assertContentEquals(
            byteArrayOf(0x0f, 0x00, 0x00, 0x00, 0x0c, 0x00, 0x00, 0x00, 0x09, 0x00, 0x00, 0x00, 0xab.toByte(), 0xcd.toByte(), 0xef.toByte()),
            PtpIpPacketCodec.encode(PtpIpOperations.endData(transactionId = 9, data = byteArrayOf(0xab.toByte(), 0xcd.toByte(), 0xef.toByte()))),
        )
    }

    @Test
    fun resetDiscardsOldConnectionFragment() {
        val decoder = PtpIpPacketCodec()
        decoder.feed(byteArrayOf(10, 0, 0))
        decoder.reset()
        val packet = PtpIpPacket(2, byteArrayOf(9))
        val result = decoder.feed(PtpIpPacketCodec.encode(packet))
        assertEquals(1, result.size)
        assertEquals(2, result.single().type)
        assertContentEquals(packet.body, result.single().body)
    }

    @Test
    fun operationRequestMatchesApkObservedLittleEndianLayout() {
        val packet = PtpIpOperations.request(0x1002, 1, listOf(1))
        assertContentEquals(
            byteArrayOf(
                22, 0, 0, 0, // total packet length
                6, 0, 0, 0, // operation request
                1, 0, 0, 0, // no-data or data-in phase
                2, 0x10, // operation code
                1, 0, 0, 0, // transaction ID
                1, 0, 0, 0, // parameter
            ),
            PtpIpPacketCodec.encode(packet),
        )
    }

    @Test
    fun acceptsOneByteReadsAndHeaderOnlyPackets() {
        val decoder = PtpIpPacketCodec()
        val encoded = PtpIpPacketCodec.encode(PtpIpPacket(4, byteArrayOf()))
        val packets = encoded.flatMap { decoder.feed(byteArrayOf(it)) }
        assertEquals(1, packets.size)
        assertEquals(4, packets.single().type)
        assertTrue(packets.single().body.isEmpty())
    }
}
