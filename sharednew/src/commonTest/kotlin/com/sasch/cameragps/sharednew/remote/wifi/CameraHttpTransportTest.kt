package com.sasch.cameragps.sharednew.remote.wifi

import kotlinx.coroutines.test.runTest
import kotlin.reflect.KClass
import kotlin.test.*

class CameraHttpTransportTest : WifiLoggingTest() {
    private class Connection(response: String, fragmentSize: Int = 1) : CameraByteConnection {
        val chunks = ArrayDeque(response.encodeToByteArray().asList().chunked(fragmentSize).map { it.toByteArray() })
        var request = ""
        var closed = false
        override suspend fun write(bytes: ByteArray) { request += bytes.decodeToString() }
        override suspend fun read() = chunks.removeFirstOrNull()
        override suspend fun close() { closed = true }
    }
    private suspend fun open(connection: Connection) = CameraHttpTransport { host, port ->
        assertEquals("192.168.0.1", host)
        assertEquals(8080, port)
        connection
    }.open(SonyLiveViewEndpoint.fromUrl("http://192.168.0.1:8080/live?frame=1", "192.168.0.1"))

    private suspend fun SonyLiveViewByteStream.body(): String = buildString {
        while (true) append((read() ?: break).decodeToString())
    }

    @Test fun fragmentedChunkedBodyAndRequest() = runTest {
        val connection = Connection("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3;foo=bar\r\nabc\r\n2\r\nde\r\n0\r\n\r\n")
        val stream = open(connection)
        assertEquals("abcde", stream.body())
        assertTrue(connection.request.startsWith("GET /live?frame=1 HTTP/1.1\r\nHost: 192.168.0.1:8080\r\n"))
        stream.close()
        assertTrue(connection.closed)
    }
    @Test fun wholeBodyChunkTransfersOwnershipWithoutCopying() = runTest {
        val body = ByteArray(16 * 1024) { it.toByte() }
        val connection = object : CameraByteConnection {
            val chunks = ArrayDeque(listOf("HTTP/1.1 200 OK\r\n\r\n".encodeToByteArray(), body))
            override suspend fun write(bytes: ByteArray) = Unit
            override suspend fun read() = chunks.removeFirstOrNull()
            override suspend fun close() = Unit
        }
        val stream = CameraHttpTransport { _, _ -> connection }.open(
            SonyLiveViewEndpoint.fromUrl("http://192.168.0.1/live", "192.168.0.1")
        )
        assertSame(body, stream.read())
        assertNull(stream.read())
    }
    @Test fun returnedChunksStayOwnedAcrossReadsAndChunkBoundaries() = runTest {
        val stream = open(Connection("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n3\r\ndef\r\n0\r\n\r\n", 1024))
        val first = stream.read()!!
        val second = stream.read()!!
        assertContentEquals("abc".encodeToByteArray(), first)
        assertContentEquals("def".encodeToByteArray(), second)
        second.fill(0)
        assertContentEquals("abc".encodeToByteArray(), first)
        assertNull(stream.read())
    }
    @Test fun contentLengthStopsBeforeTrailingBytes() = runTest {
        assertEquals("abc", open(Connection("HTTP/1.0 200 OK\r\nContent-Length: 3\r\n\r\nabcEXTRA", 1024)).body())
    }
    @Test fun unframedBodyEndsAtEof() = runTest {
        assertEquals("abc", open(Connection("HTTP/1.0 200 OK\r\n\r\nabc")).body())
    }
    @Test fun classifiesTruncatedBodyChunkAndFramingLine() = runTest {
        val cases = listOf(
            "Content-Length: 9\r\n\r\nabc" to CameraHttpPart.Body,
            "Content-Length: 9223372036854775807\r\n\r\n" to CameraHttpPart.Body,
            "Transfer-Encoding: chunked\r\n\r\n9\r\nabc" to CameraHttpPart.Chunk,
            "Transfer-Encoding: chunked\r\n\r\n3\r\nabc\r" to CameraHttpPart.FramingLine,
            "Content-Length: 9\r" to CameraHttpPart.FramingLine,
        )
        for ((response, part) in cases) {
            val failure = assertFailsWith<CameraHttpTruncated> {
                open(Connection("HTTP/1.1 200 OK\r\n$response")).body()
            }
            assertEquals(part, failure.part)
        }
    }
    @Test fun refusesRedirects() = runTest {
        val connection = Connection("HTTP/1.1 302 Found\r\nLocation: http://example.com/\r\n\r\n")
        assertFailsWith<SonyLiveViewHttpStatus> { open(connection) }
        assertTrue(connection.closed)
    }

