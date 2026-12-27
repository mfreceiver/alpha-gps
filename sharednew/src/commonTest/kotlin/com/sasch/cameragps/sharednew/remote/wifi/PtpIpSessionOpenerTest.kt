package com.sasch.cameragps.sharednew.remote.wifi

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PtpIpSessionOpenerTest : WifiLoggingTest() {
    @Test
    fun invalidEventHandshakeClosesCommandDespiteBlockedEventClose() = runTest {
        val command = FakeConnection().apply { replies.trySend(commandAck()) }
        val eventBase = FakeConnection().apply { replies.trySend(PtpIpPacket(0, byteArrayOf())) }
        val gate = CompletableDeferred<Unit>()
        var eventCloses = 0
        val event = object : PtpIpPacketConnection by eventBase {
            override suspend fun close() = withContext(NonCancellable) { eventCloses++; gate.await(); eventBase.close() }
        }
        val connections = ArrayDeque<PtpIpPacketConnection>(listOf(command, event))
        val opening = async { PtpIpSessionOpener(PtpIpConnectionFactory { connections.removeFirst() }, backgroundScope).open(ByteArray(16), "AlphaGPS") }
        try {
            advanceTimeBy(2_000); runCurrent()
            assertTrue(command.closed)
            assertTrue(opening.isCompleted)
            assertNull(opening.await())
            assertEquals(1, eventCloses)
        } finally { gate.complete(Unit); runCurrent() }
        assertTrue(eventBase.closed)
    }

    @Test
    fun handshakeCleanupFailurePreservesTypedConnectionFailure() = runTest {
        val base = FakeConnection().apply { replies.trySend(commandAck()) }
        var closes = 0
        val command = object : PtpIpPacketConnection by base {
            override suspend fun close() { closes++; base.close(); error("close failed") }
        }
        val expected = WifiRemoteConnectException(WifiRemoteFailure.NetworkBlockedByVpn)
        var connects = 0
        val opener = PtpIpSessionOpener(PtpIpConnectionFactory { if (connects++ == 0) command else throw expected }, backgroundScope)
        assertSame(expected, assertFailsWith<WifiRemoteConnectException> { opener.open(ByteArray(16), "AlphaGPS") })
        assertEquals(1, closes)
    }

    @Test
    fun cancelledOrTimedOutHandshakeBoundsCleanupAndClosesEachChannelOnce() = runTest {
        for (cancel in listOf(false, true)) {
            val command = FakeConnection().apply { replies.trySend(commandAck()) }
            val eventBase = FakeConnection()
            val gate = CompletableDeferred<Unit>()
            var eventCloses = 0
            val event = object : PtpIpPacketConnection by eventBase {
                override suspend fun close() = withContext(NonCancellable) { eventCloses++; gate.await(); eventBase.close() }
            }
            val connections = ArrayDeque<PtpIpPacketConnection>(listOf(command, event))
            val opening = async { PtpIpSessionOpener(PtpIpConnectionFactory { connections.removeFirst() }, backgroundScope, 100).open(ByteArray(16), "AlphaGPS") }
            try {
                runCurrent()
                if (cancel) opening.cancel() else advanceTimeBy(100)
                runCurrent()
                assertTrue(command.closed)
                advanceTimeBy(1_001); runCurrent()
                assertTrue(opening.isCompleted)
                if (cancel) assertTrue(opening.isCancelled) else assertNull(opening.await())
                assertEquals(1, eventCloses)
            } finally { gate.complete(Unit); runCurrent() }
            assertTrue(eventBase.closed)
        }
    }

    @Test
    fun normalCloseWaitsForBothPhysicalCloses() = runTest {
        val command = FakeConnection().apply { replies.trySend(commandAck()) }
        val eventBase = FakeConnection().apply { replies.trySend(PtpIpPacket(PtpIpHandshake.INIT_EVENT_ACK, byteArrayOf())) }
        val release = CompletableDeferred<Unit>()
        val event = object : PtpIpPacketConnection by eventBase {
            override suspend fun close() { release.await(); eventBase.close() }
        }
        val connections = ArrayDeque<PtpIpPacketConnection>(listOf(command, event))
        val session = assertNotNull(PtpIpSessionOpener(
            PtpIpConnectionFactory { connections.removeFirst() }, backgroundScope,
        ).open(ByteArray(16), "AlphaGPS"))
        val closing = async { session.close() }
        try {
            advanceTimeBy(2_000)
            runCurrent()
            assertTrue(command.closed)
            assertTrue(!closing.isCompleted)
        } finally { release.complete(Unit) }
        closing.await()
        assertTrue(eventBase.closed)
    }
    @Test
    fun lostEventBlockedCloseDoesNotBlockCommandCloseOrNextSession() = runTest {
        val command = FakeConnection().apply { replies.trySend(commandAck()) }
        val eventBase = FakeConnection().apply { replies.trySend(PtpIpPacket(PtpIpHandshake.INIT_EVENT_ACK, byteArrayOf())) }
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val event = object : PtpIpPacketConnection by eventBase {
            override suspend fun close() = withContext(NonCancellable) {
                entered.complete(Unit)
                release.await()
                eventBase.close()
            }
        }
        val nextCommand = FakeConnection().apply { replies.trySend(commandAck()) }
        val nextEvent = FakeConnection().apply { replies.trySend(PtpIpPacket(PtpIpHandshake.INIT_EVENT_ACK, byteArrayOf())) }
        val connections = ArrayDeque<PtpIpPacketConnection>(listOf(command, event, nextCommand, nextEvent))
        val opener = PtpIpSessionOpener(PtpIpConnectionFactory { connections.removeFirst() }, backgroundScope)
        val session = assertNotNull(opener.open(ByteArray(16), "AlphaGPS"))
        try {
            eventBase.replies.close()
            runCurrent()
            assertTrue(entered.isCompleted)
            val closing = async { session.close() }
            advanceTimeBy(2_000)
            runCurrent()
            assertTrue(command.closed, "command close must start independently")
            assertTrue(closing.isCompleted, "blocked physical close must not indefinitely prevent reconnect")
            closing.await()
            assertNotNull(opener.open(ByteArray(16), "AlphaGPS")).close()
        } finally {
            release.complete(Unit)
            runCurrent()
        }
    }
    @Test
    fun closeFailureIsAttemptedOnceAndDoesNotPreventOtherChannelClose() = runTest {
        val command = FakeConnection().apply { replies.trySend(commandAck()) }
        val eventBase = FakeConnection().apply { replies.trySend(PtpIpPacket(PtpIpHandshake.INIT_EVENT_ACK, byteArrayOf())) }
        var eventCloseCalls = 0
        val event = object : PtpIpPacketConnection by eventBase {
            override suspend fun close() {
                eventCloseCalls++
                eventBase.close()
                throw IllegalStateException("close failed after release")
            }
        }
        val connections = ArrayDeque<PtpIpPacketConnection>(listOf(command, event))
        val session = assertNotNull(PtpIpSessionOpener(
            PtpIpConnectionFactory { connections.removeFirst() }, backgroundScope,
        ).open(ByteArray(16), "AlphaGPS"))
        eventBase.replies.close()
        runCurrent()
        session.close()
        assertEquals(1, eventCloseCalls)
        assertTrue(command.closed)
    }
    private class FakeConnection : PtpIpPacketConnection {
        val sent = mutableListOf<PtpIpPacket>()
        val replies = Channel<PtpIpPacket>(Channel.UNLIMITED)
        var closed = false

        override suspend fun send(packet: PtpIpPacket) { sent += packet }
        override suspend fun receive(): PtpIpPacket = replies.receive()
        override suspend fun close() { closed = true; replies.close() }
    }

    private fun commandAck(): PtpIpPacket = PtpIpPacket(
        PtpIpHandshake.INIT_COMMAND_ACK,
        byteArrayOf(5, 0, 0, 0) + ByteArray(16) + byteArrayOf(0x41, 0, 0, 0, 0, 0, 1, 0),
    )

    @Test
    fun opensCommandThenEventWithAcknowledgedConnectionNumber() = runTest {
        val command = FakeConnection().apply { replies.trySend(commandAck()) }
        val event = FakeConnection().apply { replies.trySend(PtpIpPacket(PtpIpHandshake.INIT_EVENT_ACK, byteArrayOf())) }
        val connections = ArrayDeque(listOf(command, event))
        val opener = PtpIpSessionOpener(PtpIpConnectionFactory { connections.removeFirst() }, backgroundScope)

        val session = assertNotNull(opener.open(ByteArray(16), "AlphaGPS"))
        assertEquals(PtpIpHandshake.INIT_COMMAND_REQUEST, command.sent.single().type)
        assertEquals(PtpIpHandshake.INIT_EVENT_REQUEST, event.sent.single().type)
        assertEquals(5, event.sent.single().body[0].toInt())
        assertEquals(5, session.camera.connectionNumber)
        session.close()
        assertTrue(command.closed)
        assertTrue(event.closed)
    }

    @Test
    fun initFailureClosesOnlyOpenedConnection() = runTest {
        val command = FakeConnection().apply { replies.trySend(PtpIpPacket(PtpIpHandshake.INIT_FAIL, byteArrayOf(1, 0, 0, 0))) }
        val opener = PtpIpSessionOpener(PtpIpConnectionFactory { command }, backgroundScope)
        assertNull(opener.open(ByteArray(16), "AlphaGPS"))
        assertTrue(command.closed)
    }

    @Test
    fun eventSocketFailureKeepsNetworkGuidanceAndClosesCommandSocket() = runTest {
        val command = FakeConnection().apply { replies.trySend(commandAck()) }
        val failure = WifiRemoteConnectException(WifiRemoteFailure.NetworkConnectionFailed)
        var connections = 0
        val opener = PtpIpSessionOpener(PtpIpConnectionFactory {
            if (connections++ == 0) command else throw failure
        }, backgroundScope)
        assertSame(failure, assertFailsWith<WifiRemoteConnectException> {
            opener.open(ByteArray(16), "AlphaGPS")
        })
        assertTrue(command.closed)
    }

    @Test
    fun badEventFrameAbortsCommandsEvenWhenNormalCloseAlreadyStarted() = runTest {
        for (closeFirst in listOf(false, true)) {
            val command = FakeConnection().apply { replies.trySend(commandAck()) }
            val eventReads = Channel<ByteArray>(Channel.UNLIMITED)
            var eventClosed = false
            val closeEntered = CompletableDeferred<Unit>()
            val allowClose = CompletableDeferred<Unit>()
            val event = CameraPtpIpConnection(object : CameraByteConnection {
                override suspend fun write(bytes: ByteArray) = Unit
                override suspend fun read(): ByteArray? = eventReads.receiveCatching().getOrNull()
                override suspend fun close() { closeEntered.complete(Unit); allowClose.await(); eventClosed = true; eventReads.close() }
            })
            eventReads.send(PtpIpPacketCodec.encode(PtpIpPacket(PtpIpHandshake.INIT_EVENT_ACK, byteArrayOf())))
            val connections = ArrayDeque<PtpIpPacketConnection>(listOf(command, event))
            val session = assertNotNull(PtpIpSessionOpener(
                PtpIpConnectionFactory { connections.removeFirst() }, backgroundScope,
            ).open(ByteArray(16), "AlphaGPS"))
            val operations = listOf(0x1001, 0x1002, 0x1003, 0x9201, 0x9202)
            val info = byteArrayOf(100, 0, 6, 0, 0, 0, 1, 0, 1, 0, 0, 0, 0,
                operations.size.toByte(), 0, 0, 0) +
                operations.flatMap { listOf(it.toByte(), (it ushr 8).toByte()) }.toByteArray()
            command.replies.send(PtpIpPacket(PtpIpPacketType.START_DATA,
                byteArrayOf(1, 0, 0, 0, info.size.toByte(), 0, 0, 0, 0, 0, 0, 0)))
            command.replies.send(PtpIpPacket(PtpIpPacketType.END_DATA, byteArrayOf(1, 0, 0, 0) + info))
            command.replies.send(PtpIpPacket(PtpIpPacketType.OPERATION_RESPONSE, byteArrayOf(1, 0x20, 1, 0, 0, 0)))
            command.replies.send(PtpIpPacket(PtpIpPacketType.OPERATION_RESPONSE, byteArrayOf(1, 0x20, 2, 0, 0, 0)))
            val initialization = async { session.initializeSony() }
            runCurrent() // OpenSession succeeded; the next initialization command is pending.
            assertEquals(4, command.sent.size) // handshake plus three commands
            val capture = async { session.commands.executeNoData(0xD2C6) }
            runCurrent()
            val close = if (closeFirst) async { session.close() } else null
            runCurrent()
            eventReads.send(byteArrayOf(7, 0, 0, 0, 0, 0, 0, 0))
            runCurrent()
            try {
                assertTrue(closeEntered.isCompleted)
                // Independent cleanup may already have physically closed the command channel.
                command.replies.trySend(PtpIpPacket(PtpIpPacketType.OPERATION_RESPONSE, byteArrayOf(1, 0x20, 3, 0, 0, 0)))
                runCurrent()
                assertTrue(capture.isCompleted, "capture must be released immediately; closeFirst=$closeFirst")
                assertEquals(PtpIpTransactionResult.Closed, capture.await())
                assertTrue(initialization.isCompleted)
                assertEquals(4, command.sent.size, "queued capture and CloseSession must not be sent")
            } finally { allowClose.complete(Unit) }
            runCurrent()
            assertTrue(command.closed)
            assertTrue(eventClosed)
            close?.await()
            session.close()
        }
    }

    @Test
    fun lostEventConnectionClosesCommandConnection() = runTest {
        val command = FakeConnection().apply { replies.trySend(commandAck()) }
        val event = FakeConnection().apply { replies.trySend(PtpIpPacket(PtpIpHandshake.INIT_EVENT_ACK, byteArrayOf())) }
        val connections = ArrayDeque(listOf(command, event))
        val opener = PtpIpSessionOpener(PtpIpConnectionFactory { connections.removeFirst() }, backgroundScope)
        assertNotNull(opener.open(ByteArray(16), "AlphaGPS"))
        event.replies.close()
        runCurrent()
        assertTrue(command.closed)
        assertTrue(event.closed)
    }
}
