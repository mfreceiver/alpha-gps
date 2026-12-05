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
        for (declared in listOf(limit + 1, 0xFFFF_FFFFL)) {
            var reads = 0
            val connection = CameraPtpIpConnection(object : CameraByteConnection {
                override suspend fun write(bytes: ByteArray) = Unit
                override suspend fun read(): ByteArray? {
                    reads += 1
                    // The first read delivers the header alone; every further read would be body.
                    return if (reads == 1) header(declared) else null
                }
                override suspend fun close() = Unit
            })
            val failure = assertFailsWith<IllegalArgumentException> { connection.receive() }
            assertEquals("Invalid PTP/IP packet length: $declared", failure.message)
            assertEquals(1, reads, "a header declaring $declared bytes must not get its body requested")
        }
        // Exactly at the limit the header is accepted and the body is asked for.
        var reads = 0
        val connection = CameraPtpIpConnection(object : CameraByteConnection {
            override suspend fun write(bytes: ByteArray) = Unit
            override suspend fun read(): ByteArray? {
                reads += 1
                return if (reads == 1) header(limit) else null
            }
            override suspend fun close() = Unit
        })
        assertFailsWith<CameraByteStreamClosed> { connection.receive() }
        assertEquals(2, reads)
    }

    /** A packet header announcing [length] bytes, little endian, delivered without any body. */
    private fun header(length: Long, type: Int = 6): ByteArray = ByteArray(PtpIpPacketCodec.HEADER_BYTES).also {
        for (index in 0..3) it[index] = (length ushr (index * 8)).toByte()
        it[4] = type.toByte()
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