    // A head the framing rules reject is an argument problem, reported while opening, and the
    // connection behind it is closed. Each kind is checked for its own exception category and the
    // stage that reports it (opening, or the first read of the body); the wording of the diagnostic
    // is not part of the contract (F-T10), and two limits of the same category are told apart by a
    // head that exactly fits and one that is a single byte too much.
    @Test fun ambiguousFramingHeadersAreRejectedWhileOpening() = runTest {
        for (headers in listOf(
            "Content-Length: 1\r\nContent-Length: 1",
            "Transfer-Encoding: chunked\r\nTransfer-Encoding: chunked",
            "Content-Length: 1\r\nTransfer-Encoding: chunked",
        )) assertRejectedHead(headers, IllegalArgumentException::class)
    }
    @Test fun unknownEncodingsAreRejectedWhileOpening() = runTest {
        assertRejectedHead("Content-Encoding: gzip", IllegalArgumentException::class)
        assertRejectedHead("Transfer-Encoding: gzip", IllegalArgumentException::class)
        assertRejectedHead("Transfer-Encoding: chunked, gzip", IllegalArgumentException::class)
    }
    // A length that cannot be read at all is a state problem, not an argument one.
    @Test fun unreadableContentLengthIsAnIllegalStateWhileOpening() = runTest {
        for (value in listOf("-1", "abc", "9223372036854775808")) {
            assertRejectedHead("Content-Length: $value", IllegalStateException::class)
        }
    }
    // One line holds at most 8192 bytes before its LF ("X: " + 8188 letters + CR); one more is too long.
    @Test fun headerLinesAreLimitedToEightKibibytes() = runTest {
        val widest = "X: ${"a".repeat(8188)}"
        assertEquals("ok", open(Connection("HTTP/1.1 200 OK\r\n$widest\r\nContent-Length: 2\r\n\r\nok")).body())
        assertRejectedHead("X: ${"a".repeat(8189)}\r\nContent-Length: 2", IllegalArgumentException::class)
    }
    // The lines after the status line, CR LF included, hold at most 16 KiB:
    // (8191 + 2) + (8187 + 2) + 2 for the blank line = 16384; one more letter is too much.
    @Test fun headerBlockIsLimitedToSixteenKibibytes() = runTest {
        val first = "X: ${"a".repeat(8188)}"
        val widest = "$first\r\nY: ${"a".repeat(8184)}"
        assertEquals("ok", open(Connection("HTTP/1.0 200 OK\r\n$widest\r\n\r\nok", 4096)).body())
        val tooMuch = "$first\r\nY: ${"a".repeat(8185)}"
        assertRejectedHead(tooMuch, IllegalArgumentException::class)
    }
    // The framing of the body is only read once the head is open. A chunk of 8 MiB is still
    // accepted and yields its data; the stream just ends before the announced chunk does.
    @Test fun anEightMibibyteChunkIsAcceptedAndReadsItsData() = runTest {
        val stream = open(Connection("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n800000\r\nabc", 1024))
        assertEquals("abc", stream.read()?.decodeToString())
        assertEquals(CameraHttpPart.Chunk, assertFailsWith<CameraHttpTruncated> { stream.read() }.part)
    }
    // A larger chunk is a state problem of the body: the head opens, the first read reports it.
    @Test fun largerChunksAreAnIllegalStateWhileReadingTheBody() = runTest {
        for (length in listOf("800001", "FFFFFFFF")) {
            val stream = open(Connection("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n$length\r\nabc"))
            val failure = assertFails { stream.read() }
            assertEquals(IllegalStateException::class, failure::class, "chunk length $length")
        }
    }
    @Test fun aNonHexadecimalChunkLengthIsAnIllegalArgumentWhileReadingTheBody() = runTest {
        val stream = open(Connection("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nZZ\r\nabc"))
        val failure = assertFails { stream.read() }
        assertEquals(IllegalArgumentException::class, failure::class)
    }

    /** Opens a response carrying [headers] and checks the exception category and that the connection closed. */
    private suspend fun assertRejectedHead(headers: String, type: KClass<out Throwable>) {
        val connection = Connection("HTTP/1.1 200 OK\r\n$headers\r\n\r\n")
        val failure = assertFails { open(connection) }
        assertEquals(type, failure::class, headers)
        assertTrue(connection.closed, "a rejected head must close its connection ($headers)")
    }
}
