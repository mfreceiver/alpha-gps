package com.sasch.cameragps.sharednew.remote.wifi

import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class AndroidPtpIpConnectionTest : WifiLoggingTest() {
    @Test
    fun cancelledReadThatConsumesBytesRetiresSocketBeforeNextCommand() = runBlocking {
        val started = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val closed = CompletableDeferred<Unit>()
        val writes = java.util.concurrent.atomic.AtomicInteger()
        val socket = object : Socket() {
            @Volatile var retired = false
            override fun close() { retired = true; release.countDown(); closed.complete(Unit) }
            override fun getOutputStream() = object : java.io.OutputStream() {
                override fun write(b: Int) { if (retired) throw java.io.IOException(); writes.incrementAndGet() }
                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (retired) throw java.io.IOException()
                    writes.incrementAndGet()
                }
            }
            override fun getInputStream() = object : java.io.InputStream() {
                override fun read(): Int = error("bulk read expected")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    started.countDown()
                    release.await()
                    byteArrayOf(14, 0, 0, 0).copyInto(b, off)
                    return 4
                }
            }
        }
        val transport = AndroidPtpIpConnection(socket)
        val queue = PtpIpCommandQueue(transport, this, timeoutMs = 100)
        val releaser = thread {
            started.await()
            Thread.sleep(250)
            release.countDown()
        }
        try {
            assertEquals(PtpIpTransactionResult.Uncertain, queue.executeNoData(0x1002))
            assertEquals(PtpIpTransactionResult.Closed, queue.executeNoData(0xD2C6))
            assertEquals(1, writes.get())
            withTimeout(1_000) { closed.await() }
            kotlin.test.assertTrue(socket.retired)
        } finally {
            queue.close()
            transport.close()
            releaser.join()
        }
    }

    @Test
    fun cancelledReadThatConsumesBytesReportsStreamLossWithoutAnotherCommand() = runBlocking {
        val started = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val closed = CompletableDeferred<Unit>()
        val writes = java.util.concurrent.atomic.AtomicInteger()
        val socket = object : Socket() {
            @Volatile var retired = false
            override fun close() { retired = true; release.countDown(); closed.complete(Unit) }
            override fun getOutputStream() = object : java.io.OutputStream() {
                override fun write(b: Int) { if (retired) throw java.io.IOException(); writes.incrementAndGet() }
                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (retired) throw java.io.IOException()
                    writes.incrementAndGet()
                }
            }
            override fun getInputStream() = object : java.io.InputStream() {
                override fun read(): Int = error("bulk read expected")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    started.countDown()
                    release.await()
                    byteArrayOf(14, 0, 0, 0).copyInto(b, off)
                    return 4
                }
            }
        }
        val transport = AndroidPtpIpConnection(socket)
        val queue = PtpIpCommandQueue(transport, this, timeoutMs = 100)
        val eventReads = Channel<PtpIpPacket>()
        val event = object : PtpIpPacketConnection {
            override suspend fun send(packet: PtpIpPacket) = Unit
            override suspend fun receive(): PtpIpPacket = eventReads.receive()
            override suspend fun close() { eventReads.close() }
        }
        val session = PtpIpOpenedSession(PtpIpCommandAck(1, ByteArray(16), "camera", 1), queue, transport, event, this)
        val loss = async(start = CoroutineStart.UNDISPATCHED) { session.streamLoss.first() }
        val releaser = thread {
            started.await()
            Thread.sleep(250)
            release.countDown()
        }
        try {
            assertEquals(PtpIpTransactionResult.Uncertain, queue.executeNoData(0x1002))
            kotlin.test.assertTrue(queue.streamClosed.value)
            assertEquals("command", withTimeout(1_000) { loss.await() })
            assertEquals(1, writes.get())
            withTimeout(1_000) { closed.await() }
            kotlin.test.assertTrue(socket.retired)
        } finally {
            queue.close()
            loss.cancel()
            session.close()
            releaser.join()
        }
    }

    @Test
    fun byteReadsRemainOwnedAfterLaterReads() = runBlocking {
        val input = object : java.io.InputStream() {
            var next = 0
            override fun read(): Int = error("bulk read expected")
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                if (next == 0) {
                    next++
                    throw java.net.SocketTimeoutException()
                }
                if (next == 3) return -1
                bytes[offset] = (next++).toByte()
                return 1
            }
        }
        val socket = object : Socket() {
            override fun getInputStream(): java.io.InputStream = input
        }
        val connection = AndroidCameraByteConnection(socket)
        val first = connection.read()!!
        val second = connection.read()!!
        assertContentEquals(byteArrayOf(1), first)
        assertContentEquals(byteArrayOf(2), second)
        assertEquals(null, connection.read())
    }

    @Test
    fun preservesPacketsAcrossFragmentedAndCombinedTcpReads() = runBlocking {
        ServerSocket(0).use { server ->
            val first = PtpIpPacket(7, byteArrayOf(1, 2, 3))
            val second = PtpIpPacket(8, byteArrayOf(4, 5))
            val encoded = PtpIpPacketCodec.encode(first) + PtpIpPacketCodec.encode(second)
            val worker = thread {
                server.accept().use { peer ->
                    peer.getOutputStream().write(encoded, 0, 3)
                    peer.getOutputStream().write(encoded, 3, encoded.size - 3)
                }
            }
            val socket = Socket("127.0.0.1", server.localPort)
            val connection = AndroidPtpIpConnection(socket)
            try {
                val receivedFirst = withTimeout(3_000) { connection.receive() }
                val receivedSecond = withTimeout(3_000) { connection.receive() }
                assertEquals(first.type, receivedFirst.type)
                assertContentEquals(first.body, receivedFirst.body)
                assertEquals(second.type, receivedSecond.type)
                assertContentEquals(second.body, receivedSecond.body)
            } finally {
                connection.close()
                worker.join(3_000)
            }
        }
    }

    @Test
    fun putsThePacketOnTheWireAsLaidOutAndReadsAPresetFrame() = runBlocking {
        // Both byte strings are written out by hand from the PTP/IP packet layout (length and type,
        // little endian). The request is what must reach the camera for an Operation Request without
        // parameters (code 0x1002, transaction 2); the response is the Cmd_Response the camera sends
        // (code 0x2001, same transaction, no parameters). Neither side is built with the codec.
        val requestOnTheWire = byteArrayOf(
            0x12, 0x00, 0x00, 0x00, 0x06, 0x00, 0x00, 0x00,
            0x01, 0x00, 0x00, 0x00, 0x02, 0x10, 0x02, 0x00, 0x00, 0x00,
        )
        // 14 bytes in total: 8 of header, the 2-byte code, the 4-byte transaction.
        val responseFromTheCamera = byteArrayOf(
            0x0e, 0x00, 0x00, 0x00, 0x07, 0x00, 0x00, 0x00, 0x01, 0x20, 0x02, 0x00, 0x00, 0x00,
        )
        val reachedTheCamera = LinkedBlockingQueue<ByteArray>()
        ServerSocket(0).use { server ->
            val worker = thread {
                server.accept().use { peer ->
                    peer.soTimeout = 3_000
                    val request = ByteArray(requestOnTheWire.size)
                    val input = peer.getInputStream()
                    var filled = 0
                    while (filled < request.size) {
                        val count = input.read(request, filled, request.size - filled)
                        if (count < 0) break
                        filled += count
                    }
                    reachedTheCamera.put(request.copyOf(filled))
                    // The frame arrives in two pieces, as TCP may deliver it.
                    peer.getOutputStream().write(responseFromTheCamera, 0, 5)
                    peer.getOutputStream().write(responseFromTheCamera, 5, responseFromTheCamera.size - 5)
                }
            }
            val socket = Socket("127.0.0.1", server.localPort)
            val connection = AndroidPtpIpConnection(socket)
            try {
                connection.send(PtpIpPacket(6, byteArrayOf(0x01, 0x00, 0x00, 0x00, 0x02, 0x10, 0x02, 0x00, 0x00, 0x00)))
                assertContentEquals(requestOnTheWire, reachedTheCamera.poll(3, TimeUnit.SECONDS))
                val response = withTimeout(3_000) { connection.receive() }
                assertEquals(7, response.type, "packet type")
                assertContentEquals(byteArrayOf(0x01, 0x20, 0x02, 0x00, 0x00, 0x00), response.body, "response payload")
                assertEquals(
                    PtpIpOperationResponse(code = 0x2001, transactionId = 2, parameters = emptyList()),
                    PtpIpOperations.response(response),
                )
            } finally {
                connection.close()
                worker.join(3_000)
            }
        }
    }
}
